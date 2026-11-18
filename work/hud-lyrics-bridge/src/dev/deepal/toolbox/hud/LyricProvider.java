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
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

final class LyricProvider {
    interface Callback {
        void onResult(String trackKey, LrcLyrics lyrics, String state,
                      String message, boolean cached);
    }

    private static final String USER_AGENT =
            "DeepalToolbox/0.4.24 (https://github.com/yukiryo/deepal-toolbox)";
    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int READ_TIMEOUT_MS = 7000;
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
        LrcLyrics cached = readCache(cache);
        if (cached != null) {
            callback.onResult(key, cached, "ready", "", true);
            return;
        }
        try {
            FetchResult result = fetch(track);
            if (!current(key, requestGeneration)) return;
            if (result.lyrics != null) {
                writeCache(cache, result.raw);
                cleanupCache();
                callback.onResult(key, result.lyrics, "ready", "", false);
            } else {
                callback.onResult(key, null, "missing",
                        result.message == null ? "没有找到同步歌词" : result.message, false);
            }
        } catch (Throwable error) {
            if (!current(key, requestGeneration)) return;
            callback.onResult(key, null, "error", readable(error), false);
        }
    }

    private boolean current(String key, long requestGeneration) {
        return !closed.get() && requestGeneration == generation && key.equals(latestKey);
    }

    private FetchResult fetch(HudTrack track) throws Exception {
        String artist = track.artist;
        String album = track.album;
        int durationSeconds = track.durationMs > 0
                ? (int) Math.round(track.durationMs / 1000.0) : 0;
        String exact = "https://lrclib.net/api/get?track_name=" + encode(track.title)
                + (artist.length() == 0 ? "" : "&artist_name=" + encode(artist))
                + (album.length() == 0 ? "" : "&album_name=" + encode(album))
                + (durationSeconds > 0 ? "&duration=" + durationSeconds : "");
        try {
            JSONObject direct = getJsonObject(exact);
            FetchResult result = fromRecord(direct, durationSeconds);
            if (result.lyrics != null) return result;
        } catch (HttpStatusException error) {
            if (error.status != 404) throw error;
        }

        List<JSONObject> candidates = new ArrayList<>();
        if (artist.length() > 0) {
            readSearchResults("https://lrclib.net/api/search?track_name=" + encode(track.title)
                    + "&artist_name=" + encode(artist), candidates);
            if (candidates.isEmpty()) {
                readSearchResults("https://lrclib.net/api/search?track_name="
                        + encode(track.title), candidates);
            }
        } else {
            readSearchResults("https://lrclib.net/api/search?track_name="
                    + encode(track.title), candidates);
        }
        JSONObject best = chooseBest(candidates, track, durationSeconds);
        if (best == null) {
            return FetchResult.missing("没有找到同步歌词");
        }
        FetchResult result = fromRecord(best, durationSeconds);
        return result.lyrics == null ? FetchResult.missing(result.message) : result;
    }

    private void readSearchResults(String url, List<JSONObject> output) throws Exception {
        JSONArray array = getJsonArray(url);
        for (int i = 0; i < array.length(); i++) {
            JSONObject object = array.optJSONObject(i);
            if (object != null) output.add(object);
        }
    }

    private static JSONObject chooseBest(List<JSONObject> records, HudTrack track,
                                         int durationSeconds) {
        final class Ranked {
            final JSONObject record;
            final int score;
            final int durationDistance;

            Ranked(JSONObject record, int score, int durationDistance) {
                this.record = record;
                this.score = score;
                this.durationDistance = durationDistance;
            }
        }
        List<Ranked> ranked = new ArrayList<>();
        String title = HudTrack.normalize(track.title);
        String artist = HudTrack.normalize(track.artist);
        Set<String> seen = new HashSet<>();
        for (JSONObject record : records) {
            String synced = record.optString("syncedLyrics", "");
            if (synced == null || synced.length() == 0) continue;
            String recordTitle = HudTrack.normalize(record.optString("trackName", ""));
            String recordArtist = HudTrack.normalize(record.optString("artistName", ""));
            int score = 0;
            if (recordTitle.equals(title)) score += 6;
            else if (recordTitle.contains(title) || title.contains(recordTitle)) score += 3;
            if (artist.length() > 0) {
                if (recordArtist.equals(artist)) score += 4;
                else if (recordArtist.contains(artist) || artist.contains(recordArtist)) score += 2;
            }
            if (score == 0) continue;
            int recordDuration = record.optInt("duration", 0);
            int distance = durationSeconds > 0 && recordDuration > 0
                    ? Math.abs(recordDuration - durationSeconds) : 999;
            if (distance <= 2) score += 4;
            else if (distance <= 6) score += 2;
            else if (distance > 15 && durationSeconds > 0 && recordDuration > 0) score -= 3;
            String fingerprint = recordTitle + "\n" + recordArtist + "\n" + synced;
            if (!seen.add(fingerprint)) continue;
            ranked.add(new Ranked(record, score, distance));
        }
        if (ranked.isEmpty()) return null;
        Collections.sort(ranked, new Comparator<Ranked>() {
            @Override
            public int compare(Ranked first, Ranked second) {
                if (first.score != second.score) return Integer.compare(second.score, first.score);
                return Integer.compare(first.durationDistance, second.durationDistance);
            }
        });
        return ranked.get(0).score > 0 ? ranked.get(0).record : null;
    }

    private static FetchResult fromRecord(JSONObject record, int expectedDuration) {
        if (record == null) return FetchResult.missing("没有找到同步歌词");
        if (record.optBoolean("instrumental", false)) {
            return FetchResult.missing("这首歌是纯音乐");
        }
        String synced = record.optString("syncedLyrics", "");
        if (synced != null && synced.length() > 0) {
            LrcLyrics lyrics = LrcLyrics.parse(synced);
            if (lyrics != null) return FetchResult.ready(lyrics, synced);
        }
        String plain = record.optString("plainLyrics", "");
        return FetchResult.missing(plain != null && plain.length() > 0
                ? "只有非同步歌词，HUD 不能按进度显示" : "没有找到同步歌词");
    }

    private static JSONObject getJsonObject(String url) throws Exception {
        String body = get(url);
        return new JSONObject(body);
    }

    private static JSONArray getJsonArray(String url) throws Exception {
        String body = get(url);
        return new JSONArray(body);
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
                if (status == 429) throw new HttpStatusException(status, "歌词服务繁忙，请稍后再试");
                if (status == 503) throw new HttpStatusException(status, "歌词服务暂时不可用");
                throw new HttpStatusException(status, "歌词服务返回 " + status);
            }
            int declared = connection.getContentLength();
            if (declared > MAX_RESPONSE_BYTES) throw new IOException("歌词响应过大");
            InputStream input = connection.getInputStream();
            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream(
                        declared > 0 ? Math.min(declared, 65536) : 8192);
                byte[] buffer = new byte[8192];
                int total = 0;
                int read;
                while ((read = input.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_RESPONSE_BYTES) throw new IOException("歌词响应过大");
                    output.write(buffer, 0, read);
                }
                return output.toString("UTF-8");
            } finally {
                input.close();
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private File cacheFile(String key) {
        return new File(cacheDirectory, sha256(key) + ".lrc");
    }

    private static LrcLyrics readCache(File file) {
        if (!file.isFile() || file.length() <= 0 || file.length() > MAX_RESPONSE_BYTES) {
            return null;
        }
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int offset = 0;
            while (offset < bytes.length) {
                int read = input.read(bytes, offset, bytes.length - offset);
                if (read < 0) break;
                offset += read;
            }
            if (offset != bytes.length) return null;
            return LrcLyrics.parse(new String(bytes, "UTF-8"));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void writeCache(File file, String raw) {
        if (raw == null || raw.length() == 0) return;
        File temporary = null;
        try {
            if (!cacheDirectory.isDirectory() && !cacheDirectory.mkdirs()) return;
            temporary = new File(cacheDirectory, file.getName() + ".tmp");
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(raw.getBytes("UTF-8"));
                output.getFD().sync();
            }
            if (!temporary.renameTo(file)) {
                if (file.exists()) file.delete();
                temporary.renameTo(file);
            }
        } catch (Throwable ignored) {
        } finally {
            if (temporary != null && temporary.exists()) temporary.delete();
        }
    }

    private void cleanupCache() {
        File[] files = cacheDirectory.listFiles();
        if (files == null || files.length <= MAX_CACHE_FILES) return;
        List<File> lrcFiles = new ArrayList<>();
        for (File file : files) {
            if (file.isFile() && file.getName().endsWith(".lrc")) lrcFiles.add(file);
        }
        Collections.sort(lrcFiles, new Comparator<File>() {
            @Override
            public int compare(File first, File second) {
                return Long.compare(first.lastModified(), second.lastModified());
            }
        });
        int remove = Math.max(0, lrcFiles.size() - MAX_CACHE_FILES);
        for (int i = 0; i < remove; i++) lrcFiles.get(i).delete();
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value == null ? "" : value, "UTF-8");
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
            return message == null || message.length() == 0 ? "歌词服务暂时不可用" : message;
        }
        if (error instanceof java.net.SocketTimeoutException) return "连接歌词服务超时";
        if (error instanceof java.net.UnknownHostException) return "无法连接歌词服务";
        return "歌词匹配失败，请稍后重试";
    }

    private static final class FetchResult {
        final LrcLyrics lyrics;
        final String raw;
        final String message;

        private FetchResult(LrcLyrics lyrics, String raw, String message) {
            this.lyrics = lyrics;
            this.raw = raw;
            this.message = message;
        }

        static FetchResult ready(LrcLyrics lyrics, String raw) {
            return new FetchResult(lyrics, raw, "");
        }

        static FetchResult missing(String message) {
            return new FetchResult(null, "", message);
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
