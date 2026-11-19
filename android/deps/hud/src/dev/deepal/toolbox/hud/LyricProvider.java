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
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

final class LyricProvider {
    interface Callback {
        void onResult(String trackKey, LrcLyrics lyrics, String state,
                      String message, boolean cached);
    }

    private static final String USER_AGENT =
            "DeepalToolbox/0.5.5 (https://github.com/yukiryo/deepal-toolbox)";
    private static final String[] CATALOGS = {"netease", "qq", "kugou"};
    private static final long CATALOG_WAIT_SECONDS = 8L;
    private static final long LRCLIB_WAIT_SECONDS = 16L;
    private static final int CONNECT_TIMEOUT_MS = 6_000;
    private static final int READ_TIMEOUT_MS = 7_000;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_CACHE_FILES = 64;

    private final File cacheDirectory;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "hud-lyrics-network");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile String latestKey = "";
    private volatile long generation;

    LyricProvider(Context context) {
        cacheDirectory = new File(context.getCacheDir(), "hud-lyrics");
    }

    void request(HudTrack track, Callback callback) {
        if (closed.get()) return;
        String key = track.lyricsKey();
        latestKey = key;
        long requestGeneration = ++generation;
        worker.execute(() -> load(track, key, requestGeneration, callback));
    }

    void close() {
        closed.set(true);
        generation++;
        worker.shutdownNow();
    }

    private void load(HudTrack track, String key, long requestGeneration, Callback callback) {
        if (!current(key, requestGeneration)) return;
        File cache = cacheFile(key);
        LrcLyrics cachedLyrics = readCache(cache);
        if (cachedLyrics != null) {
            callback.onResult(key, cachedLyrics, "ready", "", true);
            return;
        }
        try {
            FetchResult result = fetch(track);
            if (!current(key, requestGeneration)) return;
            if (result.lyrics != null) {
                writeCache(cache, result.raw);
                cleanupCache();
                callback.onResult(key, result.lyrics, "ready", result.message, false);
            } else {
                callback.onResult(key, null, result.state,
                        result.message == null || result.message.isEmpty()
                                ? "没有找到同步歌词" : result.message,
                        false);
            }
        } catch (Throwable error) {
            if (!current(key, requestGeneration)) return;
            callback.onResult(key, null, "error", readable(error), false);
        }
    }

    private boolean current(String key, long requestGeneration) {
        return !closed.get() && requestGeneration == generation && key.equals(latestKey);
    }

    static FetchResult fetch(HudTrack track) {
        int durationSeconds = track.durationMs > 0L
                ? (int) Math.round(track.durationMs / 1000.0) : 0;
        List<String> misses = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        ExecutorService providerWorker = Executors.newFixedThreadPool(
                CATALOGS.length + 1, runnable -> {
            Thread thread = new Thread(runnable, "hud-lyrics-provider");
            thread.setDaemon(true);
            return thread;
        });
        List<Future<CatalogLyrics.Hit>> catalogFutures = new ArrayList<>();
        Future<FetchResult> lrclibFuture = null;
        try {
            for (String catalog : CATALOGS) {
                Callable<CatalogLyrics.Hit> task = () ->
                        CatalogLyrics.load(catalog, track.title, track.artist, track.durationMs);
                catalogFutures.add(providerWorker.submit(task));
            }
            lrclibFuture = providerWorker.submit(() -> fetchLrclib(track, durationSeconds));
            for (int index = 0; index < CATALOGS.length; index++) {
                String catalog = CATALOGS[index];
                String label = CatalogLyrics.label(catalog);
                CatalogLyrics.Hit hit;
                try {
                    hit = catalogFutures.get(index).get(
                            CATALOG_WAIT_SECONDS, TimeUnit.SECONDS);
                } catch (TimeoutException timeout) {
                    catalogFutures.get(index).cancel(true);
                    errors.add(label + "：连接超时");
                    continue;
                } catch (Throwable error) {
                    errors.add(label + "：请求失败");
                    continue;
                }
                if (hit == null) {
                    misses.add(label);
                    continue;
                }
                if (hit.raw != null && !hit.raw.isEmpty()) {
                    LrcLyrics lyrics = LrcLyrics.parse(hit.raw);
                    if (lyrics != null) return FetchResult.ready(lyrics, hit.raw, label);
                }
                if (hit.message != null && !hit.message.isEmpty()) {
                    errors.add(label + "：" + hit.message);
                } else {
                    misses.add(label);
                }
            }

            FetchResult lrclib;
            try {
                lrclib = lrclibFuture.get(LRCLIB_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException timeout) {
                lrclibFuture.cancel(true);
                errors.add("LRCLIB：连接超时");
                lrclib = null;
            } catch (Throwable error) {
                errors.add("LRCLIB：请求失败");
                lrclib = null;
            }
            if (lrclib != null) {
                if (lrclib.lyrics != null || "instrumental".equals(lrclib.state)) {
                    return lrclib;
                }
                if ("error".equals(lrclib.state)) {
                    errors.add("LRCLIB：" + lrclib.message);
                } else {
                    misses.add("LRCLIB");
                }
            }
        } finally {
            for (Future<CatalogLyrics.Hit> future : catalogFutures) future.cancel(true);
            if (lrclibFuture != null) lrclibFuture.cancel(true);
            providerWorker.shutdownNow();
        }

        if (misses.isEmpty() && !errors.isEmpty()) {
            return FetchResult.error("歌词服务暂时不可用：" + errors.get(0));
        }
        return FetchResult.missing("没有可用的同步歌词（已尝试 4 个歌词来源）");
    }

    static List<String> providerOrder() {
        List<String> order = new ArrayList<>();
        Collections.addAll(order, CATALOGS);
        order.add("lrclib");
        return order;
    }

    private static FetchResult fetchLrclib(HudTrack track, int durationSeconds) {
        FetchResult exactMissing = null;
        String exact = "https://lrclib.net/api/get?track_name=" + encode(track.title)
                + (track.artist.isEmpty() ? "" : "&artist_name=" + encode(track.artist))
                + (track.album.isEmpty() ? "" : "&album_name=" + encode(track.album))
                + (durationSeconds > 0 ? "&duration=" + durationSeconds : "");
        try {
            FetchResult exactResult = fromRecord(getJsonObject(exact), durationSeconds);
            if (exactResult.lyrics != null || "instrumental".equals(exactResult.state)) {
                return exactResult;
            }
            exactMissing = exactResult;
        } catch (HttpStatusException status) {
            if (status.status != 404) {
                return FetchResult.error(readable(status));
            }
        } catch (Throwable error) {
            return FetchResult.error(readable(error));
        }

        List<JSONObject> records = new ArrayList<>();
        try {
            if (!track.artist.isEmpty()) {
                readSearchResults("https://lrclib.net/api/search?track_name="
                        + encode(track.title) + "&artist_name=" + encode(track.artist), records);
                if (records.isEmpty()) {
                    readSearchResults("https://lrclib.net/api/search?track_name="
                            + encode(track.title), records);
                }
            } else {
                readSearchResults("https://lrclib.net/api/search?track_name="
                        + encode(track.title), records);
            }
            JSONObject best = chooseBest(records, track, durationSeconds);
            if (best == null) {
                return exactMissing == null ? FetchResult.missing("没有找到同步歌词")
                        : FetchResult.missing(exactMissing.message);
            }
            FetchResult result = fromRecord(best, durationSeconds);
            return result.lyrics == null
                    ? FetchResult.missing(result.message) : result;
        } catch (Throwable error) {
            return FetchResult.error(readable(error));
        }
    }

    private static void readSearchResults(String address, List<JSONObject> into) throws Exception {
        JSONArray records = getJsonArray(address);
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

    private static FetchResult fromRecord(JSONObject record, int durationSeconds) {
        if (record == null) return FetchResult.missing("没有找到同步歌词");
        if (record.optBoolean("instrumental", false)) {
            return FetchResult.instrumental("这首歌是纯音乐");
        }
        String synced = record.optString("syncedLyrics", "");
        if (synced != null && !synced.isEmpty()) {
            LrcLyrics lyrics = LrcLyrics.parse(synced);
            if (lyrics != null) return FetchResult.ready(lyrics, synced, "LRCLIB");
        }
        String plain = record.optString("plainLyrics", "");
        return FetchResult.missing(plain != null && !plain.isEmpty()
                ? "只有非同步歌词，HUD 不能按进度显示" : "没有找到同步歌词");
    }

    private static JSONObject getJsonObject(String address) throws Exception {
        return new JSONObject(get(address));
    }

    private static JSONArray getJsonArray(String address) throws Exception {
        return new JSONArray(get(address));
    }

    private static String get(String address) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(address).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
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
                    if (output.size() + read > MAX_RESPONSE_BYTES) {
                        throw new IOException("歌词响应过大");
                    }
                    output.write(buffer, 0, read);
                }
                return new String(output.toByteArray(), "UTF-8");
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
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
            temporary = new File(cacheDirectory, file.getName() + ".tmp");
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

        private FetchResult(LrcLyrics lyrics, String raw, String state, String message) {
            this.lyrics = lyrics;
            this.raw = raw == null ? "" : raw;
            this.state = state;
            this.message = message == null ? "" : message;
        }

        static FetchResult ready(LrcLyrics lyrics, String raw, String message) {
            return new FetchResult(lyrics, raw, "ready", message);
        }

        static FetchResult missing(String message) {
            return new FetchResult(null, "", "missing", message);
        }

        static FetchResult error(String message) {
            return new FetchResult(null, "", "error", message);
        }

        static FetchResult instrumental(String message) {
            return new FetchResult(null, "", "instrumental", message);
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
