package dev.deepal.toolbox

import dev.deepal.toolbox.tools.ProxySelectionPolicy
import dev.deepal.toolbox.update.GitHubProxyManager
import dev.deepal.toolbox.update.ProxyListPolicy
import dev.deepal.toolbox.update.ProxyNode
import dev.deepal.toolbox.update.ProxySpeedResult
import dev.deepal.toolbox.update.ReleaseInfo
import dev.deepal.toolbox.update.SpeedTextPolicy
import dev.deepal.toolbox.update.UpdateManager
import dev.deepal.toolbox.update.UpdatePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.runBlocking
import java.io.InputStream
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

        val remote = listOf(proxy, ProxyNode("p2", "p2", "https://p2/"))
        assertEquals(remote.size + 2, ProxySelectionPolicy.customIndex(remote))
        assertEquals(3, ProxySelectionPolicy.selectedIndex(UpdatePreferences.PROXY_MODE_SPECIFIC, "p2", remote))
        assertEquals(0, ProxySelectionPolicy.selectedIndex(UpdatePreferences.PROXY_MODE_SPECIFIC, oldId, remote))
        assertEquals(0, ProxySelectionPolicy.selectedIndex(UpdatePreferences.PROXY_MODE_AUTO, oldId, remote))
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
        responseWithStream(bytes.inputStream(), type)

    private fun responseWithStream(stream: InputStream, type: String = "application/octet-stream") =
        object : HttpURLConnection(URL(rawUrl)) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode() = 200
            override fun getContentType() = type
            override fun getInputStream() = stream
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
        assertTrue(builtin.size >= 3)
        assertTrue(builtin.any { it.name == "gh-proxy.com" })
        assertTrue(builtin.any { it.name == "gh-proxy.org" })
        assertTrue(builtin.all { it.prefix.endsWith("/") })
        assertTrue(builtin.all { it.prefix.startsWith("https://") })
    }

    @Test
    fun throughputOutranksLatencyAndUnavailableStaysLast() {
        val raw = ProxyNode.RAW
        val fastProxy = ProxyNode("fast", "fast", "https://fast.example/")
        val offline = ProxyNode("offline", "offline", "https://offline.example/")
        val sorted = GitHubProxyManager.sortSpeedResults(
            listOf(
                ProxySpeedResult(raw, latencyMs = 90L, isAvailable = true, speedBps = 60L * 1024L),
                ProxySpeedResult(fastProxy, latencyMs = 800L, isAvailable = true, speedBps = 2L * 1024L * 1024L),
                ProxySpeedResult(offline, latencyMs = 20L, isAvailable = false, speedBps = 9L * 1024L * 1024L)
            )
        )
        assertEquals(listOf("fast", "raw", "offline"), sorted.map { it.node.id })
        assertEquals(listOf(fastProxy, raw), GitHubProxyManager.autoCandidates(sorted))
    }

    @Test
    fun slowNodeIsAbortedAndNextCandidateFinishesDownload() = runBlocking {
        val complete = ByteArray(4096)
        val slowProxy = ProxyNode("slow", "slow", "https://slow.example/")
        val fastProxy = ProxyNode("fast", "fast", "https://fast.example/")
        val folder = cache.newFolder()
        val requests = mutableListOf<String>()
        var fakeNow = 1_000L

        val slowStream = object : InputStream() {
            private var calls = 0
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                calls++
                if (calls == 1) {
                    for (i in 0 until 1024) b[off + i] = 7
                    return 1024
                }
                if (calls == 2) {
                    fakeNow += 4_000L
                    for (i in 0 until 1024) b[off + i] = 7
                    return 1024
                }
                return -1
            }
        }

        val result = UpdateManager.downloadFromNodes(
            release = release.copy(assetSize = 4096, assetSha256 = null),
            candidateNodes = listOf(slowProxy, fastProxy),
            updatesDir = folder,
            onProgress = { _, _, _ -> },
            resolveRaw = { error("unexpected direct request") },
            isSelfPackage = { true },
            openConnection = { url ->
                requests.add(url)
                if (url.startsWith(slowProxy.prefix)) responseWithStream(slowStream) else response(complete)
            },
            nowMs = { fakeNow }
        )

        assertEquals(4096L, result.getOrThrow().length())
        assertEquals(
            listOf(slowProxy.prefix + release.browserDownloadUrl, fastProxy.prefix + release.browserDownloadUrl),
            requests
        )
    }

    @Test
    fun proxyListPolicyFiltersInvalidEntriesAndNormalizesPrefix() {
        val json = """
            {
              "schema": 1,
              "nodes": [
                {"id": "ok_one", "name": "ok one", "prefix": "https://ok.example"},
                {"id": "raw", "name": "reserved", "prefix": "https://reserved.example/"},
                {"id": "http_only", "name": "insecure", "prefix": "http://insecure.example/"},
                {"id": "ok_one", "name": "duplicate", "prefix": "https://dup.example/"},
                {"id": "Bad ID", "name": "bad id", "prefix": "https://bad.example/"},
                {"id": "no_name", "name": "  ", "prefix": "https://noname.example/"},
                {"id": "ok_two", "name": "ok two", "prefix": "https://ok2.example/gh/"}
              ]
            }
        """.trimIndent()
        val nodes = ProxyListPolicy.parseRemoteNodes(json)
        assertEquals(listOf("ok_one", "ok_two"), nodes.map { it.id })
        assertEquals("https://ok.example/", nodes[0].prefix)
        assertEquals("https://ok2.example/gh/", nodes[1].prefix)

        assertEquals(emptyList<ProxyNode>(), ProxyListPolicy.parseRemoteNodes(""))
        assertEquals(emptyList<ProxyNode>(), ProxyListPolicy.parseRemoteNodes("{not json"))
        assertEquals(emptyList<ProxyNode>(), ProxyListPolicy.parseRemoteNodes("""{"schema":9,"nodes":[]}"""))
        val many = (1..30).joinToString(",") { """{"id":"n$it","name":"n$it","prefix":"https://n$it.example/"}""" }
        assertEquals(ProxyListPolicy.MAX_NODES, ProxyListPolicy.parseRemoteNodes("""{"schema":1,"nodes":[$many]}""").size)
    }

    @Test
    fun speedTextPolicyFormatsBytesPerSecond() {
        assertEquals("0 KB/s", SpeedTextPolicy.formatSpeed(0L))
        assertEquals("512 B/s", SpeedTextPolicy.formatSpeed(512L))
        assertEquals("50 KB/s", SpeedTextPolicy.formatSpeed(50L * 1024L))
        assertEquals("1.5 MB/s", SpeedTextPolicy.formatSpeed((1.5 * 1024 * 1024).toLong()))
        assertEquals("1.5 MB/s · 200ms", SpeedTextPolicy.formatSpeedDetail((1.5 * 1024 * 1024).toLong(), 200L))
        assertEquals("超时", SpeedTextPolicy.formatSpeedDetail(0L, -1L))
    }
}
