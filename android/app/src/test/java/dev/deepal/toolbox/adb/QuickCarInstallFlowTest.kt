package dev.deepal.toolbox.adb

import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.File
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QuickCarInstallFlowTest {
    @get:Rule val temporary = TemporaryFolder()
    private val car = AdbEndpoint("192.0.2.20", 5555, networkId = 1)
    private val networks = listOf(
        AdbLanNetwork(1, 7, "wlan0", listOf(AdbLocalAddress("192.0.2.10", 24)), true, false),
        AdbLanNetwork(2, 8, "ap0", listOf(AdbLocalAddress("198.51.100.1", 24)), false, false, true)
    )

    @Test
    fun singleCarWaitsForHostApprovalThenUsesDefaultInstallsAndWaitsForRelaunch() {
        L06AdbClientProtocolTest.FakeDevice(
            expectedVerification = "adb36987".toCharArray(), holdAuthorization = true, blockOnRelaunch = true
        ).use { device ->
            fixture(device).use { flow ->
                flow.coordinator.start()
                assertEquals(car, flow.awaitStage<QuickCarInstallStage.AwaitingCarAuth>().endpoint)
                assertTrue(device.publicKeyReceived.await(3, TimeUnit.SECONDS))
                assertEquals(0, device.uploadedBytes)
                device.confirmAuthorization.countDown()
                assertTrue(device.relaunchEntered.await(10, TimeUnit.SECONDS))
                assertFalse(flow.stages.any { it is QuickCarInstallStage.Succeeded })
                assertTrue(flow.installer.isOperationInProgress())
                device.releaseRelaunch.countDown()
                val success = flow.awaitStage<QuickCarInstallStage.Succeeded>()
                assertEquals(car, success.endpoint)
                assertEquals("dev.deepal.toolbox/dev.deepal.toolbox.MainActivity", success.relaunchComponent)
                assertEquals(listOf(true), device.verificationAttempts.toList())
                assertEquals(flow.apk.length().toInt(), device.uploadedBytes)
                assertTrue(device.events.indexOf("proof") < device.events.indexOf("upload"))
                val command = device.installCommands.single()
                assertTrue(command.indexOf("setprop vecentek.model 1") < command.indexOf("pm install -r"))
                assertTrue(command.indexOf("pm install -r") < command.indexOf("am start -n"))
                assertTrue(command.contains("am start -n 'dev.deepal.toolbox/dev.deepal.toolbox.MainActivity'"))
                assertFalse(flow.installer.isConnected())
                assertFalse(flow.installer.isOperationInProgress())
                assertEquals(listOf(1L, 2L), flow.searchedNetworks.get().map { it.id })
                assertEquals(AdbMode.L06_COMPATIBLE, flow.discoveryMode.get())
                val stages = flow.diagnostics.map { it.first }
                assertTrue(stages.containsAll(listOf("start", "preflight", "scan", "select_target", "await_auth", "connect", "install", "success")))
                flow.assertDiagnosticsArePrivate()
                assertFalse(device.protocolFailed.get())
            }
        }
    }

    @Test
    fun rejectedDefaultPausesWithoutUploadingAndManualPasswordContinuesTheSameSession() {
        L06AdbClientProtocolTest.FakeDevice(
            expectedVerification = charArrayOf('n', 'e', 'w', 'v', 'a', 'l', 'u', 'e'), rejectFirstVerification = true
        ).use { device ->
            fixture(device).use { flow ->
                flow.coordinator.start()
                assertFalse(flow.awaitStage<QuickCarInstallStage.PasswordRequired>().rejectedManual)
                assertTrue(flow.installer.isConnected())
                assertFalse(flow.installer.isOperationInProgress())
                assertEquals(0, device.uploadedBytes)
                assertFalse(device.events.contains("upload"))
                val password = charArrayOf('n', 'e', 'w', 'v', 'a', 'l', 'u', 'e')
                flow.coordinator.retryWithPassword(password)
                flow.awaitStage<QuickCarInstallStage.Succeeded>()
                assertTrue(password.all { it == '\u0000' })
                assertEquals(listOf(true, true), device.verificationAttempts.toList())
                assertEquals(1, device.authEvents.count { it == "connected" })
                assertTrue(flow.diagnostics.any { it.first == "password_prompt" })
                flow.assertDiagnosticsArePrivate()
            }
        }
    }

    @Test
    fun rejectedManualPasswordCanBeRetriedWithoutDiscardingTheSelectedSession() {
        L06AdbClientProtocolTest.FakeDevice(
            expectedVerification = charArrayOf('n', 'e', 'w'), rejectFirstVerification = true
        ).use { device ->
            fixture(device).use { flow ->
                flow.coordinator.start()
                flow.awaitStage<QuickCarInstallStage.PasswordRequired>()
                flow.coordinator.retryWithPassword(charArrayOf('b', 'a', 'd'))
                assertTrue(flow.awaitStage<QuickCarInstallStage.PasswordRequired>().rejectedManual)
                assertTrue(flow.installer.isConnected())
                assertEquals(0, device.uploadedBytes)
                flow.coordinator.retryWithPassword(charArrayOf('n', 'e', 'w'))
                flow.awaitStage<QuickCarInstallStage.Succeeded>()
                assertEquals(listOf(true, false, true), device.verificationAttempts.toList())
                assertEquals(1, device.authEvents.count { it == "connected" })
            }
        }
    }

    @Test
    fun multipleCandidatesPauseUntilAnOfferedTargetIsExplicitlyChosen() {
        L06AdbClientProtocolTest.FakeDevice().use { device ->
            val other = car.copy(host = "192.0.2.21")
            fixture(device, endpoints = listOf(car, other)).use { flow ->
                flow.coordinator.start()
                assertEquals(listOf(car, other), flow.awaitStage<QuickCarInstallStage.MultipleCandidates>().candidates)
                assertEquals(1L, device.publicKeyReceived.count)
                assertFalse(flow.installer.isConnected())
                try {
                    flow.coordinator.continueWithSelectedEndpoint(car.copy(host = "192.0.2.99"))
                    fail("A target outside the offered candidates was accepted.")
                } catch (_: IllegalArgumentException) { }
                flow.coordinator.continueWithSelectedEndpoint(other)
                assertEquals(other, flow.awaitStage<QuickCarInstallStage.Succeeded>().endpoint)
            }
        }
    }

    @Test
    fun missingNetworkReturnsWithoutDiscoveryOrConnection() {
        fixture(null, availableNetworks = emptyList()).use { flow ->
            flow.coordinator.start()
            flow.awaitStage<QuickCarInstallStage.MissingNetwork>()
            assertNull(flow.discoveryMode.get())
            assertFalse(flow.installer.isOperationInProgress())
            assertFalse(flow.stages.any { it is QuickCarInstallStage.Connecting })
        }
    }

    @Test
    fun noDiscoveredTargetReturnsWithoutAttemptingToConnect() {
        fixture(null, endpoints = emptyList()).use { flow ->
            flow.coordinator.start()
            flow.awaitStage<QuickCarInstallStage.NoDeviceFound>()
            assertTrue(flow.stages.any { it is QuickCarInstallStage.Scanning && it.progress != null })
            assertFalse(flow.stages.any { it is QuickCarInstallStage.Connecting })
            assertFalse(flow.installer.isOperationInProgress())
        }
    }

    @Test
    fun invalidSelfApkStopsBeforeDiscoveryAndReportsOnlyASafeFailure() {
        fixture(null, validApk = false).use { flow ->
            flow.coordinator.start()
            val failure = flow.awaitStage<QuickCarInstallStage.Failed>()
            assertFalse(failure.message.contains(flow.apk.absolutePath))
            assertNull(flow.discoveryMode.get())
            assertTrue(flow.diagnostics.any { it.first == "failure" })
        }
    }

    @Test
    fun cancellationDuringAuthorizationReleasesTheInstallerForAnImmediateNewRun() {
        L06AdbClientProtocolTest.FakeDevice(holdAuthorization = true).use { first ->
            fixture(first).use { flow ->
                flow.coordinator.start()
                flow.awaitStage<QuickCarInstallStage.AwaitingCarAuth>()
                assertTrue(first.publicKeyReceived.await(3, TimeUnit.SECONDS))
                val started = System.nanoTime()
                flow.coordinator.cancel()
                flow.awaitStage<QuickCarInstallStage.Cancelled>()
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_500)
                assertFalse(flow.installer.isOperationInProgress())
                assertEquals(0, first.uploadedBytes)
                L06AdbClientProtocolTest.FakeDevice().use { second ->
                    flow.useDevice(second)
                    flow.coordinator.start()
                    flow.awaitStage<QuickCarInstallStage.Succeeded>()
                    assertEquals(flow.apk.length().toInt(), second.uploadedBytes)
                    assertFalse(flow.installer.isOperationInProgress())
                }
                assertTrue(flow.diagnostics.any { it.first == "cancel" })
            }
        }
    }

    @Test
    fun cancellationInterruptsAnActiveDiscoveryAndDoesNotEmitALateFailure() {
        val entered = CountDownLatch(1)
        val exited = CountDownLatch(1)
        val discovery = AdbDiscoveryPort { _, _ ->
            entered.countDown()
            try { CountDownLatch(1).await(); emptyList() } finally { exited.countDown() }
        }
        fixture(null, customDiscovery = discovery).use { flow ->
            flow.coordinator.start()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            flow.coordinator.cancel()
            flow.awaitStage<QuickCarInstallStage.Cancelled>()
            assertTrue(exited.await(1, TimeUnit.SECONDS))
            assertFalse(flow.stages.any { it is QuickCarInstallStage.Failed })
            assertFalse(flow.installer.isOperationInProgress())
        }
    }

    @Test
    fun unavailableStandardCommandServerStillReleasesTheOperationLockAndClearsInput() {
        val directory = temporary.newFolder()
        val installer = AdbInstaller(File(directory, "keys"), AdbDiscoveryPort { _, _ -> emptyList() },
            object : AdbSubnetSource { override fun connectedNetworks() = emptyList<AdbLanNetwork>() },
            initialMode = AdbMode.STANDARD, l06ClientFactory = { _, _, _, _ -> error("Unexpected L06 connection") })
        val verification = charArrayOf('t', 'e', 's', 't')
        try {
            try {
                installer.install(File(directory, "self.apk"), verification, false) { _, _ -> }
                fail("Installation without a session was accepted.")
            } catch (_: IllegalStateException) { }
            assertFalse("A failed setup retained the install operation lock.", installer.isOperationInProgress())
            assertTrue(verification.all { it == '\u0000' })
        } finally { installer.close() }
    }

    @Test
    fun existingInstallerOverloadsKeepThePromptChoiceAndDoNotRequestRelaunch() {
        L06AdbClientProtocolTest.FakeDevice().use { device ->
            fixture(device).use { flow ->
                flow.installer.selectCandidate(car, networks.first())
                flow.installer.connect(car, AdbMode.L06_COMPATIBLE)
                try {
                    flow.installer.install(flow.apk, null, false) { _, _ -> }
                    fail("The existing overload submitted default verification without a choice.")
                } catch (_: AdbVerificationRequiredException) { }
                assertEquals(0, device.uploadedBytes)
                assertEquals("Success", flow.installer.install(flow.apk, charArrayOf(), false) { _, _ -> })
                assertFalse(device.installCommands.single().contains("am start -n"))
                assertFalse(flow.installer.isOperationInProgress())
            }
        }
    }

    @Test
    fun cancellationDuringUploadInterruptsTheTransferAndReleasesTheOperationLock() {
        L06AdbClientProtocolTest.FakeDevice(blockOnFirstSyncWrite = true).use { device ->
            fixture(device).use { flow ->
                flow.coordinator.start()
                assertTrue(device.syncWriteEntered.await(10, TimeUnit.SECONDS))
                assertTrue(flow.installer.isOperationInProgress())
                device.expectClientDisconnect()
                flow.coordinator.cancel()
                device.releaseSyncWrite.countDown()
                flow.awaitStage<QuickCarInstallStage.Cancelled>()
                assertFalse(flow.installer.isOperationInProgress())
                assertFalse(flow.installer.isConnected())
                assertEquals(0, device.uploadedBytes)
                assertTrue(device.installCommands.isEmpty())
            }
        }
    }

    @Test
    fun aCancelledConnectionCannotStartAHandshakeFromALateClientFactory() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        L06AdbClientProtocolTest.FakeDevice().use { device ->
            fixture(device, beforeClientCreation = {
                entered.countDown()
                check(release.await(3, TimeUnit.SECONDS))
            }).use { flow ->
                flow.coordinator.start()
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                flow.installer.cancelInstall()
                release.countDown()
                flow.awaitStage<QuickCarInstallStage.Failed>()
                assertFalse(flow.installer.isOperationInProgress())
                assertFalse(flow.installer.isConnected())
                assertTrue("A cancelled connection still sent the host handshake.", device.authEvents.isEmpty())
            }
        }
    }

    @Test fun quickInstallAndCompanionUseTheSameGateUntilCancellationFinishes() {
        val entered = CountDownLatch(1)
        val discovery = AdbDiscoveryPort { _, _ ->
            entered.countDown()
            CountDownLatch(1).await()
            emptyList()
        }
        fixture(null, customDiscovery = discovery).use { flow ->
            val companionOwner = Any()
            assertTrue(AdbCompanionOperationGate.tryBegin(companionOwner))
            try {
                try { flow.coordinator.start(); fail("伴侣操作忙碌时仍启动一键装机") }
                catch (_: IllegalStateException) { }
                assertTrue(flow.stages.isEmpty())
            } finally { AdbCompanionOperationGate.end(companionOwner) }
            flow.coordinator.start()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertFalse(AdbCompanionOperationGate.tryBegin(companionOwner))
            flow.coordinator.cancel()
            flow.awaitStage<QuickCarInstallStage.Cancelled>()
            assertTrue(AdbCompanionOperationGate.tryBegin(companionOwner))
            AdbCompanionOperationGate.end(companionOwner)
        }
    }

    private fun fixture(
        device: L06AdbClientProtocolTest.FakeDevice?,
        endpoints: List<AdbEndpoint> = listOf(car),
        availableNetworks: List<AdbLanNetwork> = networks,
        validApk: Boolean = true,
        customDiscovery: AdbDiscoveryPort? = null,
        beforeClientCreation: (() -> Unit)? = null
    ): FlowFixture = FlowFixture(temporary.newFolder(), device, endpoints, availableNetworks, validApk, customDiscovery, beforeClientCreation)

    private class FlowFixture(
        directory: File,
        device: L06AdbClientProtocolTest.FakeDevice?,
        endpoints: List<AdbEndpoint>,
        availableNetworks: List<AdbLanNetwork>,
        validApk: Boolean,
        customDiscovery: AdbDiscoveryPort?,
        beforeClientCreation: (() -> Unit)?
    ) : AutoCloseable {
        val apk = File(directory, "self.apk").apply { writeBytes(ByteArray(5000) { (it % 127).toByte() }) }
        private val keys = File(directory, "keys")
        private val currentDevice = AtomicReference(device)
        val searchedNetworks = AtomicReference<List<AdbLanNetwork>>(emptyList())
        val discoveryMode = AtomicReference<AdbMode?>()
        val stages = CopyOnWriteArrayList<QuickCarInstallStage>()
        private val queue = LinkedBlockingQueue<QuickCarInstallStage>()
        val diagnostics = CopyOnWriteArrayList<Triple<String, DiagnosticResult, String>>()
        private val diagnosticDirectory = File(directory, "diagnostics").apply { mkdirs() }
        private val discovery = customDiscovery ?: object : AdbDiscoveryPort {
            override fun discover(networks: List<AdbLanNetwork>, timeoutMs: Long) = endpoints
            override fun discover(networks: List<AdbLanNetwork>, timeoutMs: Long, mode: AdbMode?,
                listener: AdbDiscoveryListener?, onMetrics: ((String) -> Unit)?): List<AdbEndpoint> {
                searchedNetworks.set(networks)
                discoveryMode.set(mode)
                listener?.onUpdate(AdbDiscoveryProgress(1, 2, endpoints.size, "test", "正在搜索车机"), endpoints)
                return endpoints
            }
        }
        val installer = AdbInstaller(keys, discovery, object : AdbSubnetSource {
            override fun connectedNetworks() = availableNetworks
        }, l06ClientFactory = { _, selected, currentSession, onAuth ->
            beforeClientCreation?.invoke()
            val target = checkNotNull(currentDevice.get())
            L06AdbClient(AdbEndpoint("127.0.0.1", target.port), null, keys,
                selected = selected, currentSession = currentSession, onAwaitingDeviceAuth = onAuth)
        })
        val coordinator = QuickCarInstallCoordinator(
            installer = installer,
            networkProbe = { availableNetworks },
            selfApk = {
                if (validApk) Result.success(SelfApkLocator.SelfApkDescriptor(apk, apk.length()))
                else Result.failure(IllegalStateException("当前安装包不可用，请重新安装完整版。"))
            },
            relaunchComponent = "dev.deepal.toolbox/dev.deepal.toolbox.MainActivity",
            source = QuickInstallSource.HOME_CARD,
            diagnostic = { stage, result, detail ->
                diagnostics += Triple(stage, result, detail)
                File(diagnosticDirectory, "events.current.txt").appendText(checkNotNull(
                    ToolboxDiagnostics.formatEventLine("quick_car_install", stage, result, detail, null)))
            },
            onStage = { stages += it; queue.offer(it) }
        )

        init {
            AdbHostIdentity.load(keys)
            device?.let(::useDevice)
        }

        fun useDevice(device: L06AdbClientProtocolTest.FakeDevice) {
            device.expectedPublicKey = KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(File(keys, "identity.der").readBytes())
            ) as RSAPublicKey
            currentDevice.set(device)
        }

        inline fun <reified T : QuickCarInstallStage> awaitStage(): T {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (System.nanoTime() < deadline) {
                val stage = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                if (stage is T) return stage
                if (stage is QuickCarInstallStage.Failed) throw AssertionError("Unexpected failure: ${stage.errorType}")
            }
            throw AssertionError("Stage not reached: ${T::class.java.simpleName}; stages=${stages.map { it.javaClass.simpleName }}")
        }

        fun assertDiagnosticsArePrivate() {
            val header = ToolboxDiagnostics.formatReportHeader("test", 1, "15", 35, "test", "test")
            val report = ToolboxDiagnostics.readReportContent(diagnosticDirectory, header)
            assertTrue(report.startsWith("深蓝L06工具箱诊断日志"))
            assertTrue(report.contains("版本：test (1)"))
            assertTrue(report.contains("\"module\":\"quick_car_install\""))
            diagnostics.map { it.first }.distinct().forEach { stage ->
                assertTrue("The exported report omitted $stage", report.contains("\"stage\":\"$stage\""))
            }
            listOf("192.0.2", "127.0.0", apk.absolutePath, "newvalue").forEach { assertFalse(report.contains(it)) }
            diagnostics.forEach { (_, _, detail) ->
                assertFalse(detail.contains("192.0.2"))
                assertFalse(detail.contains("127.0.0"))
                assertFalse(detail.contains(apk.absolutePath))
                assertFalse(detail.contains("newvalue"))
                assertTrue(detail.all { it.code in 32..126 })
            }
        }

        override fun close() {
            coordinator.cancel()
            installer.close()
        }
    }
}
