package dev.deepal.toolbox.adb

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.math.BigInteger
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ConcurrentHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class L06AdbClientProtocolTest {
    @Test
    fun publicKeyNotifiesBeforeSendingAndUsesTheConfirmationTimeout() {
        val notified = AtomicBoolean(false)
        FakeDevice(holdAuthorization = true, onPublicKeyReceived = { assertTrue(notified.get()) }).use { device ->
            withClient(device, authConfirmTimeoutMs = 180, onAwaitingDeviceAuth = { notified.set(true) }) { client, _ ->
                val started = System.nanoTime()
                try {
                    client.connect(1)
                    throw AssertionError("An unconfirmed host key must time out.")
                } catch (_: java.net.SocketTimeoutException) { }
                val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                assertTrue(notified.get())
                assertTrue(device.publicKeyReceived.await(1, TimeUnit.SECONDS))
                assertTrue("Confirmation timeout was not applied: ${elapsed}ms", elapsed in 100..2_000)
                assertTrue(clientSocket(client).isClosed)
            }
        }
    }

    @Test
    fun confirmedHostRestoresTheRegularSocketTimeout() {
        FakeDevice().use { device ->
            var notifications = 0
            withClient(device, authConfirmTimeoutMs = 250, onAwaitingDeviceAuth = { notifications++ }) { client, _ ->
                client.connect(1)
                assertEquals(1, notifications)
                assertEquals(15_000, clientSocket(client).soTimeout)
            }
        }
    }

    @Test
    fun cancellingWhileWaitingForHostConfirmationInterruptsTheSocketRead() {
        FakeDevice(holdAuthorization = true).use { device ->
            withClient(device, authConfirmTimeoutMs = 60_000) { client, _ ->
                val failure = AtomicReference<Throwable?>()
                val worker = Thread {
                    try { client.connect(1) } catch (error: Throwable) { failure.set(error) }
                }.apply { start() }
                try {
                    assertTrue(device.publicKeyReceived.await(3, TimeUnit.SECONDS))
                    val started = System.nanoTime()
                    client.cancelInstall()
                    worker.join(1_000)
                    assertFalse(worker.isAlive)
                    assertTrue(failure.get() is java.io.IOException)
                    assertTrue(clientSocket(client).isClosed)
                    assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_000)
                } finally {
                    client.close()
                    worker.join(1_000)
                }
            }
        }
    }

    private fun clientSocket(client: L06AdbClient): Socket =
        L06AdbClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.get(client) as Socket

    @Test
    fun authTokenRequiresRawSha1DigestSignatureAndValidAndroidPublicKeyBeforeShell() {
        FakeDevice().use { device ->
            withClient(device) { client, apk ->
                client.connect(1)
                assertTrue(device.signatureVerified)
                assertTrue(device.publicKeyVerified)
                assertEquals(listOf("token", "signature", "public_key", "connected"), device.authEvents.toList())
                try {
                    client.install(apk, null) { _, _ -> }
                    throw AssertionError("Expected a prompt decision before shell authentication.")
                } catch (error: AdbVerificationRequiredException) {
                    assertTrue(error.promptObserved)
                }
                assertEquals("Success", client.install(apk, charArrayOf()) { _, _ -> })
                assertTrue(device.events.contains("proof"))
            }
        }
    }

    @Test
    fun fourKiBPeerReceivesNoOversizedWriteFrames() {
        assertFrameLimit(4096, 4096)
    }

    @Test
    fun peerLargerThanLocalProtocolLimitReceivesOnlyLocalBoundedFrames() {
        assertFrameLimit(AdbWireCodec.MAX_PAYLOAD, AdbWireCodec.LOCAL_MAX_DATA)
    }

    @Test
    fun cancelingInstallClosesSocketAndRejectsConcurrentInstall() {
        FakeDevice(expectedVerification = charArrayOf('t', 'e', 's', 't'), blockOnFirstSyncWrite = true).use { device ->
            withClient(device) { client, apk ->
                client.connect(1)
                val failure = AtomicReference<Throwable?>()
                val worker = Thread {
                    try {
                        client.install(apk, charArrayOf('t', 'e', 's', 't')) { _, _ -> }
                    } catch (error: Throwable) {
                        failure.set(error)
                    }
                }.apply { start() }

                assertTrue(device.syncWriteEntered.await(5, TimeUnit.SECONDS))
                val cancelledSession = client.isInstallInProgress()
                assertTrue(cancelledSession)
                try {
                    client.install(apk, charArrayOf()) { _, _ -> }
                    throw AssertionError("Concurrent installation was accepted.")
                } catch (_: IllegalStateException) { }

                device.expectClientDisconnect()
                client.cancelInstall()
                device.releaseSyncWrite.countDown()
                worker.join(5_000)

                assertFalse(worker.isAlive)
                assertTrue(failure.get() is java.io.IOException || failure.get() is IllegalStateException)
                assertFalse(client.isInstallInProgress())
                assertEquals(0, device.uploadedBytes)
                assertFalse(device.events.contains("pm_install"))
            }
        }
    }

    @Test
    fun cancellingL06InstallDoesNotReleaseGlobalOperationLockBeforeWorkerExits() {
        FakeDevice(expectedVerification = charArrayOf('t', 'e', 's', 't'), blockOnFirstSyncWrite = true).use { device ->
            withClient(device) { client, apk ->
                client.connect(1)
                val operationLock = AdbOperationLock()
                val operationOwner = Any()
                val worker = Thread {
                    if (operationLock.tryBegin(operationOwner)) {
                        try {
                            client.install(apk, charArrayOf('t', 'e', 's', 't')) { _, _ -> }
                        } finally {
                            operationLock.end(operationOwner)
                        }
                    }
                }.apply { start() }

                assertTrue(device.syncWriteEntered.await(5, TimeUnit.SECONDS))
                assertTrue(operationLock.isBusyFor(operationOwner))
                assertFalse(operationLock.tryBegin(Any()))

                device.expectClientDisconnect()
                client.cancelInstall()
                assertTrue(operationLock.isBusyFor(operationOwner))
                assertFalse(operationLock.tryBegin(Any()))
                device.releaseSyncWrite.countDown()
                worker.join(5_000)

                assertFalse(worker.isAlive)
                assertFalse(operationLock.isBusyFor(operationOwner))
                val nextOwner = Any()
                assertTrue(operationLock.tryBegin(nextOwner))
                operationLock.end(nextOwner)
                assertEquals(0, device.uploadedBytes)
                assertFalse(device.events.contains("pm_install"))
            }
        }
    }

    private fun assertFrameLimit(peerMaxData: Int, maximum: Int) {
        FakeDevice(peerMaxData = peerMaxData).use { device ->
            withClient(device) { client, apk ->
                apk.writeBytes(ByteArray(150_000) { (it % 127).toByte() })
                client.connect(1)
                assertEquals("Success", client.install(apk, charArrayOf()) { _, _ -> })
                assertEquals(apk.length().toInt(), device.uploadedBytes)
                assertTrue(device.writeSizes.isNotEmpty())
                assertTrue(device.writeSizes.all { it in 1..maximum })
                if (peerMaxData == 4096) assertTrue(device.writeSizes.contains(4096))
            }
        }
    }

    @Test
    fun slowSyncDataAcknowledgementUsesTransferTimeoutInsteadOfProbeTimeoutLeftover() {
        FakeDevice(noPassword = true, delaySyncDataAckMs = 400).use { device ->
            withClient(device, transferAckTimeoutMs = 2_000, probeTimeoutMs = 120) { client, apk ->
                apk.writeBytes(ByteArray(128 * 1024) { (it % 127).toByte() })
                client.connect(1)
                val progress = mutableListOf<Pair<String, Int>>()
                assertEquals("Success", client.install(apk, charArrayOf()) { message, percent ->
                    progress += message to percent
                })
                assertEquals(apk.length().toInt(), device.uploadedBytes)
                assertTrue(progress.contains("正在传送 APK…" to 0))
            }
        }
    }

    @Test
    fun syncDataAcknowledgementTimeoutFailsWithExplicitTransferTimeout() {
        FakeDevice(noPassword = true, delaySyncDataAckMs = 800).use { device ->
            device.expectClientDisconnect()
            withClient(device, transferAckTimeoutMs = 200, probeTimeoutMs = 120) { client, apk ->
                client.connect(1)
                val started = System.nanoTime()
                try {
                    client.install(apk, charArrayOf()) { _, _ -> }
                    throw AssertionError("Expected a write acknowledgement timeout.")
                } catch (error: java.net.SocketTimeoutException) {
                    assertTrue(
                        "超时消息应指出写入确认超时：${error.message}",
                        error.message.orEmpty().contains("等待车机确认写入超时")
                    )
                }
                val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                assertTrue("写入确认应按注入的传输超时快速失败：${elapsed}ms", elapsed < 4_000)
            }
        }
    }

    @Test
    fun blankInputUsesActualBuiltInValueAndShellProofBeforeAnySyncUpload() {
        FakeDevice().use { device ->
            withClient(device) { client, apk ->
                client.connect(1)
                try {
                    client.install(apk, null) { _, _ -> }
                    throw AssertionError("Expected a prompt choice before the default is used")
                } catch (error: AdbVerificationRequiredException) {
                    assertTrue(error.promptObserved)
                }
                assertEquals(emptyList<String>(), device.events)
                assertEquals("Success", client.install(apk, charArrayOf()) { _, _ -> })

                assertTrue(device.verificationMatched)
                assertTrue(device.commandsHaveNewlines)
                assertEquals(apk.length().toInt(), device.uploadedBytes)
                assertTrue(device.events.indexOf("proof") < device.events.indexOf("sync"))
                assertTrue(device.events.indexOf("proof") < device.events.indexOf("upload"))
                assertEquals(listOf("verification", "proof", "sync", "sync", "upload", "install", "cleanup"), device.events)
            }
        }
    }

    @Test
    fun nonemptyInputOverridesBuiltInValueOnTheRealClientPath() {
        FakeDevice(expectedVerification = charArrayOf('m', 'a', 'n', 'u', 'a', 'l')).use { device ->
            withClient(device) { client, apk ->
                val supplied = charArrayOf('m', 'a', 'n', 'u', 'a', 'l')
                client.connect(1)
                assertEquals("Success", client.install(apk, supplied) { _, _ -> })

                assertTrue(device.verificationMatched)
                assertTrue(supplied.all { it == '\u0000' })
            }
        }
    }

    @Test
    fun rejectedDefaultAuthenticationOpensNoSyncChannelAndUploadsZeroBytes() {
        FakeDevice(rejectVerification = true).use { device ->
            withClient(device) { client, apk ->
                client.connect(1)
                try {
                    client.install(apk, null) { _, _ -> }
                    throw AssertionError("Expected the device prompt before default authentication")
                } catch (error: AdbVerificationRequiredException) { assertTrue(error.promptObserved) }
                try {
                    client.install(apk, charArrayOf()) { _, _ -> }
                    throw AssertionError("Expected authentication to be rejected")
                } catch (_: AdbVerificationRequiredException) { }

                assertEquals(listOf("verification"), device.events)
                assertEquals(0, device.uploadedBytes)
            }
        }
    }

    @Test
    fun rejectedManualAuthenticationClearsInputAndUploadsZeroBytes() {
        FakeDevice(rejectVerification = true).use { device ->
            withClient(device) { client, apk ->
                val supplied = charArrayOf('w', 'r', 'o', 'n', 'g')
                client.connect(1)
                try {
                    client.install(apk, supplied) { _, _ -> }
                    throw AssertionError("Expected authentication to be rejected")
                } catch (_: AdbVerificationRejectedException) { }

                assertEquals(0, device.uploadedBytes)
                assertEquals(listOf("verification"), device.events)
                assertTrue(supplied.all { it == '\u0000' })
            }
        }
    }

    @Test
    fun actualPromptDuringShellProofCanBeRetriedWithoutFabricatingPromptText() {
        FakeDevice(delayedPrompt = true).use { device ->
            withClient(device) { client, apk ->
                client.connect(1)
                try {
                    client.install(apk, null) { _, _ -> }
                    throw AssertionError("Expected the delayed shell prompt")
                } catch (error: AdbVerificationRequiredException) {
                    assertTrue(error.promptObserved)
                }
                assertEquals(0, device.uploadedBytes)
                assertFalse(device.events.contains("verification"))

                assertEquals("Success", client.install(apk, null) { _, _ -> })
                assertTrue(device.verificationMatched)
                assertEquals(1, device.events.count { it == "verification" })
            }
        }
    }

    @Test
    fun ordinaryPermissionErrorNeverReceivesPasswordAndNeverStartsUpload() {
        FakeDevice(permissionDenied = true).use { device ->
            withClient(device) { client, apk ->
                client.connect(1)
                try {
                    client.install(apk, null) { _, _ -> }
                    throw AssertionError("Expected shell proof to fail")
                } catch (_: IllegalStateException) { }

                assertFalse(device.events.contains("verification"))
                assertFalse(device.events.contains("sync"))
                assertEquals(0, device.uploadedBytes)
            }
        }
    }

    @Test
    fun changedSessionCannotSubmitBuiltInValueOrStartUpload() {
        FakeDevice().use { device ->
            var currentSession = 1L
            withClient(device, currentSession = { currentSession }) { client, apk ->
                client.connect(1)
                currentSession = 2L
                try {
                    client.install(apk, null) { _, _ -> }
                    throw AssertionError("Expected stale session to fail")
                } catch (_: IllegalStateException) { }

                assertFalse(device.events.contains("verification"))
                assertEquals(0, device.uploadedBytes)
            }
        }
    }

    @Test
    fun asciiSyncFallbackHasNoPaddingAndPreservesSplitFrames() {
        FakeDevice(asciiSync = true).use { device ->
            withClient(device) { client, apk ->
                apk.writeBytes(ByteArray(65_539) { (it % 127).toByte() })
                client.connect(1)
                try {
                    client.install(apk, null) { _, _ -> }
                    throw AssertionError("Expected the device prompt before default authentication")
                } catch (error: AdbVerificationRequiredException) { assertTrue(error.promptObserved) }
                assertEquals("Success", client.install(apk, null) { _, _ -> })

                assertEquals(apk.length().toInt(), device.uploadedBytes)
                assertTrue(device.syncFramesWereExact)
                assertEquals(3, device.events.count { it == "sync" })
            }
        }
    }

    @Test
    fun authorizeShellWaitsForDelayedPasswordPromptWithoutSendingCommandAsPassword() {
        FakeDevice(promptDelayMs = 600L).use { device ->
            withClient(device) { client, _ ->
                client.connect(1)
                val result = client.execShell("echo ok")
                assertEquals(0, result.exitCode)
                assertEquals("ok", result.stdout)
                assertTrue(device.verificationMatched)
                assertEquals(1, device.events.count { it == "verification" })
            }
        }
    }

    @Test
    fun authorizeShellStopsEarlyOnShellPromptWithoutPassword() {
        FakeDevice(noPassword = true).use { device ->
            withClient(device) { client, _ ->
                client.connect(1)
                val startedNs = System.nanoTime()
                client.authorizeShell()
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)
                assertTrue("无密码提示符应提前结束等待，实际耗时=${elapsedMs}ms", elapsedMs < 900L)
                val result = client.execShell("echo ok")
                assertEquals(0, result.exitCode)
                assertEquals("ok", result.stdout)
                assertEquals(0, device.events.count { it == "verification" })
            }
        }
    }

    @Test fun receiveFileUsesTheNegotiatedNumericAndAsciiProtocol() {
        val payload = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3)
        listOf(false, true).forEach { ascii ->
            FakeDevice(noPassword = true, asciiSync = ascii, downloadBytes = payload).use { device ->
                withClient(device) { client, _ ->
                    client.connect(1)
                    val output = ByteArrayOutputStream()
                    client.syncRecv("/data/local/tmp/test.png", output, payload.size.toLong())
                    assertTrue(payload.contentEquals(output.toByteArray()))
                    assertTrue(device.events.contains("download"))
                    assertTrue(device.syncFramesWereExact)
                }
            }
        }
    }

    @Test fun receiveRejectsTruncatedAndExcessFilesBeforeReportingCompletion() {
        listOf(2L, 4L).forEach { expected ->
            FakeDevice(noPassword = true, downloadBytes = byteArrayOf(1, 2, 3)).use { device ->
                withClient(device) { client, _ ->
                    client.connect(1)
                    try {
                        client.syncRecv("/data/local/tmp/test.png", ByteArrayOutputStream(), expected)
                        throw AssertionError("文件长度与预期不符却成功")
                    } catch (_: IllegalArgumentException) { }
                }
            }
        }
    }

    @Test fun rejectedShellAuthorizationCannotUploadThroughTheStreamEntry() {
        FakeDevice(rejectVerification = true).use { device ->
            withClient(device) { client, _ ->
                client.connect(1)
                try {
                    client.syncPush(byteArrayOf(1, 2, 3).inputStream(), "/data/local/tmp/test.apk")
                    throw AssertionError("认证未通过却上传了文件")
                } catch (_: AdbVerificationRequiredException) { }
                assertEquals(0, device.uploadedBytes)
                assertFalse(device.events.contains("upload"))
            }
        }
    }

    @Test fun cancelledReceiveDoesNotSendTheReceiveRequest() {
        FakeDevice(noPassword = true).use { device ->
            withClient(device) { client, _ ->
                client.connect(1)
                try {
                    client.syncRecv("/data/local/tmp/test.png", ByteArrayOutputStream(), isCancelled = { true })
                    throw AssertionError("已取消却继续接收")
                } catch (_: IllegalStateException) { }
                assertFalse(device.events.contains("download"))
            }
        }
    }

    @Test fun uploadRejectsNegativeShortAndExcessLengthsWithoutSendingDone() {
        listOf(-1L, 2L, 4L).forEach { expected ->
            FakeDevice(noPassword = true).use { device ->
                withClient(device) { client, _ ->
                    client.connect(1)
                    try {
                        client.syncPush(byteArrayOf(1, 2, 3).inputStream(), "/data/local/tmp/test.apk", totalBytes = expected)
                        throw AssertionError("上传长度错误却成功")
                    } catch (_: IllegalArgumentException) { }
                    assertEquals(0, device.uploadDoneCount)
                }
            }
        }
    }

    private fun withClient(
        device: FakeDevice,
        currentSession: () -> Long = { 1L },
        authConfirmTimeoutMs: Int = 60_000,
        onAwaitingDeviceAuth: (() -> Unit)? = null,
        transferAckTimeoutMs: Int = 60_000,
        probeTimeoutMs: Int = 3_000,
        action: (L06AdbClient, File) -> Unit
    ) {
        val directory = Files.createTempDirectory("l06-adb-protocol-").toFile()
        val apk = File(directory, "sample.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val keys = File(directory, "keys")
        AdbHostIdentity.load(keys)
        device.expectedPublicKey = KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(File(keys, "identity.der").readBytes())
        ) as RSAPublicKey
        val client = L06AdbClient(
            AdbEndpoint("127.0.0.1", device.port), null, keys,
            selected = { true }, currentSession = currentSession,
            authConfirmTimeoutMs = authConfirmTimeoutMs, onAwaitingDeviceAuth = onAwaitingDeviceAuth,
            transferAckTimeoutMs = transferAckTimeoutMs, probeTimeoutMs = probeTimeoutMs
        )
        try {
            action(client, apk)
            assertFalse(device.protocolFailed.get())
        } finally {
            client.close()
            directory.deleteRecursively()
        }
    }

    internal class FakeDevice(
        private val expectedVerification: CharArray? = null,
        private val rejectVerification: Boolean = false,
        private val delayedPrompt: Boolean = false,
        private val permissionDenied: Boolean = false,
        private val asciiSync: Boolean = false,
        private val peerMaxData: Int = 262144,
        private val blockOnFirstSyncWrite: Boolean = false,
        private val delaySyncDataAckMs: Long = 0L,
        private val promptDelayMs: Long = 0L,
        private val noPassword: Boolean = false,
        private val holdAuthorization: Boolean = false,
        private val onPublicKeyReceived: (() -> Unit)? = null,
        private val rejectFirstVerification: Boolean = false,
        private val blockOnRelaunch: Boolean = false,
        private val downloadBytes: ByteArray = byteArrayOf(),
    ) : AutoCloseable {
        private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = listener.localPort
        val events = CopyOnWriteArrayList<String>()
        val authEvents = CopyOnWriteArrayList<String>()
        val writeSizes = CopyOnWriteArrayList<Int>()
        val syncWriteEntered = CountDownLatch(1)
        val releaseSyncWrite = CountDownLatch(1)
        val protocolFailed = AtomicBoolean(false)
        val publicKeyReceived = CountDownLatch(1)
        val confirmAuthorization = CountDownLatch(1)
        val relaunchEntered = CountDownLatch(1)
        val releaseRelaunch = CountDownLatch(1)
        val verificationAttempts = CopyOnWriteArrayList<Boolean>()
        val installCommands = CopyOnWriteArrayList<String>()
        val companionCommands = CopyOnWriteArrayList<String>()
        var companionResponse: ((String) -> Pair<Int, String>)? = null
        @Volatile var installResponse: String = "Success\r\n"
        val remoteFiles = ConcurrentHashMap<String, ByteArray>()
        @Volatile var lastSendPath = ""
        @Volatile var closeNextShellCommand = false
        lateinit var expectedPublicKey: RSAPublicKey
        @Volatile var signatureVerified = false
        @Volatile var publicKeyVerified = false
        @Volatile var verificationMatched = false
        @Volatile var commandsHaveNewlines = true
        @Volatile var uploadedBytes = 0
        @Volatile var uploadDoneCount = 0
        @Volatile var syncFramesWereExact = true
        @Volatile private var closed = false
        @Volatile private var expectClientClose = false
        @Volatile private var socket: Socket? = null
        private val sendLock = Any()
        private val services = mutableMapOf<Int, String>()
        private val syncBuffers = mutableMapOf<Int, ByteArray>()
        private val syncTargets = mutableMapOf<Int, String>()
        private val delayedFirstSyncData = AtomicBoolean(false)
        @Volatile private var authenticated = permissionDenied || noPassword
        @Volatile private var promptSent = false
        private val token = ByteArray(20) { (it * 13 + 7).toByte() }
        private var hostAuthorized = false

        private val worker = Thread({ serve() }, "l06-adb-protocol-device").apply {
            isDaemon = true
            start()
        }

        private fun serve() {
            try {
                listener.accept().use { connection ->
                    socket = connection
                    connection.soTimeout = 12_000
                    val input = DataInputStream(connection.getInputStream())
                    while (!closed) {
                        val frame = AdbWireCodec.read(input)
                        when (frame.command) {
                            AdbWireCodec.CNXN -> {
                                authEvents += "token"
                                send(AdbWireCodec.AUTH, 1, 0, token)
                            }
                            AdbWireCodec.AUTH -> authenticate(frame)
                            AdbWireCodec.OPEN -> {
                                check(hostAuthorized)
                                open(frame)
                            }
                            AdbWireCodec.WRTE -> {
                                check(hostAuthorized)
                                writeSizes += frame.payload.size
                                check(frame.payload.size <= minOf(peerMaxData, AdbWireCodec.LOCAL_MAX_DATA))
                                if (blockOnFirstSyncWrite && services[frame.arg0] == "sync:" && syncWriteEntered.count == 1L) {
                                    syncWriteEntered.countDown()
                                    if (!releaseSyncWrite.await(5, TimeUnit.SECONDS)) {
                                        throw java.net.SocketTimeoutException("Test sync write was not released.")
                                    }
                                }
                                if (delaySyncDataAckMs > 0 && services[frame.arg0] == "sync:" &&
                                    isSyncDataFrame(frame) && delayedFirstSyncData.compareAndSet(false, true)) {
                                    Thread.sleep(delaySyncDataAckMs)
                                }
                                send(AdbWireCodec.OKAY, frame.arg1, frame.arg0)
                                if (services[frame.arg0] == "shell:") shell(frame.arg0, frame.payload)
                                else sync(frame.arg0, frame.payload)
                            }
                            AdbWireCodec.OKAY -> Unit
                            AdbWireCodec.CLSE -> send(AdbWireCodec.CLSE, frame.arg1, frame.arg0)
                            else -> throw IllegalStateException("Unexpected protocol command")
                        }
                    }
                }
            } catch (_: java.io.IOException) {
                if (!closed && !expectClientClose && socket?.isClosed != true) protocolFailed.set(true)
            } catch (_: Throwable) {
                protocolFailed.set(true)
            }
        }

        private fun authenticate(frame: AdbWireFrame) {
            when (frame.arg0) {
                2 -> {
                    val digestInfo = Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
                        init(Cipher.DECRYPT_MODE, expectedPublicKey)
                        doFinal(frame.payload)
                    }
                    val expectedPrefix = byteArrayOf(
                        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
                        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
                    )
                    check(digestInfo.contentEquals(expectedPrefix + token))
                    signatureVerified = true
                    authEvents += "signature"
                    send(AdbWireCodec.AUTH, 1, 0, token)
                }
                3 -> {
                    onPublicKeyReceived?.invoke()
                    check(signatureVerified)
                    val text = frame.payload.toString(Charsets.US_ASCII)
                    val bytes = Base64.getDecoder().decode(text.substringBefore(' '))
                    check(bytes.size == 524)
                    val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    check(fields.int == 64)
                    val n0inv = fields.int
                    val modulusBytes = ByteArray(256).also { fields.get(it) }
                    val rrBytes = ByteArray(256).also { fields.get(it) }
                    val modulus = BigInteger(1, modulusBytes.reversedArray())
                    check(modulus == expectedPublicKey.modulus)
                    check(n0inv * ByteBuffer.wrap(modulusBytes).order(ByteOrder.LITTLE_ENDIAN).int == -1)
                    check(BigInteger(1, rrBytes.reversedArray()) == BigInteger.ONE.shiftLeft(4096).mod(modulus))
                    check(fields.int == expectedPublicKey.publicExponent.toInt())
                    publicKeyVerified = true
                    publicKeyReceived.countDown()
                    if (holdAuthorization && !confirmAuthorization.await(5, TimeUnit.SECONDS)) return
                    if (closed) return
                    hostAuthorized = true
                    authEvents += "public_key"
                    send(AdbWireCodec.CNXN, 0x01000000, peerMaxData, "device::\u0000".toByteArray())
                    authEvents += "connected"
                }
                else -> error("Unexpected AUTH step")
            }
        }

        private fun open(frame: AdbWireFrame) {
            val service = frame.payload.toString(Charsets.UTF_8).trimEnd('\u0000')
            services[frame.arg0] = service
            send(AdbWireCodec.OKAY, frame.arg0 + 100, frame.arg0)
            when (service) {
                "shell:" -> {
                    when {
                        permissionDenied -> {
                            promptSent = false
                            write(frame.arg0, "permission denied while opening shell\n".toByteArray())
                        }
                        noPassword -> {
                            promptSent = false
                            write(frame.arg0, "shell@device:/ $ \n".toByteArray())
                        }
                        promptDelayMs > 0L -> {
                            promptSent = false
                            Thread({
                                runCatching {
                                    Thread.sleep(promptDelayMs)
                                    if (!closed) {
                                        promptSent = true
                                        write(frame.arg0, "Please input password:\n".toByteArray())
                                    }
                                }
                            }, "l06-delayed-prompt").apply {
                                isDaemon = true
                                start()
                            }
                        }
                        delayedPrompt -> {
                            promptSent = false
                            write(frame.arg0, "welcome\n".toByteArray())
                        }
                        else -> {
                            promptSent = true
                            write(frame.arg0, "Please input password:\n".toByteArray())
                        }
                    }
                }
                "sync:" -> events += "sync"
                else -> throw IllegalStateException("Unexpected service")
            }
        }

        private fun shell(channel: Int, bytes: ByteArray) {
            if (!authenticated && promptSent) {
                events += "verification"
                val supplied = bytes.toString(Charsets.UTF_8).trimEnd('\n').toCharArray()
                val expected = if (rejectFirstVerification && verificationAttempts.isEmpty()) {
                    L06DefaultVerification.forObservedPrompt(true)!!
                } else expectedVerification?.copyOf() ?: L06DefaultVerification.forObservedPrompt(true)!!
                verificationMatched = supplied.contentEquals(expected)
                verificationAttempts += verificationMatched
                supplied.fill('\u0000')
                expected.fill('\u0000')
                bytes.fill(0)
                if (rejectVerification || !verificationMatched || rejectFirstVerification && verificationAttempts.size == 1) {
                    write(channel, "password:\n".toByteArray())
                }
                else {
                    authenticated = true
                    write(channel, "shell@device:/ $ \n".toByteArray())
                }
                return
            }
            commandsHaveNewlines = commandsHaveNewlines && bytes.lastOrNull() == 10.toByte()
            val command = bytes.toString(Charsets.UTF_8)
            val marker = Regex("__DEEPAL_[0-9a-f]{32}").find(command)?.value
            if (marker != null) {
                if (!authenticated) {
                    promptSent = true
                    write(channel, "password:\n".toByteArray())
                    return
                }
                val result = when {
                    command.contains("pm install") -> {
                        installCommands += command
                        events += "install"
                        if (command.contains("am start -n")) {
                            relaunchEntered.countDown()
                            if (blockOnRelaunch) check(releaseRelaunch.await(5, TimeUnit.SECONDS))
                        }
                        installResponse
                    }
                    command.startsWith("rm -f") -> { events += "cleanup"; "" }
                    else -> { events += "proof"; "" }
                }
                val code = if (permissionDenied) 1 else 0
                write(channel, "$result\r\n$marker:$code\r\n".toByteArray())
                return
            }
            val startParts = Regex("'(__DEEPAL_S_[^']*)' '([^']*)'").find(command)
            val endParts = Regex("'(__DEEPAL_E_[^']*)' '([^']*)'").find(command)
            if (startParts != null && endParts != null) {
                if (closeNextShellCommand) {
                    closeNextShellCommand = false
                    send(AdbWireCodec.CLSE, channel + 100, channel)
                    return
                }
                if (!authenticated) {
                    promptSent = true
                    write(channel, "password:\n".toByteArray())
                    return
                }
                val startMarker = startParts.groupValues[1] + startParts.groupValues[2]
                val endMarker = endParts.groupValues[1] + endParts.groupValues[2]
                companionCommands += command
                val (code, body) = companionResponse?.invoke(command) ?: (0 to if (command.contains("echo ok")) "ok\r\n" else "")
                write(channel, "\r\n$startMarker\r\n$body\r\n$endMarker:$code\r\n".toByteArray())
                return
            }
            throw IllegalStateException("Missing shell marker")
        }

        private fun sync(channel: Int, bytes: ByteArray) {
            val codec = if (asciiSync) L06SyncCodecs.ascii else L06SyncCodecs.numeric
            var buffer = (syncBuffers[channel] ?: byteArrayOf()) + bytes
            while (buffer.size >= 8) {
                val header = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
                val id = header.int
                val size = header.int
                if (id == codec.done) {
                    uploadDoneCount++
                    buffer = buffer.copyOfRange(8, buffer.size)
                    write(channel, L06SyncPackets.encode(codec.okay, byteArrayOf()))
                    continue
                }
                if (size < 0 || size > AdbWireCodec.MAX_PAYLOAD) throw IllegalStateException("Invalid SYNC length")
                if (buffer.size < 8 + size) break
                val payload = buffer.copyOfRange(8, 8 + size)
                buffer = buffer.copyOfRange(8 + size, buffer.size)
                when (id) {
                    codec.stat -> {
                        val path = payload.toString(Charsets.UTF_8)
                        val content = remoteFiles[path]
                        val stat = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(if (content != null || path == "/data/local/tmp") 0x81B4 else 0)
                            .putInt(content?.size ?: 0).putInt(0).array()
                        write(channel, L06SyncWireIds.encode(codec.stat) + stat)
                    }
                    codec.send -> {
                        events += "upload"
                        lastSendPath = payload.toString(Charsets.UTF_8).substringBeforeLast(',')
                        syncTargets[channel] = lastSendPath
                        remoteFiles[lastSendPath] = byteArrayOf()
                    }
                    codec.data -> {
                        uploadedBytes += payload.size
                        syncTargets[channel]?.let { path -> remoteFiles[path] = (remoteFiles[path] ?: byteArrayOf()) + payload }
                    }
                    codec.recv -> {
                        events += "download"
                        write(channel, L06SyncPackets.encode(codec.data, remoteFiles[payload.toString(Charsets.UTF_8)] ?: downloadBytes) +
                            L06SyncWireIds.encode(codec.done) + ByteArray(4))
                    }
                    else -> {
                        if (asciiSync && id == L06SyncCodecs.numeric.stat) {
                            write(channel, L06SyncPackets.encode(codec.fail, byteArrayOf()))
                        } else {
                            syncFramesWereExact = false
                            throw IllegalStateException("Unexpected SYNC id")
                        }
                    }
                }
            }
            syncBuffers[channel] = buffer
        }

        private fun write(channel: Int, payload: ByteArray) = send(AdbWireCodec.WRTE, channel + 100, channel, payload)

        private fun isSyncDataFrame(frame: AdbWireFrame): Boolean {
            if (frame.payload.size < 8) return false
            return if (asciiSync) {
                frame.payload[0] == 'D'.code.toByte() && frame.payload[1] == 'A'.code.toByte() &&
                    frame.payload[2] == 'T'.code.toByte() && frame.payload[3] == 'A'.code.toByte()
            } else {
                frame.payload[0] == 6.toByte() && frame.payload[1] == 0.toByte() &&
                    frame.payload[2] == 0.toByte() && frame.payload[3] == 0.toByte()
            }
        }

        private fun send(command: Int, arg0: Int, arg1: Int, payload: ByteArray = byteArrayOf()) {
            synchronized(sendLock) {
                socket!!.getOutputStream().apply {
                    write(AdbWireCodec.encode(command, arg0, arg1, payload))
                    flush()
                }
            }
        }

        override fun close() {
            closed = true
            confirmAuthorization.countDown()
            releaseRelaunch.countDown()
            socket?.close()
            listener.close()
            worker.join(2_000)
        }

        fun expectClientDisconnect() {
            expectClientClose = true
        }
    }
}
