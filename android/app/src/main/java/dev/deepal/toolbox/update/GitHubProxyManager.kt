package dev.deepal.toolbox.update

import android.content.Context
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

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
    val isAvailable: Boolean
)

object GitHubProxyManager {
    val BUILTIN_PROXIES = listOf(
        ProxyNode("ghproxy_net", "ghproxy.net", "https://ghproxy.net/"),
        ProxyNode("mirror_ghproxy", "mirror.ghproxy.com", "https://mirror.ghproxy.com/"),
        ProxyNode("gh_proxy_com", "gh-proxy.com", "https://gh-proxy.com/"),
        ProxyNode("gh_ddlc_top", "gh.ddlc.top", "https://gh.ddlc.top/"),
        ProxyNode("ghps_cc", "ghps.cc", "https://ghps.cc/")
    )

    fun getAllConfiguredNodes(context: Context): List<ProxyNode> {
        val list = mutableListOf<ProxyNode>()
        list.add(ProxyNode.RAW)
        list.addAll(BUILTIN_PROXIES)
        val customUrl = UpdatePreferences.getCustomProxyUrl(context)
        if (customUrl.isNotBlank()) {
            val normalized = if (customUrl.endsWith("/")) customUrl else "$customUrl/"
            list.add(ProxyNode("custom", "自定义代理", normalized, isCustom = true))
        }
        return list
    }

    fun findNodeById(context: Context, id: String): ProxyNode? =
        getAllConfiguredNodes(context).find { it.id == id }

    fun sortSpeedResults(results: List<ProxySpeedResult>): List<ProxySpeedResult> =
        results.sortedWith(compareBy({ !it.isAvailable }, { it.latencyMs }))

    suspend fun testNodeSpeed(node: ProxyNode, timeoutMs: Int = 2500): ProxySpeedResult =
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val testUrl = if (node.isRaw) "https://api.github.com" else node.prefix
            val startNanos = System.nanoTime()
            var isAvailable = false
            var latency = -1L
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(testUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = if (node.isRaw) "HEAD" else "GET"
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "DeepalToolbox-Updater")
                }
                val code = conn.responseCode
                val elapsed = (System.nanoTime() - startNanos) / 1_000_000L
                if (code in 200..399 && elapsed <= timeoutMs) {
                    isAvailable = true
                    latency = elapsed.coerceAtLeast(1L)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                isAvailable = false
                latency = -1L
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
            ProxySpeedResult(node, latency, isAvailable)
        }

    suspend fun testAllProxies(context: Context, force: Boolean = false): List<ProxySpeedResult> =
        withContext(Dispatchers.IO) {
            if (!force) {
                val cached = UpdatePreferences.getCachedSpeedTest(context)
                if (cached != null) {
                    val nodes = getAllConfiguredNodes(context)
                    return@withContext sortSpeedResults(
                        nodes.map { node ->
                            val latency = cached.latencies[node.id] ?: -1L
                            ProxySpeedResult(node, latency, latency > 0)
                        }
                    )
                }
            }

            ToolboxDiagnostics.event("update", "speed_test", DiagnosticResult.START, "开始并发测速")
            val nodes = getAllConfiguredNodes(context)
            val deferred = nodes.map { node ->
                async { testNodeSpeed(node) }
            }
            val results = deferred.awaitAll()
            val sorted = sortSpeedResults(results)

            val latenciesMap = results.associate { it.node.id to it.latencyMs }
            val best = sorted.firstOrNull { it.isAvailable } ?: results.firstOrNull { it.node.isRaw } ?: results.first()
            UpdatePreferences.saveSpeedTest(
                context,
                bestPrefix = best.node.prefix,
                bestName = best.node.name,
                bestLatency = best.latencyMs,
                latencies = latenciesMap
            )

            ToolboxDiagnostics.event(
                "update", "speed_test", DiagnosticResult.SUCCESS,
                "测速完成，最优节点: ${best.node.name} (${best.latencyMs}ms)"
            )
            sorted
        }

    internal fun autoCandidates(sorted: List<ProxySpeedResult>): List<ProxyNode> {
        val available = sorted.filter { it.isAvailable }.map { it.node }
        return if (available.any { it.isRaw }) available else available + ProxyNode.RAW
    }

    suspend fun getCandidateNodesToTry(context: Context): List<ProxyNode> = withContext(Dispatchers.IO) {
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
            else -> autoCandidates(testAllProxies(context, force = false))
        }
    }

    fun getProxySummary(context: Context): String {
        val mode = UpdatePreferences.getProxyMode(context)
        val cached = UpdatePreferences.getCachedSpeedTest(context)
        return when (mode) {
            UpdatePreferences.PROXY_MODE_RAW -> {
                val rawLatency = cached?.latencies?.get(ProxyNode.RAW.id) ?: -1L
                if (rawLatency > 0) "直连 raw · ${rawLatency}ms" else "直连 raw"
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
                    if (latency > 0) "${node.name} · ${latency}ms" else node.name
                } else "指定代理 ($id)"
            }
            else -> {
                if (cached != null && cached.bestLatency > 0) {
                    "自动测速 (${cached.bestName} · ${cached.bestLatency}ms)"
                } else {
                    "自动测速选择 (推荐)"
                }
            }
        }
    }
}
