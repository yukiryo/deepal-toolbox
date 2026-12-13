package dev.deepal.toolbox

import dev.deepal.toolbox.tools.ProxySelectionPolicy
import dev.deepal.toolbox.update.GitHubProxyManager
import dev.deepal.toolbox.update.ProxyNode
import dev.deepal.toolbox.update.ProxySpeedResult
import dev.deepal.toolbox.update.ReleaseInfo
import dev.deepal.toolbox.update.UpdateManager
import dev.deepal.toolbox.update.UpdatePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.URL

class GitHubProxyTest {
    @Test
    fun savedStrategyRestoresTheMatchingOptionEvenWithAnOldNodeId() {
        val builtin = GitHubProxyManager.BUILTIN_PROXIES
        val oldId = builtin.last().id
        assertEquals(0, ProxySelectionPolicy.selectedIndex(UpdatePreferences.PROXY_MODE_AUTO, oldId))
        assertEquals(1, ProxySelectionPolicy.selectedIndex(UpdatePreferences.PROXY_MODE_RAW, oldId))
        builtin.forEachIndexed { index, node ->
            assertEquals(index + 2, ProxySelectionPolicy.selectedIndex(UpdatePreferences.PROXY_MODE_SPECIFIC, node.id))
        }
        assertEquals(builtin.size + 2, ProxySelectionPolicy.selectedIndex(UpdatePreferences.PROXY_MODE_CUSTOM, oldId))
        assertEquals(0, ProxySelectionPolicy.selectedIndex(UpdatePreferences.PROXY_MODE_SPECIFIC, "removed"))
        assertEquals(0, ProxySelectionPolicy.selectedIndex("unknown", oldId))
    }

    @get:Rule val cache = TemporaryFolder()
    private val proxy = ProxyNode("proxy", "proxy", "https://proxy.example/")
    private val rawUrl = "https://asset.s3.amazonaws.com/file.apk"
    private val release = ReleaseInfo("v1", "1", "", "", "", 1, "toolbox.apk", 3,
        "https://github.com/example/releases/download/v1/toolbox.apk")

    @Test
    fun autoKeepsRawInSpeedOrderOrAppendsItOnce() {
        val direct = ProxySpeedResult(ProxyNode.RAW, 119, true)
        val other = ProxySpeedResult(proxy, 200, true)
        val sorted = GitHubProxyManager.sortSpeedResults(listOf(other, direct))
        assertEquals(listOf(ProxyNode.RAW, proxy), GitHubProxyManager.autoCandidates(sorted))
        assertEquals(listOf(proxy, ProxyNode.RAW), GitHubProxyManager.autoCandidates(listOf(other, direct.copy(isAvailable = false))))
        assertEquals(listOf(ProxyNode.RAW), GitHubProxyManager.autoCandidates(emptyList()))
    }

    private fun response(bytes: ByteArray, type: String = "application/octet-stream") =
        object : HttpURLConnection(URL(rawUrl)) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode() = 200
            override fun getContentType() = type
            override fun getInputStream() = bytes.inputStream()
        }

    @Test
    fun htmlAndShortResponsesFallBackToDirectWithCleanCache() = runBlocking {
        val complete = ByteArray(4096)
        for (bad in listOf(response(complete, "Text/HTML; charset=utf-8"), response(ByteArray(2476)))) {
            val folder = cache.newFolder()
            val requests = mutableListOf<String>()
            val progress = mutableListOf<Long>()
            val result = UpdateManager.downloadFromNodes(release.copy(assetSize = 4096), listOf(proxy, ProxyNode.RAW), folder,
                onProgress = { bytes, _, _ -> progress.add(bytes) },
                resolveRaw = {
                    check(requests.size == 1 && folder.list()!!.isEmpty())
                    rawUrl
                }, isSelfPackage = { true }, openConnection = { url ->
                    requests.add(url)
                    if (url == rawUrl) response(complete) else bad
                })
            assertEquals(4096L, result.getOrThrow().length())
            assertEquals(listOf(proxy.prefix + release.browserDownloadUrl, rawUrl), requests)
            assertEquals(listOf(4096L), progress)
        }
    }

    @Test
    fun digestAndPackageMustBothMatch() = runBlocking {
        val hash = "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD"
        assertEquals(null, UpdateManager.parseSha256("sha256:abc"))
        assertEquals(hash, UpdateManager.parseSha256("sha256:$hash"))
        suspend fun accepted(bytes: String, self: Boolean): Boolean {
            val folder = cache.newFolder()
            val result = UpdateManager.downloadFromNodes(release.copy(assetSha256 = hash), listOf(proxy), folder,
                { _, _, _ -> }, { error("unexpected direct request") }, { self }, { response(bytes.toByteArray()) })
            if (result.isFailure) assertTrue(folder.list()!!.isEmpty())
            return result.isSuccess
        }
        assertFalse(accepted("abd", true))
        assertFalse(accepted("abc", false))
        assertTrue(accepted("abc", true))
    }

    @Test
    fun testSpeedTestResultSorting() {
        val rawNode = ProxyNode.RAW
        val proxy1 = ProxyNode("ghproxy_net", "ghproxy.net", "https://ghproxy.net/")
        val proxy2 = ProxyNode("mirror_ghproxy", "mirror.ghproxy.com", "https://mirror.ghproxy.com/")
        val proxyOffline = ProxyNode("offline", "offline.proxy", "https://offline.proxy/")

        val results = listOf(
            ProxySpeedResult(rawNode, 280L, isAvailable = true),
            ProxySpeedResult(proxy1, 115L, isAvailable = true),
            ProxySpeedResult(proxyOffline, -1L, isAvailable = false),
            ProxySpeedResult(proxy2, 190L, isAvailable = true)
        )

        val sorted = GitHubProxyManager.sortSpeedResults(results)

        assertEquals("ghproxy_net", sorted[0].node.id)
        assertEquals(115L, sorted[0].latencyMs)
        assertEquals("mirror_ghproxy", sorted[1].node.id)
        assertEquals(190L, sorted[1].latencyMs)
        assertEquals("raw", sorted[2].node.id)
        assertEquals(280L, sorted[2].latencyMs)
        assertEquals("offline", sorted[3].node.id)
        assertFalse(sorted[3].isAvailable)

        val best = sorted.firstOrNull { it.isAvailable }
        assertEquals("ghproxy_net", best?.node?.id)
    }

    @Test
    fun testFallbackToRawWhenAllProxiesFail() {
        val rawNode = ProxyNode.RAW
        val proxy1 = ProxyNode("p1", "p1", "https://p1/")
        val proxy2 = ProxyNode("p2", "p2", "https://p2/")

        val results = listOf(
            ProxySpeedResult(proxy1, -1L, isAvailable = false),
            ProxySpeedResult(proxy2, -1L, isAvailable = false),
            ProxySpeedResult(rawNode, 320L, isAvailable = true)
        )

        val sorted = GitHubProxyManager.sortSpeedResults(results)
        val best = sorted.firstOrNull { it.isAvailable } ?: results.first { it.node.isRaw }

        assertEquals("raw", best.node.id)
        assertTrue(best.isAvailable)
    }

    @Test
    fun testBuiltinProxiesConfigured() {
        val builtin = GitHubProxyManager.BUILTIN_PROXIES
        assertTrue(builtin.size >= 5)
        assertTrue(builtin.any { it.name == "ghproxy.net" })
        assertTrue(builtin.any { it.name == "mirror.ghproxy.com" })
        assertTrue(builtin.all { it.prefix.endsWith("/") })
    }
}
