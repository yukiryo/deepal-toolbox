package dev.deepal.toolbox.hud

import android.content.Context
import dev.deepal.toolbox.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class LyricProvider(context: Context) {
    fun interface Callback {
        fun onResult(
            trackKey: String,
            lyrics: LrcLyrics?,
            state: String,
            message: String,
            cached: Boolean,
            source: String,
            elapsedMs: Long,
            summary: String
        )
    }

    internal class CacheHit(
        val lyrics: LrcLyrics?,
        val state: String,
        val message: String,
        val source: String,
        val summary: String
    )

    internal data class ProbeSpec(
        val provider: String,
        val url: String,
        val referer: String?,
        val cookie: String?,
        val userAgent: String
    )

    private val cacheDirectory = File(context.cacheDir, "hud-lyrics")
    private val coordinatorPool = createPool("hud-lyrics-coord", 4)
    private val providerPool = createPool("hud-lyrics-provider", 12)
    private val closed = AtomicBoolean()
    private val requestLock = Any()
    private val cacheLock = Any()
    private val memoryCache = object : LinkedHashMap<String, MemoryEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, MemoryEntry>
        ): Boolean = size > MAX_MEMORY_CACHE
    }

    @Volatile
    private var latestKey = ""

    @Volatile
    private var generation = 0L
    private var activeCancel: RequestCancel? = null
    private var activeFuture: Future<*>? = null

    fun peekMemory(
        track: HudTrack?,
        preferredSource: String? = HudLyricSources.SOURCE_AUTO
    ): CacheHit? {
        if (track == null || closed.get()) return null
        return peekMemoryByKey(cacheKey(track, preferredSource))
    }

    fun request(track: HudTrack, callback: Callback) {
        request(track, HudLyricSources.SOURCE_AUTO, false, callback)
    }

    fun request(
        track: HudTrack,
        preferredSource: String? = HudLyricSources.SOURCE_AUTO,
        bypassCache: Boolean = false,
        callback: Callback
    ) {
        if (closed.get()) return
        val normalizedSource = HudLyricSources.normalize(preferredSource)
        val key = cacheKey(track, normalizedSource)
        val nextCancel = RequestCancel()
        var previousCancel: RequestCancel? = null
        var previousFuture: Future<*>? = null
        var requestGeneration = 0L
        synchronized(requestLock) {
            if (closed.get()) return
            previousCancel = activeCancel
            previousFuture = activeFuture
            activeCancel = nextCancel
            activeFuture = null
            latestKey = key
            requestGeneration = ++generation
        }
        previousCancel?.cancel()
        previousFuture?.cancel(true)
        try {
            val submitted = coordinatorPool.submit(
                Runnable {
                    load(
                        track = track,
                        preferredSource = normalizedSource,
                        key = key,
                        bypassCache = bypassCache,
                        requestGeneration = requestGeneration,
                        cancel = nextCancel,
                        callback = callback
                    )
                }
            )
            var cancelNew = false
            synchronized(requestLock) {
                if (!closed.get() && generation == requestGeneration && activeCancel === nextCancel) {
                    activeFuture = submitted
                } else {
                    cancelNew = true
                }
            }
            if (cancelNew) {
                nextCancel.cancel()
                submitted.cancel(true)
            }
        } catch (_: Throwable) {
            nextCancel.cancel()
        }
    }

    fun cancelActive() {
        val (toCancel, toInterrupt) = synchronized(requestLock) {
            latestKey = ""
            generation++
            val keptCancel = activeCancel
            activeCancel = null
            val keptFuture = activeFuture
            activeFuture = null
            keptCancel to keptFuture
        }
        toCancel?.cancel()
        toInterrupt?.cancel(true)
    }

    fun close() {
        closed.set(true)
        val (toCancel, toInterrupt) = synchronized(requestLock) {
            generation++
            val keptCancel = activeCancel
            activeCancel = null
            val keptFuture = activeFuture
            activeFuture = null
            keptCancel to keptFuture
        }
        toCancel?.cancel()
        toInterrupt?.cancel(true)
        coordinatorPool.shutdownNow()
        providerPool.shutdownNow()
    }

    private fun load(
        track: HudTrack,
        preferredSource: String,
        key: String,
        bypassCache: Boolean,
        requestGeneration: Long,
        cancel: RequestCancel,
        callback: Callback
    ) {
        if (!current(key, requestGeneration) || cancel.isCancelled()) return
        val startNs = System.nanoTime()
        val cache = cacheFile(key)
        if (!bypassCache) {
            val memoryHit = peekMemoryByKey(key)
            if (memoryHit != null) {
                callback.onResult(
                    key, memoryHit.lyrics, memoryHit.state, memoryHit.message,
                    true, memoryHit.source, elapsedMs(startNs), memoryHit.summary
                )
                return
            }
            val cachedLyrics = readCache(cache)
            if (cachedLyrics != null) {
                val elapsed = elapsedMs(startNs)
                val summary = "本地缓存:命中(${elapsed}ms)"
                putMemory(key, MemoryEntry(cachedLyrics, "ready", "", "disk-cache", System.nanoTime()))
                if (!current(key, requestGeneration) || cancel.isCancelled()) return
                callback.onResult(key, cachedLyrics, "ready", "", true, "disk-cache", elapsed, summary)
                try {
                    cache.setLastModified(System.currentTimeMillis())
                } catch (_: Throwable) {
                }
                return
            }
        }
        try {
            val result = fetch(track, preferredSource, cancel, providerPool)
            if (!current(key, requestGeneration) || cancel.isCancelled()) return
            if (result.state == "cancelled") return
            if (result.lyrics != null) {
                val entry = MemoryEntry(
                    result.lyrics, "ready", result.message, result.source, System.nanoTime()
                )
                val isFallbackHit = preferredSource != HudLyricSources.SOURCE_AUTO &&
                    result.source != preferredSource
                val targetCacheFile = if (isFallbackHit) {
                    val autoKey = track.lyricsKey()
                    putMemory(autoKey, entry)
                    cacheFile(autoKey)
                } else {
                    putMemory(key, entry)
                    cache
                }
                callback.onResult(
                    key, result.lyrics, "ready", result.message,
                    false, result.source, result.elapsedMs, result.summary
                )
                writeCache(targetCacheFile, result.raw)
                cleanupCache()
            } else {
                val message = if (result.message.isEmpty()) "没有找到同步歌词" else result.message
                if (result.state == "instrumental" || result.state == "missing") {
                    putMemory(
                        key,
                        MemoryEntry(null, result.state, message, result.source, System.nanoTime())
                    )
                }
                callback.onResult(
                    key, null, result.state, message,
                    false, result.source, result.elapsedMs, result.summary
                )
            }
        } catch (error: Throwable) {
            if (!current(key, requestGeneration) || cancel.isCancelled()) return
            val elapsed = elapsedMs(startNs)
            callback.onResult(
                key, null, "error", readable(error), false, "error",
                elapsed, "匹配异常(${elapsed}ms)"
            )
        }
    }

    private fun current(key: String, requestGeneration: Long): Boolean =
        !closed.get() && requestGeneration == generation && key == latestKey

    private fun peekMemoryByKey(key: String): CacheHit? {
        synchronized(cacheLock) {
            val entry = memoryCache[key] ?: return null
            if (entry.state == "ready" && entry.lyrics != null) {
                return CacheHit(entry.lyrics, "ready", entry.message, "memory-cache", "内存缓存:命中(0ms)")
            }
            if (System.nanoTime() - entry.storedAtNs <= NEGATIVE_CACHE_TTL_NS) {
                return CacheHit(
                    null, entry.state, entry.message, "memory-cache",
                    "内存缓存:${entry.state}(0ms)"
                )
            }
            memoryCache.remove(key)
            return null
        }
    }

    private fun putMemory(key: String, entry: MemoryEntry) {
        synchronized(cacheLock) {
            memoryCache[key] = entry
        }
    }

    private fun cacheFile(key: String): File = File(cacheDirectory, sha256(key) + ".lrc")

    private fun writeCache(file: File, raw: String) {
        if (raw.isEmpty()) return
        val temporary = File(cacheDirectory, file.name + "." + System.nanoTime() + ".tmp")
        try {
            if (!cacheDirectory.isDirectory && !cacheDirectory.mkdirs()) return
            FileOutputStream(temporary).use { output ->
                output.write(raw.toByteArray(StandardCharsets.UTF_8))
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) {
                if (file.exists() && !file.delete()) return
                if (!temporary.renameTo(file)) return
            }
        } catch (_: Throwable) {
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun cleanupCache() {
        val files = cacheDirectory.listFiles() ?: return
        if (files.size <= MAX_CACHE_FILES) return
        val lyrics = files
            .filter { it.isFile && it.name.endsWith(".lrc") }
            .sortedBy { it.lastModified() }
        val remove = maxOf(0, lyrics.size - MAX_CACHE_FILES)
        for (index in 0 until remove) lyrics[index].delete()
    }

    internal class FetchResult private constructor(
        val lyrics: LrcLyrics?,
        val raw: String,
        val state: String,
        val message: String,
        val source: String,
        val elapsedMs: Long,
        val summary: String
    ) {
        companion object {
            fun ready(lyrics: LrcLyrics, raw: String, message: String): FetchResult =
                ready(lyrics, raw, message, "", 0L, "")

            fun ready(
                lyrics: LrcLyrics,
                raw: String,
                message: String,
                source: String,
                elapsedMs: Long,
                summary: String
            ): FetchResult =
                FetchResult(
                    lyrics, raw, "ready", message, source,
                    elapsedMs.coerceAtLeast(0L), summary
                )

            fun missing(message: String, elapsedMs: Long, summary: String): FetchResult =
                FetchResult(
                    null, "", "missing", message, "none",
                    elapsedMs.coerceAtLeast(0L), summary
                )

            fun error(message: String, elapsedMs: Long, summary: String): FetchResult =
                FetchResult(
                    null, "", "error", message, "error",
                    elapsedMs.coerceAtLeast(0L), summary
                )

            fun instrumental(
                message: String,
                source: String,
                elapsedMs: Long,
                summary: String
            ): FetchResult =
                FetchResult(
                    null, "", "instrumental", message, source,
                    elapsedMs.coerceAtLeast(0L), summary
                )

            fun cancelled(elapsedMs: Long): FetchResult =
                FetchResult(null, "", "cancelled", "", "", elapsedMs.coerceAtLeast(0L), "")
        }
    }

    private class ProviderOutcome(
        val provider: String,
        val label: String,
        val hit: CatalogLyrics.Hit,
        val elapsedMs: Long
    )

    private class MemoryEntry(
        val lyrics: LrcLyrics?,
        val state: String,
        val message: String,
        val source: String,
        val storedAtNs: Long
    )

    private class Ranked(
        val record: JSONObject,
        val score: Int,
        val distance: Long
    )

    private class HttpStatusException(val status: Int, message: String) : IOException(message)

    companion object {
        private const val USER_AGENT =
            "DeepalToolbox/${BuildConfig.VERSION_NAME} (https://github.com/yukiryo/deepal-toolbox)"
        private val CATALOGS = arrayOf(
            HudLyricSources.SOURCE_NETEASE,
            HudLyricSources.SOURCE_QQ,
            HudLyricSources.SOURCE_KUGOU
        )
        private const val DOMESTIC_BUDGET_MS = 3_500L
        private const val LRCLIB_BUDGET_MS = 5_000L
        private const val CONNECT_TIMEOUT_MS = 3_000
        private const val READ_TIMEOUT_MS = 4_000
        private const val MAX_RESPONSE_BYTES = 1024 * 1024
        private const val MAX_CACHE_FILES = 64
        private const val MAX_MEMORY_CACHE = 48
        private val NEGATIVE_CACHE_TTL_NS = TimeUnit.SECONDS.toNanos(60L)

        fun providerOrder(): List<String> {
            val order = ArrayList<String>()
            order.addAll(CATALOGS.toList())
            order.add(HudLyricSources.SOURCE_LRCLIB)
            return order
        }

        fun providerStages(preferredSource: String?): List<List<String>> =
            when (HudLyricSources.normalize(preferredSource)) {
                HudLyricSources.SOURCE_NETEASE -> listOf(
                    listOf(HudLyricSources.SOURCE_NETEASE),
                    listOf(HudLyricSources.SOURCE_QQ, HudLyricSources.SOURCE_KUGOU),
                    listOf(HudLyricSources.SOURCE_LRCLIB)
                )
                HudLyricSources.SOURCE_QQ -> listOf(
                    listOf(HudLyricSources.SOURCE_QQ),
                    listOf(HudLyricSources.SOURCE_NETEASE, HudLyricSources.SOURCE_KUGOU),
                    listOf(HudLyricSources.SOURCE_LRCLIB)
                )
                HudLyricSources.SOURCE_KUGOU -> listOf(
                    listOf(HudLyricSources.SOURCE_KUGOU),
                    listOf(HudLyricSources.SOURCE_NETEASE, HudLyricSources.SOURCE_QQ),
                    listOf(HudLyricSources.SOURCE_LRCLIB)
                )
                HudLyricSources.SOURCE_LRCLIB -> listOf(
                    listOf(HudLyricSources.SOURCE_LRCLIB),
                    listOf(
                        HudLyricSources.SOURCE_NETEASE,
                        HudLyricSources.SOURCE_QQ,
                        HudLyricSources.SOURCE_KUGOU
                    )
                )
                else -> listOf(
                    listOf(
                        HudLyricSources.SOURCE_NETEASE,
                        HudLyricSources.SOURCE_QQ,
                        HudLyricSources.SOURCE_KUGOU
                    ),
                    listOf(HudLyricSources.SOURCE_LRCLIB)
                )
            }

        fun cacheKey(lyricsKey: String, preferredSource: String?): String {
            val normalized = HudLyricSources.normalize(preferredSource)
            return if (normalized == HudLyricSources.SOURCE_AUTO) {
                lyricsKey
            } else {
                "$lyricsKey\nsrc=$normalized"
            }
        }

        fun cacheKey(track: HudTrack, preferredSource: String?): String =
            cacheKey(track.lyricsKey(), preferredSource)

        internal fun probeSpec(provider: String): ProbeSpec? = when (provider) {
            HudLyricSources.SOURCE_NETEASE -> ProbeSpec(
                provider = HudLyricSources.SOURCE_NETEASE,
                url = "https://music.163.com/api/song/lyric?id=186016&lv=1",
                referer = "https://music.163.com/",
                cookie = "os=pc",
                userAgent = CatalogLyrics.browserUserAgent()
            )
            HudLyricSources.SOURCE_QQ -> ProbeSpec(
                provider = HudLyricSources.SOURCE_QQ,
                url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?p=1&n=1&w=%E6%99%B4%E5%A4%A9&format=json",
                referer = "https://y.qq.com/",
                cookie = null,
                userAgent = CatalogLyrics.browserUserAgent()
            )
            HudLyricSources.SOURCE_KUGOU -> ProbeSpec(
                provider = HudLyricSources.SOURCE_KUGOU,
                url = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=%E6%99%B4%E5%A4%A9&duration=269000",
                referer = "https://www.kugou.com/",
                cookie = null,
                userAgent = CatalogLyrics.browserUserAgent()
            )
            HudLyricSources.SOURCE_LRCLIB -> ProbeSpec(
                provider = HudLyricSources.SOURCE_LRCLIB,
                url = "https://lrclib.net/api/get?track_name=Yesterday&artist_name=The%20Beatles",
                referer = null,
                cookie = null,
                userAgent = USER_AGENT
            )
            else -> null
        }

        fun probeLatencies(timeoutMs: Int = 3500): Map<String, Long> {
            val effectiveTimeoutMs = timeoutMs.coerceAtLeast(500)
            val providers = HudLyricSources.PROVIDERS
            val pool = createPool("hud-lyrics-probe", providers.size)
            val cancel = RequestCancel()
            val futures = LinkedHashMap<String, Future<Long>>(providers.size)
            val results = LinkedHashMap<String, Long>(providers.size)
            val startNs = System.nanoTime()
            val deadlineNs = startNs + TimeUnit.MILLISECONDS.toNanos(effectiveTimeoutMs + 300L)
            try {
                for (provider in providers) {
                    val spec = probeSpec(provider)
                    if (spec == null) {
                        results[provider] = -1L
                        continue
                    }
                    futures[provider] = pool.submit(Callable {
                        probeSingle(spec, effectiveTimeoutMs, cancel)
                    })
                }
                for ((provider, future) in futures) {
                    val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
                        .coerceAtLeast(1L)
                    results[provider] = try {
                        future.get(remainingMs, TimeUnit.MILLISECONDS)
                    } catch (_: Throwable) {
                        -1L
                    }
                }
            } finally {
                cancel.cancel()
                for (future in futures.values) future.cancel(true)
                pool.shutdownNow()
            }
            val ordered = LinkedHashMap<String, Long>(providers.size)
            for (provider in providers) {
                ordered[provider] = results[provider] ?: -1L
            }
            return ordered
        }

        private fun probeSingle(spec: ProbeSpec, timeoutMs: Int, cancel: RequestCancel): Long {
            val startNs = System.nanoTime()
            var connection: HttpURLConnection? = null
            var keepAlive = false
            return try {
                cancel.throwIfCancelled()
                val conn = URL(spec.url).openConnection() as HttpURLConnection
                connection = conn
                cancel.register(conn)
                conn.requestMethod = "GET"
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = true
                conn.useCaches = false
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("User-Agent", spec.userAgent)
                if (!spec.referer.isNullOrEmpty()) conn.setRequestProperty("Referer", spec.referer)
                if (!spec.cookie.isNullOrEmpty()) conn.setRequestProperty("Cookie", spec.cookie)
                val status = conn.responseCode
                if (status !in 200..299) {
                    drainQuietly(conn.errorStream)
                    return -1L
                }
                val length = conn.contentLength
                if (length > MAX_RESPONSE_BYTES) return -1L
                conn.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        cancel.throwIfCancelled()
                        total += read
                        if (total > MAX_RESPONSE_BYTES) return -1L
                    }
                }
                keepAlive = true
                elapsedMs(startNs).coerceAtLeast(1L)
            } catch (_: Throwable) {
                -1L
            } finally {
                cancel.unregister(connection)
                if (connection != null && !keepAlive) connection.disconnect()
            }
        }

        fun fetch(track: HudTrack): FetchResult =
            fetch(track, HudLyricSources.SOURCE_AUTO)

        fun fetch(track: HudTrack, preferredSource: String?): FetchResult {
            val localPool = createPool("hud-lyrics-once", CATALOGS.size + 1)
            return try {
                fetch(track, preferredSource, RequestCancel(), localPool)
            } finally {
                localPool.shutdownNow()
            }
        }

        fun fetch(track: HudTrack, cancel: RequestCancel?, executor: ExecutorService): FetchResult =
            fetch(track, HudLyricSources.SOURCE_AUTO, cancel, executor)

        fun fetch(
            track: HudTrack,
            preferredSource: String?,
            cancel: RequestCancel?,
            executor: ExecutorService
        ): FetchResult {
            val startNs = System.nanoTime()
            val rootCancel = cancel ?: RequestCancel()
            if (rootCancel.isCancelled()) return FetchResult.cancelled(elapsedMs(startNs))
            val durationSeconds =
                if (track.durationMs > 0L) Math.round(track.durationMs / 1000.0).toInt() else 0
            val misses = ArrayList<String>()
            val errors = ArrayList<String>()
            val traces = ArrayList<String>()

            for (stage in providerStages(preferredSource)) {
                if (rootCancel.isCancelled()) return FetchResult.cancelled(elapsedMs(startNs))
                val terminal = if (stage.size == 1 && stage[0] == HudLyricSources.SOURCE_LRCLIB) {
                    runLrclibStage(
                        track = track,
                        durationSeconds = durationSeconds,
                        rootCancel = rootCancel,
                        executor = executor,
                        startNs = startNs,
                        misses = misses,
                        errors = errors,
                        traces = traces
                    )
                } else {
                    runCatalogStage(
                        providers = stage,
                        track = track,
                        rootCancel = rootCancel,
                        executor = executor,
                        startNs = startNs,
                        misses = misses,
                        errors = errors,
                        traces = traces
                    )
                }
                if (terminal != null) return terminal
            }

            if (rootCancel.isCancelled()) return FetchResult.cancelled(elapsedMs(startNs))
            val totalElapsedMs = elapsedMs(startNs)
            val summary = joinTraces(traces)
            if (misses.isEmpty() && errors.isNotEmpty()) {
                return FetchResult.error(
                    "歌词服务暂时不可用：" + errors[0], totalElapsedMs, summary
                )
            }
            return FetchResult.missing(
                "没有可用的同步歌词（已尝试 4 个歌词来源）", totalElapsedMs, summary
            )
        }

        private fun runCatalogStage(
            providers: List<String>,
            track: HudTrack,
            rootCancel: RequestCancel,
            executor: ExecutorService,
            startNs: Long,
            misses: MutableList<String>,
            errors: MutableList<String>,
            traces: MutableList<String>
        ): FetchResult? {
            if (providers.isEmpty()) return null
            var stageInstrumental = false
            var instrumentalProvider = ""
            val stageCancel = rootCancel.child()
            val completion = ExecutorCompletionService<ProviderOutcome>(executor)
            val futures = ArrayList<Future<ProviderOutcome>>(providers.size)
            val stageStartNs = System.nanoTime()
            val singleLabel = if (providers.size == 1) CatalogLyrics.label(providers[0]) else ""
            try {
                for (catalog in providers) {
                    val label = CatalogLyrics.label(catalog)
                    futures.add(
                        completion.submit(Callable {
                            val itemStartNs = System.nanoTime()
                            val hit = CatalogLyrics.load(
                                catalog, track.title, track.artist, track.durationMs, stageCancel
                            )
                            ProviderOutcome(catalog, label, hit, elapsedMs(itemStartNs))
                        })
                    )
                }

                val deadlineNs = stageStartNs + TimeUnit.MILLISECONDS.toNanos(DOMESTIC_BUDGET_MS)
                var completed = 0
                while (completed < providers.size) {
                    if (rootCancel.isCancelled()) return FetchResult.cancelled(elapsedMs(startNs))
                    val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
                    if (remainingMs <= 0L) {
                        if (singleLabel.isNotEmpty()) {
                            traces.add("$singleLabel:超时(${DOMESTIC_BUDGET_MS}ms)")
                            errors.add("$singleLabel：连接超时")
                        } else {
                            traces.add("国内源超时(${DOMESTIC_BUDGET_MS}ms)")
                            errors.add("国内歌词源：连接超时")
                        }
                        break
                    }
                    val finished = try {
                        completion.poll(remainingMs, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return FetchResult.cancelled(elapsedMs(startNs))
                    }
                    if (finished == null) {
                        if (singleLabel.isNotEmpty()) {
                            traces.add("$singleLabel:超时(${DOMESTIC_BUDGET_MS}ms)")
                            errors.add("$singleLabel：连接超时")
                        } else {
                            traces.add("国内源超时(${DOMESTIC_BUDGET_MS}ms)")
                            errors.add("国内歌词源：连接超时")
                        }
                        break
                    }
                    completed++
                    val outcome = try {
                        finished.get()
                    } catch (_: Throwable) {
                        errors.add(if (singleLabel.isNotEmpty()) "$singleLabel：请求失败" else "国内歌词源：请求失败")
                        continue
                    }
                    if (outcome.hit.cancelled) continue
                    if (outcome.hit.hasLyrics()) {
                        val lyrics = LrcLyrics.parse(outcome.hit.raw)
                        if (lyrics != null && !lyrics.isPureMusicNotice()) {
                            traces.add("${outcome.label}:命中(${outcome.elapsedMs}ms)")
                            stageCancel.cancel()
                            return FetchResult.ready(
                                lyrics, outcome.hit.raw, outcome.label,
                                outcome.provider, elapsedMs(startNs), joinTraces(traces)
                            )
                        }
                    }
                    if (outcome.hit.instrumental) {
                        stageInstrumental = true
                        if (instrumentalProvider.isEmpty()) instrumentalProvider = outcome.provider
                        traces.add("${outcome.label}:纯音乐(${outcome.elapsedMs}ms)")
                    } else if (outcome.hit.message.isNotEmpty()) {
                        errors.add(outcome.label + "：" + outcome.hit.message)
                        traces.add("${outcome.label}:异常(${outcome.elapsedMs}ms)")
                    } else {
                        misses.add(outcome.label)
                        traces.add("${outcome.label}:未命中(${outcome.elapsedMs}ms)")
                    }
                }
            } finally {
                stageCancel.cancel()
                for (future in futures) future.cancel(true)
            }
            if (rootCancel.isCancelled()) return FetchResult.cancelled(elapsedMs(startNs))
            if (stageInstrumental) {
                return FetchResult.instrumental(
                    "这首歌是纯音乐", instrumentalProvider,
                    elapsedMs(startNs), joinTraces(traces)
                )
            }
            return null
        }

        private fun runLrclibStage(
            track: HudTrack,
            durationSeconds: Int,
            rootCancel: RequestCancel,
            executor: ExecutorService,
            startNs: Long,
            misses: MutableList<String>,
            errors: MutableList<String>,
            traces: MutableList<String>
        ): FetchResult? {
            val lrclibCancel = rootCancel.child()
            var lrclibFuture: Future<FetchResult>? = null
            val lrclibStartNs = System.nanoTime()
            try {
                lrclibFuture = executor.submit(Callable {
                    fetchLrclib(track, durationSeconds, lrclibCancel, startNs)
                })
                val lrclib = lrclibFuture.get(LRCLIB_BUDGET_MS, TimeUnit.MILLISECONDS)
                val lrclibElapsedMs = elapsedMs(lrclibStartNs)
                if (lrclib != null) {
                    if (lrclib.lyrics != null) {
                        traces.add("LRCLIB:命中(${lrclibElapsedMs}ms)")
                        return FetchResult.ready(
                            lrclib.lyrics, lrclib.raw, "LRCLIB", HudLyricSources.SOURCE_LRCLIB,
                            elapsedMs(startNs), joinTraces(traces)
                        )
                    }
                    if (lrclib.state == "instrumental") {
                        traces.add("LRCLIB:纯音乐(${lrclibElapsedMs}ms)")
                        return FetchResult.instrumental(
                            lrclib.message, HudLyricSources.SOURCE_LRCLIB,
                            elapsedMs(startNs), joinTraces(traces)
                        )
                    }
                    if (lrclib.state == "cancelled") {
                        return FetchResult.cancelled(elapsedMs(startNs))
                    }
                    if (lrclib.state == "error") {
                        errors.add("LRCLIB：" + lrclib.message)
                        traces.add("LRCLIB:异常(${lrclibElapsedMs}ms)")
                    } else {
                        misses.add("LRCLIB")
                        traces.add("LRCLIB:未命中(${lrclibElapsedMs}ms)")
                    }
                }
            } catch (_: TimeoutException) {
                lrclibCancel.cancel()
                errors.add("LRCLIB：连接超时")
                traces.add("LRCLIB:超时(${LRCLIB_BUDGET_MS}ms)")
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                lrclibCancel.cancel()
                return FetchResult.cancelled(elapsedMs(startNs))
            } catch (_: Throwable) {
                errors.add("LRCLIB：请求失败")
                traces.add("LRCLIB:异常(${elapsedMs(lrclibStartNs)}ms)")
            } finally {
                lrclibCancel.cancel()
                lrclibFuture?.cancel(true)
            }
            return null
        }

        private fun fetchLrclib(
            track: HudTrack,
            durationSeconds: Int,
            cancel: RequestCancel,
            startNs: Long
        ): FetchResult {
            var exactMissing: FetchResult? = null
            val cleanedTitle = LyricSearch.cleanTitle(track.title)
            val queryTitle = if (cleanedTitle.isEmpty()) track.title else cleanedTitle
            val primaryArtist = LyricSearch.primaryArtist(track.artist)
            val exact = "https://lrclib.net/api/get?track_name=" + encode(queryTitle) +
                (if (primaryArtist.isEmpty()) "" else "&artist_name=" + encode(primaryArtist)) +
                (if (track.album.isEmpty()) "" else "&album_name=" + encode(track.album)) +
                (if (durationSeconds > 0) "&duration=$durationSeconds" else "")
            try {
                cancel.throwIfCancelled()
                val exactResult = fromRecord(
                    getJsonObject(exact, cancel), durationSeconds, elapsedMs(startNs)
                )
                if (exactResult.lyrics != null || exactResult.state == "instrumental") {
                    return exactResult
                }
                exactMissing = exactResult
            } catch (_: RequestCancel.CancelledException) {
                return FetchResult.cancelled(elapsedMs(startNs))
            } catch (status: HttpStatusException) {
                if (status.status != 404) {
                    return FetchResult.error(readable(status), elapsedMs(startNs), "")
                }
            } catch (error: Throwable) {
                if (cancel.isCancelled()) return FetchResult.cancelled(elapsedMs(startNs))
                return FetchResult.error(readable(error), elapsedMs(startNs), "")
            }

            val records = ArrayList<JSONObject>()
            try {
                cancel.throwIfCancelled()
                if (primaryArtist.isNotEmpty()) {
                    readSearchResults(
                        "https://lrclib.net/api/search?track_name=" + encode(queryTitle) +
                            "&artist_name=" + encode(primaryArtist),
                        records,
                        cancel
                    )
                } else {
                    readSearchResults(
                        "https://lrclib.net/api/search?track_name=" + encode(queryTitle),
                        records,
                        cancel
                    )
                }
                val best = chooseBest(records, track, durationSeconds)
                if (best == null) {
                    val missing = exactMissing
                    return if (missing == null) {
                        FetchResult.missing("没有找到同步歌词", elapsedMs(startNs), "")
                    } else {
                        FetchResult.missing(missing.message, elapsedMs(startNs), "")
                    }
                }
                val result = fromRecord(best, durationSeconds, elapsedMs(startNs))
                return if (result.lyrics == null) {
                    FetchResult.missing(result.message, elapsedMs(startNs), "")
                } else {
                    result
                }
            } catch (_: RequestCancel.CancelledException) {
                return FetchResult.cancelled(elapsedMs(startNs))
            } catch (error: Throwable) {
                if (cancel.isCancelled()) return FetchResult.cancelled(elapsedMs(startNs))
                return FetchResult.error(readable(error), elapsedMs(startNs), "")
            }
        }

        private fun readSearchResults(
            address: String,
            into: MutableList<JSONObject>,
            cancel: RequestCancel
        ) {
            val records = getJsonArray(address, cancel)
            for (index in 0 until records.length()) {
                val record = records.optJSONObject(index)
                if (record != null) into.add(record)
            }
        }

        private fun chooseBest(
            records: List<JSONObject>,
            track: HudTrack,
            durationSeconds: Int
        ): JSONObject? {
            val ranked = ArrayList<Ranked>()
            val seen = HashSet<String>()
            for (record in records) {
                val synced = record.optString("syncedLyrics", "")
                if (synced.isEmpty()) continue
                val title = record.optString("trackName", "")
                val artist = record.optString("artistName", "")
                val candidateSeconds = record.optInt("duration", 0)
                val candidateDurationMs =
                    if (candidateSeconds > 0) candidateSeconds * 1000L else 0L
                if (!LyricSearch.plausibleMatch(
                        track.title, track.artist, track.durationMs,
                        title, artist, candidateDurationMs
                    )
                ) {
                    continue
                }
                val score = LyricSearch.score(
                    track.title, track.artist, track.durationMs,
                    title, artist, candidateDurationMs
                )
                val key = title + "\n" + artist + "\n" + synced
                if (!seen.add(key)) continue
                val distance = if (durationSeconds > 0 && candidateSeconds > 0) {
                    Math.abs(candidateSeconds - durationSeconds).toLong()
                } else {
                    Long.MAX_VALUE
                }
                ranked.add(Ranked(record, score, distance))
            }
            if (ranked.isEmpty()) return null
            ranked.sortWith(compareByDescending<Ranked> { it.score }.thenBy { it.distance })
            return ranked[0].record
        }

        private fun fromRecord(
            record: JSONObject?,
            durationSeconds: Int,
            elapsedMs: Long
        ): FetchResult {
            if (record == null) return FetchResult.missing("没有找到同步歌词", elapsedMs, "")
            if (record.optBoolean("instrumental", false)) {
                return FetchResult.instrumental("这首歌是纯音乐", "lrclib", elapsedMs, "")
            }
            val synced = record.optString("syncedLyrics", "")
            if (synced.isNotEmpty()) {
                val lyrics = LrcLyrics.parse(synced)
                if (lyrics != null) {
                    if (lyrics.isPureMusicNotice()) {
                        return FetchResult.instrumental("这首歌是纯音乐", "lrclib", elapsedMs, "")
                    }
                    return FetchResult.ready(lyrics, synced, "LRCLIB", "lrclib", elapsedMs, "")
                }
            }
            val plain = record.optString("plainLyrics", "")
            return FetchResult.missing(
                if (plain.isNotEmpty()) "只有非同步歌词，HUD 不能按进度显示" else "没有找到同步歌词",
                elapsedMs,
                ""
            )
        }

        private fun getJsonObject(address: String, cancel: RequestCancel): JSONObject =
            JSONObject(get(address, cancel))

        private fun getJsonArray(address: String, cancel: RequestCancel): JSONArray =
            JSONArray(get(address, cancel))

        private fun get(address: String, cancel: RequestCancel?): String {
            cancel?.throwIfCancelled()
            var connection: HttpURLConnection? = null
            var keepAlive = false
            try {
                val conn = URL(address).openConnection() as HttpURLConnection
                connection = conn
                cancel?.register(conn)
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("User-Agent", USER_AGENT)
                val status = conn.responseCode
                if (status < 200 || status >= 300) {
                    drainQuietly(conn.errorStream)
                    if (status == 429) throw HttpStatusException(status, "歌词服务繁忙，请稍后再试")
                    if (status == 503) throw HttpStatusException(status, "歌词服务暂时不可用")
                    throw HttpStatusException(status, "歌词服务返回 $status")
                }
                val length = conn.contentLength
                if (length > MAX_RESPONSE_BYTES) throw IOException("歌词响应过大")
                val bytes = conn.inputStream.use { input ->
                    ByteArrayOutputStream(
                        if (length > 0) minOf(length, 64 * 1024) else 8192
                    ).use { output ->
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

        private fun readCache(file: File): LrcLyrics? {
            if (!file.isFile || file.length() <= 0L || file.length() > MAX_RESPONSE_BYTES) {
                return null
            }
            return try {
                FileInputStream(file).use { input ->
                    val bytes = ByteArray(file.length().toInt())
                    var offset = 0
                    while (offset < bytes.size) {
                        val read = input.read(bytes, offset, bytes.size - offset)
                        if (read < 0) break
                        offset += read
                    }
                    if (offset != bytes.size) return null
                    LrcLyrics.parse(String(bytes, StandardCharsets.UTF_8))
                }
            } catch (_: Throwable) {
                null
            }
        }

        private fun createPool(prefix: String, maxThreads: Int): ExecutorService {
            val counter = AtomicInteger(1)
            val executor = ThreadPoolExecutor(
                maxThreads,
                maxThreads,
                30L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue<Runnable>(),
                ThreadFactory { runnable ->
                    Thread(runnable, "$prefix-${counter.getAndIncrement()}").apply {
                        isDaemon = true
                    }
                }
            )
            executor.allowCoreThreadTimeOut(true)
            return executor
        }

        private fun elapsedMs(startNs: Long): Long =
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(0L)

        private fun joinTraces(traces: List<String>): String {
            if (traces.isEmpty()) return ""
            val result = StringBuilder()
            for (index in traces.indices) {
                if (index > 0) result.append("，")
                result.append(traces[index])
            }
            return result.toString()
        }

        private fun encode(value: String?): String {
            return try {
                URLEncoder.encode(value ?: "", StandardCharsets.UTF_8.name())
            } catch (_: Throwable) {
                ""
            }
        }

        private fun sha256(value: String): String {
            return try {
                val digest = MessageDigest.getInstance("SHA-256")
                val bytes = digest.digest(value.toByteArray(StandardCharsets.UTF_8))
                val result = StringBuilder(bytes.size * 2)
                for (item in bytes) result.append(String.format(Locale.ROOT, "%02x", item))
                result.toString()
            } catch (_: Throwable) {
                Integer.toHexString(value.hashCode())
            }
        }

        private fun readable(error: Throwable): String = when (error) {
            is HttpStatusException -> {
                val message = error.message
                if (message.isNullOrEmpty()) "歌词服务暂时不可用" else message
            }
            is SocketTimeoutException -> "连接歌词服务超时"
            is UnknownHostException -> "无法连接歌词服务"
            else -> "歌词匹配失败，请稍后重试"
        }
    }
}
