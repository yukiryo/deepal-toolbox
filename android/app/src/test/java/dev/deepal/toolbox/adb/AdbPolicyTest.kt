package dev.deepal.toolbox.adb

import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.net.InetAddress
import java.net.Inet6Address
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbPolicyTest {
    @Test
    fun adbWireFramesAreReadBackToBackWithoutAlignmentPadding() {
        val first = AdbWireCodec.encode(AdbWireCodec.WRTE, 1, 2, byteArrayOf(0x41))
        val second = AdbWireCodec.encode(AdbWireCodec.CLSE, 3, 4, byteArrayOf(0x42, 0x43))
        val input = DataInputStream(ByteArrayInputStream(first + second))
        assertEquals(25, first.size)
        assertEquals(listOf<Byte>(0x41), AdbWireCodec.read(input).payload.toList())
        assertEquals(listOf<Byte>(0x42, 0x43), AdbWireCodec.read(input).payload.toList())
        assertEquals(0, input.available())
    }

    @Test
    fun adbFramesWaitingOnOtherChannelsDoNotBlockSelectedChannelReads() {
        val inbox = AdbFrameInbox()
        val other = AdbWireFrame(AdbWireCodec.WRTE, 7, 2, byteArrayOf(9))
        val selected = AdbWireFrame(AdbWireCodec.WRTE, 8, 1, byteArrayOf(4))
        inbox.offer(other)
        inbox.offer(selected)
        assertEquals(selected, inbox.poll(1))
        assertEquals(other, inbox.poll(2))
        assertNull(inbox.poll(1))
    }

    @Test
    fun shellProofRequiresZeroExitStatusFromGeneratedMarker() {
        val marker = "__DEEPAL_0123456789abcdef0123456789abcdef"
        assertTrue(AdbShellProof.isSuccessful("\n$marker:0\n", marker))
        assertFalse(AdbShellProof.isSuccessful("\n$marker:1\n", marker))
        assertFalse(AdbShellProof.isSuccessful("\n__DEEPAL_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa:0\n", marker))
        assertFalse(AdbShellProof.isSuccessful("verification accepted", marker))
    }

    @Test
    fun selectedDeviceRelayForwardsBytesAndClosesWithItsSession() {
        val device = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val deviceReply = byteArrayOf(8, 6, 7, 5)
        val deviceWorker = Thread {
            device.accept().use { socket ->
                val request = ByteArray(4)
                socket.getInputStream().read(request)
                socket.getOutputStream().write(deviceReply)
            }
        }.apply { isDaemon = true; start() }
        val relay = AdbNetworkRelay("127.0.0.1", device.localPort) { }
        try {
            val (relayHost, relayPort) = relay.localAddress.split(':')
            Socket(relayHost, relayPort.toInt()).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write(byteArrayOf(1, 3, 3, 7))
                val response = ByteArray(deviceReply.size)
                socket.getInputStream().read(response)
                assertEquals(deviceReply.toList(), response.toList())
            }
            deviceWorker.join(2_000)
            assertFalse(deviceWorker.isAlive)
        } finally {
            relay.close()
            device.close()
        }
    }

    @Test
    fun networkRelayRequiresSelectedNetworkBinderForDeviceSocket() {
        val device = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        val deviceWorker = Thread {
            device.accept().use { socket ->
                socket.soTimeout = 2_000
                val request = ByteArray(3)
                socket.getInputStream().read(request)
                socket.getOutputStream().write(byteArrayOf(9))
            }
        }.apply { isDaemon = true; start() }
        val relay = AdbNetworkRelay("127.0.0.1", device.localPort) { socket -> seen += "bound" }
        try {
            val (host, port) = relay.localAddress.split(':')
            Socket(host, port.toInt()).use { client ->
                client.soTimeout = 2_000
                client.getOutputStream().write(byteArrayOf(1, 2, 3))
                assertEquals(9, client.getInputStream().read())
            }
            deviceWorker.join(2_000)
            assertEquals(listOf("bound"), seen)
            assertFalse(deviceWorker.isAlive)
        } finally {
            relay.close()
            device.close()
        }
    }

    @Test
    fun syncCodecsUseLittleEndianNumericIdsOrAsciiIds() {
        assertEquals(2, L06SyncCodecs.numeric.stat)
        assertEquals(4, L06SyncCodecs.numeric.send)
        assertEquals(0x54415453, L06SyncCodecs.ascii.stat)
        assertEquals(0x444E4553, L06SyncCodecs.ascii.send)
        assertEquals(listOf<Byte>(2, 0, 0, 0), L06SyncWireIds.encode(L06SyncCodecs.numeric.stat).toList())
        assertEquals("STAT", L06SyncWireIds.encode(L06SyncCodecs.ascii.stat).toString(Charsets.US_ASCII))
    }

    @Test
    fun syncPacketsHaveExactLengthAndNoAlignmentPadding() {
        val payload = byteArrayOf(0x31, 0x32, 0x33)
        val numeric = L06SyncPackets.encode(L06SyncCodecs.numeric.data, payload)
        val ascii = L06SyncPackets.encode("DATA", payload)

        assertEquals(8 + payload.size, numeric.size)
        assertEquals(8 + payload.size, ascii.size)
        assertEquals(listOf<Byte>(6, 0, 0, 0, 3, 0, 0, 0, 0x31, 0x32, 0x33), numeric.toList())
        assertEquals("DATA", ascii.copyOfRange(0, 4).toString(Charsets.US_ASCII))
        assertEquals(listOf<Byte>(3, 0, 0, 0), ascii.copyOfRange(4, 8).toList())
        assertEquals(payload.toList(), ascii.copyOfRange(8, ascii.size).toList())
    }

    @Test
    fun partiallyStartedUploadIsEligibleForRemoteTemporaryCleanup() {
        assertTrue(AdbUploadCleanupPolicy.shouldRemoveTemporaryFile(true, true, false))
        assertFalse(AdbUploadCleanupPolicy.shouldRemoveTemporaryFile(false, true, false))
        assertFalse(AdbUploadCleanupPolicy.shouldRemoveTemporaryFile(true, false, false))
        assertFalse(AdbUploadCleanupPolicy.shouldRemoveTemporaryFile(true, true, true))
    }

    @Test
    fun searchRangeSelectsCurrentNetworkByDefaultAndAllWhenEnabled() {
        val current = network(1, true)
        val other = network(2, false)
        val secondSubnet = other.copy(addresses = listOf(AdbLocalAddress("10.0.0.2", 24)))
        assertEquals(listOf(current), AdbNetworkPolicy.searchNetworks(listOf(current, other), false))
        assertEquals(listOf(current, other), AdbNetworkPolicy.searchNetworks(listOf(current, other), true))
        assertEquals(listOf(2L), AdbNetworkPolicy.searchNetworks(listOf(current.copy(isCurrent = false), secondSubnet.copy(isCurrent = true)), false).map { it.id })
    }

    @Test
    fun manualDeviceSelectionMustBelongToAnExplicitlySearchedNetwork() {
        val current = network(1, true, "192.0.2.3/24")
        val other = network(2, false, "198.51.100.5/24")

        val selectedOnCurrent = AdbNetworkPolicy.manualEndpoint("192.0.2.8", 5555, AdbServiceKind.LEGACY, listOf(current))
        assertEquals(1L, selectedOnCurrent.networkId)
        try {
            AdbNetworkPolicy.manualEndpoint("192.0.2.8", 5555, AdbServiceKind.LEGACY, listOf(other))
            throw AssertionError("Expected an address outside the selected network to be rejected")
        } catch (_: IllegalArgumentException) { }

        try {
            AdbNetworkPolicy.manualEndpoint("192.0.2.8", 5555, AdbServiceKind.LEGACY, listOf(current, current.copy(id = 3)))
            throw AssertionError("Expected overlapping network ownership to be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun serviceKindsSeparatePairingAndConnectPorts() {
        assertEquals(AdbServiceKind.LEGACY, AdbNetworkPolicy.SERVICE_TYPES["_adb._tcp."])
        assertEquals(AdbServiceKind.TLS_CONNECT, AdbNetworkPolicy.SERVICE_TYPES["_adb-tls-connect._tcp."])
        assertEquals(AdbServiceKind.PAIRING, AdbNetworkPolicy.SERVICE_TYPES["_adb-tls-pairing._tcp."])
        assertFalse(AdbServiceKind.PAIRING == AdbServiceKind.TLS_CONNECT)
    }

    @Test
    fun ipv6LinkLocalRetainsScopeAndRejectsWrongNetwork() {
        val owner = network(1, true, "fe80::1234%1/64")
        val endpoint = AdbNetworkPolicy.resolvedEndpoint("fe80::5678", 5555, AdbServiceKind.LEGACY, "device", 1, listOf(owner))
        assertTrue(endpoint!!.host.endsWith("%1"))
        assertNull(AdbNetworkPolicy.resolvedEndpoint("fe80::5678%2", 5555, AdbServiceKind.LEGACY, "device", 1, listOf(owner)))
    }

    @Test
    fun userCanOnlyConnectAfterExplicitlySelectingMatchingCandidate() {
        val selected = AdbEndpoint("192.0.2.8", 5555, AdbServiceKind.LEGACY)
        val other = AdbEndpoint("192.0.2.9", 5555, AdbServiceKind.LEGACY)
        assertEquals(selected, AdbNetworkPolicy.connectTarget(selected, selected))
        assertNull(AdbNetworkPolicy.connectTarget(null, selected))
        assertNull(AdbNetworkPolicy.connectTarget(selected, other))
        assertNull(AdbNetworkPolicy.connectTarget(selected.copy(kind = AdbServiceKind.PAIRING), selected.copy(kind = AdbServiceKind.PAIRING)))
    }

    @Test
    fun deviceVerificationPromptIsDetectedOnlyWhenPresented() {
        assertTrue(AdbPasswordPrompt.isPrompt("Please input password:"))
        assertTrue(AdbPasswordPrompt.isPrompt("请输入车机密码："))
        assertTrue(AdbPasswordPrompt.isPrompt("验证shell密码："))
        assertFalse(AdbPasswordPrompt.isPrompt("pm install -r app.apk"))
    }

    @Test
    fun genericAuthorizationMessagesDoNotTriggerL06ShellPassword() {
        assertFalse(AdbPasswordPrompt.isPrompt("device offline: unauthorized"))
        assertFalse(AdbPasswordPrompt.isPrompt("error: failed to authenticate to device"))
        assertFalse(AdbPasswordPrompt.isPrompt("authorization failed"))
        assertFalse(AdbPasswordPrompt.isPrompt("verification required"))
        assertFalse(AdbPasswordPrompt.isPrompt("verification code:"))
        assertFalse(AdbPasswordPrompt.isPrompt("permission denied while opening shell"))
        assertFalse(AdbPasswordPrompt.isPrompt("command output says please input password for another service"))
        assertFalse(AdbPasswordPrompt.isPrompt("warning\nPlease input password for another service"))
    }

    @Test
    fun blankVerificationUsesBuiltInCandidateOnlyForAnObservedSelectedSessionPrompt() {
        val defaultCandidate = L06DefaultVerification.forObservedPrompt(true)
        val emptyInputCandidate = AdbVerificationInputPolicy.candidate(charArrayOf())
        val inputOverride = AdbVerificationInputPolicy.candidate(charArrayOf('u', 's', 'e', 'r'))
        assertTrue(defaultCandidate != null)
        assertEquals(null, L06DefaultVerification.forObservedPrompt(false))
        assertTrue(emptyInputCandidate.isEmpty())
        assertEquals(listOf('u', 's', 'e', 'r'), inputOverride!!.toList())
        defaultCandidate?.fill('\u0000')
        inputOverride.fill('\u0000')

        val events = mutableListOf<String>()
        val completed = L06AuthorizationGate(L06DefaultVerification::forObservedPrompt).authorizeThen(
            "password:", true, true, 7L, 7L, FakeShellPort(events, listOf("accepted"))
        ) { events += "upload" }

        assertEquals(Unit, completed)
        assertEquals(listOf("verification", "proof", "upload"), events)
    }

    @Test
    fun changingAdbModeRequiresDroppingThePriorConnection() {
        assertFalse(AdbConnectionPolicy.requiresDisconnect(AdbMode.STANDARD, AdbMode.STANDARD))
        assertTrue(AdbConnectionPolicy.requiresDisconnect(AdbMode.STANDARD, AdbMode.L06_COMPATIBLE))
        assertTrue(AdbConnectionPolicy.requiresDisconnect(AdbMode.L06_COMPATIBLE, AdbMode.STANDARD))
    }

    @Test
    fun cancelledOldConnectionCannotPublishAfterSelectionChanges() {
        val oldEndpoint = AdbEndpoint("192.0.2.8", 5555)
        val newEndpoint = AdbEndpoint("192.0.2.9", 5555)
        val oldSelectionIsCurrent = java.util.concurrent.atomic.AtomicBoolean(true)
        val oldClosed = java.util.concurrent.atomic.AtomicBoolean(false)
        val published = java.util.concurrent.CopyOnWriteArrayList<AdbEndpoint>()
        val blocked = java.util.concurrent.CountDownLatch(1)
        val continueHandshake = java.util.concurrent.CountDownLatch(1)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val oldRelay = object : AdbConnectionRelay {
            override val localAddress: String = "127.0.0.1:12345"
            override fun close() { oldClosed.set(true) }
        }
        val worker = Thread {
            try {
                AdbConnectionTransaction.connect(
                    endpoint = oldEndpoint,
                    requestedMode = AdbMode.STANDARD,
                    isCurrent = { oldSelectionIsCurrent.get() },
                    connectStandard = { oldRelay },
                    connectL06 = { error("unused") },
                    publication = AdbConnectionPublication(oldEndpoint, AdbMode.STANDARD, 1),
                    publish = { expected, _, _ ->
                        check(oldSelectionIsCurrent.get())
                        published += expected.endpoint
                    },
                    runCommand = AdbConnectionCommandPort { arguments, _ ->
                        if (arguments.first() == "connect") AdbCommandResult(0, "connected")
                        else {
                            blocked.countDown()
                            continueHandshake.await(5, java.util.concurrent.TimeUnit.SECONDS)
                            AdbCommandResult(0, "device")
                        }
                    }
                )
            } catch (error: Throwable) {
                failure.set(error)
            }
        }.apply { start() }

        assertTrue(blocked.await(2, java.util.concurrent.TimeUnit.SECONDS))
        oldSelectionIsCurrent.set(false)
        continueHandshake.countDown()
        worker.join(2_000)

        assertFalse(worker.isAlive)
        assertTrue(failure.get() is IllegalStateException)
        assertTrue(oldClosed.get())
        assertTrue(published.isEmpty())
    }

    @Test
    fun cancellingBusyAdbOperationKeepsInstallMutexUntilWorkerExits() {
        val operation = AdbOperationLock()
        val owner = Any()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val worker = Thread {
            if (operation.tryBegin(owner)) {
                entered.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                operation.end(owner)
            }
        }.apply { start() }

        assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(operation.isBusyFor(owner))
        assertFalse(operation.tryBegin(Any()))
        assertTrue(operation.isBusyFor(owner))

        release.countDown()
        worker.join(2_000)

        assertFalse(worker.isAlive)
        assertFalse(operation.isBusyFor(owner))
        val nextOwner = Any()
        assertTrue(operation.tryBegin(nextOwner))
        operation.end(nextOwner)
    }

    @Test
    fun standardAdbCancellationDestroysTheActiveInstallProcess() {
        val cancellation = AdbCommandCancellation()
        val generation = cancellation.begin()
        val destroyCalled = java.util.concurrent.atomic.AtomicBoolean(false)
        val releaseWait = java.util.concurrent.CountDownLatch(1)
        val process = object : Process() {
            @Volatile private var alive = true
            override fun getOutputStream() = java.io.ByteArrayOutputStream()
            override fun getInputStream() = java.io.ByteArrayInputStream(byteArrayOf())
            override fun getErrorStream() = java.io.ByteArrayInputStream(byteArrayOf())
            override fun waitFor(): Int { releaseWait.await(2, java.util.concurrent.TimeUnit.SECONDS); alive = false; return 137 }
            override fun waitFor(timeout: Long, unit: java.util.concurrent.TimeUnit): Boolean =
                releaseWait.await(timeout, unit).also { if (it) alive = false }
            override fun exitValue(): Int = if (alive) throw IllegalThreadStateException() else 137
            override fun destroy() { alive = false; releaseWait.countDown() }
            override fun destroyForcibly(): Process { destroyCalled.set(true); alive = false; releaseWait.countDown(); return this }
            override fun isAlive(): Boolean = alive
        }

        assertTrue(cancellation.attach(generation, process))
        cancellation.cancel()

        assertTrue(destroyCalled.get())
        assertFalse(process.isAlive)
        assertFalse(cancellation.canContinue(generation))
    }

    @Test
    fun updateCancellationCompletesUiOnlyAfterAdbOperationHasStopped() {
        val operationStopped = java.util.concurrent.CountDownLatch(1)
        val uiCompleted = java.util.concurrent.CountDownLatch(1)
        val eventOrder = java.util.concurrent.CopyOnWriteArrayList<String>()
        AdbUpdateCancellation.cancel(
            AdbUpdateCancellationPort {
                eventOrder += "cancel_started"
                operationStopped.await(3, java.util.concurrent.TimeUnit.SECONDS)
                eventOrder += "operation_stopped"
            }
        ) {
            eventOrder += "ui_unlocked"
            uiCompleted.countDown()
        }

        assertEquals(1, uiCompleted.count)
        operationStopped.countDown()
        assertTrue(uiCompleted.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(listOf("cancel_started", "operation_stopped", "ui_unlocked"), eventOrder.toList())
    }

    @Test
    fun connectionCommitRejectsChangedSessionModeOrDevice() {
        val oldEndpoint = AdbEndpoint("192.0.2.8", 5555)
        assertTrue(AdbSessionCommitPolicy.mayPublishConnection(4, 4, oldEndpoint, oldEndpoint, AdbMode.STANDARD, AdbMode.STANDARD))
        assertFalse(AdbSessionCommitPolicy.mayPublishConnection(4, 5, oldEndpoint, oldEndpoint, AdbMode.STANDARD, AdbMode.STANDARD))
        assertFalse(AdbSessionCommitPolicy.mayPublishConnection(4, 4, oldEndpoint, AdbEndpoint("192.0.2.9", 5555), AdbMode.STANDARD, AdbMode.STANDARD))
        assertFalse(AdbSessionCommitPolicy.mayPublishConnection(4, 4, oldEndpoint, oldEndpoint, AdbMode.L06_COMPATIBLE, AdbMode.STANDARD))
    }

    @Test
    fun rejectedAuthenticationUploadsNoBytesAndDisconnects() {
        val fixture = FakeInstallOperations(verificationAccepted = false, proofAccepted = false)
        val apk = temporaryApk()
        try {
            AdbInstallTransaction(fixture).run(apk, null)
            throw AssertionError("Expected authorization failure")
        } catch (_: IllegalStateException) {
            assertEquals(0, fixture.uploadCount)
            assertEquals(1, fixture.disconnectCount)
        } finally { apk.delete() }
    }

    @Test
    fun wrongManualVerificationUploadNoBytesAndClearInput() {
        val apk = temporaryApk()
        val verification = charArrayOf('x')
        val fixture = FakeInstallOperations(verificationAccepted = false, proofAccepted = true)
        try {
            AdbInstallTransaction(fixture).run(apk, verification)
            throw AssertionError("Expected verification failure")
        } catch (_: IllegalStateException) {
            assertEquals(0, fixture.uploadCount)
            assertEquals(1, fixture.disconnectCount)
            assertTrue(verification.all { it == '\u0000' })
        } finally { apk.delete() }
    }

    @Test
    fun goodVerificationIsClearedAndShellProofPrecedesTransfer() {
        val apk = temporaryApk()
        val fixture = FakeInstallOperations(verificationAccepted = true, proofAccepted = true)
        val verification = charArrayOf('s', 'a', 'f', 'e')
        try {
            assertEquals("Success", AdbInstallTransaction(fixture).run(apk, verification))
            assertTrue(verification.all { it == '\u0000' })
            assertEquals(1, fixture.uploadCount)
            assertEquals(1, fixture.installCount)
            assertTrue(fixture.events.indexOf("proof") < fixture.events.indexOf("upload"))
        } finally { apk.delete() }
    }

    @Test
    fun installFailureCleansUploadedFileAndDisconnects() {
        val fixture = FakeInstallOperations(verificationAccepted = true, proofAccepted = true, installOutput = "Failure [INSTALL_FAILED]")
        val apk = temporaryApk()
        try {
            AdbInstallTransaction(fixture).run(apk, null)
            throw AssertionError("Expected install failure")
        } catch (_: IllegalStateException) {
            assertEquals(1, fixture.uploadCount)
            assertEquals(1, fixture.cleanupCount)
            assertEquals(0, fixture.disconnectCount)
        } finally { apk.delete() }
    }

    @Test
    fun onlyExplicitSuccessLineCountsAsInstalled() {
        assertTrue(AdbNetworkPolicy.isExplicitSuccess("Success\n", 0))
        assertFalse(AdbNetworkPolicy.isExplicitSuccess("Installation succeeded", 0))
        assertFalse(AdbNetworkPolicy.isExplicitSuccess("Success", 1))
    }

    @Test
    fun diagnosticsContainOnlyStageModeCountTimingAndErrorType() {
        val output = AdbDiagnosticRecord("install", "failure", "selected_device", 0, 42, "IOException").format()
        assertTrue(output.contains("mode=selected_device"))
        assertTrue(output.contains("count=0"))
        assertFalse(output.contains("192.0.2.8"))
        assertFalse(output.contains("device-name"))
        assertFalse(output.contains("host-key"))
    }

    @Test
    fun explicitNetworkSelectionFiltersMdnCandidateToThatConnectedNetwork() {
        val first = network(1, true, "192.0.2.3/24")
        val second = network(2, false, "198.51.100.5/24")
        val candidate = AdbEndpoint("192.0.2.8", 5555, AdbServiceKind.TLS_CONNECT, networkId = 1)
        assertTrue(AdbNetworkPolicy.candidateBelongsTo(candidate, listOf(first), allConnected = true))
        assertFalse(AdbNetworkPolicy.candidateBelongsTo(candidate, listOf(second), allConnected = true))
        assertTrue(AdbNetworkPolicy.candidateBelongsTo(candidate, listOf(first, second), allConnected = true))
    }

    @Test
    fun relayRouteIsPinnedToItsSingleDiscoveredNetwork() {
        val currentNetworkDevice = AdbEndpoint("192.0.2.8", 5555, networkId = 1)
        val otherNetworkDevice = AdbEndpoint("198.51.100.8", 5555, networkId = 2)

        assertEquals(1L, AdbNetworkRoutePolicy.selectedNetworkId(currentNetworkDevice, listOf(1L, 2L)))
        assertEquals(2L, AdbNetworkRoutePolicy.selectedNetworkId(otherNetworkDevice, listOf(1L, 2L)))
        assertNull(AdbNetworkRoutePolicy.selectedNetworkId(currentNetworkDevice.copy(networkId = 0), listOf(1L, 2L)))
        assertEquals(1L, AdbNetworkRoutePolicy.selectedNetworkId(currentNetworkDevice.copy(networkId = 0), listOf(1L, 1L)))
    }

    @Test
    fun legacyDeviceWithoutMdnsRequiresManualAddressAndPort() {
        val local = network(1, true, "192.0.2.3/24")
        val noDiscoveredServices = emptyList<AdbEndpoint>()

        assertTrue(noDiscoveredServices.isEmpty())
        assertEquals(
            AdbEndpoint("192.0.2.8", 5555, AdbServiceKind.LEGACY, interfaceIndex = 1, networkId = 1),
            AdbNetworkPolicy.manualEndpoint("192.0.2.8", 5555, AdbServiceKind.LEGACY, listOf(local))
        )
    }

    @Test
    fun discoveryScopeHonorsPreAndroid13CurrentNetworkFallback() {
        val current = network(1, true)
        val other = network(2, false, "198.51.100.5/24")
        val otherCandidate = AdbEndpoint("198.51.100.8", 5555, networkId = 2)

        assertFalse(AdbDiscoveryScopePolicy.contains(otherCandidate, listOf(current, other), true, true))
        assertTrue(AdbDiscoveryScopePolicy.contains(otherCandidate, listOf(current, other), true, false))
    }

    @Test
    fun diagnosticsNeverSerializeDeviceAddressOrName() {
        val record = AdbDiagnosticRecord("discovery", "success", "current_network", 2)
        val report = record.format()
        assertFalse(report.contains("192."))
        assertFalse(report.contains("deepal-head-unit"))
    }

    @Test
    fun boundedAdbFrameRejectsOversizedPayload() {
        try {
            AdbWireCodec.encode(AdbWireCodec.WRTE, 1, 1, ByteArray(AdbWireCodec.MAX_PAYLOAD + 1))
            throw AssertionError("Expected oversized frame rejection")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun ipv6ManualAddressMustKeepAValidScope() {
        val address = AdbNetworkPolicy.numericAddress("fe80::1234%1") as Inet6Address
        assertEquals(1, address.scopeId)
        try {
            AdbNetworkPolicy.numericAddress("fe80::1234")
            throw AssertionError("Expected missing IPv6 scope rejection")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun l06VerificationIsLimitedToOneSelectedLiveConnection() {
        val scope = AdbVerificationScope()
        val first = AdbEndpoint("192.0.2.11", 5555)
        val second = AdbEndpoint("192.0.2.12", 5555)
        scope.connect(first, AdbMode.L06_COMPATIBLE)
        scope.requireVerification(first, AdbMode.L06_COMPATIBLE)
        assertFalse(scope.canReuse(first, AdbMode.L06_COMPATIBLE))
        scope.authorize(first, AdbMode.L06_COMPATIBLE)
        assertTrue(scope.canReuse(first, AdbMode.L06_COMPATIBLE))
        assertFalse(scope.canReuse(second, AdbMode.L06_COMPATIBLE))
        assertFalse(scope.canReuse(first, AdbMode.STANDARD))
        scope.invalidate()
        assertFalse(scope.canReuse(first, AdbMode.L06_COMPATIBLE))
    }

    @Test
    fun shellAuthorizationHasPromptGateAndMustPrecedeUpload() {
        val events = mutableListOf<String>()
        val port = FakeShellPort(events, listOf("", "marker:0"))
        L06AuthorizationGate { null }.authorize("welcome", true, true, 1L, 1L, port)
        events += "push"
        events += "install"
        assertEquals(listOf("proof", "push", "install"), events)
    }

    @Test
    fun shellPromptUsesCandidateAndSuccessProofBeforeTransfer() {
        val events = mutableListOf<String>()
        L06AuthorizationGate { prompt -> if (prompt) charArrayOf('s', 'a', 'm', 'p', 'l', 'e') else null }
            .authorize("input password:", true, true, 1L, 1L, FakeShellPort(events, listOf("accepted", "marker:0")))
        events += "push"
        assertEquals(listOf("verification", "proof", "push"), events)
    }

    @Test
    fun emptyAndRepeatedShellPromptsNeverReachTransfer() {
        val empty = mutableListOf<String>()
        try {
            L06AuthorizationGate { null }.authorize("password:", true, true, 1L, 1L, FakeShellPort(empty, listOf("marker:0")))
            throw AssertionError("Expected empty verification prompt")
        } catch (_: AdbVerificationRequiredException) { }
        assertTrue(empty.isEmpty())

        val rejected = mutableListOf<String>()
        try {
            L06AuthorizationGate { charArrayOf('w', 'r', 'o', 'n', 'g') }.authorize(
                "password:", true, true, 1L, 1L, FakeShellPort(rejected, listOf("password:"))
            )
            throw AssertionError("Expected rejected verification")
        } catch (_: AdbVerificationRequiredException) { }
        assertEquals(listOf("verification"), rejected)
        assertFalse(rejected.contains("push"))
    }

    @Test
    fun failedDefaultAndManualAuthenticationNeverRunUploadCallback() {
        var uploadCount = 0
        val defaultEvents = mutableListOf<String>()
        try {
            L06AuthorizationGate(L06DefaultVerification::forObservedPrompt).authorizeThen(
                "password:", true, true, 1L, 1L, FakeShellPort(defaultEvents, listOf("password:"))
            ) { uploadCount++ }
            throw AssertionError("Expected rejected built-in verification")
        } catch (_: AdbVerificationRequiredException) { }
        assertEquals(listOf("verification"), defaultEvents)
        assertEquals(0, uploadCount)

        val manualEvents = mutableListOf<String>()
        try {
            L06AuthorizationGate(L06DefaultVerification::forObservedPrompt).authorizeThen(
                "password:", true, true, 2L, 2L,
                FakeShellPort(manualEvents, listOf("password:")),
                suppliedVerification = charArrayOf('b', 'a', 'd')
            ) { uploadCount++ }
            throw AssertionError("Expected rejected manual verification")
        } catch (_: AdbVerificationRejectedException) { }
        assertEquals(listOf("verification"), manualEvents)
        assertEquals(0, uploadCount)
    }

    @Test
    fun verificationInputOverridesBuiltInCandidateWithoutCallingDefaultProvider() {
        var defaultWasRequested = false
        val events = mutableListOf<String>()
        L06AuthorizationGate {
            defaultWasRequested = true
            L06DefaultVerification.forObservedPrompt(it)
        }.authorize(
            "password:", true, true, 1L, 1L,
            FakeShellPort(events, listOf("accepted", "marker:0")),
            suppliedVerification = charArrayOf('u', 's', 'e', 'r')
        )

        assertFalse(defaultWasRequested)
        assertEquals(listOf("verification", "proof"), events)
    }

    @Test
    fun badManualVerificationFailsBeforeUploadAndDoesNotLeak() {
        val events = mutableListOf<String>()
        val verification = charArrayOf('s', 'a', 'f', 'e')
        val port = FakeShellPort(events, listOf("password:"))
        try {
            L06AuthorizationGate { charArrayOf('d', 'e', 'f', 'a', 'u', 'l', 't') }
                .authorize("password:", true, true, 1L, 1L, port, suppliedVerification = verification)
            throw AssertionError("Expected rejected verification")
        } catch (_: AdbVerificationRejectedException) { }
        assertEquals(listOf("verification"), events)
        assertFalse(events.contains("push"))
        assertTrue(verification.all { it == '\u0000' })
    }

    @Test
    fun disconnectedOrUnselectedSessionCannotUseVerificationCandidate() {
        listOf(false to true, true to false).forEach { (selected, connected) ->
            val events = mutableListOf<String>()
            try {
                L06AuthorizationGate { null }.authorize("password:", selected, connected, 1L, 1L, FakeShellPort(events, emptyList()))
                throw AssertionError("Expected session rejection")
            } catch (_: IllegalStateException) { }
            assertTrue(events.isEmpty())
        }
    }

    @Test
    fun pairingServiceCannotBeUsedForConnectOrInstall() {
        val pairing = AdbEndpoint("192.0.2.8", 37123, AdbServiceKind.PAIRING)
        assertNull(AdbNetworkPolicy.connectTarget(pairing, pairing))
        try {
            pairing.validateConnectTarget()
            throw AssertionError("Expected pairing port rejection")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun pairingEntryRequiresStandardModeSelectedPairingServiceAndMatchingNetwork() {
        val current = network(1, true, "192.0.2.3/24")
        val other = network(2, false, "198.51.100.5/24")
        val pairing = AdbEndpoint("192.0.2.8", 37123, AdbServiceKind.PAIRING, networkId = current.id)

        assertEquals("输入配对码", AdbPairingEntryPolicy.BUTTON_LABEL)
        assertEquals("配对", AdbPairingEntryPolicy.CONFIRM_LABEL)
        assertTrue(AdbPairingEntryPolicy.canOpen(AdbMode.STANDARD, pairing, pairing, listOf(current), false))
        assertFalse(AdbPairingEntryPolicy.canOpen(AdbMode.STANDARD, pairing, null, listOf(current), false))
        assertFalse(AdbPairingEntryPolicy.canOpen(AdbMode.STANDARD, pairing, pairing, listOf(other), true))
        assertFalse(AdbPairingEntryPolicy.canOpen(AdbMode.L06_COMPATIBLE, pairing, pairing, listOf(current), false))
        assertFalse(AdbPairingEntryPolicy.canOpen(AdbMode.STANDARD, pairing.copy(kind = AdbServiceKind.TLS_CONNECT), pairing, listOf(current), false))
    }

    @Test
    fun pairingButtonAndPositiveActionRemainConnectedToTheDialogFlow() {
        val source = File("src/main/java/dev/deepal/toolbox/tools/AdbInstallPage.kt").readText()

        assertTrue(source.contains("pairButton = context.toolButton(AdbPairingEntryPolicy.BUTTON_LABEL, Glyph.WIFI, ButtonStyle.OUTLINED) { showPairingDialog() }"))
        assertTrue(source.contains(".setPositiveButton(AdbPairingEntryPolicy.CONFIRM_LABEL, null)"))
        assertTrue(source.contains("dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener"))
        assertTrue(source.contains("adbInstaller.pair(endpoint, code, searchAllConnectedNetworks)"))
    }

    @Test
    fun oldAndroidDiscoveryScopeIsExplicitlyLimitedToCurrentNetwork() {
        val current = network(1, true)
        val other = network(2, false, "198.51.100.5/24")
        assertEquals(listOf(current), AdbNetworkPolicy.discoverableNetworks(listOf(current, other), true, false))
        assertEquals(listOf(current, other), AdbNetworkPolicy.discoverableNetworks(listOf(current, other), true, true))
    }

    @Test
    fun subnetScannerGenerates253TargetsForSlash24AndExcludesOwnAndBoundaryIps() {
        val targets = AdbSubnetScannerPolicy.ipv4TargetsFor(AdbLocalAddress("192.168.43.100", 24))
        assertEquals(253, targets.size)
        assertEquals("192.168.43.1", targets.first())
        assertEquals("192.168.43.254", targets.last())
        assertFalse(targets.contains("192.168.43.0"))
        assertFalse(targets.contains("192.168.43.255"))
        assertFalse(targets.contains("192.168.43.100"))
    }

    @Test
    fun subnetScannerCapsWidePrefixesToLocalSlash24AndHandlesPointToPoint() {
        val wide16 = AdbSubnetScannerPolicy.ipv4TargetsFor(AdbLocalAddress("172.16.12.9", 16))
        val wide20 = AdbSubnetScannerPolicy.ipv4TargetsFor(AdbLocalAddress("10.10.5.7", 20))
        assertEquals(253, wide16.size)
        assertTrue(wide16.all { it.startsWith("172.16.12.") })
        assertFalse(wide16.contains("172.16.12.9"))
        assertEquals(253, wide20.size)
        assertTrue(wide20.all { it.startsWith("10.10.5.") })
        assertEquals(listOf("192.168.1.1"), AdbSubnetScannerPolicy.ipv4TargetsFor(AdbLocalAddress("192.168.1.0", 31)))
        assertTrue(AdbSubnetScannerPolicy.ipv4TargetsFor(AdbLocalAddress("192.168.1.9", 32)).isEmpty())
        assertTrue(AdbSubnetScannerPolicy.ipv4TargetsFor(AdbLocalAddress("169.254.1.2", 16)).isEmpty())
    }

    @Test
    fun localInterfaceFilterAcceptsHotspotAndLanAndRejectsCellularAndVpn() {
        listOf("ap0", "softap0", "swlan0", "wlan0", "wlan1", "eth0", "rndis0").forEach { name ->
            assertTrue("Expected $name to be accepted", AdbLocalInterfaceFilter.isHotspotOrLanInterface(name))
        }
        listOf("", "lo", "rmnet_data0", "ccmni0", "pdp0", "clat4", "tun0", "tap0", "ppp0", "ipsec0", "dummy0").forEach { name ->
            assertFalse("Expected $name to be rejected", AdbLocalInterfaceFilter.isHotspotOrLanInterface(name))
        }
    }

    @Test
    fun lanPortScannerFindsOpenLoopbackPortAndReportsIncrementalProgress() {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { openServer ->
            val lan = network(-1005L, true, "192.168.43.1/24").copy(isSystemNetwork = false, isHotspot = true)
            val targets = listOf(
                AdbScanTarget("192.168.43.10", openServer.localPort, lan),
                AdbScanTarget("192.168.43.11", openServer.localPort, lan),
                AdbScanTarget("192.168.43.12", openServer.localPort, lan)
            )
            val updates = CopyOnWriteArrayList<Triple<Int, Int, AdbEndpoint?>>()
            val scanner = AdbLanPortScanner(
                probe = { target, _, sockets ->
                    if (target.host != "192.168.43.11") {
                        false
                    } else {
                        Socket().use { client ->
                            sockets += client
                            try {
                                client.connect(java.net.InetSocketAddress("127.0.0.1", target.port), 500)
                                true
                            } finally {
                                sockets.remove(client)
                            }
                        }
                    }
                },
                concurrency = 2,
                socketTimeoutMs = 300
            )
            val found = scanner.scan(targets, totalTimeoutMs = 3_000) { scanned, total, endpoint ->
                updates += Triple(scanned, total, endpoint)
            }
            assertEquals(1, found.size)
            assertEquals("192.168.43.11", found.single().host)
            assertEquals(openServer.localPort, found.single().port)
            assertEquals(AdbServiceKind.LEGACY, found.single().kind)
            assertEquals(-1005L, found.single().networkId)
            assertTrue(updates.any { it.third?.host == "192.168.43.11" })
            assertEquals(3, updates.maxOf { it.first })
            assertTrue(updates.all { it.second == 3 })
        }
    }

    @Test
    fun lanPortScannerInterruptStopsImmediatelyAndClosesActiveSockets() {
        val lan = network(1L, true, "192.168.43.1/24")
        val targets = listOf(AdbScanTarget("192.168.43.20", 5555, lan))
        val entered = CountDownLatch(1)
        val probeClosed = CountDownLatch(1)
        val interrupted = AtomicReference<Throwable?>()
        val scanner = AdbLanPortScanner(
            probe = { _, _, sockets ->
                val fakeSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { ss ->
                    Socket("127.0.0.1", ss.localPort)
                }
                sockets += fakeSocket
                entered.countDown()
                try {
                    while (!fakeSocket.isClosed) Thread.sleep(20)
                    false
                } catch (_: InterruptedException) {
                    false
                } finally {
                    sockets.remove(fakeSocket)
                    runCatching { fakeSocket.close() }
                    probeClosed.countDown()
                }
            },
            concurrency = 1,
            socketTimeoutMs = 5_000
        )
        val worker = Thread {
            try {
                scanner.scan(targets, totalTimeoutMs = 10_000) { _, _, _ -> }
            } catch (error: Throwable) {
                interrupted.set(error)
            }
        }.apply { start() }

        assertTrue(entered.await(2, TimeUnit.SECONDS))
        worker.interrupt()
        worker.join(2_000)

        assertFalse(worker.isAlive)
        assertTrue(interrupted.get() is InterruptedException)
        assertTrue(probeClosed.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun hotspotNonSystemNetworkSupportsRoutingSelectionAndLocalBindResolution() {
        val hotspot = AdbLanNetwork(
            id = -1007L,
            interfaceIndex = 7,
            name = "ap0",
            addresses = listOf(AdbLocalAddress("192.168.43.1", 24)),
            isCurrent = true,
            isSystemNetwork = false,
            isHotspot = true
        )
        val otherWifi = network(25L, false, "10.0.0.2/24")
        val selected = AdbNetworkPolicy.manualEndpoint("192.168.43.88", 5555, AdbServiceKind.LEGACY, listOf(hotspot, otherWifi))
        assertEquals(-1007L, selected.networkId)
        assertTrue(AdbNetworkPolicy.candidateBelongsTo(selected, listOf(hotspot, otherWifi), allConnected = true))
        assertEquals(-1007L, AdbNetworkRoutePolicy.selectedNetworkId(selected, listOf(otherWifi.id, hotspot.id)))
        val bindAddress = AdbNetworkPolicy.localBindAddress(hotspot, InetAddress.getByName("192.168.43.88"))
        assertEquals("192.168.43.1", bindAddress?.hostAddress)
    }

    @Test
    fun mergeDiscoveredEndpointsDeduplicatesAndPrefersMdnsDeviceName() {
        val scanned = AdbEndpoint("192.168.43.12", 5555, AdbServiceKind.LEGACY, "局域网 ADB 设备", 3, 1L)
        val mdnsNamed = AdbEndpoint("192.168.43.12", 5555, AdbServiceKind.LEGACY, "L06-Car-HeadUnit", 3, 1L)
        val earlierIp = AdbEndpoint("192.168.43.9", 5555, AdbServiceKind.LEGACY, "局域网 ADB 设备", 3, 1L)

        val merged = AdbNetworkPolicy.mergeDiscoveredEndpoints(listOf(scanned, mdnsNamed, earlierIp))
        assertEquals(2, merged.size)
        assertEquals("192.168.43.9", merged[0].host)
        assertEquals("192.168.43.12", merged[1].host)
        assertEquals("L06-Car-HeadUnit", merged[1].name)
    }

    @Test
    fun networkSummaryDescribesSubnetKindAndDiagnosticsStayRedacted() {
        val wifi = AdbLanNetwork(10L, 4, "wlan0", listOf(AdbLocalAddress("192.168.43.55", 24)), isCurrent = true)
        val hotspot = AdbLanNetwork(-1008L, 8, "ap0", listOf(AdbLocalAddress("192.168.137.1", 24)), isCurrent = false, isSystemNetwork = false, isHotspot = true)

        assertEquals("192.168.43.0/24（Wi-Fi）", AdbNetworkPolicy.describeNetworks(listOf(wifi, hotspot), allConnected = false))
        assertEquals(
            "192.168.43.0/24（Wi-Fi）、192.168.137.0/24（个人热点）",
            AdbNetworkPolicy.describeNetworks(listOf(wifi, hotspot), allConnected = true)
        )
        assertEquals("未检测到已连接的 Wi-Fi、以太网或个人热点", AdbNetworkPolicy.describeNetworks(emptyList(), allConnected = false))

        val diag = AdbDiagnosticRecord("discovery", "success", "current_network", 1, 1850).format()
        assertFalse(diag.contains("192.168"))
        assertFalse(diag.contains("ap0"))
        assertFalse(diag.contains("L06-Car"))
    }

    @Test
    fun adbInstallPageUsesStreamlinedDirectAndPairingUiWithBackgroundValidation() {
        val source = File("src/main/java/dev/deepal/toolbox/tools/AdbInstallPage.kt").readText()
        assertTrue(source.contains("AdbInstaller(activity, initialMode = AdbMode.L06_COMPATIBLE)"))
        assertTrue(source.contains("listOf(\"直连\", \"配对\")"))
        val searchButton = "searchButton = context.toolButton(defaultSearchButtonLabel(modeCompatible), Glyph.SEARCH, ButtonStyle.TONAL) {"
        assertTrue(source.substringAfter(searchButton, "").trimStart().startsWith("onSearchButtonClick()"))
        assertTrue(source.contains("searchSpinner = context.circularProgress("))
        assertTrue(source.contains("searchProgressBar = context.progress("))
        assertTrue(source.contains("manualRow = context.addToolRow(destinations,"))
        assertTrue(source.contains("context.caption(\"手动输入地址\","))
        assertTrue(source.contains("manualHint, Glyph.TUNE, last = true) { toggleManualPanel() }"))
        assertTrue(source.contains("private val searchAllConnectedNetworks = true"))
        assertTrue(source.contains("runInterruptible(IO)"))
        assertTrue(source.contains("adbInstaller.endpointBelongsToSelectedNetwork(endpoint, searchAllConnectedNetworks)"))
        assertFalse(source.contains("pairingHostInput"))
        assertFalse(source.contains("allNetworksSwitch"))
        assertFalse(source.contains("无线调试服务（\${candidateEndpoints.size}）"))
    }

    @Test
    fun pureMemoryIpLiteralParserHandlesCompressedAndMappedIpv6WithoutDns() {
        assertEquals("0:0:0:0:0:0:0:0", AdbIpLiteralParser.parseNumeric("::")?.hostAddress)
        assertEquals("0:0:0:0:0:0:0:1", AdbIpLiteralParser.parseNumeric("[::1]")?.hostAddress)
        assertEquals(
            "fe80:0:0:0:989e:f8ff:fe3d:7fe5",
            AdbIpLiteralParser.parseNumeric("fe80::989e:f8ff:fe3d:7fe5")?.hostAddress
        )
        val embedded = AdbIpLiteralParser.parseNumeric("::ffff:192.0.2.1")
        assertTrue(embedded is java.net.Inet4Address || embedded is Inet6Address)
        val rawV6 = AdbIpLiteralParser.parseIpv6Bytes("::ffff:192.0.2.1")!!
        assertEquals(16, rawV6.size)
        assertEquals("2408:8421:6480:7d35::", AdbIpLiteralParser.formatIpv6(AdbIpLiteralParser.parseIpv6Bytes("2408:8421:6480:7d35:0:0:0:0")!!))
        assertEquals("::1", AdbIpLiteralParser.formatIpv6(AdbIpLiteralParser.parseIpv6Bytes("0:0:0:0:0:0:0:1")!!))
        assertEquals("::", AdbIpLiteralParser.formatIpv6(ByteArray(16)))
        assertNull(AdbIpLiteralParser.parseIpv6Bytes("2408::8421::1"))
        assertNull(AdbIpLiteralParser.parseIpv6Bytes("2408:::1"))
        assertNull(AdbIpLiteralParser.parseIpv6Bytes("1:2:3:4:5:6:7:8:9"))
        assertNull(AdbIpLiteralParser.parseIpv6Bytes("1:2:3:4:5:6:7"))
        assertNull(AdbIpLiteralParser.parseNumeric("device.local"))
    }

    @Test
    fun l06Ipv6GlobalAddressBelongsToPhoneSlash64NetworkAndResolvesInstallCheck() {
        val phoneWifi = AdbLanNetwork(
            id = 100L,
            interfaceIndex = 12,
            name = "wlan0",
            addresses = listOf(
                AdbLocalAddress("192.168.1.50", 24),
                AdbLocalAddress("fe80::677d:7d4d:9feb:f9c5%12", 64),
                AdbLocalAddress("2408:8421:6480:7d35:fff9:1017:65f0:bed", 64)
            ),
            isCurrent = true
        )
        val endpoint = AdbNetworkPolicy.manualEndpoint(
            "2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5",
            5555,
            AdbServiceKind.LEGACY,
            listOf(phoneWifi)
        )
        assertEquals(100L, endpoint.networkId)
        assertEquals(12, endpoint.interfaceIndex)
        assertEquals("[2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5]:5555", endpoint.address)
        assertTrue(AdbNetworkPolicy.candidateBelongsTo(endpoint, listOf(phoneWifi), allConnected = true))
        assertEquals(100L, AdbNetworkRoutePolicy.selectedNetworkId(endpoint, listOf(phoneWifi.id)))
    }

    @Test
    fun ipv6DiscoveryDerivesGlobalSlash64TargetFromLinkLocalPeerAndExcludesSelf() {
        val phoneWifi = AdbLanNetwork(
            id = 101L,
            interfaceIndex = 12,
            name = "wlan0",
            addresses = listOf(
                AdbLocalAddress("fe80::677d:7d4d:9feb:f9c5%12", 64),
                AdbLocalAddress("2408:8421:6480:7d35:fff9:1017:65f0:bed", 64)
            ),
            isCurrent = true
        )
        val peerLinkLocal = Inet6Address.getByAddress(
            null, AdbIpLiteralParser.parseIpv6Bytes("fe80::989e:f8ff:fe3d:7fe5")!!, 12
        )
        val selfLinkLocal = Inet6Address.getByAddress(
            null, AdbIpLiteralParser.parseIpv6Bytes("fe80::677d:7d4d:9feb:f9c5")!!, 12
        )
        val selfGlobal = AdbIpLiteralParser.parseNumeric("2408:8421:6480:7d35:fff9:1017:65f0:bed")!!
        val targets = AdbIpv6DiscoveryPolicy.deriveTargets(
            listOf(peerLinkLocal, selfLinkLocal, selfGlobal),
            phoneWifi
        )
        assertEquals(
            listOf("2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5", "fe80::989e:f8ff:fe3d:7fe5%12"),
            targets.map { it.host }
        )
    }

    @Test
    fun mergeDiscoveredEndpointsCombinesSamePeerIpv6PreferringGlobalOverLinkLocal() {
        val linkLocal = AdbEndpoint(
            host = "fe80::989e:f8ff:fe3d:7fe5%12",
            port = 5555,
            kind = AdbServiceKind.LEGACY,
            name = "L06-Car-HeadUnit",
            interfaceIndex = 12,
            networkId = 100L
        )
        val ula = AdbEndpoint(
            host = "fd00::989e:f8ff:fe3d:7fe5",
            port = 5555,
            kind = AdbServiceKind.LEGACY,
            name = "局域网 ADB 设备",
            interfaceIndex = 12,
            networkId = 100L
        )
        val global = AdbEndpoint(
            host = "2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5",
            port = 5555,
            kind = AdbServiceKind.LEGACY,
            name = "局域网 ADB 设备",
            interfaceIndex = 12,
            networkId = 100L
        )
        val otherDeviceLinkLocal = AdbEndpoint(
            host = "fe80::1111:2222:3333:4444%12",
            port = 5555,
            kind = AdbServiceKind.LEGACY,
            name = "局域网 ADB 设备",
            interfaceIndex = 12,
            networkId = 100L
        )
        val merged = AdbNetworkPolicy.mergeDiscoveredEndpoints(listOf(linkLocal, ula, global, otherDeviceLinkLocal))
        assertEquals(2, merged.size)
        val l06 = merged.first { it.name == "L06-Car-HeadUnit" }
        assertEquals("2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5", l06.host)
        assertTrue(merged.any { it.host == "fe80::1111:2222:3333:4444%12" })
    }

    @Test
    fun parseLinuxIpv6NeighborsFiltersStatesInterfacesAndOmitsDevKeyword() {
        val raw = """
            fe80::989e:f8ff:fe3d:7fe5 lladdr aa:bb:cc:dd:ee:ff REACHABLE
            2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5 dev wlan0 lladdr aa:bb:cc:dd:ee:ff STALE
            fe80::1 dev eth0 lladdr 11:22:33:44:55:66 REACHABLE
            fe80::2 FAILED
            fe80::3 INCOMPLETE
            ff02::16 NOARP
        """.trimIndent()
        val parsed = AdbIpv6DiscoveryPolicy.parseLinuxIpv6Neighbors(raw, "wlan0", 12)
        assertEquals(2, parsed.size)
        assertTrue(parsed.any { it.isLinkLocalAddress && it.scopeId == 12 })
        assertTrue(parsed.any { it.hostAddress == "2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5" })
    }

    @Test
    fun hotspotIpv6LinkLocalBindRetainsInterfaceScopeId() {
        val hotspot = AdbLanNetwork(
            id = -1007L,
            interfaceIndex = 7,
            name = "ap0",
            addresses = listOf(AdbLocalAddress("fe80::1%7", 64)),
            isCurrent = true,
            isSystemNetwork = false,
            isHotspot = true
        )
        val target = AdbNetworkPolicy.numericAddress("fe80::989e:f8ff:fe3d:7fe5%7", 7)
        val bindAddr = AdbNetworkPolicy.localBindAddress(hotspot, target) as? Inet6Address
        assertEquals(7, bindAddr?.scopeId)
    }

    @Test
    fun describeNetworksDisplaysIpv6PrefixAndDualStackCleanly() {
        val dualStack = AdbLanNetwork(
            id = 1L,
            interfaceIndex = 4,
            name = "wlan0",
            addresses = listOf(
                AdbLocalAddress("192.168.1.50", 24),
                AdbLocalAddress("2408:8421:6480:7d35:fff9:1017:65f0:bed", 64),
                AdbLocalAddress("fe80::677d:7d4d:9feb:f9c5%4", 64)
            ),
            isCurrent = true
        )
        val ipv6Only = AdbLanNetwork(
            id = 2L,
            interfaceIndex = 5,
            name = "ap0",
            addresses = listOf(AdbLocalAddress("fe80::1%5", 64)),
            isCurrent = false,
            isSystemNetwork = false,
            isHotspot = true
        )
        assertEquals(
            "192.168.1.0/24 · IPv6 2408:8421:6480:7d35::/64（Wi-Fi）",
            AdbNetworkPolicy.describeNetworks(listOf(dualStack), allConnected = false)
        )
        assertEquals(
            "192.168.1.0/24 · IPv6 2408:8421:6480:7d35::/64（Wi-Fi）、IPv6 本地链路（个人热点）",
            AdbNetworkPolicy.describeNetworks(listOf(dualStack, ipv6Only), allConnected = true)
        )
    }

    @Test
    fun localInterfaceFilterAcceptsExtraHotspotNamesAndCgnatPrivateIpv4() {
        listOf("sap0", "tether0", "p2p-wlan0-0").forEach { name ->
            assertTrue("Expected $name to be accepted", AdbLocalInterfaceFilter.isHotspotOrLanInterface(name))
        }
        assertTrue(AdbNetworkPolicy.isPrivateIpv4(AdbIpLiteralParser.parseNumeric("100.64.12.8")!!))
        assertFalse(AdbNetworkPolicy.isPrivateIpv4(AdbIpLiteralParser.parseNumeric("8.8.8.8")!!))
    }

    @Test
    fun diagnosticRecordRedactsAnyAccidentalPunctuationAndPreservesSafeMetrics() {
        val clean = AdbDiagnosticRecord(
            stage = "discovery",
            result = "success",
            mode = "all_connected_l06_compatible",
            count = 1,
            elapsedMs = 1450,
            detail = "ipv4_targets=253 ipv6_targets=2 ipv6_icmp=1"
        ).format()
        assertTrue(clean.contains("ipv4_targets=253 ipv6_targets=2 ipv6_icmp=1"))

        val unsafe = AdbDiagnosticRecord(
            stage = "discovery",
            result = "success",
            mode = "l06_compatible",
            detail = "ip=2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5 192.168.1.1"
        ).format()
        assertFalse(unsafe.contains(":"))
        assertFalse(unsafe.contains("."))
    }

    @Test
    fun filterAndMergeDiscoveredEndpointsFiltersBeforeMergingSamePeer() {
        val phoneWifi = AdbLanNetwork(
            id = 100L,
            interfaceIndex = 12,
            name = "wlan0",
            addresses = listOf(
                AdbLocalAddress("fe80::677d:7d4d:9feb:f9c5%12", 64),
                AdbLocalAddress("2408:8421:6480:7d35:fff9:1017:65f0:bed", 64)
            ),
            isCurrent = true
        )
        val validLinkLocal = AdbEndpoint(
            host = "fe80::989e:f8ff:fe3d:7fe5%12",
            port = 5555,
            kind = AdbServiceKind.LEGACY,
            name = "L06-Car-HeadUnit",
            interfaceIndex = 12,
            networkId = 100L
        )
        val foreignGlobalSameIid = AdbEndpoint(
            host = "2408:9999:0:1:989e:f8ff:fe3d:7fe5",
            port = 5555,
            kind = AdbServiceKind.LEGACY,
            name = "局域网 ADB 设备",
            interfaceIndex = 12,
            networkId = 100L
        )
        val pairingSameIid = validLinkLocal.copy(kind = AdbServiceKind.PAIRING, port = 37123)

        val kept = AdbNetworkPolicy.filterAndMergeDiscoveredEndpoints(
            listOf(foreignGlobalSameIid, validLinkLocal, pairingSameIid),
            listOf(phoneWifi),
            AdbMode.L06_COMPATIBLE
        )
        assertEquals(listOf(validLinkLocal), kept)

        val localGlobalSameIid = foreignGlobalSameIid.copy(host = "2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5")
        val mergedWithGlobal = AdbNetworkPolicy.filterAndMergeDiscoveredEndpoints(
            listOf(localGlobalSameIid, validLinkLocal),
            listOf(phoneWifi),
            AdbMode.L06_COMPATIBLE
        )
        assertEquals(1, mergedWithGlobal.size)
        assertEquals("2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5", mergedWithGlobal.single().host)
        assertEquals("L06-Car-HeadUnit", mergedWithGlobal.single().name)
    }

    @Test
    fun applyOnLinkIpv6RoutesPromotesMatchedSlash128WithoutGuessing() {
        val localAddresses = listOf(
            AdbLocalAddress("192.168.1.50", 24),
            AdbLocalAddress("fe80::677d:7d4d:9feb:f9c5%12", 64),
            AdbLocalAddress("2408:8421:6480:7d35:fff9:1017:65f0:bed", 128)
        )
        val matchingRoute = listOf(AdbLocalAddress("2408:8421:6480:7d35::", 64))
        val promoted = AdbIpv6DiscoveryPolicy.applyOnLinkIpv6Routes(localAddresses, matchingRoute)
        assertEquals(64, promoted[2].prefixLength)

        val promotedNet = AdbLanNetwork(100L, 12, "wlan0", promoted, isCurrent = true)
        val peerLinkLocal = Inet6Address.getByAddress(
            null, AdbIpLiteralParser.parseIpv6Bytes("fe80::989e:f8ff:fe3d:7fe5")!!, 12
        )
        val derived = AdbIpv6DiscoveryPolicy.deriveTargets(listOf(peerLinkLocal), promotedNet)
        assertTrue(derived.any { it.host == "2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5" })
        val carGlobal = AdbEndpoint("2408:8421:6480:7d35:989e:f8ff:fe3d:7fe5", 5555, AdbServiceKind.LEGACY, interfaceIndex = 12, networkId = 100L)
        assertTrue(AdbNetworkPolicy.candidateBelongsTo(carGlobal, listOf(promotedNet), allConnected = true))

        val unpromoted = AdbIpv6DiscoveryPolicy.applyOnLinkIpv6Routes(
            localAddresses,
            listOf(
                AdbLocalAddress("::", 0),
                AdbLocalAddress("2408:8421::", 32),
                AdbLocalAddress("2408:8421:6480:9999::", 64)
            )
        )
        assertEquals(128, unpromoted[2].prefixLength)
        val unpromotedNet = AdbLanNetwork(100L, 12, "wlan0", unpromoted, isCurrent = true)
        assertFalse(AdbNetworkPolicy.candidateBelongsTo(carGlobal, listOf(unpromotedNet), allConnected = true))

        val existingSlash64 = listOf(
            AdbLocalAddress("fe80::677d:7d4d:9feb:f9c5%12", 64),
            AdbLocalAddress("2408:8421:6480:7d35:fff9:1017:65f0:bed", 64)
        )
        val routesWithWider = listOf(
            AdbLocalAddress("2408:8421:6480::", 48),
            AdbLocalAddress("2408:8421:6480:7d35::", 64)
        )
        val keptSlash64 = AdbIpv6DiscoveryPolicy.applyOnLinkIpv6Routes(existingSlash64, routesWithWider)
        assertEquals(64, keptSlash64[1].prefixLength)
        val otherSlash64Car = AdbEndpoint("2408:8421:6480:9999:989e:f8ff:fe3d:7fe5", 5555, AdbServiceKind.LEGACY, interfaceIndex = 12, networkId = 100L)
        assertFalse(AdbNetworkPolicy.candidateBelongsTo(otherSlash64Car, listOf(AdbLanNetwork(100L, 12, "wlan0", keptSlash64, true)), allConnected = true))

        val rejectedWideFor128 = AdbIpv6DiscoveryPolicy.applyOnLinkIpv6Routes(
            localAddresses,
            listOf(AdbLocalAddress("2408:8421:6480::", 48), AdbLocalAddress("2408:8421:6480:7d00::", 56))
        )
        assertEquals(128, rejectedWideFor128[2].prefixLength)

        val specific96 = AdbIpv6DiscoveryPolicy.applyOnLinkIpv6Routes(
            localAddresses,
            listOf(
                AdbLocalAddress("2408:8421:6480:7d35::", 64),
                AdbLocalAddress("2408:8421:6480:7d35:fff9:1017::", 96)
            )
        )
        assertEquals(96, specific96[2].prefixLength)
    }

    @Test
    fun describeLocalIpv6CapabilityReportsFixedTokensWithoutSensitiveData() {
        val v4Only = AdbLanNetwork(1L, 12, "wlan0", listOf(AdbLocalAddress("192.168.1.50", 24)), true)
        val llOnly = AdbLanNetwork(2L, 12, "wlan0", listOf(AdbLocalAddress("fe80::2%12", 64)), true)
        val gua64 = AdbLanNetwork(3L, 12, "wlan0", listOf(
            AdbLocalAddress("2408:8421:6480:7d35::1", 64),
            AdbLocalAddress("fe80::2%12", 64)
        ), true)
        val gua128 = AdbLanNetwork(4L, 12, "wlan0", listOf(
            AdbLocalAddress("2408:8421:6480:7d35::1", 128),
            AdbLocalAddress("fe80::2%12", 64)
        ), true)
        val ula = AdbLanNetwork(5L, 12, "wlan0", listOf(
            AdbLocalAddress("fd00:1234::1", 64),
            AdbLocalAddress("fe80::2%12", 64)
        ), true)

        assertEquals("none", AdbIpv6DiscoveryPolicy.describeLocalIpv6Capability(emptyList()))
        assertEquals("none", AdbIpv6DiscoveryPolicy.describeLocalIpv6Capability(listOf(v4Only)))
        assertEquals("ll", AdbIpv6DiscoveryPolicy.describeLocalIpv6Capability(listOf(llOnly)))
        assertEquals("gua64_ll", AdbIpv6DiscoveryPolicy.describeLocalIpv6Capability(listOf(gua64)))
        assertEquals("gua128_ll", AdbIpv6DiscoveryPolicy.describeLocalIpv6Capability(listOf(gua128)))
        assertEquals("ula_ll", AdbIpv6DiscoveryPolicy.describeLocalIpv6Capability(listOf(ula))).also {
            listOf(gua64, gua128, ula).forEach { net ->
                val summary = AdbIpv6DiscoveryPolicy.describeLocalIpv6Capability(listOf(net))
                assertFalse(summary.contains(":"))
                assertFalse(summary.contains("."))
                assertFalse(summary.contains("wlan"))
            }
        }
    }

    @Test
    fun diagnosticRecordPreservesDetailedMetricsBeyond120CharsWhileRedactingPunctuation() {
        val longSafeDetail = "nets=2 v6_loc=gua64_gua128_ll v4_t=253 v6_t=128 icmp=3_ok mcast=2_sock_eprotonosupport neigh=1_timeout raw_v4=1 raw_v6=2 kept_v4=1 check_a=ok check_b=ok check_c=ok check_d=ok check_e=ok kept_v6=1"
        assertTrue(longSafeDetail.length in 180..210)
        val formatted = AdbDiagnosticRecord("discovery", "success", "current_network_l06_compatible", 2, 1650, detail = longSafeDetail).format()
        assertTrue(formatted.length > 240)
        assertTrue(formatted.contains("kept_v6=1"))

        val redacted = AdbDiagnosticRecord("discovery", "failure", "l06_compatible", detail = "addr=fe80::1%12/64 path=D:\\secret").format()
        assertFalse(redacted.contains(":"))
        assertFalse(redacted.contains("/"))
        assertFalse(redacted.contains("\\"))
        assertFalse(redacted.contains("."))

        val jsonLine = ToolboxDiagnostics.formatEventLine("adb", "discovery", DiagnosticResult.SUCCESS, formatted, null)!!
        val jsonObj = org.json.JSONObject(jsonLine.trim())
        assertEquals("adb", jsonObj.getString("module"))
        assertEquals("discovery", jsonObj.getString("stage"))
        val jsonDetail = jsonObj.getString("detail")
        assertTrue(jsonDetail.length > 240)
        assertTrue(jsonDetail.contains("kept_v6=1"))

        val sensitiveInput = "nets=1 token=ghp_123456789012345678901234567890 addr=2408:8421:6480:7d35::1 path=D:\\private\\secret.key"
        val formattedSensitive = AdbDiagnosticRecord("discovery", "failure", "l06_compatible", detail = sensitiveInput).format()
        listOf(":", ".", "/", "\\", "%").forEach { punct ->
            assertFalse(punct, formattedSensitive.contains(punct))
        }
        val redactedDirectLine = ToolboxDiagnostics.formatEventLine("adb", "discovery", DiagnosticResult.FAILURE, sensitiveInput, null)!!
        val redactedDirectDetail = org.json.JSONObject(redactedDirectLine.trim()).getString("detail")
        listOf("ghp_123456789012345678901234567890", "D:\\private\\secret.key").forEach { secret ->
            assertFalse(secret, redactedDirectDetail.contains(secret))
        }
        val redactedFormattedLine = ToolboxDiagnostics.formatEventLine("adb", "discovery", DiagnosticResult.FAILURE, formattedSensitive, null)!!
        val redactedFormattedDetail = org.json.JSONObject(redactedFormattedLine.trim()).getString("detail")
        listOf("ghp_123456789012345678901234567890", ":", ".", "/", "\\", "%").forEach { secret ->
            assertFalse(secret, redactedFormattedDetail.contains(secret))
        }
    }

    @Test
    fun ipv6ChannelStatusSummaryPreservesFailuresAndCancelOutcomes() {
        assertEquals("skip", AdbIpv6DiscoveryPolicy.summarizeChannelStatus(emptyList()))
        assertEquals("skip", AdbIpv6DiscoveryPolicy.summarizeChannelStatus(listOf("skip", "skip")))
        assertEquals("ok", AdbIpv6DiscoveryPolicy.summarizeChannelStatus(listOf("ok", "skip")))
        assertEquals("ok", AdbIpv6DiscoveryPolicy.summarizeChannelStatus(listOf("ok", "ok")))
        assertEquals("send_eacces", AdbIpv6DiscoveryPolicy.summarizeChannelStatus(listOf("send_eacces", "skip")))
        assertEquals("partial_send_eacces", AdbIpv6DiscoveryPolicy.summarizeChannelStatus(listOf("ok", "send_eacces")))
        assertEquals(
            "partial_send_eacces",
            AdbIpv6DiscoveryPolicy.summarizeChannelStatus(listOf("ok", "partial_send_eacces"))
        )

        assertEquals(
            "skip",
            AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
                hasPeers = false,
                cancelled = true,
                recvErrorToken = null
            )
        )
        assertEquals(
            "skip",
            AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
                hasPeers = false,
                cancelled = true,
                recvErrorToken = "recv_sock_err",
                pollError = true
            )
        )
        assertEquals(
            "recv_sock_err",
            AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
                hasPeers = false,
                cancelled = false,
                recvErrorToken = "recv_sock_err"
            )
        )
        assertEquals(
            "recv_poll_err",
            AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
                hasPeers = false,
                cancelled = false,
                recvErrorToken = null,
                pollError = true
            )
        )
        assertEquals(
            "ok",
            AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
                hasPeers = false,
                cancelled = false,
                recvErrorToken = null
            )
        )
        assertEquals(
            "ok",
            AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
                hasPeers = true,
                cancelled = true,
                recvErrorToken = "recv_sock_err"
            )
        )

        assertEquals("skip", AdbIpv6DiscoveryPolicy.resolveWaitTimeoutStatus(cancelled = true))
        assertEquals("timeout", AdbIpv6DiscoveryPolicy.resolveWaitTimeoutStatus(cancelled = false))
    }

    @Test
    fun udpDiscoveryProbeHandlesConcurrentCancelAndReceiveErrorsWithoutThrowing() {
        val loopback = InetAddress.getLoopbackAddress()

        // A: soTimeout 设置前已被 cancel() 关闭，直接返回 skip 且清理登记
        DatagramSocket(0, loopback).use { sinkA ->
            val preClosed = DatagramSocket(0, loopback).apply { close() }
            val activeA = ConcurrentHashMap.newKeySet<DatagramSocket>()
            val cancelledA = AtomicBoolean(true)
            val statusA = runUdpDiscoveryProbe(
                socket = preClosed,
                activeSockets = activeA,
                cancelled = cancelledA,
                targetAddress = loopback,
                port = sinkA.localPort,
                payloads = listOf(byteArrayOf(1)),
                windowMs = 500L,
                onPacketReceived = { false }
            )
            assertEquals("skip", statusA)
            assertTrue(activeA.isEmpty())
        }

        // B: 接收阻塞中并发 cancel()，提前唤醒并统一返回 skip（不抛异常、不误报 ok）
        DatagramSocket(0, loopback).use { sinkB ->
            sinkB.soTimeout = 1_000
            val activeB = ConcurrentHashMap.newKeySet<DatagramSocket>()
            val cancelledB = AtomicBoolean(false)
            val probeSockB = DatagramSocket(0, loopback)
            val threadErrorB = AtomicReference<Throwable?>(null)
            val cancelThread = Thread {
                try {
                    val buf = ByteArray(64)
                    sinkB.receive(DatagramPacket(buf, buf.size))
                    Thread.sleep(30)
                    cancelledB.set(true)
                    activeB.forEach { runCatching { it.close() } }
                } catch (error: Throwable) {
                    threadErrorB.set(error)
                }
            }.apply { isDaemon = true; start() }

            val startedAt = System.nanoTime()
            val statusB = runUdpDiscoveryProbe(
                socket = probeSockB,
                activeSockets = activeB,
                cancelled = cancelledB,
                targetAddress = loopback,
                port = sinkB.localPort,
                payloads = listOf(byteArrayOf(2)),
                windowMs = 1_500L,
                onPacketReceived = { false }
            )
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            cancelThread.join(1_000)
            assertFalse(cancelThread.isAlive)
            assertNull(threadErrorB.get())
            assertEquals("skip", statusB)
            assertTrue("expected early exit on cancel, elapsedMs=$elapsedMs", elapsedMs < 1_000L)
            assertTrue(activeB.isEmpty())
        }

        // C: 接收阻塞中发生非取消 SocketException，退出并返回 recv_sock_err（不吞异常、不误报 ok）
        DatagramSocket(0, loopback).use { sinkC ->
            sinkC.soTimeout = 1_000
            val activeC = ConcurrentHashMap.newKeySet<DatagramSocket>()
            val cancelledC = AtomicBoolean(false)
            val probeSockC = DatagramSocket(0, loopback)
            val threadErrorC = AtomicReference<Throwable?>(null)
            val closeThread = Thread {
                try {
                    val buf = ByteArray(64)
                    sinkC.receive(DatagramPacket(buf, buf.size))
                    Thread.sleep(30)
                    activeC.forEach { runCatching { it.close() } }
                } catch (error: Throwable) {
                    threadErrorC.set(error)
                }
            }.apply { isDaemon = true; start() }

            val startedAt = System.nanoTime()
            val statusC = runUdpDiscoveryProbe(
                socket = probeSockC,
                activeSockets = activeC,
                cancelled = cancelledC,
                targetAddress = loopback,
                port = sinkC.localPort,
                payloads = listOf(byteArrayOf(3)),
                windowMs = 1_500L,
                onPacketReceived = { false }
            )
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            closeThread.join(1_000)
            assertFalse(closeThread.isAlive)
            assertNull(threadErrorC.get())
            assertEquals("recv_sock_err", statusC)
            assertTrue("expected early exit on socket close, elapsedMs=$elapsedMs", elapsedMs < 1_000L)
            assertTrue(activeC.isEmpty())
        }

        // D: 正常静音端口跑满短窗口（仅 SocketTimeoutException），返回 ok 且清理登记
        DatagramSocket(0, loopback).use { sinkD ->
            val activeD = ConcurrentHashMap.newKeySet<DatagramSocket>()
            val cancelledD = AtomicBoolean(false)
            val probeSockD = DatagramSocket(0, loopback)
            val statusD = runUdpDiscoveryProbe(
                socket = probeSockD,
                activeSockets = activeD,
                cancelled = cancelledD,
                targetAddress = loopback,
                port = sinkD.localPort,
                payloads = listOf(byteArrayOf(4)),
                windowMs = 180L,
                onPacketReceived = { false }
            )
            assertEquals("ok", statusD)
            assertTrue(activeD.isEmpty())
        }
    }

    @Test
    fun adbVerificationAndPairingDialogsUseMaterialPaddingAndWindowFit() {
        val source = File("src/main/java/dev/deepal/toolbox/tools/AdbInstallPage.kt").readText()
        assertTrue(source.contains("private fun buildDialogInputView("))
        assertTrue(source.contains("dialogPreferredPadding"))
        assertTrue(source.contains("dp(24f)"))
        assertTrue(source.contains("dp(12f)"))

        val pairingSection = source.substringAfter("private fun openVerifiedPairingDialog(")
            .substringBefore("private fun installRemoteApk(")
        assertTrue(pairingSection.contains("buildDialogInputView("))
        assertTrue(pairingSection.contains("activity.fitDialogWindow(dialog)"))
        assertTrue(pairingSection.contains("\"pairing_dialog\""))

        val verificationSection = source.substringAfter("AdbVerificationRequiredException")
            .substringBefore("private suspend fun retryRemoteInstall(")
        assertTrue(verificationSection.contains("buildDialogInputView("))
        assertTrue(verificationSection.contains("activity.fitDialogWindow(verificationDialog)"))
        assertTrue(verificationSection.contains("\"verification_dialog\""))
    }

    @Test
    fun everyAdbInstallPageCreationRequiresDetectedDeviceRole() {
        val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
        val source = sources.joinToString("\n") { it.readText() }
        assertTrue("所有安装页创建点必须直接使用真实设备身份，且构造参数必须保持必填", isAdbInstallSourceSafe(source))
    }

    @Test
    fun quickCarInstallRejectsVehicleBeforeStartingAndHidesItsEntry() {
        val page = File("src/main/java/dev/deepal/toolbox/tools/AdbInstallPage.kt").readText()
        assertTrue("快捷安装必须在函数体第一条语句处按设备身份拒绝，且拒绝路径要记诊断并立即返回",
            quickInstallGuardIsFirstAndComplete(page))
        assertTrue(page.contains("if (allowQuickCarInstall && !localDestination && !quickMode)"))
    }

    @Test
    fun quickCarInstallSourceGateRejectsKnownBypasses() {
        val guardedConstructor = """
            class AdbInstallPage(private val allowQuickCarInstall: Boolean, val activity: Any)
            fun create() = AdbInstallPage(factory(this, nested()), allowQuickCarInstall = isPhoneQuickInstallEligible())
        """.trimIndent()
        val commentFake = """
            class AdbInstallPage(private val allowQuickCarInstall: Boolean, val activity: Any)
            // AdbInstallPage(this, allowQuickCarInstall = isPhoneQuickInstallEligible())
        """.trimIndent()
        val stringFake = """
            class AdbInstallPage(private val allowQuickCarInstall: Boolean, val activity: Any)
            val sample = "AdbInstallPage(this, allowQuickCarInstall = isPhoneQuickInstallEligible())"
        """.trimIndent()
        val shortCircuit = """
            class AdbInstallPage(private val allowQuickCarInstall: Boolean, val activity: Any)
            fun create() = AdbInstallPage(this, allowQuickCarInstall = isPhoneQuickInstallEligible() || true)
        """.trimIndent()
        val variableBypass = """
            class AdbInstallPage(private val allowQuickCarInstall: Boolean, val activity: Any)
            fun create() {
                val allow = true
                AdbInstallPage(this, allowQuickCarInstall = allow)
            }
        """.trimIndent()
        val defaultedMarker = """
            class AdbInstallPage(private val allowQuickCarInstall: Boolean = true, val activity: Any)
            fun create() = AdbInstallPage(this, allowQuickCarInstall = isPhoneQuickInstallEligible())
        """.trimIndent()

        assertTrue("合法的直接检测调用应通过", isAdbInstallSourceSafe(guardedConstructor))
        assertFalse("注释中的假构造调用不得满足创建点门禁", isAdbInstallSourceSafe(commentFake))
        assertFalse("字符串中的假构造调用不得满足创建点门禁", isAdbInstallSourceSafe(stringFake))
        assertFalse("真实检测后再用 || true 必须被拒绝", isAdbInstallSourceSafe(shortCircuit))
        assertFalse("通过局部变量转交必须被拒绝", isAdbInstallSourceSafe(variableBypass))
        assertFalse("设备身份构造参数必须保持无默认值", isAdbInstallSourceSafe(defaultedMarker))
        assertFalse("注释伪造的快捷安装防护必须被拒绝", quickInstallGuardIsFirstAndComplete(
            """
                private fun startQuickCarInstall(source: QuickInstallSource) {
                    // if (!allowQuickCarInstall) { ToolboxDiagnostics.event("quick_car_install", "device_role", DiagnosticResult.FAILURE, "allowed=false"); return }
                    if (disposed) return
                }
            """.trimIndent() + "\n".repeat(120)
        ))
        assertFalse("防护前有副作用必须被拒绝", quickInstallGuardIsFirstAndComplete(
            """
                private fun startQuickCarInstall(source: QuickInstallSource) {
                    publishStatus()
                    if (!allowQuickCarInstall) {
                        ToolboxDiagnostics.event("quick_car_install", "device_role", DiagnosticResult.FAILURE, "allowed=false")
                        return
                    }
                    if (disposed) return
                }
            """.trimIndent()
        ))
    }

    private fun isAdbInstallSourceSafe(source: String): Boolean {
        val code = maskKotlinCommentsAndStrings(source)
        val creations = mutableListOf<String>()
        val creationPattern = Regex("\\bAdbInstallPage\\s*\\(")
        for (call in creationPattern.findAll(code)) {
            if (Regex("\\bclass\\s+$").containsMatchIn(code.substring(0, call.range.first))) continue
            val opening = call.range.last
            val end = balancedEnd(code, opening, '(', ')') ?: return false
            creations += code.substring(opening + 1, end - 1)
        }
        if (creations.isEmpty() || creations.any { !hasDirectDeviceRoleArgument(it) }) return false

        val classMatch = Regex("\\bclass\\s+AdbInstallPage\\b").find(code) ?: return false
        val opening = code.indexOf('(', classMatch.range.last + 1)
        if (opening < 0) return false
        val end = balancedEnd(code, opening, '(', ')') ?: return false
        return splitTopLevelArguments(code.substring(opening + 1, end - 1)).any {
            Regex("""^\s*private\s+val\s+allowQuickCarInstall\s*:\s*Boolean\s*$""").matches(it)
        }
    }

    private fun hasDirectDeviceRoleArgument(arguments: String): Boolean {
        val named = splitTopLevelArguments(arguments).mapNotNull { argument ->
            Regex("""^\s*allowQuickCarInstall\s*=\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)
                .matchEntire(argument)?.groupValues?.get(1)?.trim()
        }
        if (named.size != 1) return false
        return Regex("""^(?:it\s*\.\s*)?isPhoneQuickInstallEligible\s*\(\s*\)$""")
            .matches(named.single())
    }

    private fun quickInstallGuardIsFirstAndComplete(source: String): Boolean {
        val code = maskKotlinCommentsAndStrings(source)
        val signature = Regex("""private\s+fun\s+startQuickCarInstall\s*\(\s*source\s*:\s*QuickInstallSource\s*\)\s*\{""")
            .find(code) ?: return false
        val bodyStart = signature.range.last
        val bodyEnd = balancedEnd(code, bodyStart, '{', '}') ?: return false
        val bodyCode = code.substring(bodyStart + 1, bodyEnd - 1)
        val bodySource = source.substring(bodyStart + 1, bodyEnd - 1)
        if (bodyCode.length !in 100..12_000) return false
        val guard = Regex("""^\s*if\s*\(\s*!\s*allowQuickCarInstall\s*\)\s*\{""")
            .find(bodyCode) ?: return false
        val guardEnd = balancedEnd(bodyCode, guard.range.last, '{', '}') ?: return false
        val guardSource = bodySource.substring(guard.range.first, guardEnd)
        return bodyCode.substring(0, guard.range.first).isBlank() &&
            guardSource.contains("ToolboxDiagnostics.event") &&
            guardSource.contains("\"device_role\"") &&
            Regex("\\breturn\\b").containsMatchIn(guard.value + guardSource)
    }

    private fun splitTopLevelArguments(source: String): List<String> {
        val arguments = mutableListOf<String>()
        var parentheses = 0
        var brackets = 0
        var braces = 0
        var start = 0
        source.forEachIndexed { index, char ->
            when (char) {
                '(' -> parentheses++
                ')' -> parentheses--
                '[' -> brackets++
                ']' -> brackets--
                '{' -> braces++
                '}' -> braces--
                ',' -> if (parentheses == 0 && brackets == 0 && braces == 0) {
                    arguments += source.substring(start, index)
                    start = index + 1
                }
            }
            if (parentheses < 0 || brackets < 0 || braces < 0) return emptyList()
        }
        if (parentheses != 0 || brackets != 0 || braces != 0) return emptyList()
        arguments += source.substring(start)
        return arguments
    }

    private fun balancedEnd(source: String, opening: Int, open: Char, close: Char): Int? {
        if (opening !in source.indices || source[opening] != open) return null
        var depth = 0
        for (index in opening until source.length) {
            when (source[index]) {
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return index + 1
                    if (depth < 0) return null
                }
            }
        }
        return null
    }

    private fun maskKotlinCommentsAndStrings(source: String): String {
        val masked = source.toCharArray()
        fun blank(start: Int, end: Int) {
            for (index in start until end) if (masked[index] != '\n' && masked[index] != '\r') masked[index] = ' '
        }

        var index = 0
        while (index < source.length) {
            when {
                source.startsWith("//", index) -> {
                    val end = source.indexOf('\n', index).let { if (it < 0) source.length else it }
                    blank(index, end)
                    index = end
                }
                source.startsWith("/*", index) -> {
                    val start = index
                    var depth = 1
                    index += 2
                    while (index < source.length && depth > 0) {
                        when {
                            source.startsWith("/*", index) -> { depth++; index += 2 }
                            source.startsWith("*/", index) -> { depth--; index += 2 }
                            else -> index++
                        }
                    }
                    blank(start, index)
                }
                source.startsWith("\"\"\"", index) -> {
                    val start = index
                    index += 3
                    val end = source.indexOf("\"\"\"", index)
                    index = if (end < 0) source.length else end + 3
                    blank(start, index)
                }
                source[index] == '"' || source[index] == '\'' -> {
                    val start = index
                    val quote = source[index++]
                    while (index < source.length) {
                        when {
                            source[index] == '\\' -> index = (index + 2).coerceAtMost(source.length)
                            source[index] == quote -> { index++; break }
                            else -> index++
                        }
                    }
                    blank(start, index)
                }
                else -> index++
            }
        }
        return String(masked)
    }

    private fun network(id: Long, current: Boolean, address: String = "192.0.2.3/24"): AdbLanNetwork {
        val pieces = address.split('/')
        val interfaceIndex = pieces[0].substringAfter('%', "").toIntOrNull() ?: 1
        return AdbLanNetwork(id, interfaceIndex, "network", listOf(AdbLocalAddress(pieces[0], pieces[1].toInt())), current)
    }

    private fun temporaryApk(): File = File.createTempFile("adb-test", ".apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }

    private class FakeInstallOperations(
        private val verificationAccepted: Boolean,
        private val proofAccepted: Boolean,
        private val installOutput: String = "Success"
    ) : AdbInstallOperations {
        var uploadCount = 0
        var cleanupCount = 0
        var disconnectCount = 0
        var installCount = 0
        val events = mutableListOf<String>()
        override fun submitShellVerification(verification: CharArray): Boolean {
            events += "verification"
            verification.fill('\u0000')
            return verificationAccepted
        }
        override fun proveShellAuthorization(): Boolean { events += "proof"; return proofAccepted }
        override fun upload(apk: File) { uploadCount++; events += "upload" }
        override fun install(): String { installCount++; events += "install"; return installOutput }
        override fun removeTemporaryFile() { cleanupCount++ }
        override fun disconnect() { disconnectCount++ }
    }

    private class FakeShellPort(
        private val events: MutableList<String>,
        responses: List<String>
    ) : L06ShellAuthorizationPort {
        private val replies = ArrayDeque(responses)
        override fun submitVerification(value: CharArray): String {
            events += "verification"
            value.fill('\u0000')
            return if (replies.isEmpty()) "" else replies.removeFirst()
        }
        override fun proveShellAuthorization(): Boolean {
            events += "proof"
            return true
        }
    }
}
