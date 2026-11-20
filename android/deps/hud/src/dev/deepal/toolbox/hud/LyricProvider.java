package dev.deepal.toolbox.hud;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class LyricProvider {
    interface Callback {
        void onResult(String trackKey, LrcLyrics lyrics, String state,
                      String message, boolean cached,
                      String source, long elapsedMs, String summary);
    }

    static final class CacheHit {
        final LrcLyrics lyrics;
        final String state;
        final String message;
        final String source;
        final String summary;

        CacheHit(LrcLyrics lyrics, String state, String message, String source, String summary) {
            this.lyrics = lyrics;
            this.state = state;
            this.message = message == null ? "" : message;
            this.source = source == null ? "" : source;
            this.summary = summary == null ? "" : summary;
        }
    }

    private static final String USER_AGENT =
            "DeepalToolbox/0.5.12 (https://github.com/yukiryo/deepal-toolbox)";
    private static final String[] CATALOGS = {"netease", "qq", "kugou"};
    private static final long DOMESTIC_BUDGET_MS = 3_500L;
    private static final long LRCLIB_BUDGET_MS = 5_000L;
    private static final int CONNECT_TIMEOUT_MS = 3_000;
    private static final int READ_TIMEOUT_MS = 4_000;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_CACHE_FILES = 64;
    private static final int MAX_MEMORY_CACHE = 48;
    private static final long NEGATIVE_CACHE_TTL_NS = TimeUnit.SECONDS.toNanos(60L);

    private final File cacheDirectory;
    private final ExecutorService coordinatorPool = createPool("hud-lyrics-coord", 4);
    private final ExecutorService providerPool = createPool("hud-lyrics-provider", 12);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object requestLock = new Object();
    private final Object cacheLock = new Object();
    private final LinkedHashMap<String, MemoryEntry> memoryCache =
            new LinkedHashMap<String, MemoryEntry>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, MemoryEntry> eldest) {
                    return size() > MAX_MEMORY_CACHE;
                }
            };
    private volatile String latestKey = "";
    private volatile long generation;
    private RequestCancel activeCancel;
    private Future<?> activeFuture;

    LyricProvider(Context context) {
        cacheDirectory = new File(context.getCacheDir(), "hud-lyrics");
    }

    CacheHit peekMemory(HudTrack track) {
        if (track == null || closed.get()) return null;
        return peekMemoryByKey(track.lyricsKey());
    }

    void request(HudTrack track, Callback callback) {
        if (closed.get()) return;
        String key = track.lyricsKey();
        final RequestCancel nextCancel = new RequestCancel();
        final RequestCancel previousCancel;
        final Future<?> previousFuture;
        final long requestGeneration;
        synchronized (requestLock) {
            if (closed.get()) return;
            previousCancel = activeCancel;
            previousFuture = activeFuture;
            activeCancel = nextCancel;
            activeFuture = null;
            latestKey = key;
            requestGeneration = ++generation;
        }
        if (previousCancel != null) {
            previousCancel.cancel();
        }
        if (previousFuture != null) {
            previousFuture.cancel(true);
        }
        try {
            Future<?> submitted = coordinatorPool.submit(
                    () -> load(track, key, requestGeneration, nextCancel, callback));
            boolean cancelNew = false;
            synchronized (requestLock) {
                if (!closed.get() && generation == requestGeneration && activeCancel == nextCancel) {
                    activeFuture = submitted;
                } else {
                    cancelNew = true;
                }
            }
            if (cancelNew) {
                nextCancel.cancel();
                submitted.cancel(true);
            }
        } catch (Throwable ignored) {
            nextCancel.cancel();
        }
    }

    void cancelActive() {
        RequestCancel toCancel;
        Future<?> toInterrupt;
        synchronized (requestLock) {
            latestKey = "";
            generation++;
            toCancel = activeCancel;
            activeCancel = null;
            toInterrupt = activeFuture;
            activeFuture = null;
        }
        if (toCancel != null) toCancel.cancel();
        if (toInterrupt != null) toInterrupt.cancel(true);
    }

    void close() {
        closed.set(true);
        RequestCancel toCancel;
        Future<?> toInterrupt;
        synchronized (requestLock) {
            generation++;
            toCancel = activeCancel;
            activeCancel = null;
            toInterrupt = activeFuture;
            activeFuture = null;
        }
        if (toCancel != null) toCancel.cancel();
        if (toInterrupt != null) toInterrupt.cancel(true);
        coordinatorPool.shutdownNow();
        providerPool.shutdownNow();
    }

    private void load(HudTrack track, String key, long requestGeneration,
                      RequestCancel cancel, Callback callback) {
        if (!current(key, requestGeneration) || cancel.isCancelled()) return;
        long startNs = System.nanoTime();
        CacheHit memoryHit = peekMemoryByKey(key);
        if (memoryHit != null) {
            long elapsedMs = elapsedMs(startNs);
            callback.onResult(key, memoryHit.lyrics, memoryHit.state, memoryHit.message,
                    true, memoryHit.source, elapsedMs, memoryHit.summary);
            return;
        }
        File cache = cacheFile(key);
        LrcLyrics cachedLyrics = readCache(cache);
        if (cachedLyrics != null) {
            long elapsedMs = elapsedMs(startNs);
            String summary = "本地缓存:命中(" + elapsedMs + "ms)";
            putMemory(key, new MemoryEntry(cachedLyrics, "ready", "", "disk-cache",
                    System.nanoTime()));
            if (!current(key, requestGeneration) || cancel.isCancelled()) return;
            callback.onResult(key, cachedLyrics, "ready", "", true, "disk-cache", elapsedMs,
                    summary);
            try {
                cache.setLastModified(System.currentTimeMillis());
            } catch (Throwable ignored) {
            }
            return;
        }
        try {
            FetchResult result = fetch(track, cancel, providerPool);
            if (!current(key, requestGeneration) || cancel.isCancelled()
                    || "cancelled".equals(result.state)) return;
            if (result.lyrics != null) {
                putMemory(key, new MemoryEntry(result.lyrics, "ready", result.message,
                        result.source, System.nanoTime()));
                callback.onResult(key, result.lyrics, "ready", result.message, false,
                        result.source, result.elapsedMs, result.summary);
                writeCache(cache, result.raw);
                cleanupCache();
            } else {
                String message = result.message == null || result.message.isEmpty()
                        ? "没有找到同步歌词" : result.message;
                if ("instrumental".equals(result.state) || "missing".equals(result.state)) {
                    putMemory(key, new MemoryEntry(null, result.state, message,
                            result.source, System.nanoTime()));
                }
                callback.onResult(key, null, result.state, message, false,
                        result.source, result.elapsedMs, result.summary);
            }
        } catch (Throwable error) {
            if (!current(key, requestGeneration) || cancel.isCancelled()) return;
            long elapsedMs = elapsedMs(startNs);
            callback.onResult(key, null, "error", readable(error), false, "error",
                    elapsedMs, "匹配异常(" + elapsedMs + "ms)");
        }
    }

    private boolean current(String key, long requestGeneration) {
        return !closed.get() && requestGeneration == generation && key.equals(latestKey);
    }

    static FetchResult fetch(HudTrack track) {
        ExecutorService localPool = createPool("hud-lyrics-once", CATALOGS.length + 1);
        try {
            return fetch(track, new RequestCancel(), localPool);
        } finally {
            localPool.shutdownNow();
        }
    }

    static FetchResult fetch(HudTrack track, RequestCancel cancel, ExecutorService executor) {
        long startNs = System.nanoTime();
        RequestCancel rootCancel = cancel == null ? new RequestCancel() : cancel;
        if (rootCancel.isCancelled()) {
            return FetchResult.cancelled(elapsedMs(startNs));
        }
        int durationSeconds = track.durationMs > 0L
                ? (int) Math.round(track.durationMs / 1000.0) : 0;
        List<String> misses = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        List<String> traces = new ArrayList<>();
        boolean domesticInstrumental = false;
        String instrumentalProvider = "";

        RequestCancel domesticCancel = rootCancel.child();
        CompletionService<ProviderOutcome> completion =
                new ExecutorCompletionService<>(executor);
        List<Future<ProviderOutcome>> domesticFutures = new ArrayList<>(CATALOGS.length);
        try {
            for (final String catalog : CATALOGS) {
                final String label = CatalogLyrics.label(catalog);
                domesticFutures.add(completion.submit(() -> {
                    long itemStartNs = System.nanoTime();
                    CatalogLyrics.Hit hit = CatalogLyrics.load(
                            catalog, track.title, track.artist, track.durationMs, domesticCancel);
                    return new ProviderOutcome(catalog, label, hit, elapsedMs(itemStartNs));
                }));
            }

            long domesticDeadlineNs = startNs + TimeUnit.MILLISECONDS.toNanos(DOMESTIC_BUDGET_MS);
            int completed = 0;
            while (completed < CATALOGS.length) {
                if (rootCancel.isCancelled()) {
                    return FetchResult.cancelled(elapsedMs(startNs));
                }
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(
                        domesticDeadlineNs - System.nanoTime());
                if (remainingMs <= 0L) {
                    traces.add("国内源超时(" + DOMESTIC_BUDGET_MS + "ms)");
                    errors.add("国内歌词源：连接超时");
                    break;
                }
                Future<ProviderOutcome> finished;
                try {
                    finished = completion.poll(remainingMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return FetchResult.cancelled(elapsedMs(startNs));
                }
                if (finished == null) {
                    traces.add("国内源超时(" + DOMESTIC_BUDGET_MS + "ms)");
                    errors.add("国内歌词源：连接超时");
                    break;
                }
                completed++;
                ProviderOutcome outcome;
                try {
                    outcome = finished.get();
                } catch (Throwable error) {
                    errors.add("国内歌词源：请求失败");
                    continue;
                }
                if (outcome == null || outcome.hit == null) {
                    continue;
                }
                if (outcome.hit.cancelled) {
                    continue;
                }
                if (outcome.hit.hasLyrics()) {
                    LrcLyrics lyrics = LrcLyrics.parse(outcome.hit.raw);
                    if (lyrics != null && !lyrics.isPureMusicNotice()) {
                        traces.add(outcome.label + ":命中(" + outcome.elapsedMs + "ms)");
                        domesticCancel.cancel();
                        return FetchResult.ready(lyrics, outcome.hit.raw, outcome.label,
                                outcome.provider, elapsedMs(startNs), joinTraces(traces));
                    }
                }
                if (outcome.hit.instrumental) {
                    domesticInstrumental = true;
                    if (instrumentalProvider.isEmpty()) instrumentalProvider = outcome.provider;
                    traces.add(outcome.label + ":纯音乐(" + outcome.elapsedMs + "ms)");
                } else if (outcome.hit.message != null && !outcome.hit.message.isEmpty()) {
                    errors.add(outcome.label + "：" + outcome.hit.message);
                    traces.add(outcome.label + ":异常(" + outcome.elapsedMs + "ms)");
                } else {
                    misses.add(outcome.label);
                    traces.add(outcome.label + ":未命中(" + outcome.elapsedMs + "ms)");
                }
            }
        } finally {
            domesticCancel.cancel();
            for (Future<ProviderOutcome> future : domesticFutures) {
                future.cancel(true);
            }
        }

        if (rootCancel.isCancelled()) {
            return FetchResult.cancelled(elapsedMs(startNs));
        }
        if (domesticInstrumental) {
            return FetchResult.instrumental("这首歌是纯音乐", instrumentalProvider,
                    elapsedMs(startNs), joinTraces(traces));
        }

        RequestCancel lrclibCancel = rootCancel.child();
        Future<FetchResult> lrclibFuture = null;
        long lrclibStartNs = System.nanoTime();
        try {
            lrclibFuture = executor.submit(
                    () -> fetchLrclib(track, durationSeconds, lrclibCancel, startNs));
            FetchResult lrclib = lrclibFuture.get(LRCLIB_BUDGET_MS, TimeUnit.MILLISECONDS);
            long lrclibElapsedMs = elapsedMs(lrclibStartNs);
            if (lrclib != null) {
                if (lrclib.lyrics != null) {
                    traces.add("LRCLIB:命中(" + lrclibElapsedMs + "ms)");
                    return FetchResult.ready(lrclib.lyrics, lrclib.raw, "LRCLIB", "lrclib",
                            elapsedMs(startNs), joinTraces(traces));
                }
                if ("instrumental".equals(lrclib.state)) {
                    traces.add("LRCLIB:纯音乐(" + lrclibElapsedMs + "ms)");
                    return FetchResult.instrumental(lrclib.message, "lrclib",
                            elapsedMs(startNs), joinTraces(traces));
                }
                if ("cancelled".equals(lrclib.state)) {
                    return FetchResult.cancelled(elapsedMs(startNs));
                }
                if ("error".equals(lrclib.state)) {
                    errors.add("LRCLIB：" + lrclib.message);
                    traces.add("LRCLIB:异常(" + lrclibElapsedMs + "ms)");
                } else {
                    misses.add("LRCLIB");
                    traces.add("LRCLIB:未命中(" + lrclibElapsedMs + "ms)");
                }
            }
        } catch (TimeoutException timeout) {
            lrclibCancel.cancel();
            errors.add("LRCLIB：连接超时");
            traces.add("LRCLIB:超时(" + LRCLIB_BUDGET_MS + "ms)");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            lrclibCancel.cancel();
            return FetchResult.cancelled(elapsedMs(startNs));
        } catch (Throwable error) {
            errors.add("LRCLIB：请求失败");
            traces.add("LRCLIB:异常(" + elapsedMs(lrclibStartNs) + "ms)");
        } finally {
            lrclibCancel.cancel();
            if (lrclibFuture != null) lrclibFuture.cancel(true);
        }

        if (rootCancel.isCancelled()) {
            return FetchResult.cancelled(elapsedMs(startNs));
        }
        long totalElapsedMs = elapsedMs(startNs);
        String summary = joinTraces(traces);
        if (misses.isEmpty() && !errors.isEmpty()) {
            return FetchResult.error("歌词服务暂时不可用：" + errors.get(0), totalElapsedMs, summary);
        }
        return FetchResult.missing("没有可用的同步歌词（已尝试 4 个歌词来源）",
                totalElapsedMs, summary);
    }

    static List<String> providerOrder() {
        List<String> order = new ArrayList<>();
        Collections.addAll(order, CATALOGS);
        order.add("lrclib");
        return order;
    }

    private static FetchResult fetchLrclib(HudTrack track, int durationSeconds,
                                           RequestCancel cancel, long startNs) {
        FetchResult exactMissing = null;
        String cleanedTitle = LyricSearch.cleanTitle(track.title);
        String queryTitle = cleanedTitle.isEmpty() ? track.title : cleanedTitle;
        String primaryArtist = LyricSearch.primaryArtist(track.artist);
        String exact = "https://lrclib.net/api/get?track_name=" + encode(queryTitle)
                + (primaryArtist.isEmpty() ? "" : "&artist_name=" + encode(primaryArtist))
                + (track.album.isEmpty() ? "" : "&album_name=" + encode(track.album))
                + (durationSeconds > 0 ? "&duration=" + durationSeconds : "");
        try {
            if (cancel != null) cancel.throwIfCancelled();
            FetchResult exactResult = fromRecord(getJsonObject(exact, cancel), durationSeconds,
                    elapsedMs(startNs));
            if (exactResult.lyrics != null || "instrumental".equals(exactResult.state)) {
                return exactResult;
            }
            exactMissing = exactResult;
        } catch (RequestCancel.CancelledException cancelled) {
            return FetchResult.cancelled(elapsedMs(startNs));
        } catch (HttpStatusException status) {
            if (status.status != 404) {
                return FetchResult.error(readable(status), elapsedMs(startNs), "");
            }
        } catch (Throwable error) {
            if (cancel != null && cancel.isCancelled()) {
                return FetchResult.cancelled(elapsedMs(startNs));
            }
            return FetchResult.error(readable(error), elapsedMs(startNs), "");
        }

        List<JSONObject> records = new ArrayList<>();
        try {
            if (cancel != null) cancel.throwIfCancelled();
            if (!primaryArtist.isEmpty()) {
                readSearchResults("https://lrclib.net/api/search?track_name="
                        + encode(queryTitle) + "&artist_name=" + encode(primaryArtist),
                        records, cancel);
            } else {
                readSearchResults("https://lrclib.net/api/search?track_name="
                        + encode(queryTitle), records, cancel);
            }
            JSONObject best = chooseBest(records, track, durationSeconds);
            if (best == null) {
                return exactMissing == null
                        ? FetchResult.missing("没有找到同步歌词", elapsedMs(startNs), "")
                        : FetchResult.missing(exactMissing.message, elapsedMs(startNs), "");
            }
            FetchResult result = fromRecord(best, durationSeconds, elapsedMs(startNs));
            return result.lyrics == null
                    ? FetchResult.missing(result.message, elapsedMs(startNs), "") : result;
        } catch (RequestCancel.CancelledException cancelled) {
            return FetchResult.cancelled(elapsedMs(startNs));
        } catch (Throwable error) {
            if (cancel != null && cancel.isCancelled()) {
                return FetchResult.cancelled(elapsedMs(startNs));
            }
            return FetchResult.error(readable(error), elapsedMs(startNs), "");
        }
    }

    private static void readSearchResults(String address, List<JSONObject> into,
                                          RequestCancel cancel) throws Exception {
        JSONArray records = getJsonArray(address, cancel);
        for (int index = 0; index < records.length(); index++) {
            JSONObject record = records.optJSONObject(index);
            if (record != null) into.add(record);
        }
    }

    private static JSONObject chooseBest(List<JSONObject> records, HudTrack track,
                                         int durationSeconds) {
        List<Ranked> ranked = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JSONObject record : records) {
            String synced = record.optString("syncedLyrics", "");
            if (synced == null || synced.isEmpty()) continue;
            String title = record.optString("trackName", "");
            String artist = record.optString("artistName", "");
            int candidateSeconds = record.optInt("duration", 0);
            long candidateDurationMs = candidateSeconds > 0
                    ? candidateSeconds * 1000L : 0L;
            if (!LyricSearch.plausibleMatch(track.title, track.artist, track.durationMs,
                    title, artist, candidateDurationMs)) continue;
            int score = LyricSearch.score(track.title, track.artist, track.durationMs,
                    title, artist, candidateDurationMs);
            String key = title + "\n" + artist + "\n" + synced;
            if (!seen.add(key)) continue;
            long distance = durationSeconds > 0 && candidateSeconds > 0
                    ? Math.abs(candidateSeconds - durationSeconds) : Long.MAX_VALUE;
            ranked.add(new Ranked(record, score, distance));
        }
        if (ranked.isEmpty()) return null;
        Collections.sort(ranked, (left, right) -> {
            if (left.score != right.score) return Integer.compare(right.score, left.score);
            return Long.compare(left.distance, right.distance);
        });
        return ranked.get(0).record;
    }

    private static FetchResult fromRecord(JSONObject record, int durationSeconds, long elapsedMs) {
        if (record == null) return FetchResult.missing("没有找到同步歌词", elapsedMs, "");
        if (record.optBoolean("instrumental", false)) {
            return FetchResult.instrumental("这首歌是纯音乐", "lrclib", elapsedMs, "");
        }
        String synced = record.optString("syncedLyrics", "");
        if (synced != null && !synced.isEmpty()) {
            LrcLyrics lyrics = LrcLyrics.parse(synced);
            if (lyrics != null) {
                if (lyrics.isPureMusicNotice()) {
                    return FetchResult.instrumental("这首歌是纯音乐", "lrclib", elapsedMs, "");
                }
                return FetchResult.ready(lyrics, synced, "LRCLIB", "lrclib", elapsedMs, "");
            }
        }
        String plain = record.optString("plainLyrics", "");
        return FetchResult.missing(plain != null && !plain.isEmpty()
                ? "只有非同步歌词，HUD 不能按进度显示" : "没有找到同步歌词", elapsedMs, "");
    }

    private static JSONObject getJsonObject(String address, RequestCancel cancel) throws Exception {
        return new JSONObject(get(address, cancel));
    }

    private static JSONArray getJsonArray(String address, RequestCancel cancel) throws Exception {
        return new JSONArray(get(address, cancel));
    }

    private static String get(String address, RequestCancel cancel) throws Exception {
        if (cancel != null) cancel.throwIfCancelled();
        HttpURLConnection connection = null;
        boolean keepAlive = false;
        try {
            connection = (HttpURLConnection) new URL(address).openConnection();
            if (cancel != null) cancel.register(connection);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                drainQuietly(connection.getErrorStream());
                if (status == 429) {
                    throw new HttpStatusException(status, "歌词服务繁忙，请稍后再试");
                }
                if (status == 503) {
                    throw new HttpStatusException(status, "歌词服务暂时不可用");
                }
                throw new HttpStatusException(status, "歌词服务返回 " + status);
            }
            int length = connection.getContentLength();
            if (length > MAX_RESPONSE_BYTES) throw new IOException("歌词响应过大");
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream(
                         length > 0 ? Math.min(length, 64 * 1024) : 8192)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (cancel != null) cancel.throwIfCancelled();
                    if (output.size() + read > MAX_RESPONSE_BYTES) {
                        throw new IOException("歌词响应过大");
                    }
                    output.write(buffer, 0, read);
                }
                keepAlive = true;
                return new String(output.toByteArray(), "UTF-8");
            }
        } finally {
            if (cancel != null) cancel.unregister(connection);
            if (connection != null && !keepAlive) connection.disconnect();
        }
    }

    private static void drainQuietly(InputStream stream) {
        if (stream == null) return;
        try (InputStream input = stream) {
            byte[] buffer = new byte[2048];
            int total = 0;
            int read;
            while (total < 16384 && (read = input.read(buffer)) != -1) {
                total += read;
            }
        } catch (Throwable ignored) {
        }
    }

    private CacheHit peekMemoryByKey(String key) {
        synchronized (cacheLock) {
            MemoryEntry entry = memoryCache.get(key);
            if (entry == null) return null;
            if ("ready".equals(entry.state) && entry.lyrics != null) {
                return new CacheHit(entry.lyrics, "ready", entry.message,
                        "memory-cache", "内存缓存:命中(0ms)");
            }
            if (System.nanoTime() - entry.storedAtNs <= NEGATIVE_CACHE_TTL_NS) {
                return new CacheHit(null, entry.state, entry.message,
                        "memory-cache", "内存缓存:" + entry.state + "(0ms)");
            }
            memoryCache.remove(key);
            return null;
        }
    }

    private void putMemory(String key, MemoryEntry entry) {
        synchronized (cacheLock) {
            memoryCache.put(key, entry);
        }
    }

    private static ExecutorService createPool(final String prefix, int maxThreads) {
        final AtomicInteger counter = new AtomicInteger(1);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                maxThreads,
                maxThreads,
                30L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(),
                new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable runnable) {
                        Thread thread = new Thread(runnable,
                                prefix + "-" + counter.getAndIncrement());
                        thread.setDaemon(true);
                        return thread;
                    }
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private static long elapsedMs(long startNs) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs));
    }

    private static String joinTraces(List<String> traces) {
        if (traces == null || traces.isEmpty()) return "";
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < traces.size(); index++) {
            if (index > 0) result.append("，");
            result.append(traces.get(index));
        }
        return result.toString();
    }

    private File cacheFile(String key) {
        return new File(cacheDirectory, sha256(key) + ".lrc");
    }

    private static LrcLyrics readCache(File file) {
        if (!file.isFile() || file.length() <= 0L || file.length() > MAX_RESPONSE_BYTES) {
            return null;
        }
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int offset = 0;
            int read;
            while (offset < bytes.length
                    && (read = input.read(bytes, offset, bytes.length - offset)) >= 0) {
                offset += read;
            }
            if (offset != bytes.length) return null;
            return LrcLyrics.parse(new String(bytes, "UTF-8"));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void writeCache(File file, String raw) {
        if (raw == null || raw.isEmpty()) return;
        File temporary = null;
        try {
            if (!cacheDirectory.isDirectory() && !cacheDirectory.mkdirs()) return;
            temporary = new File(cacheDirectory,
                    file.getName() + "." + System.nanoTime() + ".tmp");
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(raw.getBytes("UTF-8"));
                output.getFD().sync();
            }
            if (!temporary.renameTo(file)) {
                if (file.exists() && !file.delete()) return;
                if (!temporary.renameTo(file)) return;
            }
        } catch (Throwable ignored) {
        } finally {
            if (temporary != null && temporary.exists()) temporary.delete();
        }
    }

    private void cleanupCache() {
        File[] files = cacheDirectory.listFiles();
        if (files == null || files.length <= MAX_CACHE_FILES) return;
        List<File> lyrics = new ArrayList<>();
        for (File file : files) {
            if (file.isFile() && file.getName().endsWith(".lrc")) lyrics.add(file);
        }
        Collections.sort(lyrics, Comparator.comparingLong(File::lastModified));
        int remove = Math.max(0, lyrics.size() - MAX_CACHE_FILES);
        for (int index = 0; index < remove; index++) lyrics.get(index).delete();
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes("UTF-8"));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte item : bytes) result.append(String.format(Locale.ROOT, "%02x", item));
            return result.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(value.hashCode());
        }
    }

    private static String readable(Throwable error) {
        if (error instanceof HttpStatusException) {
            String message = error.getMessage();
            return message == null || message.isEmpty() ? "歌词服务暂时不可用" : message;
        }
        if (error instanceof SocketTimeoutException) return "连接歌词服务超时";
        if (error instanceof UnknownHostException) return "无法连接歌词服务";
        return "歌词匹配失败，请稍后重试";
    }

    private static final class Ranked {
        final JSONObject record;
        final int score;
        final long distance;

        Ranked(JSONObject record, int score, long distance) {
            this.record = record;
            this.score = score;
            this.distance = distance;
        }
    }

    static final class FetchResult {
        final LrcLyrics lyrics;
        final String raw;
        final String state;
        final String message;
        final String source;
        final long elapsedMs;
        final String summary;

        private FetchResult(LrcLyrics lyrics, String raw, String state, String message,
                            String source, long elapsedMs, String summary) {
            this.lyrics = lyrics;
            this.raw = raw == null ? "" : raw;
            this.state = state;
            this.message = message == null ? "" : message;
            this.source = source == null ? "" : source;
            this.elapsedMs = Math.max(0L, elapsedMs);
            this.summary = summary == null ? "" : summary;
        }

        static FetchResult ready(LrcLyrics lyrics, String raw, String message) {
            return ready(lyrics, raw, message, "", 0L, "");
        }

        static FetchResult ready(LrcLyrics lyrics, String raw, String message,
                                 String source, long elapsedMs, String summary) {
            return new FetchResult(lyrics, raw, "ready", message, source, elapsedMs, summary);
        }

        static FetchResult missing(String message, long elapsedMs, String summary) {
            return new FetchResult(null, "", "missing", message, "none", elapsedMs, summary);
        }

        static FetchResult error(String message, long elapsedMs, String summary) {
            return new FetchResult(null, "", "error", message, "error", elapsedMs, summary);
        }

        static FetchResult instrumental(String message, String source,
                                        long elapsedMs, String summary) {
            return new FetchResult(null, "", "instrumental", message, source, elapsedMs, summary);
        }

        static FetchResult cancelled(long elapsedMs) {
            return new FetchResult(null, "", "cancelled", "", "", elapsedMs, "");
        }
    }

    private static final class ProviderOutcome {
        final String provider;
        final String label;
        final CatalogLyrics.Hit hit;
        final long elapsedMs;

        ProviderOutcome(String provider, String label, CatalogLyrics.Hit hit, long elapsedMs) {
            this.provider = provider;
            this.label = label;
            this.hit = hit;
            this.elapsedMs = elapsedMs;
        }
    }

    private static final class MemoryEntry {
        final LrcLyrics lyrics;
        final String state;
        final String message;
        final String source;
        final long storedAtNs;

        MemoryEntry(LrcLyrics lyrics, String state, String message, String source, long storedAtNs) {
            this.lyrics = lyrics;
            this.state = state;
            this.message = message;
            this.source = source;
            this.storedAtNs = storedAtNs;
        }
    }

    private static final class HttpStatusException extends IOException {
        final int status;

        HttpStatusException(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
