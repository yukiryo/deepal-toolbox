package dev.deepal.toolbox.companion

import dev.deepal.toolbox.adb.AdbDiagnosticSink
import dev.deepal.toolbox.adb.AdbDiscoveryPort
import dev.deepal.toolbox.adb.AdbEndpoint
import dev.deepal.toolbox.adb.AdbInstaller
import dev.deepal.toolbox.adb.AdbLanNetwork
import dev.deepal.toolbox.adb.AdbLocalAddress
import dev.deepal.toolbox.adb.AdbMode
import dev.deepal.toolbox.adb.AdbNetworkPolicy
import dev.deepal.toolbox.adb.AdbServiceKind
import dev.deepal.toolbox.adb.AdbSubnetSource
import dev.deepal.toolbox.adb.CarInstalledApp
import dev.deepal.toolbox.adb.LocalInstalledApp
import dev.deepal.toolbox.adb.RecentAdbDevice
import dev.deepal.toolbox.adb.RemoteAdbSessionSnapshot
import dev.deepal.toolbox.adb.RemoteSessionPhase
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
            val ui = CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(
                phase, message = if (phase == RemoteSessionPhase.ERROR) "本次连接失败。" else ""
            ))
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

    @Test fun failedConnectionRescanAndRetryClearOnlyTheOldDisplayMessage() {
        val previousEndpoint = AdbEndpoint("192.0.2.8", 5555, AdbServiceKind.LEGACY, networkId = 1)
        val previousSession = RemoteAdbSessionSnapshot(
            RemoteSessionPhase.ERROR, previousEndpoint, AdbMode.L06_COMPATIBLE, "上轮连接失败。"
        )
        val previous = CompanionState(
            session = previousSession,
            candidates = listOf(previousEndpoint),
            message = "上轮连接失败。",
            connectionHint = "上轮连接建议"
        )

        val scanning = CompanionUiPolicy.beginScan(previous)
        assertEquals(RemoteSessionPhase.ERROR, scanning.session.phase)
        assertEquals(previousEndpoint, scanning.session.endpoint)
        assertEquals("", scanning.session.message)
        assertEquals("正在搜索当前网络…", scanning.message)
        assertTrue(scanning.candidates.isEmpty())
        assertEquals("", scanning.connectionHint)
        val scanningConnection = CompanionUiPolicy.connection(scanning.session)
        assertEquals("未连接", scanningConnection.title)
        assertTrue(scanningConnection.message.contains("重新搜索"))
        assertFalse(scanningConnection.message.contains("上轮"))
        assertSame(scanning.session, CompanionUiPolicy.sessionAfterUpdate(scanning.session, previousSession))

        val retryConnecting = RemoteAdbSessionSnapshot(
            RemoteSessionPhase.CONNECTING, previousEndpoint, AdbMode.L06_COMPATIBLE, "正在连接本次目标。", true
        )
        assertSame(retryConnecting, CompanionUiPolicy.sessionAfterUpdate(scanning.session, retryConnecting))
        val retrySessionFailure = RemoteAdbSessionSnapshot(
            RemoteSessionPhase.ERROR, previousEndpoint, AdbMode.L06_COMPATIBLE, "本次连接中断。"
        )
        assertSame(retrySessionFailure, CompanionUiPolicy.sessionAfterUpdate(retryConnecting, retrySessionFailure))
        assertEquals("本次连接中断。", CompanionUiPolicy.connection(retrySessionFailure).message)

        val result = CompanionUiPolicy.completeScan(scanning, listOf(previousEndpoint))
        assertSame(previousEndpoint, result.candidates.single())
        assertEquals(1L, result.candidates.single().networkId)
        assertEquals(CompanionUiPolicy.SCAN_SUCCESS, result.message)
        assertEquals("", result.connectionHint)
        assertEquals(RemoteSessionPhase.ERROR, result.session.phase)

        val retryFailure = CompanionUiPolicy.connectionFailed(
            result, CompanionUiPolicy.ConnectionFailure.INTERRUPTED, ""
        )
        assertEquals(CompanionUiPolicy.ConnectionFailure.INTERRUPTED.message, retryFailure.message)
        assertEquals(RemoteSessionPhase.ERROR, retryFailure.session.phase)
        assertEquals("上轮连接失败。", previous.session.message)

        val connectedSession = RemoteAdbSessionSnapshot(
            RemoteSessionPhase.CONNECTED, previousEndpoint, AdbMode.L06_COMPATIBLE, "车机已连接", true
        )
        val connectedScan = CompanionUiPolicy.beginScan(CompanionState(session = connectedSession))
        assertSame(connectedSession, connectedScan.session)
        assertEquals("已连接", CompanionUiPolicy.connection(connectedScan.session).title)
        assertSame(connectedSession, CompanionUiPolicy.sessionAfterUpdate(connectedSession, connectedSession))
    }

    @Test fun connectionFailureClassificationUsesTypesAndFixedReasons() {
        assertEquals(CompanionUiPolicy.ConnectionFailure.INVALID_PORT,
            CompanionUiPolicy.connectionFailure(CompanionUiPolicy.ConnectionFailureException(
                CompanionUiPolicy.ConnectionFailure.INVALID_PORT
            )))
        assertEquals(CompanionUiPolicy.ConnectionFailure.NETWORK_MISMATCH,
            CompanionUiPolicy.connectionFailure(CompanionUiPolicy.ConnectionFailureException(
                CompanionUiPolicy.ConnectionFailure.NETWORK_MISMATCH, IllegalArgumentException("arbitrary detail")
            )))
        assertEquals(CompanionUiPolicy.ConnectionFailure.INTERRUPTED,
            CompanionUiPolicy.connectionFailure(EOFException("arbitrary detail")))
        assertEquals(CompanionUiPolicy.ConnectionFailure.INTERRUPTED,
            CompanionUiPolicy.connectionFailure(IOException("arbitrary detail")))
        assertEquals(CompanionUiPolicy.ConnectionFailure.UNKNOWN,
            CompanionUiPolicy.connectionFailure(IllegalArgumentException("network mismatch")))
    }

    @Test fun scannedEndpointSelectionPreservesNetworkAndRejectsNetworkChanges() {
        val originalNetwork = network(1, 12, "wlan0", "192.0.2.4", 24)
        val currentNetworks = AtomicReference(listOf(originalNetwork))
        val endpoint = AdbEndpoint("192.0.2.8", 5555, AdbServiceKind.LEGACY, interfaceIndex = 12, networkId = 1)
        val installer = installer { currentNetworks.get() }
        try {
            installer.selectManualCandidate(endpoint, allConnectedNetworks = false)
            assertSame(endpoint, installer.selectedEndpoint())
            assertTrue(installer.endpointBelongsToSelectedNetwork(endpoint, allConnectedNetworks = false))

            currentNetworks.set(listOf(network(2, 13, "wlan1", "198.51.100.4", 24)))
            assertFalse(installer.endpointBelongsToSelectedNetwork(endpoint, allConnectedNetworks = false))
            try {
                installer.selectManualCandidate(endpoint, allConnectedNetworks = false)
                fail("切网后必须拒绝旧搜索候选")
            } catch (_: IllegalArgumentException) { }

            val overlappingNetworks = listOf(
                originalNetwork,
                network(2, 13, "wlan1", "192.0.2.5", 24)
            )
            currentNetworks.set(overlappingNetworks)
            val ambiguous = endpoint.copy(networkId = 0, interfaceIndex = 0)
            assertFalse(installer.endpointBelongsToSelectedNetwork(ambiguous, allConnectedNetworks = true))
            try {
                installer.selectManualCandidate(ambiguous, allConnectedNetworks = true)
                fail("网络归属不唯一时必须要求重新搜索")
            } catch (_: IllegalArgumentException) { }
        } finally {
            installer.close()
        }
    }

    @Test fun manualIpv6SelectionStillRequiresExistingNetworkAndScopeValidation() {
        val globalNetwork = network(4, 14, "wlan4", "2001:db8:4::2", 64)
        val installer = installer { listOf(globalNetwork) }
        try {
            val endpoint = installer.selectManual("2001:db8:4::8", 5555, AdbServiceKind.LEGACY, false)
            assertEquals(4L, endpoint.networkId)
            assertEquals(14, endpoint.interfaceIndex)
            try {
                installer.selectManual("2001:db8:5::8", 5555, AdbServiceKind.LEGACY, false)
                fail("不属于当前网络的手输 IPv6 应继续拒绝")
            } catch (_: IllegalArgumentException) { }
        } finally {
            installer.close()
        }

        val linkLocalInstaller = installer {
            listOf(network(5, 15, "wlan5", "fe80::2%15", 64))
        }
        try {
            val endpoint = linkLocalInstaller.selectManual("fe80::8%15", 5555, AdbServiceKind.LEGACY, false)
            assertEquals(15, endpoint.interfaceIndex)
            try {
                AdbNetworkPolicy.numericAddress("fe80::8")
                fail("无 scope 的 link-local IPv6 应继续拒绝")
            } catch (_: IllegalArgumentException) { }
        } finally {
            linkLocalInstaller.close()
        }

        val source = File("src/main/java/dev/deepal/toolbox/companion/CompanionViewModel.kt").readText()
        val manualConnect = blockAfter(source, "fun connect(host: String, port: String)")
        assertTrue(manualConnect.indexOf("AdbNetworkPolicy.numericAddress(address)") <
            manualConnect.indexOf("installer.selectManual(address"))
    }

    @Test fun companionExportContainsFixedReasonsAndFoundCountWithoutInputDetails() {
        val directory = Files.createTempDirectory("companion-diagnostic-export").toFile()
        try {
            val privateValues = "192.0.2.88 fe80::8%17 password=do-not-log D:\\private\\car.apk com.private.car"
            val connectionEvent = ToolboxDiagnostics.formatEventLine(
                "companion_ui", "connect", DiagnosticResult.FAILURE,
                CompanionUiPolicy.diagnosticDetail(
                    CompanionAction.CONNECT, CompanionUiPolicy.ConnectionFailure.NETWORK_MISMATCH
                ),
                IllegalArgumentException(privateValues)
            )!!
            val scanEvent = ToolboxDiagnostics.formatEventLine(
                "companion_ui", "scan", DiagnosticResult.SUCCESS,
                CompanionUiPolicy.diagnosticDetail(CompanionAction.SCAN, count = 1), null
            )!!
            File(directory, "events.current.txt").writeText(connectionEvent + scanEvent)

            val report = ToolboxDiagnostics.readReportContent(directory, "header\n")
            assertTrue(report.contains("reason=network_mismatch"))
            assertTrue(report.contains("count=1"))
            assertFalse(report.contains("count=0"))
            listOf("192.0.2.88", "fe80::8%17", "do-not-log", "D:\\private", "com.private.car").forEach {
                assertFalse("診斷導出不得包含 $it", report.contains(it))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun completedSearchLogsOnlyOneSuccessWithItsRealCandidateCount() {
        val source = File("src/main/java/dev/deepal/toolbox/companion/CompanionViewModel.kt").readText()
        val scan = source.substringAfter("fun scan() {").substringBefore("\n    fun loadLocalApps()")
        val runAction = source.substringAfter("private fun runAction(")
            .substringBefore("\n    private fun CompanionOperations.Operation.updateProgress")
        assertTrue(scan.contains("successCount = { foundCount }"))
        assertTrue(scan.contains("CompanionUiPolicy.completeScan"))
        assertFalse(scan.contains("ToolboxDiagnostics.event"))
        assertTrue(runAction.contains("record(action, DiagnosticResult.SUCCESS, count = successCount())"))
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

    @Test fun companionManualUpdateUsesSharedDialogAndVisibleResults() {
        val companion = File("src/main/java/dev/deepal/toolbox/companion/CompanionScreen.kt").readText()
        val activity = File("src/main/java/dev/deepal/toolbox/MainActivity.kt").readText()
        assertTrue(companion.contains(".setNegativeButton(\"检查更新\")"))
        assertTrue(companion.contains("activity.checkManualUpdate()"))
        assertFalse("伴侣页不得保留独立更新检查任务", companion.contains("UpdateManager.checkUpdate"))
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

    private fun network(id: Long, interfaceIndex: Int, name: String, host: String, prefixLength: Int) =
        AdbLanNetwork(id, interfaceIndex, name, listOf(AdbLocalAddress(host, prefixLength)), true, isSystemNetwork = false)

    private fun installer(networks: () -> List<AdbLanNetwork>) = AdbInstaller(
        keyDirectory = File(System.getProperty("java.io.tmpdir") ?: "."),
        discovery = AdbDiscoveryPort { _, _ -> emptyList() },
        subnetSource = object : AdbSubnetSource {
            override fun connectedNetworks() = networks()
        },
        initialMode = AdbMode.L06_COMPATIBLE,
        diagnostic = AdbDiagnosticSink { },
        l06ClientFactory = { _, _, _, _ -> error("宿主策略测试不得创建 ADB 会话") }
    )

    private fun await(latch: CountDownLatch) { check(latch.await(5, TimeUnit.SECONDS)) { "受控任务未在 5 秒内到达检查点" } }
}
