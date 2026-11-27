package dev.deepal.toolbox.hud

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.Base64

internal object CatalogLyrics {
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val CONNECT_TIMEOUT_MS = 2_500
    private const val READ_TIMEOUT_MS = 3_000
    private const val MAX_RESPONSE_BYTES = 1024 * 1024
    private const val MAX_QUERIES_PER_PROVIDER = 2
    private const val MAX_KUGOU_DOWNLOADS = 2

    fun load(provider: String, title: String, artist: String, durationMs: Long): Hit =
        load(provider, title, artist, durationMs, null)

    fun load(
        provider: String,
        title: String,
        artist: String,
        durationMs: Long,
        cancel: RequestCancel?
    ): Hit {
        return try {
            cancel?.throwIfCancelled()
            when (provider) {
                "netease" -> netease(title, artist, durationMs, cancel)
                "qq" -> qq(title, artist, durationMs, cancel)
                "kugou" -> kugou(title, artist, durationMs, cancel)
                else -> Hit.missing()
            }
        } catch (_: RequestCancel.CancelledException) {
            Hit.cancelled()
        } catch (error: Throwable) {
            if (cancel != null && cancel.isCancelled()) Hit.cancelled() else Hit.error(readable(error))
        }
    }

    fun browserUserAgent(): String = USER_AGENT

    fun label(provider: String): String = when (provider) {
        HudLyricSources.SOURCE_NETEASE -> "网易云音乐"
        HudLyricSources.SOURCE_QQ -> "QQ 音乐"
        HudLyricSources.SOURCE_KUGOU -> "酷狗音乐"
        HudLyricSources.SOURCE_LRCLIB -> "LRCLIB"
        else -> "在线歌词"
    }

    fun parseNeteaseSearch(response: String): List<Candidate> =
        parseNeteaseSearch(JSONObject(response))

    fun parseQqSearch(response: String): List<Candidate> =
        parseQqSearch(JSONObject(response))

    fun parseKugouSearch(response: String): List<Candidate> =
        parseKugouSearch(JSONObject(response))

    fun parseNeteaseLyric(response: String): String {
        val root = JSONObject(response)
        val lrc = root.optJSONObject("lrc")
        val raw = lrc?.optString("lyric", "") ?: ""
        return raw.trim()
    }

    fun parseQqLyric(response: String): String {
        val root = JSONObject(response)
        return decodeEntities(root.optString("lyric", "")).trim()
    }

    fun parseKugouLyric(response: String): String {
        val root = JSONObject(response)
        if (root.optInt("status", 0) != 200) return ""
        val encoded = root.optString("content", "")
        if (encoded.isEmpty()) return ""
        val bytes = Base64.getDecoder().decode(encoded)
        return String(bytes, StandardCharsets.UTF_8).replace("\uFEFF", "").trim()
    }

    private fun netease(
        title: String,
        artist: String,
        durationMs: Long,
        cancel: RequestCancel?
    ): Hit {
        val queries = LyricSearch.queries(title, artist)
        val limit = minOf(queries.size, MAX_QUERIES_PER_PROVIDER)
        val triedIds = HashSet<String>()
        var sawInstrumental = false
        for (index in 0 until limit) {
            cancel?.throwIfCancelled()
            val query = queries[index]
            val body = "s=" + encode(searchText(query)) + "&type=1&limit=8&offset=0"
            val response = postForm(
                "https://music.163.com/api/search/get",
                body,
                "https://music.163.com/",
                "application/json",
                "os=pc",
                cancel
            )
            val root = JSONObject(response)
            val code = root.optInt("code", 200)
            if (code != 200) throw HttpStatusException(code)
            val candidates = parseNeteaseSearch(root)
            val best = LyricSearch.bestCandidate(title, artist, durationMs, candidates)
            if (best == null || !triedIds.add(best.id)) continue
            cancel?.throwIfCancelled()
            val lyricResponse = get(
                "https://music.163.com/api/song/lyric?id=" + encode(best.id) + "&lv=1&kv=1&tv=-1",
                "https://music.163.com/",
                "application/json",
                "os=pc",
                cancel
            )
            val lyricRoot = JSONObject(lyricResponse)
            val lrc = lyricRoot.optJSONObject("lrc")
            val raw = (lrc?.optString("lyric", "") ?: "").trim()
            val parsed = LrcLyrics.parse(raw)
            if (parsed != null && !parsed.isPureMusicNotice()) {
                return Hit.ready(raw)
            }
            if (lyricRoot.optBoolean("pureMusic", false) ||
                (parsed != null && parsed.isPureMusicNotice())
            ) {
                sawInstrumental = true
            }
            break
        }
        return if (sawInstrumental) Hit.instrumental() else Hit.missing()
    }

    private fun qq(
        title: String,
        artist: String,
        durationMs: Long,
        cancel: RequestCancel?
    ): Hit {
        val queries = LyricSearch.queries(title, artist)
        val limit = minOf(queries.size, MAX_QUERIES_PER_PROVIDER)
        val triedIds = HashSet<String>()
        var sawInstrumental = false
        for (index in 0 until limit) {
            cancel?.throwIfCancelled()
            val query = queries[index]
            val address = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp" +
                "?p=1&n=8&w=" + encode(searchText(query)) + "&format=json"
            val candidates = parseQqSearch(
                get(address, "https://y.qq.com/", "application/json", null, cancel)
            )
            val best = LyricSearch.bestCandidate(title, artist, durationMs, candidates)
            if (best == null || !triedIds.add(best.id)) continue
            cancel?.throwIfCancelled()
            val raw = parseQqLyric(
                get(
                    "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=" +
                        encode(best.id) + "&format=json&nobase64=1",
                    "https://y.qq.com/",
                    "application/json",
                    null,
                    cancel
                )
            )
            val parsed = LrcLyrics.parse(raw)
            if (parsed != null && !parsed.isPureMusicNotice()) {
                return Hit.ready(raw)
            }
            if (parsed != null && parsed.isPureMusicNotice()) {
                sawInstrumental = true
            }
            break
        }
        return if (sawInstrumental) Hit.instrumental() else Hit.missing()
    }

    private fun kugou(
        title: String,
        artist: String,
        durationMs: Long,
        cancel: RequestCancel?
    ): Hit {
        val queries = LyricSearch.queries(title, artist)
        val limit = minOf(queries.size, MAX_QUERIES_PER_PROVIDER)
        var sawPlausibleCandidate = false
        var sawInstrumental = false
        for (index in 0 until limit) {
            cancel?.throwIfCancelled()
            val query = queries[index]
            val keyword = if (query.artist.isEmpty()) query.title else query.artist + " - " + query.title
            val address = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=" +
                encode(keyword) +
                (if (durationMs > 0L) "&duration=$durationMs" else "")
            val lyricCandidates = parseKugouLyricCandidates(
                get(address, "https://www.kugou.com/", "application/json", null, cancel)
            )
            val sorted = sortedCandidates(title, artist, durationMs, ArrayList(lyricCandidates))
            if (sorted.isEmpty()) continue
            sawPlausibleCandidate = true
            val downloaded = downloadKugouCandidates(sorted, cancel)
            if (downloaded.hasLyrics()) return downloaded
            if (downloaded.instrumental) sawInstrumental = true
            break
        }
        if (!sawPlausibleCandidate && !sawInstrumental && queries.isNotEmpty()) {
            cancel?.throwIfCancelled()
            val primary = queries[0]
            val address = "https://songsearch.kugou.com/song_search_v2?keyword=" +
                encode(searchText(primary)) +
                "&page=1&pagesize=8&userid=-1&clientver=&platform=WebFilter"
            val songs = parseKugouSearch(
                get(address, "https://www.kugou.com/", "application/json", null, cancel)
            )
            val song = LyricSearch.bestCandidate(title, artist, durationMs, songs)
            if (song != null) {
                cancel?.throwIfCancelled()
                val lyricCandidates = parseKugouLyricCandidates(
                    get(
                        "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&hash=" +
                            encode(song.id),
                        "https://www.kugou.com/",
                        "application/json",
                        null,
                        cancel
                    )
                )
                val downloaded = downloadKugouCandidates(
                    sortedCandidates(title, artist, durationMs, ArrayList(lyricCandidates)),
                    cancel
                )
                if (downloaded.hasLyrics()) return downloaded
                if (downloaded.instrumental) sawInstrumental = true
            }
        }
        return if (sawInstrumental) Hit.instrumental() else Hit.missing()
    }

    private fun downloadKugouCandidates(
        candidates: List<Candidate>,
        cancel: RequestCancel?
    ): Hit {
        var attempts = 0
        var sawInstrumental = false
        for (candidate in candidates) {
            if (attempts >= MAX_KUGOU_DOWNLOADS) break
            if (candidate.extra.isEmpty()) continue
            cancel?.throwIfCancelled()
            attempts++
            val raw = parseKugouLyric(
                get(
                    "https://lyrics.kugou.com/download?ver=1&client=pc&id=" +
                        encode(candidate.id) + "&accesskey=" + encode(candidate.extra) +
                        "&fmt=lrc&charset=utf8",
                    "https://www.kugou.com/",
                    "application/json",
                    null,
                    cancel
                )
            )
            val parsed = LrcLyrics.parse(raw)
            if (parsed != null && !parsed.isPureMusicNotice()) {
                return Hit.ready(raw)
            }
            if (parsed != null && parsed.isPureMusicNotice()) {
                sawInstrumental = true
            }
        }
        return if (sawInstrumental) Hit.instrumental() else Hit.missing()
    }

    private fun parseNeteaseSearch(root: JSONObject): List<Candidate> {
        val result = ArrayList<Candidate>()
        val data = root.optJSONObject("result")
        val songs = data?.optJSONArray("songs") ?: return result
        for (index in 0 until minOf(songs.length(), 20)) {
            val song = songs.optJSONObject(index) ?: continue
            result.add(
                Candidate(
                    song.optLong("id", -1L).toString(),
                    song.optString("name", ""),
                    firstNeteaseArtist(song.optJSONArray("artists")),
                    song.optLong("duration", 0L),
                    0,
                    ""
                )
            )
        }
        return result
    }

    private fun parseQqSearch(root: JSONObject): List<Candidate> {
        val result = ArrayList<Candidate>()
        val data = root.optJSONObject("data")
        val songData = data?.optJSONObject("song")
        val songs = songData?.optJSONArray("list") ?: return result
        for (index in 0 until minOf(songs.length(), 20)) {
            val song = songs.optJSONObject(index) ?: continue
            val seconds = song.optLong("interval", 0L)
            result.add(
                Candidate(
                    song.optString("songmid", ""),
                    song.optString("songname", ""),
                    firstQqArtist(song.optJSONArray("singer")),
                    if (seconds > 0L) seconds * 1000L else 0L,
                    0,
                    ""
                )
            )
        }
        return result
    }

    private fun parseKugouSearch(root: JSONObject): List<Candidate> {
        val result = ArrayList<Candidate>()
        val data = root.optJSONObject("data")
        val songs = data?.optJSONArray("lists") ?: return result
        for (index in 0 until minOf(songs.length(), 20)) {
            val song = songs.optJSONObject(index) ?: continue
            val hash = firstNonEmpty(
                song.optString("FileHash", ""),
                song.optString("HQFileHash", ""),
                song.optString("SQFileHash", "")
            )
            val seconds = song.optLong("Duration", 0L)
            result.add(
                Candidate(
                    hash,
                    song.optString("SongName", ""),
                    song.optString("SingerName", ""),
                    if (seconds > 0L) seconds * 1000L else 0L,
                    0,
                    ""
                )
            )
        }
        return result
    }

    private fun parseKugouLyricCandidates(response: String): List<Candidate> {
        val root = JSONObject(response)
        val result = ArrayList<Candidate>()
        val candidates = root.optJSONArray("candidates") ?: return result
        for (index in 0 until minOf(candidates.length(), 20)) {
            val candidate = candidates.optJSONObject(index) ?: continue
            val accessKey = candidate.optString("accesskey", "")
            val id = candidate.optString("id", "")
            if (id.isEmpty() || accessKey.isEmpty()) continue
            var rank = candidate.optInt("score", 0)
            if ("官方推荐歌词" == candidate.optString("product_from", "")) rank += 20
            result.add(
                Candidate(
                    id,
                    candidate.optString("song", ""),
                    candidate.optString("singer", ""),
                    candidate.optLong("duration", 0L),
                    rank,
                    accessKey
                )
            )
        }
        return result
    }

    private fun sortedCandidates(
        title: String,
        artist: String,
        durationMs: Long,
        candidates: MutableList<Candidate>
    ): List<Candidate> {
        val result = ArrayList<Candidate>()
        while (candidates.isNotEmpty()) {
            val best = LyricSearch.bestCandidate(title, artist, durationMs, candidates) ?: break
            result.add(best)
            candidates.remove(best)
        }
        return result
    }

    private fun get(
        address: String,
        referer: String?,
        accept: String,
        cookie: String?,
        cancel: RequestCancel?
    ): String = request("GET", address, null, referer, accept, cookie, cancel)

    private fun postForm(
        address: String,
        body: String,
        referer: String?,
        accept: String,
        cookie: String?,
        cancel: RequestCancel?
    ): String = request("POST", address, body, referer, accept, cookie, cancel)

    private fun request(
        method: String,
        address: String,
        body: String?,
        referer: String?,
        accept: String,
        cookie: String?,
        cancel: RequestCancel?
    ): String {
        cancel?.throwIfCancelled()
        var connection: HttpURLConnection? = null
        var keepAlive = false
        try {
            val conn = URL(address).openConnection() as HttpURLConnection
            connection = conn
            cancel?.register(conn)
            conn.requestMethod = method
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (!referer.isNullOrEmpty()) conn.setRequestProperty("Referer", referer)
            if (!cookie.isNullOrEmpty()) conn.setRequestProperty("Cookie", cookie)
            if (method == "POST" && body != null) {
                val payload = body.toByteArray(StandardCharsets.UTF_8)
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(payload.size)
                conn.setRequestProperty(
                    "Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8"
                )
                conn.outputStream.use { output -> output.write(payload) }
            }
            val status = conn.responseCode
            if (status < 200 || status >= 300) {
                drainQuietly(conn.errorStream)
                throw HttpStatusException(status)
            }
            val length = conn.contentLength
            if (length > MAX_RESPONSE_BYTES) throw IOException("歌词响应过大")
            val bytes = conn.inputStream.use { input ->
                ByteArrayOutputStream(if (length > 0) minOf(length, 64 * 1024) else 8192).use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        cancel?.throwIfCancelled()
                        if (output.size() + read > MAX_RESPONSE_BYTES) {
                            throw IOException("歌词响应过大")
                        }
                        output.write(buffer, 0, read)
                    }
                    output.toByteArray()
                }
            }
            keepAlive = true
            return String(bytes, StandardCharsets.UTF_8)
        } finally {
            cancel?.unregister(connection)
            if (connection != null && !keepAlive) connection.disconnect()
        }
    }

    private fun drainQuietly(stream: InputStream?) {
        if (stream == null) return
        try {
            stream.use { input ->
                val buffer = ByteArray(2048)
                var total = 0
                while (total < 16384) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    total += read
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun firstNeteaseArtist(artists: JSONArray?): String {
        val artist = artists?.optJSONObject(0)
        return artist?.optString("name", "") ?: ""
    }

    private fun firstQqArtist(artists: JSONArray?): String {
        val artist = artists?.optJSONObject(0)
        return artist?.optString("name", "") ?: ""
    }

    private fun searchText(query: LyricSearch.Query): String =
        if (query.artist.isEmpty()) query.title else query.title + " " + query.artist

    private fun decodeEntities(value: String): String = value
        .replace("&#58;", ":").replace("&#46;", ".")
        .replace("&#39;", "'").replace("&apos;", "'")
        .replace("&quot;", "\"").replace("&nbsp;", " ")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun encode(value: String?): String {
        return try {
            URLEncoder.encode(value ?: "", StandardCharsets.UTF_8.name())
        } catch (_: Throwable) {
            ""
        }
    }

    private fun firstNonEmpty(vararg values: String?): String {
        for (value in values) {
            if (!value.isNullOrEmpty()) return value
        }
        return ""
    }

    private fun readable(error: Throwable): String = when (error) {
        is SocketTimeoutException -> "连接超时"
        is UnknownHostException -> "无法联网"
        is HttpStatusException -> "服务返回 " + error.status
        else -> "服务暂不可用"
    }

    internal class Candidate(
        id: String?,
        title: String?,
        artist: String?,
        lengthMs: Long,
        val rank: Int,
        extra: String?
    ) {
        val id: String = id?.trim() ?: ""
        val title: String = title?.trim() ?: ""
        val artist: String = artist?.trim() ?: ""
        val durationMs: Long = lengthMs.coerceAtLeast(0L)
        val extra: String = extra?.trim() ?: ""
    }

    internal class Hit private constructor(
        val raw: String,
        val message: String,
        val instrumental: Boolean,
        val cancelled: Boolean
    ) {
        fun hasLyrics(): Boolean = raw.isNotEmpty()

        companion object {
            fun ready(raw: String): Hit = Hit(raw, "", false, false)
            fun instrumental(): Hit = Hit("", "", true, false)
            fun missing(): Hit = Hit("", "", false, false)
            fun error(message: String?): Hit = Hit("", message ?: "", false, false)
            fun cancelled(): Hit = Hit("", "", false, true)
        }
    }

    private class HttpStatusException(val status: Int) : IOException("HTTP $status")
}
