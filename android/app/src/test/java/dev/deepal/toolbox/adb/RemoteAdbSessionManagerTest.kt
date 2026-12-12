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

    private fun fixture(device: L06AdbClientProtocolTest.FakeDevice?, failDiagnostics: Boolean = false): Fixture =
        Fixture(temporary.newFolder(), device, failDiagnostics)

    private class Fixture(directory: File, device: L06AdbClientProtocolTest.FakeDevice?, failDiagnostics: Boolean) : AutoCloseable {
        val store = RecentAdbDeviceStore()
        private val keys = File(directory, "keys")
        private val networks = listOf(AdbLanNetwork(1, 7, "wlan0", listOf(AdbLocalAddress("192.0.2.10", 24)), true, false))
        private val installer = AdbInstaller(keys, AdbDiscoveryPort { _, _ -> emptyList() },
            object : AdbSubnetSource { override fun connectedNetworks() = networks },
            l06ClientFactory = { _, selected, generation, onAuth ->
                val target = checkNotNull(device)
                L06AdbClient(AdbEndpoint("127.0.0.1", target.port), null, keys,
                    selected = selected, currentSession = generation, onAwaitingDeviceAuth = onAuth)
            })
        val diagnosticDirectory = File(directory, "diagnostics").apply { mkdirs() }
        val manager = RemoteAdbSessionManager(installer, store) { stage, result, detail, error ->
            if (failDiagnostics) throw IOException("diagnostic write failed")
            File(diagnosticDirectory, "events.current.txt").appendText(checkNotNull(
                ToolboxDiagnostics.formatEventLine("companion_adb", stage, result, detail, error)))
        }

        init {
            AdbHostIdentity.load(keys)
            device?.expectedPublicKey = KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(File(keys, "identity.der").readBytes())) as RSAPublicKey
        }

        override fun close() { manager.close() }
    }
}
