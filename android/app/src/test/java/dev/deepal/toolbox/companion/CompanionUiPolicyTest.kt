package dev.deepal.toolbox.companion

import dev.deepal.toolbox.adb.*
import dev.deepal.toolbox.companion.CompanionUiPolicy.ConnectionFailure.*
import dev.deepal.toolbox.companion.CompanionUiPolicy.Primary
import dev.deepal.toolbox.companion.CompanionUiPolicy.Entry
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class CompanionUiPolicyTest {
    @Test fun compactPortraitUsesCompanion() {
        assertTrue(CompanionUiPolicy.useCompanion(393, 851, 393, 440, false))
        assertTrue(CompanionUiPolicy.useCompanion(599, 900, 599, 320, false))
    }

    @Test fun landscapeAndSquareKeepToolbox() {
        assertFalse(CompanionUiPolicy.useCompanion(851, 393, 393, 440, false))
        assertFalse(CompanionUiPolicy.useCompanion(393, 393, 393, 440, false))
    }

    @Test fun largeScreensAndNarrowTabletWindowsKeepToolbox() {
        assertFalse(CompanionUiPolicy.useCompanion(600, 960, 600, 320, false))
        assertFalse(CompanionUiPolicy.useCompanion(400, 900, 800, 320, false))
    }

    @Test fun vehicleAndHighDpiAlwaysKeepToolbox() {
        assertFalse(CompanionUiPolicy.useCompanion(180, 320, 180, 1280, false))
        assertFalse(CompanionUiPolicy.useCompanion(393, 851, 393, 440, true))
        assertFalse(CompanionUiPolicy.useCompanion(393, 851, 393, 960, false))
    }

    @Test fun unknownWindowDoesNotBecomeCompanion() {
        assertFalse(CompanionUiPolicy.useCompanion(0, 851, 393, 440, false))
        assertFalse(CompanionUiPolicy.useCompanion(393, 851, 0, 440, false))
    }

    @Test fun tabletMaximumBoundsStayToolboxWhenFreeformConfigurationBecomesPhoneSized() {
        val device = CompanionUiPolicy.deviceShortSideDp(2560, 1600, 320)
        assertEquals(800, device)
        assertFalse(CompanionUiPolicy.useCompanion(400, 700, device, 320, false))
        assertFalse(CompanionUiPolicy.useCompanion(320, 640, device, 320, false))
    }

    @Test fun phoneMaximumBoundsDoNotFollowSplitWindowShortSide() {
        val device = CompanionUiPolicy.deviceShortSideDp(1080, 2400, 440)
        assertEquals(392, device)
        assertTrue(CompanionUiPolicy.useCompanion(320, 600, device, 440, false))
        assertFalse(CompanionUiPolicy.useCompanion(600, 320, device, 440, false))
    }

    @Test fun foldPostureUsesMaximumDisplayBoundsOfThatPosture() {
        val folded = CompanionUiPolicy.deviceShortSideDp(1080, 2400, 440)
        val unfolded = CompanionUiPolicy.deviceShortSideDp(2208, 1840, 440)
        assertTrue(CompanionUiPolicy.useCompanion(392, 850, folded, 440, false))
        assertFalse(CompanionUiPolicy.useCompanion(400, 700, unfolded, 440, false))
        assertTrue(CompanionUiPolicy.useCompanion(392, 850, folded, 440, false))
    }

    @Test fun maximumBoundsAreRotationIndependentAndRejectUnknownMetrics() {
        assertEquals(800, CompanionUiPolicy.deviceShortSideDp(1600, 2560, 320))
        assertEquals(800, CompanionUiPolicy.deviceShortSideDp(2560, 1600, 320))
        assertEquals(0, CompanionUiPolicy.deviceShortSideDp(1080, 2400, 0))
        assertEquals(0, CompanionUiPolicy.deviceShortSideDp(0, 2400, 440))
        assertEquals(0, CompanionUiPolicy.deviceShortSideDp(-1, 2400, 440))
    }

    @Test fun slowScanCancellationWaitsForCleanupBeforeReconnectAndRejectsLateState() = runBlocking {
        val operations = CompanionOperations(this)
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val releaseCleanup = CountDownLatch(1)
        val old = CompletableDeferred<CompanionOperations.Operation>()
        val disconnected = CompletableDeferred<Job>()
        val message = AtomicReference("")
        try {
            assertTrue(operations.launch {
                old.complete(this)
                try {
                    interruptible {
                        entered.countDown()
                        try { CountDownLatch(1).await() } finally {
                            interrupted.countDown()
                            await(releaseCleanup)
                        }
                    }
                } finally { publish { message.set("迟到的搜索结果") } }
            })
            await(entered)
            assertTrue(operations.launch(replace = true) { previous ->
                publish { message.set("正在断开") }
                previous?.join()
                publish { message.set("已断开") }
                disconnected.complete(job)
            })
            await(interrupted)
            assertFalse(disconnected.isCompleted)
            assertFalse(operations.launch { message.set("过早重连") })
            assertFalse(old.await().publish { message.set("迟到的进度 90%") })
            releaseCleanup.countDown()
            withTimeout(5_000) { disconnected.await().join() }
            assertEquals("已断开", message.get())
            val reconnected = CompletableDeferred<Job>()
            assertTrue(operations.launch {
                publish { message.set("新连接") }
                reconnected.complete(job)
            })
            withTimeout(5_000) { reconnected.await().join() }
            assertFalse(old.await().publish { message.set("旧失败提示") })
            assertEquals("新连接", message.get())
        } finally {
            releaseCleanup.countDown()
            operations.close().join()
        }
    }

    @Test fun cancelledJobCannotPublishEvenBeforeGenerationChanges() = runBlocking {
        val operations = CompanionOperations(this)
        val started = CompletableDeferred<CompanionOperations.Operation>()
        try {
            operations.launch { started.complete(this); awaitCancellation() }
            val operation = withTimeout(5_000) { started.await() }
            operation.job.cancel()
            assertFalse(operation.publish { fail("取消后不得发布进度或结果") })
        } finally { operations.close().join() }
    }

    @Test fun closingDuringScreenshotWaitsForReturnedFileAndDisposesIt() = runBlocking {
        val operations = CompanionOperations(this)
        val started = CountDownLatch(1)
        val returnFile = CountDownLatch(1)
        val screenshot = Files.createTempFile("companion-cancel-shot", ".png").toFile()
        val accepted = AtomicBoolean(false)
        val cleanupObserved = AtomicBoolean(false)
        try {
            operations.launch {
                // 模拟底层已完成接收、尚未把文件返回给界面的竞态。
                withContext(NonCancellable) { started.countDown(); await(returnFile) }
                if (!publish { accepted.set(true) }) screenshot.delete()
            }
            await(started)
            // 销毁恰好发生在断开任务刚替换截图任务之后，仍须等待旧截图收尾。
            assertTrue(operations.launch(replace = true) { previous -> previous?.join() })
            val closed = operations.close(interrupt = { returnFile.countDown() }, cleanup = {
                cleanupObserved.set(!screenshot.exists())
            })
            withTimeout(5_000) { closed.join() }
            assertFalse(accepted.get())
            assertFalse(screenshot.exists())
            assertTrue(cleanupObserved.get())
            assertFalse(operations.launch { fail("销毁后不得启动任务") })
        } finally { returnFile.countDown(); screenshot.delete(); operations.close().join() }
    }

    @Test fun closingDisposesAlreadyAcceptedScreenshotAfterOperationFinishes() = runBlocking {
        val operations = CompanionOperations(this)
        val screenshot = Files.createTempFile("companion-owned-shot", ".png").toFile()
        val accepted = CompletableDeferred<Job>()
        try {
            operations.launch { publish { accepted.complete(job) } }
            withTimeout(5_000) { accepted.await().join() }
            withTimeout(5_000) { operations.close(cleanup = { screenshot.delete() }).join() }
            assertFalse(screenshot.exists())
        } finally { screenshot.delete(); operations.close().join() }
    }

    @Test fun localAppsLoadWhileRemoteScanIsBusyAndOnlyOneLocalLoadRuns() = runBlocking {
        val remote = CompanionOperations(this)
        val local = CompanionOperations(this)
        val remoteStarted = CountDownLatch(1)
        val localStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val loaded = CompletableDeferred<Job>()
        val apps = AtomicReference<List<String>>(emptyList())
        try {
            remote.launch { interruptible { remoteStarted.countDown(); CountDownLatch(1).await() } }
            await(remoteStarted)
            assertTrue(local.launch {
                interruptible { localStarted.countDown(); await(release) }
                publish { apps.set(listOf("本机应用")) }
                loaded.complete(job)
            })
            await(localStarted)
            assertFalse(local.launch { fail("重复读取") })
            release.countDown()
            withTimeout(5_000) { loaded.await().join() }
            assertEquals(listOf("本机应用"), apps.get())
            assertFalse(remote.launch { fail("搜索仍在执行") })
        } finally { release.countDown(); remote.close().join(); local.close().join() }
    }

    @Test fun jobIdentityIsReadyBeforeImmediateDispatcherPublishes() = runBlocking {
        val operations = CompanionOperations(this, Dispatchers.Unconfined)
        var published = false
        var prepared = false
        assertTrue(operations.launch(prepare = { prepared = true }) {
            assertTrue("开始状态必须早于任务执行，拦住断开按钮连点", prepared)
            publish { published = true }
        })
        assertTrue(published)
        operations.close().join()
    }

    @Test fun everyPhaseHasReadableStateAndFallback() {
        val titles = listOf("未连接", "正在连接", "已连接", "正在重连", "连接异常")
        RemoteSessionPhase.entries.forEachIndexed { index, phase ->
            val ui = CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(phase, message = if (phase == RemoteSessionPhase.ERROR) "失败" else ""))
            assertEquals(titles[index], ui.title)
            assertTrue(ui.message.isNotBlank())
            assertEquals(phase == RemoteSessionPhase.CONNECTED, ui.canOperate)
        }
    }

    @Test fun sessionMessageIsShownUnchanged() {
        val message = "等待车机确认调试授权…"
        assertEquals(message, CompanionUiPolicy.connection(
            RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTING, message = message)).message)
    }

    @Test fun busySessionDisablesOperationsButAllowsDisconnect() {
        val ui = CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, operationBusy = true))
        assertFalse(ui.canOperate)
        assertFalse(ui.canConnect)
        assertTrue(ui.canDisconnect)
    }

    @Test fun connectingCannotStartAnotherConnection() {
        listOf(RemoteSessionPhase.CONNECTING, RemoteSessionPhase.RECONNECTING).forEach {
            val ui = CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(it))
            assertFalse(ui.canConnect)
            assertTrue(ui.canDisconnect)
        }
    }

    @Test fun disconnectedAndErrorCanRetry() {
        assertTrue(CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(RemoteSessionPhase.ERROR)).canConnect)
        assertFalse(CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED)).canDisconnect)
    }

    private val lan = AdbLanNetwork(1, 12, "wlan0", listOf(AdbLocalAddress("192.0.2.4", 24),
        AdbLocalAddress("2001:db8:4::2", 64), AdbLocalAddress("fe80::2%12", 64)), true)
    private val other = lan.copy(id = 2, interfaceIndex = 13, name = "wlan1")
    private val endpoint = AdbEndpoint("192.0.2.8", 5555, name = "com.private.car", interfaceIndex = 12, networkId = 1)
    private var networks = listOf(lan)
    private var devices = listOf(endpoint)
    @get:org.junit.Rule val temporary = org.junit.rules.TemporaryFolder()
    private val record = CompanionDiagnostics { module, stage, result, detail, error ->
        File(temporary.root, "events.current.txt").appendText(ToolboxDiagnostics.formatEventLine(module, stage, result, detail, error)!!)
    }
    private val discoveryPort = object : AdbDiscoveryPort {
        override fun discover(networks: List<AdbLanNetwork>, timeoutMs: Long): List<AdbEndpoint> = devices

        override fun discover(
            networks: List<AdbLanNetwork>,
            timeoutMs: Long,
            mode: AdbMode?,
            listener: AdbDiscoveryListener?,
            onMetrics: ((String) -> Unit)?
        ): List<AdbEndpoint> {
            val matchedRaw = devices.filter { mode == null || AdbNetworkPolicy.matchesMode(it, mode) }
            val kept = AdbNetworkPolicy.filterAndMergeDiscoveredEndpoints(devices, networks, mode)
            val rawV4 = matchedRaw.count { ':' !in it.host }
            val rawV6 = matchedRaw.count { ':' in it.host }
            val keptV4 = kept.count { ':' !in it.host }
            val keptV6 = kept.count { ':' in it.host }
            onMetrics?.invoke(
                "nets=${networks.size} v6_loc=${AdbIpv6DiscoveryPolicy.describeLocalIpv6Capability(networks)} v4_t=253 v6_t=1 icmp=1_ok mcast=0_ok neigh=0_denied raw_v4=$rawV4 raw_v6=$rawV6 kept_v4=$keptV4 kept_v6=$keptV6"
            )
            return devices
        }
    }
    private val installer = AdbInstaller(File(checkNotNull(System.getProperty("java.io.tmpdir"))), discoveryPort,
        object : AdbSubnetSource { override fun connectedNetworks() = networks }, diagnostic = record,
        l06ClientFactory = { _, _, _, _ -> error("宿主测试禁止连接设备") })
    @org.junit.After fun closeInstaller() = installer.close()

    private fun rejected(target: AdbEndpoint, expected: CompanionUiPolicy.ConnectionFailure = NETWORK_MISMATCH,
        scanned: Boolean = false, open: (AdbEndpoint) -> Unit = { fail("不得尝试连接") }) =
        assertThrows(Exception::class.java) { CompanionUiPolicy.connect(installer, target, scanned, open) }
            .also { assertEquals(target.address, expected, CompanionUiPolicy.connectionFailure(it)) }

    @Test fun candidateKeepsIdentityAndNeverFallsBackEvenOnOverlappingSubnets() {
        CompanionUiPolicy.connect(installer, endpoint, true) { assertSame(endpoint, it) }
        assertSame(endpoint, installer.selectedEndpoint())
        rejected(endpoint, scanned = true) { networks = listOf(other); throw IOException() }
        rejected(endpoint, scanned = true)
        networks = listOf(lan, other)
        rejected(endpoint.copy(networkId = 0, interfaceIndex = 0), scanned = true)
    }

    @Test fun manualAddressRetainsFamilyAndBindsOnlyToVerifiedInterface() {
        mapOf(" 192.0.2.8 " to endpoint.host, "[2001:db8:4::8]" to "2001:db8:4::8", "fe80::8" to "fe80::8%12",
            "[fe80::8%12]" to "fe80::8%12", "fe80::8%wlan0" to "fe80::8%12").forEach { (input, expected) ->
            CompanionUiPolicy.connect(installer, CompanionUiPolicy.manualTarget(input, " 5555 "), false) { assertSame(installer.selectedEndpoint(), it) }
            assertEquals(input, endpoint.copy(host = expected, name = ""), installer.selectedEndpoint())
        }
        listOf("198.51.100.8", "2001:db8:5::8", "fe80::8%13", "fe80::8%wlan1", "fe80::8%0", "2001:db8:4::8%13")
            .forEach { rejected(AdbEndpoint(it, 5555)) }
        listOf(emptyList(), listOf(lan, other), listOf(lan, other.copy(isCurrent = false)), listOf(lan.copy(isCurrent = false)),
            listOf(lan.copy(interfaceIndex = 0)), listOf(lan.copy(addresses = emptyList())), listOf(other)).forEach {
            networks = it
            rejected(AdbEndpoint("fe80::8", 5555))
        }
    }

    @Test fun inputFailuresAreDistinctFromNetworkAndTransportErrors() {
        listOf("", "0", "65536", "abc", "+1").forEach { rejected(CompanionUiPolicy.manualTarget(endpoint.host, it), INVALID_PORT) }
        listOf("bad.ip", "[fe80:::8]", "fe80::8%", "192.0.2.8%12", "192.0.2.8:5555")
            .forEach { rejected(CompanionUiPolicy.manualTarget(it, "5555"), UNKNOWN) }
        listOf(EOFException(), IOException(), java.util.concurrent.TimeoutException()).forEach {
            rejected(endpoint, INTERRUPTED, scanned = true) { _ -> throw IllegalStateException(it) }
        }
    }

    @Test fun rescanClearsOnlyStaleDisplayAndRetryShowsNewError() {
        val old = RemoteAdbSessionSnapshot(RemoteSessionPhase.ERROR, endpoint, AdbMode.L06_COMPATIBLE, "旧错误")
        val previous = CompanionState(old, candidates = devices, message = old.message, connectionHint = "旧建议", progress = 80)
        val scanning = previous.begin(CompanionAction.SCAN, CompanionUiPolicy.SCAN_PENDING)
        assertEquals(CompanionState(old.copy(message = ""), action = CompanionAction.SCAN, message = "正在搜索当前网络…"), scanning)
        assertEquals(CompanionStatus("未连接", "正在搜索当前网络…", ""), scanning.status())
        assertEquals(scanning.session, CompanionUiPolicy.sessionAfterUpdate(scanning.session, old))
        val retry = old.copy(phase = RemoteSessionPhase.CONNECTING, operationBusy = true)
        assertSame(retry, CompanionUiPolicy.sessionAfterUpdate(scanning.session, retry))
        val failure = old.copy(message = INTERRUPTED.message)
        assertEquals(INTERRUPTED.message, CompanionUiPolicy.connection(CompanionUiPolicy.sessionAfterUpdate(retry, failure)).message)
        val connected = old.copy(phase = RemoteSessionPhase.CONNECTED, message = "已连接")
        assertSame(connected, previous.copy(session = connected).begin(CompanionAction.SCAN, CompanionUiPolicy.SCAN_PENDING).session)
    }

    @Test fun exportedEventsHaveOneRealCountPerScanAndOnlyFixedReasons() {
        val privateValues = listOf(endpoint.host, "fe80::8", lan.name, "do-not-log", "D:\\private", endpoint.name)
        listOf(listOf(endpoint, endpoint.copy(host = "fe80::8%12")), emptyList()).forEach { results ->
            devices = results + endpoint.copy(networkId = 2)
            val state = CompanionViewModel.completeScan(CompanionState(), installer.discover(false))
            assertEquals(results, state.candidates)
            assertEquals(if (results.isEmpty()) "没有发现车机。" else "搜索完成，点击设备连接", state.message)
            assertEquals(results.isEmpty(), state.connectionHint.isNotBlank())
            record.success(CompanionAction.SCAN, state)
        }
        val detail = "password=" + privateValues.joinToString(" ")
        listOf(rejected(endpoint.copy(port = 0), INVALID_PORT), rejected(endpoint.copy(networkId = 2), scanned = true),
            IOException(detail), IllegalArgumentException("network mismatch $detail"))
            .forEach { record(CompanionAction.CONNECT, DiagnosticResult.FAILURE, error = it) }
        val report = ToolboxDiagnostics.readReportContent(temporary.root, "header\n")
        privateValues.forEach { assertFalse(it, report.contains(it)) }
        val expected = listOf("action=SCAN count=2", "action=SCAN count=0") +
            listOf("invalid_port", "network_mismatch", "connection_interrupted", "unknown").map { "action=CONNECT reason=$it" }
        val events = report.trim().lines().drop(1).map { org.json.JSONObject(it) }
        assertEquals(expected, events.filter { it.getString("module") == "companion_ui" }.map { it.getString("detail") })
        val adbDiscoveryEvents = events.filter { it.getString("module") == "adb" && it.getString("stage") == "discovery" }
        assertEquals(2, adbDiscoveryEvents.size)
        val firstDetail = adbDiscoveryEvents[0].getString("detail")
        assertTrue(firstDetail.contains("count=2"))
        assertTrue(firstDetail.contains("v6_loc=gua64_ll"))
        assertTrue(firstDetail.contains("icmp=1_ok"))
        assertTrue(firstDetail.contains("neigh=0_denied"))
        assertTrue(firstDetail.contains("raw_v4=2 raw_v6=1 kept_v4=1 kept_v6=1"))

        val secondDetail = adbDiscoveryEvents[1].getString("detail")
        assertTrue(secondDetail.contains("count=0"))
        assertTrue(secondDetail.contains("v6_loc=gua64_ll"))
        assertTrue(secondDetail.contains("raw_v4=1 raw_v6=0 kept_v4=0 kept_v6=0"))
    }

    @Test fun disconnectedSessionExplainsManualReconnectAfterReopening() {
        val ui = CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED))
        assertTrue(ui.message.contains("应用重开后需要重新连接车机"))
        assertTrue(ui.message.contains("最近设备"))
        assertTrue(ui.canConnect)
        assertFalse(ui.canOperate)
    }

    @Test fun phoneAndCarShareStartupAndPeriodicUpdateChecks() {
        val source = File("src/main/java/dev/deepal/toolbox/MainActivity.kt").readText()
        val onCreate = source.substringAfter("override fun onCreate(savedInstanceState: Bundle?)")
            .substringBefore("onBackPressedDispatcher.addCallback")
        val carOnly = blockAfter(onCreate, "if (!companionMode) {")
        assertTrue(carOnly.contains("showOnboarding(manual = false)"))
        assertFalse("启动检查不得仍被车机门控包住", carOnly.contains("checkSilentUpdate()"))
        assertTrue(onCreate.contains("if (!startupUpdateHandled && UpdatePreferences.isCheckOnStartup(this))"))
        val onResume = source.substringAfter("override fun onResume() {").substringBefore("fun showOnboarding(")
        val phoneOnly = blockAfter(onResume, "if (companionMode) {")
        assertTrue(phoneOnly.contains("companionScreen.resume()"))
        assertFalse("手机不得在周期检查前返回", phoneOnly.contains("return"))
        assertTrue(onResume.contains("UpdatePreferences.isCheckPeriodic(this) && UpdateManager.shouldCheckPeriodic(now, last)"))
    }

    @Test fun companionTabsSeparateCarToolsFromLocalSettings() {
        assertEquals(listOf("连接", "安装", "工具"), CompanionDestination.entries.map { it.title })
    }

    @Test fun moreEntryPreservesActiveTabAndReturnsToSourceTab() {
        for (source in CompanionDestination.entries) {
            val opened = CompanionNavState(tab = source).openMore()
            assertEquals(source, opened.tab)
            assertTrue(opened.showingMore)
            assertFalse(opened.managingApps)
            assertFalse(CompanionUiPolicy.showsNavigationCapsule(opened.showingMore, opened.managingApps, imeVisible = false))
            assertFalse(CompanionUiPolicy.showsMoreAction(opened.showingMore, opened.managingApps))

            val backed = opened.back()
            assertNotNull(backed)
            assertEquals(source, backed!!.tab)
            assertFalse(backed.showingMore)
            assertTrue(CompanionUiPolicy.showsNavigationCapsule(backed.showingMore, backed.managingApps, imeVisible = false))
            assertTrue(CompanionUiPolicy.showsMoreAction(backed.showingMore, backed.managingApps))
        }
    }

    @Test fun carAppsSubpageAndImeHideNavigationCapsuleWithoutLosingTab() {
        val carApps = CompanionNavState(tab = CompanionDestination.TOOLS).openCarApps()
        assertTrue(carApps.managingApps)
        assertFalse(carApps.showingMore)
        assertFalse(CompanionUiPolicy.showsNavigationCapsule(carApps.showingMore, carApps.managingApps, imeVisible = false))
        assertFalse(CompanionUiPolicy.showsMoreAction(carApps.showingMore, carApps.managingApps))

        val backToTools = carApps.back()
        assertEquals(CompanionNavState(tab = CompanionDestination.TOOLS), backToTools)
        assertEquals(CompanionNavState(tab = CompanionDestination.CONNECTION), backToTools?.back())
        assertNull(CompanionNavState(tab = CompanionDestination.CONNECTION).back())

        assertFalse(CompanionUiPolicy.showsNavigationCapsule(showingMore = false, managingApps = false, imeVisible = true))
        assertTrue(CompanionUiPolicy.showsNavigationCapsule(showingMore = false, managingApps = false, imeVisible = false))
    }

    @Test fun statusAreaStaysVisibleForRemoteWorkButNotIdleSettings() {
        for (busy in listOf(false, true)) {
            assertFalse(CompanionUiPolicy.showsStatusArea(CompanionDestination.CONNECTION, showingMore = false, busy = busy))
            assertTrue(CompanionUiPolicy.showsStatusArea(CompanionDestination.INSTALL, showingMore = false, busy = busy))
            assertTrue(CompanionUiPolicy.showsStatusArea(CompanionDestination.TOOLS, showingMore = false, busy = busy))
            assertEquals(busy, CompanionUiPolicy.showsStatusArea(CompanionDestination.CONNECTION, showingMore = true, busy = busy))
            assertEquals(busy, CompanionUiPolicy.showsStatusArea(CompanionDestination.TOOLS, showingMore = true, busy = busy))
        }
    }

    @Test fun capsuleSlidesIndependentlyAndManualEntryNeverOverridesItsVisibility() {
        val screen = File("src/main/java/dev/deepal/toolbox/companion/CompanionScreen.kt").readText()
        val visibility = blockAfter(screen, "private fun updateCapsuleVisibility(animate: Boolean) {")
        for (required in listOf("capsule.height + bottomMargin", "MotionSpring.DEFAULT_SPATIAL",
            "ToolboxMotion.isMotionEnabled(context)", "alpha(targetAlpha).setDuration(220L)",
            "capsule.animate().cancel()", "applyCapsuleScrollInset()")) assertTrue(required, required in visibility)
        assertFalse(screen.contains("navigationCapsule.visibility = View.GONE"))
        assertFalse(screen.contains("navigationCapsule.setVisibilityAnimated("))
        assertTrue("底栏 B 须使用零描边紧致单色悬浮胶囊", screen.contains("strokeWidth = 0"))
        assertTrue(screen.contains("setCardBackgroundColor(context.colorOf(R.color.tool_high))"))
        assertTrue(screen.contains("context.colorOf(R.color.home_m3e_primary)"))
        assertTrue(screen.contains("minimumHeight = context.toolPx(48f)"))
        assertTrue(screen.contains("pulseSubtle(1.08f)"))
        assertTrue(blockAfter(screen, "private fun showManualConnectionDialog() {").contains("updateCapsuleVisibility(animate = true)"))
        val restore = blockAfter(screen, "owner.post {")
        assertTrue("owner === root" in restore && "reopenManual = false" in restore)
        assertTrue("if (!reopenManual) updateCapsuleVisibility(animate = true)" in restore)
        assertTrue(blockAfter(screen, "fun detach() {").contains("capsuleSlide.snapTo(0f)"))
    }

    @Test fun companionDialogsUseTheSameCandidateViewAndRecheckBeforeActions() {
        val screen = File("src/main/java/dev/deepal/toolbox/companion/CompanionScreen.kt").readText()
        assertTrue(screen.contains("CappedDialogRoot(context, \"companion_ui\")"))
        assertFalse(screen.contains(".setItems("))
        assertTrue(screen.contains("candidateRow(endpoint) {"))
        assertTrue(screen.contains("candidateRow(endpoint, recommend = true)"))
        val candidate = screen.substringAfter("private fun candidateRow(").substringBefore("private fun connectCandidate(")
        for (token in listOf("Glyph.CAR", "targetHintLabel(endpoint)", "TruncateAt.END", "TruncateAt.MIDDLE"))
            assertTrue(token, token in candidate)
        assertTrue(screen.contains("endpoint !in current.candidates"))
        assertTrue(screen.contains("setToolAvailable(!quick.commandPending)"))
        val actions = blockAfter(screen, "private fun showCarAppActions(app: CarInstalledApp) {")
        assertTrue(actions.contains("!stillConnected(target) || app !in model.state.value.carApps"))
        assertTrue(actions.contains("action(\"卸载\", Glyph.ALERT, destructive = true)"))
        assertTrue(actions.contains("R.color.deepal_error"))
    }

    @Test fun recycledAppRowsKeepListGesturesAndUseTheCurrentRoundedMask() {
        val source = File("src/main/java/dev/deepal/toolbox")
        val screen = source.resolve("companion/CompanionScreen.kt").readText()
        assertEquals(2, screen.split("selector = ColorDrawable(Color.TRANSPARENT)").size - 1)
        assertTrue(screen.contains("setOnItemLongClickListener"))
        assertTrue(screen.contains("header.beginSmoothLayoutChange(200L)"))
        assertTrue(screen.contains("local.corners(first = false, last = !installDetailsExpanded)"))
        val rows = screen.substringAfter("private class AppRows")
        assertFalse(rows.contains("setOnClickListener"))
        assertTrue(rows.contains("Glyph.APP, \"\", \"\", null"))
        val corners = rows.indexOf("corners(position == 0, position == rows.lastIndex)")
        assertTrue(corners >= 0 && rows.indexOf("updateTapShape()") > corners)
        val mask = source.resolve("ui/NavigationViews.kt").readText().substringAfter("internal fun View.updateTapShape(")
        assertTrue(mask.contains("foreground = RippleDrawable(ripple, focus, mask)"))
        assertTrue(mask.contains("clipToOutline = true"))
    }

    @Test fun connectionTextAndColorsHonorReducedMotionAndPreserveFullRowLabels() {
        val source = File("src/main/java/dev/deepal/toolbox/companion")
        val header = source.resolve("ConnectionHeader.kt").readText()
        for (token in listOf("message.setTextAnimated(copy)", "ArgbEvaluator()", "duration = 200L",
            "ToolboxMotion.isMotionEnabled(context)", "statusColor?.cancel()", "primaryColor?.cancel()"))
            assertTrue(token, token in header)
        val row = source.resolve("CompanionRow.kt").readText()
        val heading = row.substringAfter("private val heading").substringBefore("private val description")
        val detail = row.substringAfter("private val description").substringBefore("private val arrow")
        assertTrue("maxLines = 1" in heading && "TruncateAt.END" in heading)
        assertTrue("maxLines = 2" in detail && "TruncateAt.MIDDLE" in detail)
        assertTrue(row.contains("contentDescription = label"))
        assertTrue(row.contains("rotation(target).setDuration(200L)"))
    }

    @Test fun moreReusesDisclosureStateWhenTheShellIsRebuilt() {
        val source = File("src/main/java/dev/deepal/toolbox")
        val screen = source.resolve("companion/CompanionScreen.kt").readText()
        assertTrue(screen.contains("private val updateSettingsState = UpdateSettingsPanel.State()"))
        assertTrue(screen.contains("CompanionMoreSection(activity, updateSettingsState)"))
        val more = source.resolve("companion/CompanionMoreSection.kt").readText()
        assertTrue(more.contains("expanded = updateSettingsState.expanded"))
        val common = source.resolve("ui/AboutInfoSections.kt").readText()
        assertTrue("SettingsDisclosure(group, \"关于与开源声明\"" in common)
        assertTrue("expanded, \"about.compact_details\"" in common)
        assertFalse(more.contains("materialSwitch("))
    }

    @Test fun moreShowsOnlyOneResultForAnObservedBusyToIdleTransition() {
        val done = CompanionState(message = "车机安装完成")
        val active = done.copy(action = CompanionAction.INSTALL, message = "正在安装到车机…")
        val settling = done.copy(session = done.session.copy(operationBusy = true))
        var previousBusy = false
        val results = listOf(done, active, settling, done, done, active, done.copy(message = "   ")).mapNotNull { state ->
            CompanionUiPolicy.completedTaskMessage(showingMore = true, previousBusy, state).also { previousBusy = state.busy }
        }
        assertEquals(listOf(done.message), results)
        assertNull(CompanionUiPolicy.completedTaskMessage(showingMore = true, wasBusy = false, state = done))
        assertNull(CompanionUiPolicy.completedTaskMessage(showingMore = false, wasBusy = true, state = done))
    }

    @Test fun companionManualUpdateUsesSharedDialogAndVisibleResults() {
        val source = File("src/main/java/dev/deepal/toolbox")
        val companion = source.resolve("companion/CompanionScreen.kt").readText()
        assertTrue(companion.contains("navState.showingMore ->"))
        assertTrue(companion.contains("CompanionMoreSection("))
        assertTrue(companion.contains("icon = Glyph.INFO.drawable("))
        assertTrue(companion.contains("toolbar.navigationIcon = Glyph.BACK.drawable("))
        assertFalse(companion.contains("R.drawable.ic_info"))
        assertFalse(companion.contains("showAbout("))
        val more = source.resolve("companion/CompanionMoreSection.kt").readText()
        val panel = source.resolve("tools/UpdateSettingsPanel.kt").readText()
        val about = source.resolve("tools/AboutPage.kt").readText()
        val activity = source.resolve("MainActivity.kt").readText()
        val showMessageBody = blockAfter(activity, "fun showMessage(message: String) {")
        assertTrue(showMessageBody.contains("companionScreen.snackbarAnchor()"))
        assertTrue(showMessageBody.contains("showStyledSnackbar(snackbarHost, message, anchor)"))
        val snackbar = source.resolve("ui/ViewKit.kt").readText().substringAfter("internal fun showStyledSnackbar(")
            .substringBefore("internal fun Context.toolNotice")
        assertTrue(snackbar.contains("anchor?.let(bar::setAnchorView)"))
        assertTrue(snackbar.contains("val margin = context.toolPx(16f)"))
        assertTrue(snackbar.contains("R.color.tool_surface"))
        assertTrue(snackbar.contains("R.color.tool_ink), 16f"))
        assertTrue(snackbar.contains("setMargins(margin, margin, margin, margin)"))
        assertTrue(showMessageBody.contains("activeSnackbar = bar"))
        assertTrue(showMessageBody.contains("if (activeSnackbar === transientBottomBar) activeSnackbar = null"))
        val dismissMessageBody = blockAfter(activity, "fun dismissMessage() {")
        assertTrue(dismissMessageBody.contains("activeSnackbar?.dismiss()"))
        assertTrue(dismissMessageBody.contains("activeSnackbar = null"))
        assertTrue(companion.contains("activity.dismissMessage()"))
        assertTrue(companion.contains("configuration.screenWidthDp"))
        assertTrue(companion.contains("updateCapsuleWidth("))
        assertFalse(companion.contains("displayMetrics.widthPixels"))
        for (host in listOf(more, about)) {
            assertTrue(host.contains("UpdateSettingsPanel("))
            assertTrue(host.contains("AboutInfoSections("))
        }
        assertFalse(more.contains("PrivilegeBackendChoicePanel"))
        assertFalse(more.contains("showOnboarding("))
        assertTrue(panel.contains("activity.checkManualUpdate()"))
        for (page in listOf(companion, more, panel, about)) {
            assertFalse("页面不得自行发起更新检查", page.contains("UpdateManager.checkUpdate"))
        }
        val coordinator = blockAfter(activity, "private fun requestUpdateCheck(forceManual: Boolean) {")
        val waitForOld = coordinator.indexOf("previous.cancelAndJoin()")
        val startCheck = coordinator.indexOf("UpdateManager.checkUpdate(this@MainActivity, forceManual = forceManual)")
        assertTrue("手动检查必须先等旧任务结束", waitForOld >= 0 && waitForOld < startCheck)
        assertTrue("手动检查须保留强制联网标记", coordinator.contains("forceManual = forceManual"))
        assertTrue("结果发布前按任务身份校验", coordinator.contains("updateCheckJob !== currentTask"))
        assertTrue("清除任务引用前按任务身份校验", coordinator.contains("if (updateCheckJob === currentTask)"))
        assertTrue(coordinator.contains("is UpdateCheckResult.NoUpdate ->"))
        assertTrue(coordinator.contains("showMessage(\"已是最新版本"))
        assertTrue(coordinator.contains("showError(result.message)"))
        assertTrue(coordinator.contains("UpdateDialog.show(this@MainActivity, result.release, uiContext)"))
    }

    @Test fun restoringCompanionDoesNotSilentlyReconnect() {
        val source = File("src/main/java/dev/deepal/toolbox/companion/CompanionViewModel.kt").readText()
        assertFalse(source.contains("autoReconnectIfEligible("))
        assertTrue(blockAfter(source, "init {").contains("refreshRecent()"))
    }

    @Test fun localAppsSortByNameThenPackageAndRemoveDuplicates() {
        val apps = listOf(app("Zebra", "org.z"), app("Alpha", "org.b"), app("alpha", "org.a"), app("Alpha", "org.b"))
        assertEquals(listOf("org.a", "org.b", "org.z"), CompanionUiPolicy.localApps(apps, "", false).map { it.packageName })
    }

    @Test fun localSearchMatchesNameOrPackageIgnoringCaseAndWhitespace() {
        val apps = listOf(app("音乐", "org.music"), app("地图", "org.map"))
        assertEquals(listOf("org.music"), CompanionUiPolicy.localApps(apps, " MUSIC ", false).map { it.packageName })
        assertEquals("地图", CompanionUiPolicy.localApps(apps, "地", false).single().name)
        assertTrue(CompanionUiPolicy.localApps(apps, "missing", false).isEmpty())
    }

    @Test fun systemAppsAreOptIn() {
        val apps = listOf(app("用户", "org.user"), app("系统", "org.system", true))
        assertEquals(1, CompanionUiPolicy.localApps(apps, "", false).size)
        assertEquals(2, CompanionUiPolicy.localApps(apps, "", true).size)
    }

    @Test fun carAppsSortFilterAndDeduplicate() {
        val apps = listOf(CarInstalledApp("org.z", "音乐"), CarInstalledApp("org.a", "地图"), CarInstalledApp("org.z"))
        assertEquals(listOf("org.a", "org.z"), CompanionUiPolicy.carApps(apps, "").map { it.packageName })
        assertEquals("org.z", CompanionUiPolicy.carApps(apps, "音乐").single().packageName)
        assertEquals("org.a", CompanionUiPolicy.carApps(apps, " ORG.A ").single().packageName)
    }

    @Test fun recentDevicesPreferLatestAndKeepDifferentModes() {
        val apps = listOf(recent("10.0.0.1", 1), recent("10.0.0.2", 4), recent("10.0.0.1", 3),
            RecentAdbDevice("10.0.0.1", 5555, AdbMode.STANDARD, lastConnectedAt = 2))
        val actual = CompanionUiPolicy.recentDevices(apps)
        assertEquals(listOf(4L, 3L, 2L), actual.map { it.lastConnectedAt })
    }

    @Test fun recentDevicesLimitSix() {
        assertEquals(listOf(8L, 7L, 6L, 5L, 4L, 3L), CompanionUiPolicy.recentDevices(
            (1L..8L).map { recent("10.0.0.$it", it) }).map { it.lastConnectedAt })
    }

    @Test fun scanProgressShowsScannedHostsWhenTotalIsKnown() {
        assertEquals("正在搜索… 已扫描 128/254", CompanionUiPolicy.scanProgressMessage(128, 254, 0))
        assertEquals("正在搜索… 已扫描 0/254", CompanionUiPolicy.scanProgressMessage(-1, 254, 0))
        assertEquals("正在搜索… 已扫描 254/254", CompanionUiPolicy.scanProgressMessage(255, 254, 0))
    }

    @Test fun scanProgressPrioritizesDiscoveredDevices() {
        assertEquals("正在搜索… 已发现 1 台", CompanionUiPolicy.scanProgressMessage(128, 254, 1))
        assertEquals("正在搜索… 已发现 2 台", CompanionUiPolicy.scanProgressMessage(0, 0, 2))
    }

    @Test fun scanProgressWithoutHostsKeepsStartingMessage() {
        assertEquals(CompanionUiPolicy.SCAN_PENDING, CompanionUiPolicy.scanProgressMessage(0, 0, 0))
    }

    @Test fun unknownTotalShowsIndeterminateProgress() {
        assertNull(CompanionUiPolicy.progress(100, null))
        assertNull(CompanionUiPolicy.progress(100, 0))
    }

    @Test fun progressHandlesLargeFilesAndBounds() {
        assertEquals(50, CompanionUiPolicy.progress(4_000_000_000, 8_000_000_000))
        assertEquals(100, CompanionUiPolicy.progress(Long.MAX_VALUE, 1))
        assertEquals(0, CompanionUiPolicy.progress(-1, 100))
    }

    @Test fun mdProgressLabelFormatsAndBoundsPercent() {
        assertEquals("", CompanionUiPolicy.progressLabel(null))
        assertEquals("0%", CompanionUiPolicy.progressLabel(-5))
        assertEquals("42%", CompanionUiPolicy.progressLabel(42))
        assertEquals("100%", CompanionUiPolicy.progressLabel(120))
    }

    @Test fun statusDetailShowsInstallPercentageOnlyWhenProgressIsKnown() {
        assertEquals(
            "正在安装到车机… 42%",
            CompanionUiPolicy.statusDetail(CompanionAction.INSTALL, "正在读取安装包…", 42)
        )
        assertEquals(
            "正在安装到车机… 0%",
            CompanionUiPolicy.statusDetail(CompanionAction.INSTALL, "正在安装到车机…", 0)
        )
        assertEquals(
            "正在传送文件… 67%",
            CompanionUiPolicy.statusDetail(CompanionAction.PUSH_FILE, "正在传送文件…", 67)
        )
        assertEquals(
            "正在安装到车机…",
            CompanionUiPolicy.statusDetail(CompanionAction.INSTALL, "正在安装到车机…", null)
        )
        assertEquals(
            "正在安装到车机… 42%",
            CompanionUiPolicy.statusDetail(CompanionAction.INSTALL, "", 42)
        )
    }

    @Test fun companionUiShowsMaterialThreeProgressBarWithPercentage() {
        val companion = File("src/main/java/dev/deepal/toolbox/companion/CompanionScreen.kt").readText()
        listOf("mdProgressBar", "progressLabel", "progressPercent", "quickSheetPercent",
            "trackStopIndicatorSize", "indicatorTrackGapSize").forEach {
            assertTrue("缺少 M3 进度条实现：$it", companion.contains(it))
        }
        assertTrue(companion.contains("progressRow?.visibility = if (showProgress) View.VISIBLE else View.GONE"))
        assertTrue(companion.contains("percentView?.text = CompanionUiPolicy.progressLabel(uiState.percent)"))
    }

    @Test fun companionQuickInstallStateAndSheetDismissFollowBusyRules() {
        assertFalse(CompanionState().busy)
        assertTrue(CompanionUiPolicy.canStartQuickInstall(CompanionState()))

        val checking = CompanionQuickInstallState(visible = true, stage = QuickCarInstallStage.CheckingPrerequisites)
        assertTrue(checking.busy)
        assertFalse(CompanionUiPolicy.canDismissQuickInstallSheet(checking))
        assertFalse(CompanionUiPolicy.canStartQuickInstall(CompanionState(quickInstall = checking)))

        val cancelling = CompanionQuickInstallState(visible = true,
            stage = QuickCarInstallStage.Succeeded(endpoint, "comp"), cancelling = true)
        assertTrue(cancelling.busy)
        assertFalse(CompanionUiPolicy.canDismissQuickInstallSheet(cancelling))

        val pending = CompanionQuickInstallState(visible = true,
            stage = QuickCarInstallStage.MultipleCandidates(listOf(endpoint)), commandPending = true)
        assertTrue(pending.busy)
        assertFalse(CompanionUiPolicy.canDismissQuickInstallSheet(pending))

        val succeeded = CompanionQuickInstallState(visible = true,
            stage = QuickCarInstallStage.Succeeded(endpoint, "comp"), reusedConnection = true)
        assertFalse(succeeded.busy)
        assertTrue(CompanionUiPolicy.canDismissQuickInstallSheet(succeeded))
        assertTrue(CompanionUiPolicy.canStartQuickInstall(CompanionState(quickInstall = succeeded)))
        assertEquals("完成并保持连接", CompanionUiPolicy.quickInstallSheetCloseLabel(true, true))
        assertEquals("完成", CompanionUiPolicy.quickInstallSheetCloseLabel(true, false))
        assertEquals("关闭", CompanionUiPolicy.quickInstallSheetCloseLabel(false, true))
    }

    @Test fun reusePolicyOnlyReusesIdleConnectedSessionWithEndpoint() {
        assertTrue(CompanionUiPolicy.shouldReuseConnectedSessionForQuickInstall(
            RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, endpoint = endpoint, operationBusy = false)))
        assertFalse(CompanionUiPolicy.shouldReuseConnectedSessionForQuickInstall(
            RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, endpoint = endpoint, operationBusy = true)))
        assertFalse(CompanionUiPolicy.shouldReuseConnectedSessionForQuickInstall(
            RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, endpoint = null, operationBusy = false)))
        listOf(RemoteSessionPhase.DISCONNECTED, RemoteSessionPhase.CONNECTING,
            RemoteSessionPhase.RECONNECTING, RemoteSessionPhase.ERROR).forEach { phase ->
            assertFalse(CompanionUiPolicy.shouldReuseConnectedSessionForQuickInstall(
                RemoteAdbSessionSnapshot(phase, endpoint = endpoint, operationBusy = false)))
        }
        assertTrue(CompanionUiPolicy.quickInstallConnectionSummary(false, "2.1.0").contains("前往安装页"))
        assertTrue(CompanionUiPolicy.quickInstallConnectionSummary(true, "2.1.0").contains("复用当前连接"))
        assertEquals("直推当前版本到车机", CompanionUiPolicy.quickInstallCardActionLabel(true))
        assertEquals("一键安装工具箱到车机", CompanionUiPolicy.quickInstallCardActionLabel(false))
        assertTrue(CompanionUiPolicy.quickInstallCardDescription(true, "2.1.0").contains("保持连接"))
    }

    @Test fun companionQuickInstallUiContractsArePreserved() {
        val companion = File("src/main/java/dev/deepal/toolbox/companion/CompanionScreen.kt").readText()
        val brand = File("src/main/java/dev/deepal/toolbox/companion/CompanionMoreSection.kt").readText()
        assertTrue(brand.contains("R.drawable.ic_toolbox"))
        assertTrue(companion.contains("toolButton(\"安装到车机\", Glyph.INSTALL"))
        val connection = blockAfter(companion, "private fun connectionPage(): ScrollView =")
        assertTrue(connection.contains("shortcut = true, iconRes = R.drawable.ic_toolbox"))
        val shortcut = blockAfter(companion, "private fun openInstallFromQuickShortcut() {")
        assertTrue(shortcut.contains("select(CompanionDestination.INSTALL)"))
        assertFalse(shortcut.contains("startQuickCarInstall"))
        assertTrue(companion.contains("BottomSheetDialog"))
        assertTrue(companion.contains("quick_install_shortcut"))
        assertTrue(companion.contains("IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS"))
        assertTrue(companion.contains("password.fill('\\u0000')"))
        assertTrue(companion.contains("setQuickProgressIndeterminate("))
        assertTrue(companion.contains("renderedQuickActionKey"))
        assertTrue(blockAfter(companion, "fun createView(uiContext: Context): CoordinatorLayout {").contains("if (mounted) detach()"))
        assertTrue(companion.contains("navigationBarColor = context.colorOf(R.color.tool_panel)"))
        assertFalse(companion.contains("sheet.background = GradientDrawable"))
        assertFalse(companion.contains("displayMetrics.widthPixels"))
        val vm = File("src/main/java/dev/deepal/toolbox/companion/CompanionViewModel.kt").readText()
        assertFalse(vm.contains("getCompleted()"))
    }

    @Test fun installRejectionSurfacesStandardReasonAndKeepsUnknownCodesGeneric() {
        assertEquals(
            "安装失败：安装包签名或共享权限与已安装版本冲突（INSTALL_FAILED_UPDATE_INCOMPATIBLE）",
            CompanionUiPolicy.installFailureMessage(
                LocalAdbPackageRejectedException("rejected", "INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        )
        assertEquals(
            "安装失败：设备存储空间不足，无法完成安装（INSTALL_FAILED_INSUFFICIENT_STORAGE）",
            CompanionUiPolicy.installFailureMessage(
                RuntimeException("wrap", LocalAdbPackageRejectedException("rejected", "INSTALL_FAILED_INSUFFICIENT_STORAGE")))
        )
        assertNull(CompanionUiPolicy.installFailureMessage(
            LocalAdbPackageRejectedException("rejected", "Failure [CUSTOM_OEM_BLOCK]")))
        assertNull(CompanionUiPolicy.installFailureMessage(IllegalStateException("未返回 Success 安装标记。")))
    }

    @Test fun installTimeoutAndDisconnectSurfaceActionableMessages() {
        assertEquals(
            "安装超时：车机长时间没有响应，请确认手机与车机仍在同一网络后重试。",
            CompanionUiPolicy.installFailureMessage(java.net.SocketTimeoutException("等待车机确认写入超时。"))
        )
        assertEquals(
            "安装超时：车机长时间没有响应，请确认手机与车机仍在同一网络后重试。",
            CompanionUiPolicy.installFailureMessage(
                RuntimeException("wrap", java.util.concurrent.TimeoutException("timeout")))
        )
        assertEquals(
            "安装中断：与车机的连接已断开，请检查网络后重新连接再试。",
            CompanionUiPolicy.installFailureMessage(java.net.SocketException("closed"))
        )
        assertNull(CompanionUiPolicy.installFailureMessage(IllegalStateException("设备返回了无效的通道帧。")))
    }

    @Test fun installDiagnosticsRecordFailureCodeAndInstallTargetWithoutLeakingPrivateValues() {
        record.record(AdbDiagnosticRecord("install", "failure", "l06_compatible", 0, 13929,
            "LocalAdbPackageRejectedException", "failure_code=INSTALL_FAILED_INVALID_APK"))
        record(CompanionAction.INSTALL, DiagnosticResult.FAILURE,
            error = LocalAdbPackageRejectedException("rejected", "INSTALL_FAILED_INVALID_APK"))
        val local = CompanionDiagnostics.formatInstallTarget(
            "dev.deepal.toolbox", pickedFiles = false, pieces = 1, totalBytes = 2048L)
        assertTrue(local.contains("source=local_app"))
        assertTrue(local.contains("pieces=1 size_bytes=2048"))
        assertFalse(local.contains("dev.deepal.toolbox"))
        val picked = CompanionDiagnostics.formatInstallTarget(
            "/data/private/x.apk", pickedFiles = true, pieces = 2, totalBytes = 10L)
        assertTrue(picked.contains("source=picked_files"))
        assertFalse(picked.contains("/data/"))
        assertFalse(picked.contains("private"))
        val report = ToolboxDiagnostics.readReportContent(temporary.root, "header\n")
        val details = report.trim().lines().drop(1).map { org.json.JSONObject(it).getString("detail") }
        assertTrue(details.contains(
            "action=TRANSPORT count=0 mode=l06_compatible elapsed_ms=13929 error=LocalAdbPackageRejectedException failure_code=INSTALL_FAILED_INVALID_APK"))
        assertTrue(details.contains("action=INSTALL failure_code=INSTALL_FAILED_INVALID_APK"))
        assertFalse(report.contains("dev.deepal.toolbox"))
    }

    @Test fun primaryTracksRealDiscoveryAndNeverSelectsTheFirstOfSeveralCars() {
        val start = CompanionState()
        assertEquals(Primary.SEARCH, CompanionUiPolicy.primary(start))
        assertTrue(start.recent.isEmpty())
        assertEquals(Primary.RESCAN, CompanionUiPolicy.primary(CompanionViewModel.completeScan(start, emptyList())))
        assertEquals(Primary.CONNECT, CompanionUiPolicy.primary(CompanionViewModel.completeScan(start, listOf(endpoint))))
        val many = CompanionViewModel.completeScan(start, listOf(endpoint, endpoint.copy(port = 5556)))
        assertEquals(Primary.CHOOSE, CompanionUiPolicy.primary(many))
        assertEquals(Primary.CANCEL_SCAN, CompanionUiPolicy.primary(many.begin(CompanionAction.SCAN, "正在搜索")))
        assertEquals(Primary.LEAVING, CompanionUiPolicy.primary(many.begin(CompanionAction.DISCONNECT, "正在断开")))
    }

    @Test fun retainedConnectionReportsItsRealStatusAndBusyActionsNeverDispatchTwice() {
        val live = CompanionState(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, endpoint))
        assertEquals(Primary.INSTALL, CompanionUiPolicy.primary(CompanionViewModel.completeScan(live, emptyList())))
        assertEquals(Primary.CANCEL, CompanionUiPolicy.primary(live.begin(CompanionAction.SCAN, "正在搜索")))
        assertEquals(Entry.OPERATE, CompanionUiPolicy.entry(live))
        for (action in CompanionAction.entries) {
            assertEquals(Entry.WAIT, CompanionUiPolicy.entry(live.copy(action = action)))
            assertEquals(Entry.WAIT, CompanionUiPolicy.entry(CompanionState(action = action)))
        }
        assertEquals(Entry.WAIT, CompanionUiPolicy.entry(live.copy(quickInstall = CompanionQuickInstallState(visible = true))))
        assertEquals(Entry.GUIDE, CompanionUiPolicy.entry(CompanionState()))
        assertEquals(Entry.WAIT, CompanionUiPolicy.entry(CompanionState(RemoteAdbSessionSnapshot(RemoteSessionPhase.RECONNECTING))))
    }

    @Test fun retryWithoutAnEndpointSearchesAgainAndDoesNotInventAnAuthorizationResult() {
        val failure = RemoteAdbSessionSnapshot(RemoteSessionPhase.ERROR, message = "失败")
        assertEquals(Primary.RESCAN, CompanionUiPolicy.primary(CompanionState(failure)))
        val state = CompanionState(failure.copy(endpoint = endpoint))
        assertEquals(Primary.RETRY, CompanionUiPolicy.primary(state))
        assertEquals(LinkStage.ERROR, state.linkStage())
        assertEquals(Entry.GUIDE, CompanionUiPolicy.entry(state))
    }

    @Test fun manualDialogRejectsInvalidAddressesBeforeOpeningTheSession() {
        listOf("", "abc", "0.0.0.0", "::", "ff02::1", "192.0.2.8:5555", "fe80::8%", "192.0.2.1%3").forEach {
            assertFalse(it, CompanionUiPolicy.validHost(CompanionUiPolicy.manualTarget(it, "5555")))
        }
        listOf("192.0.2.8", "[2001:db8:4::8]", "fe80::8%wlan0").forEach {
            assertTrue(it, CompanionUiPolicy.validHost(CompanionUiPolicy.manualTarget(it, "5555")))
        }
    }

    @Test fun fileSelectionOrConfirmationCannotCarryOverToAnotherSessionTarget() {
        val live = CompanionState(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, endpoint))
        assertTrue(CompanionUiPolicy.sameTarget(live, endpoint))
        assertFalse(CompanionUiPolicy.sameTarget(live, null))
        assertFalse(CompanionUiPolicy.sameTarget(live, endpoint.copy(networkId = 42)))
        assertFalse(CompanionUiPolicy.sameTarget(live.copy(action = CompanionAction.INSTALL), endpoint))
        assertFalse(CompanionUiPolicy.sameTarget(CompanionState(), endpoint))
    }

    @Test fun duplicatedCarLabelsKeepTheirIdentityEvenAfterFiltering() {
        val apps = listOf(CarInstalledApp("org.a", "地图"), CarInstalledApp("org.b", "地图"), CarInstalledApp("org.c"))
        val names = apps.groupingBy { it.label.trim().ifBlank { it.packageName } }.eachCount()
        val b = CompanionUiPolicy.carApps(apps, "org.b").single()
        val (label, detail) = CompanionUiPolicy.carAppRow(b, names)
        assertEquals("地图", label)
        assertTrue(detail.contains("org.b"))
        assertTrue(detail.contains("长按"))
        assertFalse(detail.contains("org.a"))
        assertEquals("org.c", CompanionUiPolicy.carAppRow(apps.last(), names).first)
        assertTrue(CompanionUiPolicy.carApps(apps, "无匹配").isEmpty())
    }

    @Test fun toolActionsUseTheGateAndLongPressRequiresASecondConfirmation() {
        val screen = File("src/main/java/dev/deepal/toolbox/companion/CompanionScreen.kt").readText()
        val tools = screen.substringAfter("private fun toolsPage()").substringBefore("private fun carAppsPage()")
        assertTrue(tools.contains("if (requireCarOperation()) invoke()"))
        assertTrue(tools.contains("confirm(\"激活车机 Shizuku\""))
        assertTrue(tools.contains("it.screenshot != null"))
        assertTrue("手机工具页须采用 2x2 大触控磁贴排布", tools.contains("tiles.chunked(2)"))
        assertTrue("截屏磁贴须使用丁香紫 tertiaryContainer 强调", tools.contains("tertiaryCard = true"))
        val header = File("src/main/java/dev/deepal/toolbox/companion/ConnectionHeader.kt").readText()
        assertTrue("手机连接页头图必须原样保留原版配色与非对称圆角",
            header.contains("R.color.companion_hero_surface") && header.contains("R.color.companion_hero_accent") &&
                header.contains("30f") && header.contains("42f"))
        val longPress = screen.substringAfter("private fun showCarAppActions").substringBefore("private fun confirm(")
        assertTrue(longPress.contains("confirm(\"卸载车机应用\""))
        assertTrue(longPress.contains("该应用的数据也会删除"))
        assertTrue(longPress.contains("confirm(\"强行停止车机应用\""))
        assertTrue(screen.contains("app.packageName == view.tag"))
        assertTrue(screen.contains("if (stillConnected(target)) action()"))
    }

    private fun blockAfter(source: String, marker: String): String {
        val start = source.indexOf(marker).also { assertTrue("未找到 $marker", it >= 0) } + marker.length
        var depth = 1
        for (index in start until source.length) {
            if (source[index] == '{') depth++
            if (source[index] == '}' && --depth == 0) return source.substring(start, index)
        }
        error("代码块未闭合：$marker")
    }

    private fun app(name: String, pkg: String, system: Boolean = false) =
        LocalInstalledApp(name, pkg, "/private/base.apk", emptyList(), 100, false, system)

    private fun recent(host: String, time: Long) = RecentAdbDevice(host, 5555, AdbMode.L06_COMPATIBLE, lastConnectedAt = time)

    private fun await(latch: CountDownLatch) { check(latch.await(5, TimeUnit.SECONDS)) { "受控任务未在 5 秒内到达检查点" } }
}
