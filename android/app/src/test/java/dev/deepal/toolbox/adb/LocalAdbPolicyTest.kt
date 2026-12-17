package dev.deepal.toolbox.adb

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.installer.SelfRelaunchPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher

class LocalAdbPolicyTest {
    @Test
    fun normalizePortHandlesBlankValidAndInvalidValues() {
        assertEquals(5555, LocalAdbPolicy.normalizePort(""))
        assertEquals(5555, LocalAdbPolicy.normalizePort("   "))
        assertEquals(5555, LocalAdbPolicy.normalizePort("5555"))
        assertEquals(1, LocalAdbPolicy.normalizePort("1"))
        assertEquals(65535, LocalAdbPolicy.normalizePort("65535"))
        assertEquals(5556, LocalAdbPolicy.normalizePort(" 5556 "))

        assertNull(LocalAdbPolicy.normalizePort("0"))
        assertNull(LocalAdbPolicy.normalizePort("-1"))
        assertNull(LocalAdbPolicy.normalizePort("65536"))
        assertNull(LocalAdbPolicy.normalizePort("abc"))
    }

    @Test
    fun buildCandidatesPrioritizesLoopbackThenOwnInterfaceIpv6BeforeIpv4() {
        val networks = listOf(
            AdbLanNetwork(
                id = 1L,
                interfaceIndex = 5,
                name = "wlan0",
                addresses = listOf(
                    AdbLocalAddress("192.168.1.25", 24),
                    AdbLocalAddress("fe80::1234%5", 64),
                    AdbLocalAddress("fd00:1::22", 64),
                    AdbLocalAddress("2408:8207:1::9", 64),
                    AdbLocalAddress("127.0.0.1", 8),
                    AdbLocalAddress("169.254.1.2", 16)
                ),
                isCurrent = true
            )
        )

        val candidates = LocalAdbPolicy.buildCandidates(5555, networks)
        assertEquals(
            listOf(
                LocalAdbCandidate("::1", 5555, 0, "ipv6_loopback"),
                LocalAdbCandidate("127.0.0.1", 5555, 0, "ipv4_loopback"),
                LocalAdbCandidate("2408:8207:1::9", 5555, 5, "ipv6_global"),
                LocalAdbCandidate("fd00:1::22", 5555, 5, "ipv6_ula"),
                LocalAdbCandidate("fe80::1234%5", 5555, 5, "ipv6_link_local"),
                LocalAdbCandidate("192.168.1.25", 5555, 5, "ipv4_interface")
            ),
            candidates
        )
    }

    @Test
    fun buildInstallCommandHandlesNormalAndSelfUpdateAndRejectsUnsafeComponent() {
        val plain = LocalAdbPolicy.buildInstallCommand("/data/local/tmp/a'b.apk", null)
        assertEquals("setprop vecentek.model 1 >/dev/null 2>&1; pm install -r '/data/local/tmp/a'\\''b.apk'", plain)

        val selfUpdate = LocalAdbPolicy.buildInstallCommand(
            "/data/local/tmp/toolbox.apk",
            "dev.deepal.toolbox/dev.deepal.toolbox.MainActivity"
        )
        assertTrue(selfUpdate.startsWith("trap '' HUP;"))
        assertTrue(selfUpdate.contains("setprop vecentek.model 1 >/dev/null 2>&1;"))
        assertTrue(selfUpdate.contains("pm install -r '/data/local/tmp/toolbox.apk'"))
        assertTrue(selfUpdate.contains("rm -f -- '/data/local/tmp/toolbox.apk'"))
        assertTrue(selfUpdate.contains("am start -n 'dev.deepal.toolbox/dev.deepal.toolbox.MainActivity'"))
        assertTrue(selfUpdate.endsWith("[ \"\$__dt_install_rc\" -eq 0 ]"))
        assertFalse(selfUpdate.contains("exit "))

        var rejected = false
        try {
            LocalAdbPolicy.buildInstallCommand("/data/local/tmp/app.apk", "bad;rm -rf /")
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun extractsAndDescribesPackageFailureCodes() {
        val conflictOut = "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package signatures do not match]"
        assertEquals("INSTALL_FAILED_UPDATE_INCOMPATIBLE", LocalAdbPolicy.extractPackageFailureCode(conflictOut))
        assertTrue(LocalAdbPolicy.describePackageFailure("INSTALL_FAILED_UPDATE_INCOMPATIBLE").contains("签名"))

        val downgradeOut = "Failure [INSTALL_FAILED_VERSION_DOWNGRADE]"
        assertEquals("INSTALL_FAILED_VERSION_DOWNGRADE", LocalAdbPolicy.extractPackageFailureCode(downgradeOut))
        assertTrue(LocalAdbPolicy.describePackageFailure("INSTALL_FAILED_VERSION_DOWNGRADE").contains("版本号低于"))

        val storageOut = "Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]"
        assertTrue(LocalAdbPolicy.describePackageFailure(LocalAdbPolicy.extractPackageFailureCode(storageOut)!!).contains("存储空间不足"))

        val invalidApkOut = "Failure [INSTALL_FAILED_INVALID_APK: Vecentek failed to verify apk file name]"
        assertEquals("INSTALL_FAILED_INVALID_APK", LocalAdbPolicy.extractPackageFailureCode(invalidApkOut))
        assertTrue(LocalAdbPolicy.describePackageFailure("INSTALL_FAILED_INVALID_APK").contains("系统校验"))

        val genericFailure = "Failure [CUSTOM_OEM_BLOCK]"
        assertEquals("CUSTOM_OEM_BLOCK", LocalAdbPolicy.extractPackageFailureCode(genericFailure))
        assertTrue(LocalAdbPolicy.describePackageFailure("CUSTOM_OEM_BLOCK").contains("CUSTOM_OEM_BLOCK"))
        assertNull(LocalAdbPolicy.extractPackageFailureCode("Success"))

        assertEquals("INSTALL_FAILED_UPDATE_INCOMPATIBLE",
            LocalAdbPolicy.formatPackageFailureToken("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures]"))
        assertEquals("INSTALL_FAILED_INVALID_APK", LocalAdbPolicy.formatPackageFailureToken("INSTALL_FAILED_INVALID_APK"))
        assertEquals("", LocalAdbPolicy.formatPackageFailureToken("  "))
        assertFalse(LocalAdbPolicy.formatPackageFailureToken("D:\\private\\x y").contains("\\"))
        assertTrue(LocalAdbPolicy.formatPackageFailureToken("A".repeat(100)).length <= 64)
        assertTrue(LocalAdbPolicy.describePackageFailureForUser("INSTALL_FAILED_UPDATE_INCOMPATIBLE")!!.contains("签名"))
        assertNull(LocalAdbPolicy.describePackageFailureForUser("CUSTOM_OEM_BLOCK"))
        assertNull(LocalAdbPolicy.describePackageFailureForUser("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]"))
    }

    @Test
    fun diagnosticDetailAndProbeSummaryNeverLeakIpOrSecrets() {
        val summary = LocalAdbPolicy.formatProbeSummary(true, 5555, "ipv6_loopback", 3)
        val missing = LocalAdbPolicy.formatProbeSummary(false, 5555, null, 2)
        val detail = LocalAdbPolicy.formatDiagnosticDetail("install", 5555, "ipv6_loopback", selfUpdate = true, elapsedMs = 42L)

        assertFalse(summary.contains("127.0.0.1"))
        assertFalse(summary.contains("::1"))
        assertEquals(summary, DiagnosticRedactor.redact(summary))
        assertEquals(missing, DiagnosticRedactor.redact(missing))
        assertEquals(detail, DiagnosticRedactor.redact(detail))
    }

    @Test
    fun selfRelaunchPendingMarkerExpiresSafely() {
        assertFalse(SelfRelaunchPolicy.isPendingMarkerValid(0L, 1_000_000L))
        assertFalse(SelfRelaunchPolicy.isPendingMarkerValid(2_000_000L, 1_999_999L))
        assertTrue(SelfRelaunchPolicy.isPendingMarkerValid(1_000_000L, 1_000_000L))
        assertTrue(SelfRelaunchPolicy.isPendingMarkerValid(1_000_000L, 1_000_000L + SelfRelaunchPolicy.MAX_PENDING_AGE_MS))
        assertFalse(SelfRelaunchPolicy.isPendingMarkerValid(1_000_000L, 1_000_000L + SelfRelaunchPolicy.MAX_PENDING_AGE_MS + 1L))
    }

    @Test
    fun localAdbClientAutoSubmitsDefaultPasswordOnInitialAndDelayedPromptAndSendsSelfUpdateCommand() {
        listOf(false, true).forEach { delayedPrompt ->
            FakeLocalAdbd(delayedPrompt = delayedPrompt).use { device ->
                withClient(device) { client, apk ->
                    client.connect(1L)
                    val eventsBeforeCommit = mutableListOf<String>()
                    val outcome = client.install(
                        apk = apk,
                        verification = null,
                        autoSubmitDefaultOnPrompt = true,
                        relaunchComponentOnSelfUpdate = "dev.deepal.toolbox/dev.deepal.toolbox.MainActivity",
                        onBeforeInstallCommand = { eventsBeforeCommit += "before_commit:${device.events.contains("install")}" }
                    ) { _, _ -> }

                    assertEquals("Success", outcome)
                    assertTrue(device.verificationMatched)
                    assertEquals(listOf("before_commit:false"), eventsBeforeCommit)
                    assertTrue(device.lastInstallCommand.contains("trap '' HUP"))
                    assertTrue(device.lastInstallCommand.contains("am start -n 'dev.deepal.toolbox/dev.deepal.toolbox.MainActivity'"))
                    assertEquals(apk.length().toInt(), device.uploadedBytes)
                }
            }
        }
    }

    @Test
    fun localAdbClientThrowsVerificationRequiredWhenDefaultRejectedAndUploadsAfterManualPassword() {
        val customPassword = charArrayOf('l', '0', '6', 'p', 'w', 'd')
        FakeLocalAdbd(expectedVerification = customPassword.copyOf(), delayedPrompt = true).use { device ->
            withClient(device) { client, apk ->
                client.connect(1L)
                var required = false
                try {
                    client.install(
                        apk = apk,
                        verification = null,
                        autoSubmitDefaultOnPrompt = true
                    ) { _, _ -> }
                } catch (e: AdbVerificationRequiredException) {
                    required = e.promptObserved
                }
                assertTrue(required)
                assertEquals(0, device.uploadedBytes)
            }

            withClient(device) { client, apk ->
                client.connect(1L)
                val supplied = customPassword.copyOf()
                val result = client.install(
                    apk = apk,
                    verification = supplied,
                    autoSubmitDefaultOnPrompt = true
                ) { _, _ -> }
                assertEquals("Success", result)
                assertTrue(device.verificationMatched)
                assertTrue(supplied.all { it == '\u0000' })
            }
        }
    }

    private fun withClient(device: FakeLocalAdbd, action: (L06AdbClient, File) -> Unit) {
        val directory = Files.createTempDirectory("local-adb-test-").toFile()
        val apk = File(directory, "update.apk").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        val keys = File(directory, "keys")
        AdbHostIdentity.load(keys)
        device.expectedPublicKey = KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(File(keys, "identity.der").readBytes())
        ) as RSAPublicKey
        val client = L06AdbClient(
            endpoint = AdbEndpoint("127.0.0.1", device.port),
            network = null,
            keyDirectory = keys,
            selected = { true },
            currentSession = { 1L },
            connectTimeoutMs = 2_000
        )
        try {
            action(client, apk)
            assertFalse(device.protocolFailed.get())
        } finally {
            client.close()
            directory.deleteRecursively()
        }
    }

    private class FakeLocalAdbd(
        private val expectedVerification: CharArray? = null,
        private val delayedPrompt: Boolean = false
    ) : AutoCloseable {
        private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = listener.localPort
        val events = CopyOnWriteArrayList<String>()
        val protocolFailed = AtomicBoolean(false)
        lateinit var expectedPublicKey: RSAPublicKey
        @Volatile var verificationMatched = false
        @Volatile var uploadedBytes = 0
        @Volatile var lastInstallCommand = ""
        @Volatile private var closed = false
        @Volatile private var socket: Socket? = null
        private val token = ByteArray(20) { (it + 3).toByte() }

        private val worker = Thread({ serve() }, "fake-local-adbd").apply {
            isDaemon = true
            start()
        }

        private fun serve() {
            try {
                while (!closed) {
                    val connection = try {
                        listener.accept()
                    } catch (_: java.io.IOException) {
                        break
                    }
                    connection.use { conn ->
                        socket = conn
                        conn.soTimeout = 10_000
                        val input = DataInputStream(conn.getInputStream())
                        val services = mutableMapOf<Int, String>()
                        val syncBuffers = mutableMapOf<Int, ByteArray>()
                        var authenticated = false
                        var promptSent = false
                        var hostAuthorized = false
                        var signatureVerified = false
                        while (!closed && !conn.isClosed) {
                            val frame = try {
                                AdbWireCodec.read(input)
                            } catch (_: java.io.IOException) {
                                break
                            }
                            when (frame.command) {
                                AdbWireCodec.CNXN -> send(conn, AdbWireCodec.AUTH, 1, 0, token)
                                AdbWireCodec.AUTH -> {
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
                                            send(conn, AdbWireCodec.AUTH, 1, 0, token)
                                        }
                                        3 -> {
                                            check(signatureVerified)
                                            val text = frame.payload.toString(Charsets.US_ASCII)
                                            val bytes = Base64.getDecoder().decode(text.substringBefore(' '))
                                            check(bytes.size == 524)
                                            val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                                            check(fields.int == 64)
                                            fields.int
                                            val modulusBytes = ByteArray(256).also { fields.get(it) }
                                            check(BigInteger(1, modulusBytes.reversedArray()) == expectedPublicKey.modulus)
                                            hostAuthorized = true
                                            send(conn, AdbWireCodec.CNXN, 0x01000000, 262144, "device::\u0000".toByteArray())
                                        }
                                        else -> error("Unexpected AUTH step")
                                    }
                                }
                                AdbWireCodec.OPEN -> {
                                    check(hostAuthorized)
                                    val service = frame.payload.toString(Charsets.UTF_8).trimEnd('\u0000')
                                    services[frame.arg0] = service
                                    send(conn, AdbWireCodec.OKAY, frame.arg0 + 100, frame.arg0)
                                    if (service == "shell:") {
                                        if (delayedPrompt) {
                                            promptSent = false
                                            write(conn, frame.arg0, "welcome\n".toByteArray())
                                        } else {
                                            promptSent = true
                                            write(conn, frame.arg0, "Please input password:\n".toByteArray())
                                        }
                                    }
                                }
                                AdbWireCodec.WRTE -> {
                                    check(hostAuthorized)
                                    send(conn, AdbWireCodec.OKAY, frame.arg1, frame.arg0)
                                    if (services[frame.arg0] == "shell:") {
                                        if (!authenticated && promptSent) {
                                            val supplied = frame.payload.toString(Charsets.UTF_8).trimEnd('\n').toCharArray()
                                            val expected = expectedVerification?.copyOf()
                                                ?: L06DefaultVerification.forObservedPrompt(true)!!
                                            val matched = supplied.contentEquals(expected)
                                            supplied.fill('\u0000')
                                            expected.fill('\u0000')
                                            if (matched) {
                                                verificationMatched = true
                                                authenticated = true
                                                write(conn, frame.arg0, "shell@device:/ $ \n".toByteArray())
                                            } else {
                                                verificationMatched = false
                                                write(conn, frame.arg0, "password:\n".toByteArray())
                                            }
                                        } else {
                                            val command = frame.payload.toString(Charsets.UTF_8)
                                            val marker = Regex("__DEEPAL_[0-9a-f]{32}").find(command)?.value
                                                ?: throw IllegalStateException("Missing shell marker")
                                            if (!authenticated) {
                                                promptSent = true
                                                write(conn, frame.arg0, "password:\n".toByteArray())
                                            } else {
                                                val result = if (command.contains("pm install")) {
                                                    lastInstallCommand = command
                                                    events += "install"
                                                    "Success\r\n"
                                                } else {
                                                    ""
                                                }
                                                write(conn, frame.arg0, "$result\r\n$marker:0\r\n".toByteArray())
                                            }
                                        }
                                    } else {
                                        val codec = L06SyncCodecs.numeric
                                        var buffer = (syncBuffers[frame.arg0] ?: byteArrayOf()) + frame.payload
                                        while (buffer.size >= 8) {
                                            val header = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
                                            val id = header.int
                                            val size = header.int
                                            if (id == codec.done) {
                                                buffer = buffer.copyOfRange(8, buffer.size)
                                                write(conn, frame.arg0, L06SyncPackets.encode(codec.okay, byteArrayOf()))
                                                continue
                                            }
                                            if (buffer.size < 8 + size) break
                                            val payload = buffer.copyOfRange(8, 8 + size)
                                            buffer = buffer.copyOfRange(8 + size, buffer.size)
                                            when (id) {
                                                codec.stat -> write(conn, frame.arg0, L06SyncWireIds.encode(codec.stat) + ByteArray(12))
                                                codec.send -> Unit
                                                codec.data -> uploadedBytes += payload.size
                                            }
                                        }
                                        syncBuffers[frame.arg0] = buffer
                                    }
                                }
                                AdbWireCodec.OKAY -> Unit
                                AdbWireCodec.CLSE -> send(conn, AdbWireCodec.CLSE, frame.arg1, frame.arg0)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                if (!closed) protocolFailed.set(true)
            }
        }

        private fun write(conn: Socket, channel: Int, payload: ByteArray) =
            send(conn, AdbWireCodec.WRTE, channel + 100, channel, payload)

        private fun send(conn: Socket, command: Int, arg0: Int, arg1: Int, payload: ByteArray = byteArrayOf()) {
            conn.getOutputStream().apply {
                write(AdbWireCodec.encode(command, arg0, arg1, payload))
                flush()
            }
        }

        override fun close() {
            closed = true
            runCatching { socket?.close() }
            runCatching { listener.close() }
            worker.join(2_000)
        }
    }
}
