package dev.deepal.toolbox.update

import android.content.Context
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.min

data class ProxyNode(
    val id: String,
    val name: String,
    val prefix: String,
    val isRaw: Boolean = false,
    val isCustom: Boolean = false
) {
    companion object {
        val RAW = ProxyNode("raw", "直连 (raw)", "", isRaw = true)
    }
}

data class ProxySpeedResult(
    val node: ProxyNode,
    val latencyMs: Long,
    val isAvailable: Boolean,
    val speedBps: Long = 0L
)

/**
 * 在线节点列表 `proxy-nodes.json` 解析与校验。
 * 只接受 https:// 开头的代理前缀；字段非法的条目直接忽略，整份列表为空时回退到内置节点。
 */
object ProxyListPolicy {
    const val MAX_NODES = 20
    private const val MAX_NAME_LENGTH = 40
    private val ID_REGEX = Regex("[a-z0-9][a-z0-9_.-]{0,39}")
    private val RESERVED_IDS = setOf("raw", "custom")

    fun parseRemoteNodes(jsonText: String): List<ProxyNode> {
        if (jsonText.isBlank()) return emptyList()
        return try {
            val root = JSONObject(jsonText)
            if (root.optInt("schema", 1) != 1) return emptyList()
            val array = root.optJSONArray("nodes") ?: return emptyList()
            val result = mutableListOf<ProxyNode>()
            val seen = mutableSetOf<String>()
            for (i in 0 until array.length()) {
                if (result.size >= MAX_NODES) break
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val name = obj.optString("name").trim()
                val prefixRaw = obj.optString("prefix").trim()
                if (!ID_REGEX.matches(id) || id in RESERVED_IDS || id in seen) continue
                if (name.isEmpty() || name.length > MAX_NAME_LENGTH) continue
                if (!isValidHttpsPrefix(prefixRaw)) continue
                val prefix = if (prefixRaw.endsWith("/")) prefixRaw else "$prefixRaw/"
                seen.add(id)
                result.add(ProxyNode(id = id, name = name, prefix = prefix))
            }
            result
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun isValidHttpsPrefix(raw: String): Boolean {
        val value = raw.trim()
        if (!value.startsWith("https://", ignoreCase = true)) return false
        if (value.length <= "https://".length) return false
        if (value.any { it.isWhitespace() }) return false
        return true
    }
}

object GitHubProxyManager {
    /**
     * 内置兜底节点（在线列表取不到时使用）。已按真实下载链路实测筛选：
     * 旧的 ghproxy.net / mirror.ghproxy.com / gh.ddlc.top / ghps.cc 实测超时、握手失败、429、403，已移除。
     */
    val BUILTIN_PROXIES = listOf(
        ProxyNode("gh_proxy_com", "gh-proxy.com", "https://gh-proxy.com/"),
        ProxyNode("gh_proxy_org", "gh-proxy.org", "https://gh-proxy.org/"),
        ProxyNode("ghfile_geekertao_top", "ghfile.geekertao.top", "https://ghfile.geekertao.top/")
    )

    const val REMOTE_CACHE_TTL_MS = 24L * 3600L * 1000L
    const val SPEED_TEST_BUDGET_MS = 4_000
    const val SPEED_TEST_MAX_BYTES = 512 * 1024

    fun getCachedRemoteNodes(context: Context): List<ProxyNode> =
        ProxyListPolicy.parseRemoteNodes(UpdatePreferences.getRemoteProxyNodesJson(context))

    /** 运行期节点列表：优先在线缓存的节点（校验后），没有缓存或缓存无效时回退内置节点。 */
    fun getConfiguredProxyNodes(context: Context): List<ProxyNode> =
        getCachedRemoteNodes(context).ifEmpty { BUILTIN_PROXIES }

    fun getAllConfiguredNodes(context: Context): List<ProxyNode> {
        val list = mutableListOf<ProxyNode>()
        list.add(ProxyNode.RAW)
        list.addAll(getConfiguredProxyNodes(context))
        val customUrl = UpdatePreferences.getCustomProxyUrl(context)
        if (customUrl.isNotBlank()) {
            val normalized = if (customUrl.endsWith("/")) customUrl else "$customUrl/"
            list.add(ProxyNode("custom", "自定义代理", normalized, isCustom = true))
        }
        return list
    }

    fun findNodeById(context: Context, id: String): ProxyNode? =
        getAllConfiguredNodes(context).find { it.id == id }

    /**
     * 拉取在线节点列表并写入缓存。
     * force=false 时 24 小时内直接复用缓存；force=true（用户点测速/自动重试）立即刷新。
     * 拉取或解析失败沿用旧缓存/内置节点，并写脱敏诊断。
     */
    suspend fun refreshRemoteProxyNodes(context: Context, force: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            val cachedJson = UpdatePreferences.getRemoteProxyNodesJson(context)
            val cachedAt = UpdatePreferences.getRemoteProxyFetchedAt(context)
            val fresh = cachedAt > 0L && System.currentTimeMillis() - cachedAt < REMOTE_CACHE_TTL_MS
            if (!force && fresh && ProxyListPolicy.parseRemoteNodes(cachedJson).isNotEmpty()) {
                return@withContext true
            }
            ToolboxDiagnostics.event("update", "proxy_list", DiagnosticResult.START, "开始刷新在线节点列表")
            try {
                val text = UpdateHttp.getText(
                    url = UpdateSources.PROXY_LIST_URL,
                    connectTimeoutMs = UpdateSources.META_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = UpdateSources.META_READ_TIMEOUT_MS,
                    maxChars = UpdateSources.META_MAX_CHARS,
                    accept = "application/json",
                    userAgent = UpdateSources.userAgent(BuildConfig.VERSION_NAME)
                )
                val nodes = ProxyListPolicy.parseRemoteNodes(text)
                if (nodes.isEmpty()) throw IOException("节点列表为空或格式无效")
                UpdatePreferences.setRemoteProxyNodes(context, text, System.currentTimeMillis())
                ToolboxDiagnostics.event(
                    "update",
                    "proxy_list",
                    DiagnosticResult.SUCCESS,
                    "在线节点列表刷新成功：${nodes.size} 个节点"
                )
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val fallback = if (getCachedRemoteNodes(context).isNotEmpty()) "缓存列表" else "内置列表"
                ToolboxDiagnostics.eventChain("update", "proxy_list", "在线节点列表刷新失败，沿用$fallback", e)
                false
            }
        }

    /** 排序：可用优先 → 真实下载速度高优先 → 延迟低优先；旧缓存缺少速度（0）时自然退回按延迟排序。 */
    fun sortSpeedResults(results: List<ProxySpeedResult>): List<ProxySpeedResult> =
        results.sortedWith(compareBy({ !it.isAvailable }, { -it.speedBps }, { it.latencyMs }))

    /**
     * 真实下载测速：用最新 APK 的实际下载地址，限时 [timeoutMs]、最多读取 [maxBytes] 字节，
     * 算出首字节延迟与吞吐速度。raw 直接走 github.com 下载地址（跟随跳转到对象存储），不再测 api.github.com。
     */
    suspend fun testNodeSpeed(
        node: ProxyNode,
        assetUrl: String,
        timeoutMs: Int = SPEED_TEST_BUDGET_MS,
        maxBytes: Int = SPEED_TEST_MAX_BYTES
    ): ProxySpeedResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val testUrl = if (node.isRaw) assetUrl else node.prefix + assetUrl
        val startNanos = System.nanoTime()
        var firstByteMs = -1L
        var bytesRead = 0L
        var available = false
        var speedBps = 0L
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(testUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UpdateSources.userAgent(BuildConfig.VERSION_NAME))
                setRequestProperty("Range", "bytes=0-${maxBytes - 1}")
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val contentType = conn.contentType?.substringBefore(';')?.trim().orEmpty()
                if (!contentType.equals("text/html", ignoreCase = true)) {
                    val input = conn.inputStream
                    val buffer = ByteArray(16 * 1024)
                    var firstNanos = 0L
                    while (bytesRead < maxBytes) {
                        currentCoroutineContext().ensureActive()
                        if (firstNanos > 0L && (System.nanoTime() - firstNanos) / 1_000_000L >= timeoutMs) break
                        val maxRead = min(buffer.size.toLong(), (maxBytes - bytesRead).toLong()).toInt()
                        val count = try { input.read(buffer, 0, maxRead) } catch (_: Throwable) { -1 }
                        if (count <= 0) break
                        val nowNanos = System.nanoTime()
                        if (firstNanos == 0L) {
                            firstNanos = nowNanos
                            firstByteMs = ((nowNanos - startNanos) / 1_000_000L).coerceAtLeast(1L)
                        }
                        bytesRead += count
                    }
                    if (bytesRead > 0L) {
                        available = true
                        val durationMs = if (firstNanos > 0L) {
                            ((System.nanoTime() - firstNanos) / 1_000_000L).coerceAtLeast(1L)
                        } else 1L
                        speedBps = bytesRead * 1000L / durationMs
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            available = false
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
        val latency = if (available) firstByteMs.coerceAtLeast(1L) else -1L
        ProxySpeedResult(node = node, latencyMs = latency, isAvailable = available, speedBps = speedBps)
    }

    suspend fun testAllProxies(
        context: Context,
        force: Boolean = false,
        sampleUrl: String? = null
    ): List<ProxySpeedResult> =
        withContext(Dispatchers.IO) {
            if (!force) {
                val cached = UpdatePreferences.getCachedSpeedTest(context)
                if (cached != null) {
                    val nodes = getAllConfiguredNodes(context)
                    // 在线节点列表换了新节点后，旧测速缓存里没有它们的结果，必须重新测速而不是当作不可用。
                    if (nodes.all { cached.latencies.containsKey(it.id) }) {
                        return@withContext sortSpeedResults(
                            nodes.map { node ->
                                val latency = cached.latencies[node.id] ?: -1L
                                val speed = cached.speeds[node.id] ?: 0L
                                ProxySpeedResult(node, latency, latency > 0, speed)
                            }
                        )
                    }
                }
            }

            refreshRemoteProxyNodes(context, force = force)
            val nodes = getAllConfiguredNodes(context)
            val url = sampleUrl?.takeIf { it.isNotBlank() } ?: UpdateManager.resolveSpeedTestSampleUrl(context)
            ToolboxDiagnostics.event(
                "update",
                "speed_test",
                DiagnosticResult.START,
                "开始并发下载测速；节点数=${nodes.size}"
            )
            val deferred = nodes.map { node ->
                async { testNodeSpeed(node, url) }
            }
            val results = deferred.awaitAll()
            val sorted = sortSpeedResults(results)

            val latenciesMap = results.associate { it.node.id to it.latencyMs }
            val speedsMap = results.associate { it.node.id to it.speedBps }
            val best = sorted.firstOrNull { it.isAvailable }
                ?: results.firstOrNull { it.node.isRaw }
                ?: results.first()
            UpdatePreferences.saveSpeedTest(
                context,
                bestPrefix = best.node.prefix,
                bestName = best.node.name,
                bestLatency = best.latencyMs,
                latencies = latenciesMap,
                speeds = speedsMap,
                bestSpeed = best.speedBps
            )

            ToolboxDiagnostics.event(
                "update",
                "speed_test",
                DiagnosticResult.SUCCESS,
                "下载测速完成，最快节点: ${best.node.name} (${SpeedTextPolicy.formatSpeedDetail(best.speedBps, best.latencyMs)})"
            )
            sorted
        }

    internal fun autoCandidates(sorted: List<ProxySpeedResult>): List<ProxyNode> {
        val available = sorted.filter { it.isAvailable }.map { it.node }
        return if (available.any { it.isRaw }) available else available + ProxyNode.RAW
    }

    suspend fun getCandidateNodesToTry(
        context: Context,
        sampleUrl: String? = null
    ): List<ProxyNode> = withContext(Dispatchers.IO) {
        when (UpdatePreferences.getProxyMode(context)) {
            UpdatePreferences.PROXY_MODE_RAW -> listOf(ProxyNode.RAW)
            UpdatePreferences.PROXY_MODE_CUSTOM -> {
                val custom = getAllConfiguredNodes(context).find { it.isCustom }
                if (custom != null) listOf(custom, ProxyNode.RAW) else listOf(ProxyNode.RAW)
            }
            UpdatePreferences.PROXY_MODE_SPECIFIC -> {
                val id = UpdatePreferences.getSelectedProxyId(context)
                val node = findNodeById(context, id)
                if (node != null) listOf(node, ProxyNode.RAW) else listOf(ProxyNode.RAW)
            }
            else -> {
                refreshRemoteProxyNodes(context, force = false)
                autoCandidates(testAllProxies(context, force = false, sampleUrl = sampleUrl))
            }
        }
    }

    fun getProxySummary(context: Context): String {
        val mode = UpdatePreferences.getProxyMode(context)
        val cached = UpdatePreferences.getCachedSpeedTest(context)
        return when (mode) {
            UpdatePreferences.PROXY_MODE_RAW -> {
                val rawLatency = cached?.latencies?.get(ProxyNode.RAW.id) ?: -1L
                val rawSpeed = cached?.speeds?.get(ProxyNode.RAW.id) ?: 0L
                if (rawLatency > 0) "直连 raw · ${SpeedTextPolicy.formatSpeedDetail(rawSpeed, rawLatency)}" else "直连 raw"
            }
            UpdatePreferences.PROXY_MODE_CUSTOM -> {
                val url = UpdatePreferences.getCustomProxyUrl(context)
                if (url.isNotBlank()) "自定义代理 ($url)" else "自定义代理 (未设置)"
            }
            UpdatePreferences.PROXY_MODE_SPECIFIC -> {
                val id = UpdatePreferences.getSelectedProxyId(context)
                val node = findNodeById(context, id)
                if (node != null) {
                    val latency = cached?.latencies?.get(node.id) ?: -1L
                    val speed = cached?.speeds?.get(node.id) ?: 0L
                    if (latency > 0) "${node.name} · ${SpeedTextPolicy.formatSpeedDetail(speed, latency)}" else node.name
                } else "指定代理 ($id)"
            }
            else -> {
                if (cached != null && cached.bestLatency > 0) {
                    "自动测速 (${cached.bestName} · ${SpeedTextPolicy.formatSpeedDetail(cached.bestSpeed, cached.bestLatency)})"
                } else {
                    "自动测速选择 (推荐)"
                }
            }
        }
    }
}
