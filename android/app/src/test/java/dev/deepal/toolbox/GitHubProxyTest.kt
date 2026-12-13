package dev.deepal.toolbox

import dev.deepal.toolbox.tools.ProxySelectionPolicy
import dev.deepal.toolbox.update.GitHubProxyManager
import dev.deepal.toolbox.update.ProxyNode
import dev.deepal.toolbox.update.ProxySpeedResult
import dev.deepal.toolbox.update.UpdateManager
import dev.deepal.toolbox.update.UpdatePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test
    fun testProxyNodeUrlGeneration() {
        val targetUrl = "https://github-production-release-asset.s3.amazonaws.com/123/file.apk?token=xyz"

        assertEquals(targetUrl, UpdateManager.buildDownloadUrl(targetUrl, ProxyNode.RAW))

        val proxyNode = ProxyNode("ghproxy_net", "ghproxy.net", "https://ghproxy.net/")
        assertEquals("https://ghproxy.net/$targetUrl", UpdateManager.buildDownloadUrl(targetUrl, proxyNode))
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
