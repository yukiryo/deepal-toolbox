package dev.deepal.toolbox.adb

import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.File
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class RemoteAdbSessionManagerTest {
    @get:Rule val temporary = TemporaryFolder()
    private val car = AdbEndpoint("192.0.2.20", 5555, networkId = 1)

    @Test fun anotherThreadOfTheSameSessionCannotEnterDuringConnection() {
        L06AdbClientProtocolTest.FakeDevice(holdAuthorization = true).use { device ->
            fixture(device).use { fixture ->
                val error = AtomicReference<Throwable?>()
                val done = CountDownLatch(1)
                val worker = Thread {
                    try { fixture.manager.connect(car) } catch (failure: Throwable) { error.set(failure) }
                    finally { done.countDown() }
                }.apply { isDaemon = true; start() }
                try {
                    assertTrue(device.publicKeyReceived.await(3, TimeUnit.SECONDS))
                    assertTrue(fixture.manager.snapshot.operationBusy)
                    assertRejectedPromptly { fixture.manager.executeShell("echo ok") }
                    assertRejectedPromptly { fixture.manager.connect(car) }
                } finally { device.confirmAuthorization.countDown() }
                assertTrue(done.await(5, TimeUnit.SECONDS))
                assertNull(error.get())
                assertTrue(fixture.manager.snapshot.connected)
                assertFalse(fixture.manager.snapshot.operationBusy)
                assertEquals("ok", fixture.manager.executeShell("echo ok").stdout)
                assertFalse(device.protocolFailed.get())
            }
        }
    }

    @Test fun busyQuickInstallIsRejectedAndDoesNotKeepTheGateAfterCancellation() {
        val gateOwner = Any()
        assertTrue(AdbCompanionOperationGate.tryBegin(gateOwner))
        try {
            fixture(null).use { fixture ->
                assertRejectedPromptly { fixture.manager.connect(car) }
                assertEquals(RemoteSessionPhase.DISCONNECTED, fixture.manager.snapshot.phase)
            }
        } finally { AdbCompanionOperationGate.end(gateOwner) }
        fixture(null).use { fixture ->
            assertRejectedPromptly { fixture.manager.executeShell("echo ok") }
            assertFalse(fixture.manager.snapshot.operationBusy)
        }
    }

    @Test fun listenerFailureCannotBreakSessionStateOrRelease() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            fixture(device).use { fixture ->
                fixture.manager.addListener { error("listener failure") }.use {
                    fixture.manager.connect(car)
                    assertEquals("ok", fixture.manager.executeShell("echo ok").stdout)
                    fixture.manager.disconnect()
                    assertEquals(RemoteSessionPhase.DISCONNECTED, fixture.manager.snapshot.phase)
                }
            }
        }
    }

    @Test fun disconnectInterruptsPendingAuthorizationAndLeavesNoBusyOperation() {
        L06AdbClientProtocolTest.FakeDevice(holdAuthorization = true).use { device ->
            fixture(device).use { fixture ->
                val done = CountDownLatch(1)
                Thread {
                    try { fixture.manager.connect(car) } catch (_: Exception) { }
                    finally { done.countDown() }
                }.apply { isDaemon = true; start() }
                assertTrue(device.publicKeyReceived.await(3, TimeUnit.SECONDS))
                device.expectClientDisconnect()
                val started = System.nanoTime()
                fixture.manager.disconnect()
                assertTrue(done.await(1, TimeUnit.SECONDS))
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_000)
                assertEquals(RemoteSessionPhase.DISCONNECTED, fixture.manager.snapshot.phase)
                assertFalse(fixture.manager.snapshot.operationBusy)
            }
        }
    }

    @Test fun closedManagerRejectsNewConnections() {
        fixture(null).use { fixture ->
            fixture.manager.close()
            assertRejectedPromptly { fixture.manager.connect(car) }
            assertFalse(fixture.manager.autoReconnectIfEligible())
        }
    }

    @Test fun aFailedInstallClearsItsVerificationBeforeCheckingConnection() {
        fixture(null).use { fixture ->
            val verification = charArrayOf('s', 'a', 'm', 'p', 'l', 'e')
            try { fixture.manager.install(File("missing.apk"), verification); fail("未连接却执行安装") }
            catch (_: IllegalStateException) { }
            assertTrue(verification.all { it == '\u0000' })
        }
    }

    @Test fun recentDeviceReconnectsOnlyInsideTheWindowAndDoesNotReconnectAnActiveSession() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            fixture(device).use { fixture ->
                fixture.store.record(RecentAdbDevice(car.host, car.port, AdbMode.L06_COMPATIBLE, "车机", 1_000L))
                assertFalse(fixture.manager.autoReconnectIfEligible(1_001L + SessionReconnectPolicy.WINDOW_MS))
                assertTrue(fixture.manager.autoReconnectIfEligible(1_000L + SessionReconnectPolicy.WINDOW_MS))
                assertTrue(fixture.manager.snapshot.connected)
                assertFalse(fixture.manager.autoReconnectIfEligible())
                assertFalse(fixture.manager.snapshot.operationBusy)
            }
        }
    }

    @Test fun companionEventsUseTheExportableReportAndDoNotContainUserValues() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            fixture(device).use { fixture ->
                val states = CopyOnWriteArrayList<RemoteAdbSessionSnapshot>()
                fixture.manager.addListener { states += it }.use {
                    fixture.manager.connect(car, label = "private-device-label")
                    assertEquals("ok", fixture.manager.executeShell("echo ok").stdout)
                    fixture.manager.disconnect()
                    try { fixture.manager.executeShell("echo password=sample-private-value"); fail("未连接却执行命令") }
                    catch (_: IllegalStateException) { }
                }
                val report = ToolboxDiagnostics.readReportContent(fixture.diagnosticDirectory,
                    ToolboxDiagnostics.formatReportHeader("test", 1, "15", 35, "test", "test"))
                assertTrue(report.contains("版本：test (1)"))
                assertTrue(report.contains("\"module\":\"companion_adb\""))
                listOf("connect", "shell", "shell_result", "disconnect").forEach { stage ->
                    assertTrue(report.contains("\"stage\":\"$stage\""))
                }
                listOf("START", "SUCCESS", "FAILURE").forEach { assertTrue(report.contains(it)) }
                listOf(car.host, "private-device-label", "sample-private-value", "/data/", "echo ok").forEach {
                    assertFalse("日志泄露 $it", report.contains(it))
                }
                assertTrue(states.any { it.operationBusy })
                assertFalse(states.last().operationBusy)
            }
        }
    }

    @Test fun diagnosticWriterFailureDoesNotChangeBusinessResult() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            fixture(device, failDiagnostics = true).use { fixture ->
                fixture.manager.connect(car)
                assertEquals("ok", fixture.manager.executeShell("echo ok").stdout)
                fixture.manager.disconnect()
                assertEquals(RemoteSessionPhase.DISCONNECTED, fixture.manager.snapshot.phase)
            }
        }
    }

    @Test fun splitInstallUploadsEveryPieceAndOnlyCommitsWhenAllWritesSucceed() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            device.companionResponse = { command -> 0 to when {
                command.contains("pm install-create") -> "Success: created install session [42]\n"
                command.contains("pm install-") -> "Success\n"
                else -> ""
            } }
            fixture(device).use { fixture ->
                fixture.manager.connect(car)
                val pieces = listOf(temporary.newFile("base.apk"), temporary.newFile("split.apk"))
                    .onEach { it.writeBytes(byteArrayOf(1, 2, 3)) }
                assertEquals("Success", fixture.manager.installSplitApks(pieces))
                assertEquals(6, device.uploadedBytes)
                val commands = device.companionCommands.toList()
                assertEquals(2, commands.count { it.contains("pm install-write") })
                assertEquals(1, commands.count { it.contains("pm install-commit 42") })
                assertFalse(commands.any { it.contains("pm install-abandon") })
                assertTrue(commands.last().contains("rm -f --"))
                assertFalse(fixture.manager.snapshot.operationBusy)
            }
        }
    }

    @Test fun splitWriteFailureAbandonsSessionAndCleansTemporaryFiles() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            device.companionResponse = { command -> when {
                command.contains("pm install-create") -> 0 to "Success: created install session [42]\n"
                command.contains("pm install-write") -> 1 to "Failure [INSTALL_FAILED_INVALID_APK]\n"
                else -> 0 to ""
            } }
            fixture(device).use { fixture ->
                fixture.manager.connect(car)
                val apk = temporary.newFile("bad.apk").apply { writeBytes(byteArrayOf(1)) }
                try { fixture.manager.installSplitApks(listOf(apk)); fail("分片写入失败却成功") }
                catch (_: IllegalStateException) { }
                assertTrue(device.companionCommands.any { it.contains("pm install-abandon 42") })
                assertFalse(device.companionCommands.any { it.contains("pm install-commit") })
                assertTrue(device.companionCommands.last().contains("rm -f --"))
                assertFalse(fixture.manager.snapshot.operationBusy)
            }
        }
    }

    @Test fun cancellingInConnectingNotificationPreventsAClientFromBeingCreated() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fixture(null).use { fixture ->
            fixture.manager.addListener {
                if (it.phase == RemoteSessionPhase.CONNECTING) {
                    entered.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                }
            }.use {
                val connected = CountDownLatch(1)
                Thread {
                    try { fixture.manager.connect(car) } catch (_: IllegalStateException) { }
                    finally { connected.countDown() }
                }.apply { isDaemon = true; start() }
                assertTrue(entered.await(1, TimeUnit.SECONDS))
                val disconnected = CountDownLatch(1)
                Thread { fixture.manager.disconnect(); disconnected.countDown() }.apply { isDaemon = true; start() }
                assertTrue(fixture.cancelObserved.await(1, TimeUnit.SECONDS))
                release.countDown()
                assertTrue(connected.await(1, TimeUnit.SECONDS))
                assertTrue(disconnected.await(1, TimeUnit.SECONDS))
                assertEquals(0, fixture.clientCreations)
                assertEquals(RemoteSessionPhase.DISCONNECTED, fixture.manager.snapshot.phase)
            }
        }
    }

    @Test fun closeDuringClientCreationPreventsHandshakeAndCannotBeUndoneByConcurrentClose() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        L06AdbClientProtocolTest.FakeDevice().use { device ->
            fixture(device, beforeClientCreation = { entered.countDown(); check(release.await(3, TimeUnit.SECONDS)) }).use { fixture ->
                val connected = CountDownLatch(1)
                Thread {
                    try { fixture.manager.connect(car) } catch (_: IllegalStateException) { }
                    finally { connected.countDown() }
                }.apply { isDaemon = true; start() }
                assertTrue(entered.await(2, TimeUnit.SECONDS))
                val closed = CountDownLatch(2)
                repeat(2) { Thread { fixture.manager.close(); closed.countDown() }.apply { isDaemon = true; start() } }
                assertTrue(fixture.cancelObserved.await(1, TimeUnit.SECONDS))
                release.countDown()
                assertTrue(connected.await(2, TimeUnit.SECONDS))
                assertTrue(closed.await(2, TimeUnit.SECONDS))
                assertTrue(device.authEvents.isEmpty())
                assertRejectedPromptly { fixture.manager.connect(car) }
            }
        }
    }

    @Test fun anIdleNotificationCanImmediatelyStartTheNextOperation() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            fixture(device).use { fixture ->
                val entered = AtomicBoolean()
                val result = AtomicReference<String?>()
                fixture.manager.addListener { state ->
                    if (state.connected && !state.operationBusy && entered.compareAndSet(false, true)) {
                        result.set(fixture.manager.executeShell("echo ok").stdout)
                    }
                }.use { fixture.manager.connect(car) }
                assertEquals("ok", result.get())
                assertFalse(fixture.manager.snapshot.operationBusy)
            }
        }
    }

    @Test fun connectingTheSameEndpointReusesTheAuthenticatedSession() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            fixture(device).use { fixture ->
                fixture.manager.connect(car)
                fixture.manager.connect(car)
                assertEquals(1, fixture.clientCreations)
                assertEquals("ok", fixture.manager.executeShell("echo ok").stdout)
            }
        }
    }

    @Test fun cancellationDuringRecentDeviceCommitCannotPublishConnectedOrConnectedIdle() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val entries = object : ArrayList<RecentAdbDevice>() {
            override fun addAll(elements: Collection<RecentAdbDevice>): Boolean {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return super.addAll(elements)
            }
        }
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            fixture(device, recentStore = RecentAdbDeviceStore(entries)).use { fixture ->
                val cancelled = AtomicBoolean()
                val staleSuccess = AtomicBoolean()
                fixture.manager.addListener { if (cancelled.get() && it.connected) staleSuccess.set(true) }.use {
                    val connected = CountDownLatch(1)
                    val disconnected = CountDownLatch(1)
                    val failure = AtomicReference<Throwable?>()
                    Thread {
                        try { fixture.manager.connect(car) } catch (error: Throwable) { failure.set(error) }
                        finally { connected.countDown() }
                    }.apply { isDaemon = true; start() }
                    try {
                        assertTrue(entered.await(3, TimeUnit.SECONDS))
                        device.expectClientDisconnect()
                        Thread { fixture.manager.disconnect(); disconnected.countDown() }.apply { isDaemon = true; start() }
                        assertTrue(fixture.cancelObserved.await(1, TimeUnit.SECONDS))
                        cancelled.set(true)
                    } finally { release.countDown() }
                    assertTrue(connected.await(3, TimeUnit.SECONDS))
                    assertTrue(disconnected.await(3, TimeUnit.SECONDS))
                    assertTrue(failure.get() is IllegalStateException)
                    assertFalse("取消后仍发布 CONNECTED", staleSuccess.get())
                    assertEquals(RemoteSessionPhase.DISCONNECTED, fixture.manager.snapshot.phase)
                    assertFalse(fixture.manager.snapshot.operationBusy)
                }
            }
        }
    }

    @Test fun idleAndNextBusyCallbacksAreSerialAndCannotApplyAnOlderIdleLast() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            fixture(device).use { fixture ->
                fixture.manager.connect(car)
                val idleEntered = CountDownLatch(1)
                val idleRelease = CountDownLatch(1)
                val networkEntered = CountDownLatch(1)
                val networkRelease = CountDownLatch(1)
                val busyApplied = CountDownLatch(1)
                val armed = AtomicBoolean()
                val firstIdle = AtomicBoolean()
                val activeCallbacks = AtomicInteger()
                val overlap = AtomicBoolean()
                val lastBusy = AtomicBoolean()
                device.companionResponse = { command ->
                    if (command.contains("echo waiting")) { networkEntered.countDown(); check(networkRelease.await(5, TimeUnit.SECONDS)) }
                    0 to "ok"
                }
                val finished = CountDownLatch(2)
                fixture.manager.addListener { state ->
                    if (activeCallbacks.incrementAndGet() > 1) overlap.set(true)
                    try {
                        if (armed.get() && !state.operationBusy && firstIdle.compareAndSet(false, true)) {
                            idleEntered.countDown(); check(idleRelease.await(5, TimeUnit.SECONDS))
                        }
                        lastBusy.set(state.operationBusy)
                        if (firstIdle.get() && state.operationBusy) busyApplied.countDown()
                    } finally { activeCallbacks.decrementAndGet() }
                }.use {
                    armed.set(true)
                    Thread { try { fixture.manager.executeShell("echo ok") } finally { finished.countDown() } }
                        .apply { isDaemon = true; start() }
                    try {
                        assertTrue(idleEntered.await(3, TimeUnit.SECONDS))
                        Thread { try { fixture.manager.executeShell("echo waiting") } finally { finished.countDown() } }
                            .apply { isDaemon = true; start() }
                        assertTrue(networkEntered.await(3, TimeUnit.SECONDS))
                        idleRelease.countDown()
                        assertTrue(busyApplied.await(2, TimeUnit.SECONDS))
                        assertFalse("同一监听器被并发调用", overlap.get())
                        assertTrue("旧空闲状态覆盖了新忙碌状态", lastBusy.get())
                    } finally { idleRelease.countDown(); networkRelease.countDown() }
                    assertTrue(finished.await(3, TimeUnit.SECONDS))
                    assertFalse(fixture.manager.snapshot.operationBusy)
                }
            }
        }
    }

    @Test fun idleDisconnectedEndpointIsProbedAndReconnectedInsteadOfReused() {
        listOf(false, true).forEach { automatic ->
            L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { first ->
                fixture(first).use { fixture ->
                    fixture.manager.connect(car)
                    fixture.manager.executeShell("echo ok")
                    first.close()
                    L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { next ->
                        fixture.useDevice(next)
                        if (automatic) assertTrue(fixture.manager.autoReconnectIfEligible()) else fixture.manager.connect(car)
                        assertEquals(2, fixture.clientCreations)
                        assertEquals("ok", fixture.manager.executeShell("echo ok").stdout)
                    }
                }
            }
        }
    }

    @Test fun closedRemoteShellTurnsIntoErrorAndRecentDeviceCanReconnect() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { first ->
            fixture(first).use { fixture ->
                fixture.manager.connect(car)
                assertEquals("ok", fixture.manager.executeShell("echo ok").stdout)
                first.closeNextShellCommand = true
                try { fixture.manager.executeShell("echo ok"); fail("关闭通道却执行成功") }
                catch (_: IOException) { }
                assertEquals(RemoteSessionPhase.ERROR, fixture.manager.snapshot.phase)
                assertFalse(fixture.manager.snapshot.connected)
                L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { next ->
                    fixture.useDevice(next)
                    assertTrue(fixture.manager.autoReconnectIfEligible())
                    assertEquals("ok", fixture.manager.executeShell("echo ok").stdout)
                }
            }
        }
    }

    @Test fun installWithRelaunchKeepsConnectedSessionOpenForSubsequentCommands() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            fixture(device).use { fixture ->
                fixture.manager.connect(car)
                val apk = temporary.newFile("toolbox.apk").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
                val progressPercents = mutableListOf<Int>()
                val result = fixture.manager.install(
                    apk = apk,
                    verification = null,
                    autoSubmitDefaultOnPrompt = true,
                    relaunchComponent = "dev.deepal.toolbox/dev.deepal.toolbox.MainActivity"
                ) { _, percent -> progressPercents += percent }
                assertEquals("Success", result)
                assertTrue(progressPercents.contains(100))
                assertTrue(device.installCommands.any {
                    it.contains("pm install -r") && it.contains("dev.deepal.toolbox/dev.deepal.toolbox.MainActivity")
                })
                assertTrue("装完应保持连接不断开", fixture.manager.snapshot.connected)
                assertFalse(fixture.manager.snapshot.operationBusy)
                assertEquals("ok", fixture.manager.executeShell("echo ok").stdout)
            }
        }
    }

    @Test fun rejectedInstallRecordsFailureCodeAndKeepsPackageTextOutOfTheReport() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            device.installResponse = "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package signatures do not match]\r\n"
            fixture(device).use { fixture ->
                fixture.manager.connect(car)
                val apk = temporary.newFile("toolbox.apk").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
                try {
                    fixture.manager.install(
                        apk = apk,
                        verification = null,
                        autoSubmitDefaultOnPrompt = true,
                        relaunchComponent = "dev.deepal.toolbox/dev.deepal.toolbox.MainActivity"
                    ) { _, _ -> }
                    fail("被车机拒绝的安装却返回成功")
                } catch (error: LocalAdbPackageRejectedException) {
                    assertEquals("INSTALL_FAILED_UPDATE_INCOMPATIBLE", error.failureCode)
                    assertTrue(error.message.orEmpty().contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
                }
                val report = ToolboxDiagnostics.readReportContent(fixture.diagnosticDirectory,
                    ToolboxDiagnostics.formatReportHeader("test", 1, "15", 35, "test", "test"))
                assertTrue(report.contains("failure_code=INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
                assertFalse(report.contains("Package signatures"))
                assertFalse(report.contains("toolbox.apk"))
                assertTrue(fixture.manager.snapshot.connected)
            }
        }
    }

    @Test fun splitCommitRejectionCarriesFailureCodeAndAbandonsTheSession() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true).use { device ->
            device.companionResponse = { command -> 0 to when {
                command.contains("pm install-create") -> "Success: created install session [42]\n"
                command.contains("pm install-write") -> "Success\n"
                command.contains("pm install-commit") -> "Failure [INSTALL_FAILED_VERSION_DOWNGRADE]\n"
                else -> ""
            } }
            fixture(device).use { fixture ->
                fixture.manager.connect(car)
                val pieces = listOf(temporary.newFile("base.apk"), temporary.newFile("split.apk"))
                    .onEach { it.writeBytes(byteArrayOf(1, 2, 3)) }
                try {
                    fixture.manager.installSplitApks(pieces)
                    fail("分片提交被拒却返回成功")
                } catch (error: LocalAdbPackageRejectedException) {
                    assertEquals("INSTALL_FAILED_VERSION_DOWNGRADE", error.failureCode)
                }
                assertTrue(device.companionCommands.any { it.contains("pm install-abandon 42") })
                val report = ToolboxDiagnostics.readReportContent(fixture.diagnosticDirectory,
                    ToolboxDiagnostics.formatReportHeader("test", 1, "15", 35, "test", "test"))
                assertTrue(report.contains("failure_code=INSTALL_FAILED_VERSION_DOWNGRADE"))
            }
        }
    }

    @Test fun installWriteTimeoutRecordsTransferPhaseAndProgressWithoutLeakingPaths() {
        L06AdbClientProtocolTest.FakeDevice(noPassword = true, delaySyncDataAckMs = 800).use { device ->
            device.expectClientDisconnect()
            fixture(device, transferAckTimeoutMs = 200, probeTimeoutMs = 120).use { fixture ->
                fixture.manager.connect(car)
                val apk = temporary.newFile("private-toolbox.apk").apply { writeBytes(ByteArray(1024)) }
                try {
                    fixture.manager.install(
                        apk = apk,
                        verification = null,
                        autoSubmitDefaultOnPrompt = true,
                        relaunchComponent = "dev.deepal.toolbox/dev.deepal.toolbox.MainActivity"
                    ) { _, _ -> }
                    fail("安装写入确认超时却返回成功")
                } catch (_: java.net.SocketTimeoutException) {
                }
                val failure = fixture.installerDiagnostics.lastOrNull {
                    it.stage == "install" && it.result == "failure"
                } ?: throw AssertionError("未记录安装失败诊断")
                assertEquals("SocketTimeoutException", failure.errorType)
                val detail = failure.formatExtra()
                assertTrue("失败诊断缺少阶段与进度：$detail", detail.contains("phase=upload percent=0"))
                assertFalse(detail.contains("private-toolbox.apk"))
                assertEquals(RemoteSessionPhase.ERROR, fixture.manager.snapshot.phase)
                val report = ToolboxDiagnostics.readReportContent(fixture.diagnosticDirectory,
                    ToolboxDiagnostics.formatReportHeader("test", 1, "15", 35, "test", "test"))
                assertTrue(report.contains("SocketTimeoutException"))
                assertFalse(report.contains("private-toolbox.apk"))
            }
        }
    }

    private fun assertRejectedPromptly(action: () -> Unit) {
        val failure = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)
        Thread {
            try { action() } catch (error: Throwable) { failure.set(error) }
            finally { done.countDown() }
        }.apply { isDaemon = true; start() }
        assertTrue("忙碌操作应立即拒绝，不能等候会话锁", done.await(500, TimeUnit.MILLISECONDS))
        assertTrue(failure.get() is IllegalStateException)
    }

    private fun fixture(device: L06AdbClientProtocolTest.FakeDevice?, failDiagnostics: Boolean = false,
        beforeClientCreation: (() -> Unit)? = null, recentStore: RecentAdbDeviceStore? = null,
        transferAckTimeoutMs: Int = 60_000, probeTimeoutMs: Int = 3_000): Fixture =
        Fixture(temporary.newFolder(), device, failDiagnostics, beforeClientCreation, recentStore,
            transferAckTimeoutMs, probeTimeoutMs)

    private class Fixture(directory: File, device: L06AdbClientProtocolTest.FakeDevice?, failDiagnostics: Boolean,
        beforeClientCreation: (() -> Unit)?, recentStore: RecentAdbDeviceStore?,
        transferAckTimeoutMs: Int, probeTimeoutMs: Int) : AutoCloseable {
        val store = recentStore ?: RecentAdbDeviceStore()
        private val keys = File(directory, "keys")
        private var currentDevice = device
        @Volatile var clientCreations = 0
        val cancelObserved = CountDownLatch(1)
        val installerDiagnostics = CopyOnWriteArrayList<AdbDiagnosticRecord>()
        private val networks = listOf(AdbLanNetwork(1, 7, "wlan0", listOf(AdbLocalAddress("192.0.2.10", 24)), true, false))
        private val installer = AdbInstaller(keys, AdbDiscoveryPort { _, _ -> emptyList() },
            object : AdbSubnetSource { override fun connectedNetworks() = networks },
            diagnostic = AdbDiagnosticSink { record ->
                installerDiagnostics += record
                if (record.stage == "disconnect") cancelObserved.countDown()
            },
            l06ClientFactory = { _, selected, generation, onAuth ->
                clientCreations++
                beforeClientCreation?.invoke()
                val target = checkNotNull(currentDevice)
                L06AdbClient(AdbEndpoint("127.0.0.1", target.port), null, keys,
                    selected = selected, currentSession = generation, onAwaitingDeviceAuth = onAuth,
                    transferAckTimeoutMs = transferAckTimeoutMs, probeTimeoutMs = probeTimeoutMs)
            })
        val diagnosticDirectory = File(directory, "diagnostics").apply { mkdirs() }
        val manager = RemoteAdbSessionManager(installer, store) { stage, result, detail, error ->
            if (stage == "disconnect" && result == dev.deepal.toolbox.diagnostics.DiagnosticResult.START) cancelObserved.countDown()
            if (failDiagnostics) throw IOException("diagnostic write failed")
            File(diagnosticDirectory, "events.current.txt").appendText(checkNotNull(
                ToolboxDiagnostics.formatEventLine("companion_adb", stage, result, detail, error)))
        }

        init {
            AdbHostIdentity.load(keys)
            device?.let(::useDevice)
        }

        fun useDevice(device: L06AdbClientProtocolTest.FakeDevice) {
            currentDevice = device
            device.expectedPublicKey = KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(File(keys, "identity.der").readBytes())) as RSAPublicKey
        }

        override fun close() { manager.close() }
    }
}
