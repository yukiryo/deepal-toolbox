package dev.deepal.toolbox.hud;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

final class CatalogLyrics {
    private static final String USER_AGENT =
            "DeepalToolbox/0.5.4 (https://github.com/yukiryo/deepal-toolbox)";
    private static final int CONNECT_TIMEOUT_MS = 4_000;
    private static final int READ_TIMEOUT_MS = 5_000;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;

    private CatalogLyrics() {
    }

    static Hit load(String provider, String title, String artist, long durationMs) {
        try {
            switch (provider) {
                case "netease":
                    return netease(title, artist, durationMs);
                case "qq":
                    return qq(title, artist, durationMs);
                case "kugou":
                    return kugou(title, artist, durationMs);
                default:
                    return Hit.missing();
            }
        } catch (Throwable error) {
            return Hit.error(readable(error));
        }
    }

    static String label(String provider) {
        if ("netease".equals(provider)) return "网易云音乐";
        if ("qq".equals(provider)) return "QQ 音乐";
        if ("kugou".equals(provider)) return "酷狗音乐";
        return "在线歌词";
    }

    static List<Candidate> parseNeteaseSearch(String response) throws Exception {
        return parseNeteaseSearch(new JSONObject(response));
    }

    static List<Candidate> parseQqSearch(String response) throws Exception {
        return parseQqSearch(new JSONObject(response));
    }

    static List<Candidate> parseKugouSearch(String response) throws Exception {
        return parseKugouSearch(new JSONObject(response));
    }

    static String parseNeteaseLyric(String response) throws Exception {
        JSONObject root = new JSONObject(response);
        JSONObject lrc = root.optJSONObject("lrc");
        String raw = lrc == null ? "" : lrc.optString("lyric", "");
        return raw == null ? "" : raw.trim();
    }

    static String parseQqLyric(String response) throws Exception {
        JSONObject root = new JSONObject(response);
        return decodeEntities(root.optString("lyric", "")).trim();
    }

    static String parseKugouLyric(String response) throws Exception {
        JSONObject root = new JSONObject(response);
        if (root.optInt("status", 0) != 200) return "";
        String encoded = root.optString("content", "");
        if (encoded.isEmpty()) return "";
        byte[] bytes = Base64.getDecoder().decode(encoded);
        return new String(bytes, StandardCharsets.UTF_8).replace("\uFEFF", "").trim();
    }

    private static Hit netease(String title, String artist, long durationMs) throws Exception {
        for (LyricSearch.Query query : LyricSearch.queries(title, artist)) {
            String address = "https://music.163.com/api/search/get/web?s="
                    + encode(searchText(query)) + "&type=1&limit=20&offset=0";
            List<Candidate> candidates = parseNeteaseSearch(
                    get(address, "https://music.163.com/", "application/json"));
            Candidate best = LyricSearch.bestCandidate(title, artist, durationMs, candidates);
            if (best == null) continue;
            String raw = parseNeteaseLyric(get(
                    "https://music.163.com/api/song/lyric?id=" + encode(best.id)
                            + "&lv=1&kv=1&tv=-1",
                    "https://music.163.com/", "application/json"));
            if (LrcLyrics.parse(raw) != null) return Hit.ready(raw);
        }
        return Hit.missing();
    }

    private static Hit qq(String title, String artist, long durationMs) throws Exception {
        for (LyricSearch.Query query : LyricSearch.queries(title, artist)) {
            String address = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp"
                    + "?p=1&n=20&w=" + encode(searchText(query)) + "&format=json";
            List<Candidate> candidates = parseQqSearch(
                    get(address, "https://y.qq.com/", "application/json"));
            Candidate best = LyricSearch.bestCandidate(title, artist, durationMs, candidates);
            if (best == null) continue;
            String raw = parseQqLyric(get(
                    "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid="
                            + encode(best.id) + "&format=json&nobase64=1",
                    "https://y.qq.com/", "application/json"));
            if (LrcLyrics.parse(raw) != null) return Hit.ready(raw);
        }
        return Hit.missing();
    }

    private static Hit kugou(String title, String artist, long durationMs) throws Exception {
        for (LyricSearch.Query query : LyricSearch.queries(title, artist)) {
            String address = "https://songsearch.kugou.com/song_search_v2?keyword="
                    + encode(searchText(query))
                    + "&page=1&pagesize=20&userid=-1&clientver=&platform=WebFilter";
            List<Candidate> songs = parseKugouSearch(
                    get(address, "https://www.kugou.com/", "application/json"));
            Candidate song = LyricSearch.bestCandidate(title, artist, durationMs, songs);
            if (song == null) continue;
            List<Candidate> lyricCandidates = parseKugouLyricCandidates(get(
                    "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&hash="
                            + encode(song.id),
                    "https://www.kugou.com/", "application/json"));
            for (Candidate candidate : sortedCandidates(
                    title, artist, durationMs, lyricCandidates)) {
                if (candidate.extra.isEmpty()) continue;
                String raw = parseKugouLyric(get(
                        "https://lyrics.kugou.com/download?ver=1&client=pc&id="
                                + encode(candidate.id) + "&accesskey="
                                + encode(candidate.extra) + "&fmt=lrc&charset=utf8",
                        "https://www.kugou.com/", "application/json"));
                if (LrcLyrics.parse(raw) != null) return Hit.ready(raw);
            }
        }
        return Hit.missing();
    }

    private static List<Candidate> parseNeteaseSearch(JSONObject root) {
        List<Candidate> result = new ArrayList<>();
        JSONObject data = root.optJSONObject("result");
        JSONArray songs = data == null ? null : data.optJSONArray("songs");
        if (songs == null) return result;
        for (int index = 0; index < Math.min(songs.length(), 20); index++) {
            JSONObject song = songs.optJSONObject(index);
            if (song == null) continue;
            result.add(new Candidate(
                    Long.toString(song.optLong("id", -1L)),
                    song.optString("name", ""),
                    firstNeteaseArtist(song.optJSONArray("artists")),
                    song.optLong("duration", 0L),
                    0,
                    ""));
        }
        return result;
    }

    private static List<Candidate> parseQqSearch(JSONObject root) {
        List<Candidate> result = new ArrayList<>();
        JSONObject data = root.optJSONObject("data");
        JSONObject songData = data == null ? null : data.optJSONObject("song");
        JSONArray songs = songData == null ? null : songData.optJSONArray("list");
        if (songs == null) return result;
        for (int index = 0; index < Math.min(songs.length(), 20); index++) {
            JSONObject song = songs.optJSONObject(index);
            if (song == null) continue;
            long seconds = song.optLong("interval", 0L);
            result.add(new Candidate(
                    song.optString("songmid", ""),
                    song.optString("songname", ""),
                    firstQqArtist(song.optJSONArray("singer")),
                    seconds > 0L ? seconds * 1000L : 0L,
                    0,
                    ""));
        }
        return result;
    }

    private static List<Candidate> parseKugouSearch(JSONObject root) {
        List<Candidate> result = new ArrayList<>();
        JSONObject data = root.optJSONObject("data");
        JSONArray songs = data == null ? null : data.optJSONArray("lists");
        if (songs == null) return result;
        for (int index = 0; index < Math.min(songs.length(), 20); index++) {
            JSONObject song = songs.optJSONObject(index);
            if (song == null) continue;
            String hash = firstNonEmpty(song.optString("FileHash", ""),
                    song.optString("HQFileHash", ""), song.optString("SQFileHash", ""));
            long seconds = song.optLong("Duration", 0L);
            result.add(new Candidate(
                    hash,
                    song.optString("SongName", ""),
                    song.optString("SingerName", ""),
                    seconds > 0L ? seconds * 1000L : 0L,
                    0,
                    ""));
        }
        return result;
    }

    private static List<Candidate> parseKugouLyricCandidates(String response) throws Exception {
        JSONObject root = new JSONObject(response);
        List<Candidate> result = new ArrayList<>();
        JSONArray candidates = root.optJSONArray("candidates");
        if (candidates == null) return result;
        for (int index = 0; index < Math.min(candidates.length(), 20); index++) {
            JSONObject candidate = candidates.optJSONObject(index);
            if (candidate == null) continue;
            String accessKey = candidate.optString("accesskey", "");
            String id = candidate.optString("id", "");
            if (id.isEmpty() || accessKey.isEmpty()) continue;
            int rank = candidate.optInt("score", 0);
            if ("官方推荐歌词".equals(candidate.optString("product_from", ""))) rank += 20;
            result.add(new Candidate(
                    id,
                    candidate.optString("song", ""),
                    candidate.optString("singer", ""),
                    candidate.optLong("duration", 0L),
                    rank,
                    accessKey));
        }
        return result;
    }

    private static List<Candidate> sortedCandidates(String title, String artist, long durationMs,
                                                    List<Candidate> candidates) {
        List<Candidate> result = new ArrayList<>();
        while (!candidates.isEmpty()) {
            Candidate best = LyricSearch.bestCandidate(title, artist, durationMs, candidates);
            if (best == null) break;
            result.add(best);
            candidates.remove(best);
        }
        return result;
    }

    private static String get(String address, String referer, String accept) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(address).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", accept);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            if (referer != null && !referer.isEmpty()) {
                connection.setRequestProperty("Referer", referer);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new HttpStatusException(status);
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
                return new String(output.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String firstNeteaseArtist(JSONArray artists) {
        JSONObject artist = artists == null ? null : artists.optJSONObject(0);
        return artist == null ? "" : artist.optString("name", "");
    }

    private static String firstQqArtist(JSONArray artists) {
        JSONObject artist = artists == null ? null : artists.optJSONObject(0);
        return artist == null ? "" : artist.optString("name", "");
    }

    private static String searchText(LyricSearch.Query query) {
        return query.artist.isEmpty() ? query.title : query.title + " " + query.artist;
    }

    private static String decodeEntities(String value) {
        return value.replace("&#58;", ":").replace("&#46;", ".")
                .replace("&#39;", "'").replace("&apos;", "'")
                .replace("&quot;", "\"").replace("&nbsp;", " ")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8.name());
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) return value;
        }
        return "";
    }

    private static String readable(Throwable error) {
        if (error instanceof SocketTimeoutException) return "连接超时";
        if (error instanceof UnknownHostException) return "无法联网";
        if (error instanceof HttpStatusException) {
            return "服务返回 " + ((HttpStatusException) error).status;
        }
        return "服务暂不可用";
    }

    static final class Candidate {
        final String id;
        final String title;
        final String artist;
        final long durationMs;
        final int rank;
        final String extra;

        Candidate(String id, String title, String artist, long durationMs, int rank, String extra) {
            this.id = id == null ? "" : id.trim();
            this.title = title == null ? "" : title.trim();
            this.artist = artist == null ? "" : artist.trim();
            this.durationMs = Math.max(0L, durationMs);
            this.rank = rank;
            this.extra = extra == null ? "" : extra.trim();
        }
    }

    static final class Hit {
        final String raw;
        final String message;

        private Hit(String raw, String message) {
            this.raw = raw == null ? "" : raw;
            this.message = message == null ? "" : message;
        }

        static Hit ready(String raw) {
            return new Hit(raw, "");
        }

        static Hit missing() {
            return new Hit("", "");
        }

        static Hit error(String message) {
            return new Hit("", message);
        }
    }

    private static final class HttpStatusException extends IOException {
        final int status;

        HttpStatusException(int status) {
            super("HTTP " + status);
            this.status = status;
        }
    }
}
