package dev.deepal.toolbox.adb

import android.net.Network
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.CharBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import javax.crypto.Cipher
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class AdbWireFrame(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

internal class AdbFrameInbox {
    private val byChannel = mutableMapOf<Int, ArrayDeque<AdbWireFrame>>()

    fun offer(frame: AdbWireFrame) {
        byChannel.getOrPut(frame.arg1) { ArrayDeque() }.addLast(frame)
    }

    fun poll(channelId: Int): AdbWireFrame? {
        val queue = byChannel[channelId] ?: return null
        if (queue.isEmpty()) return null
        val frame = queue.removeFirst()
        if (queue.isEmpty()) byChannel.remove(channelId)
        return frame
    }

    fun clear() = byChannel.clear()
}

internal object AdbChannelPayloads {
    fun consume(buffer: ByteArray, maximumBytes: Int): Pair<ByteArray, ByteArray> {
        val count = minOf(buffer.size, maximumBytes.coerceAtLeast(0))
        return buffer.copyOfRange(0, count) to buffer.copyOfRange(count, buffer.size)
    }
}

internal object AdbWireCodec {
    const val CNXN = 0x4e584e43
    const val AUTH = 0x48545541
    const val OPEN = 0x4e45504f
    const val OKAY = 0x59414b4f
    const val WRTE = 0x45545257
    const val CLSE = 0x45534c43
    const val STLS = 0x534c5453
    const val MAX_PAYLOAD = 1_048_576
    const val LOCAL_MAX_DATA = 262_144
    fun maxFramePayload(peerMaxData: Int): Int = minOf(peerMaxData, LOCAL_MAX_DATA)

    fun encode(command: Int, arg0: Int, arg1: Int, payload: ByteArray = byteArrayOf()): ByteArray {
        require(payload.size <= MAX_PAYLOAD)
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(payload.size)
            .putInt(payload.sumOf { it.toInt() and 0xff }).putInt(command.inv()).array()
        return header + payload
    }

    fun read(input: DataInputStream): AdbWireFrame {
        val header = ByteArray(24)
        input.readFully(header)
        val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = fields.int
        val arg0 = fields.int
        val arg1 = fields.int
        val length = fields.int
        val checksum = fields.int
        require(fields.int == command.inv()) { "ADB 帧标识无效。" }
        require(length in 0..MAX_PAYLOAD) { "ADB 帧长度超出范围。" }
        val payload = ByteArray(length)
        input.readFully(payload)
        require(payload.sumOf { it.toInt() and 0xff } == checksum) { "ADB 帧校验失败。" }
        return AdbWireFrame(command, arg0, arg1, payload)
    }

}

internal data class L06SyncCodec(
    val stat: Int,
    val send: Int,
    val data: Int,
    val done: Int,
    val okay: Int,
    val fail: Int,
    val recv: Int
)

data class L06RemoteStat(val mode: Int, val sizeBytes: Long, val modifiedEpochSeconds: Long)

internal object L06SyncCodecs {
    val numeric = L06SyncCodec(2, 4, 6, 7, 7, 8, 5)
    val ascii = L06SyncCodec(0x54415453, 0x444E4553, 0x41544144, 0x454E4F44, 0x59414B4F, 0x4C494146, 0x56434552)
}

internal object L06SyncWireIds {
    fun encode(id: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(id).array()
    fun encode(id: String): ByteArray {
        require(id.length == 4)
        return id.toByteArray(Charsets.US_ASCII)
    }
}

internal object L06SyncPackets {
    fun encode(id: Int, bytes: ByteArray): ByteArray = encode(L06SyncWireIds.encode(id), bytes)

    fun encode(id: String, bytes: ByteArray): ByteArray = encode(L06SyncWireIds.encode(id), bytes)

    private fun encode(id: ByteArray, bytes: ByteArray): ByteArray =
        ByteBuffer.allocate(id.size + Int.SIZE_BYTES + bytes.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put(id)
            .putInt(bytes.size)
            .put(bytes)
            .array()
}

internal class AdbVerificationRequiredException(val promptObserved: Boolean = false) : IllegalStateException(
    "所选 L06 设备要求额外验证。留空使用内置默认值，也可以输入该设备的调试密码。"
)
internal class AdbVerificationRejectedException : IllegalStateException(
    "所选 L06 设备未接受当次验证，未上传 APK。"
)

internal object L06DefaultVerification {
    private const val VALUE = "adb36987"
    fun forObservedPrompt(promptObserved: Boolean): CharArray? = if (promptObserved) VALUE.toCharArray() else null
}

internal object AdbVerificationPolicy {
    fun maySubmit(promptObserved: Boolean, selected: Boolean, connected: Boolean): Boolean =
        promptObserved && selected && connected
}

internal class AdbHostIdentity(private val privateEncoded: ByteArray, private val public: RSAPublicKey) {
    fun sign(token: ByteArray): ByteArray {
        val privateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privateEncoded))
        val digestInfo = SHA1_DIGEST_INFO_PREFIX + token
        return Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
            init(Cipher.ENCRYPT_MODE, privateKey)
            doFinal(digestInfo)
        }
    }

    fun publicPayload(): ByteArray {
        val modulus = public.modulus.toByteArray().let { if (it.size == 257) it.copyOfRange(1, it.size) else it }
        require(modulus.size == 256)
        val little = modulus.reversedArray()
        val first = ByteBuffer.wrap(little).order(ByteOrder.LITTLE_ENDIAN).int
        var inverse = 1
        repeat(5) { inverse *= (2 - first * inverse) }
        val result = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN).putInt(64).putInt(-inverse).put(little)
        val rr = java.math.BigInteger.ONE.shiftLeft(4096).mod(public.modulus).toByteArray()
            .let { if (it.size == 257) it.copyOfRange(1, it.size) else it }.reversedArray()
        result.put(rr.copyOf(256)).putInt(public.publicExponent.toInt())
        return (Base64.getEncoder().encodeToString(result.array()) + " toolbox@local\u0000").toByteArray()
    }

    companion object {
        private val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )

        private val loadLock = Any()

        fun load(directory: File): AdbHostIdentity = synchronized(loadLock) {
            directory.mkdirs()
            val privateFile = File(directory, "identity.pk8")
            val publicFile = File(directory, "identity.der")
            val factory = KeyFactory.getInstance("RSA")
            if (!privateFile.isFile || !publicFile.isFile) {
                val generator = KeyPairGenerator.getInstance("RSA")
                generator.initialize(2048)
                val pair = generator.generateKeyPair()
                privateFile.writeBytes(pair.private.encoded)
                publicFile.writeBytes(pair.public.encoded)
            }
            val privateEncoded = privateFile.readBytes()
            AdbHostIdentity(privateEncoded, factory.generatePublic(X509EncodedKeySpec(publicFile.readBytes())) as RSAPublicKey)
        }
    }
}

internal class L06AdbClient(
    private val endpoint: AdbEndpoint,
    private val network: Network?,
    private val keyDirectory: File,
    private val defaultVerification: (Boolean) -> CharArray? = L06DefaultVerification::forObservedPrompt,
    private val selected: () -> Boolean,
    private val currentSession: () -> Long,
    private val localBindAddress: InetAddress? = null,
    private val connectTimeoutMs: Int = 8_000,
    private val authConfirmTimeoutMs: Int = 60_000,
    private val onAwaitingDeviceAuth: (() -> Unit)? = null,
    private val transferAckTimeoutMs: Int = TRANSFER_ACK_TIMEOUT_MS,
    private val probeTimeoutMs: Int = PROBE_TIMEOUT_MS
) : AutoCloseable {
    private val socket = Socket()
    private lateinit var input: DataInputStream
    private val remoteIds = mutableMapOf<Int, Int>()
    private val pendingPayloads = mutableMapOf<Int, ByteArrayOutputStream>()
    private val deferredFrames = AdbFrameInbox()
    private val acknowledgedChannels = mutableSetOf<Int>()
    private val closedChannels = mutableSetOf<Int>()
    private val installInProgress = java.util.concurrent.atomic.AtomicBoolean(false)
    private var nextLocalId = 1
    private var pendingVerificationChannel: Int? = null
    private var pendingVerificationPromptObserved = false
    private var authorizedShellChannel: Int? = null
    @Volatile private var connected = false
    @Volatile private var closed = false
    private var sessionId = 0L
    @Volatile private var peerMaxData = AdbWireCodec.LOCAL_MAX_DATA

    fun isShellAuthorized(): Boolean = authorizedShellChannel != null && connected && !closed

    fun invalidateAuthorization() {
        pendingVerificationChannel = null
        pendingVerificationPromptObserved = false
        authorizedShellChannel = null
    }

    fun invalidatePendingVerification() {
        pendingVerificationChannel = null
        pendingVerificationPromptObserved = false
        if (authorizedShellChannel == null) close()
    }

    fun connect(currentSessionId: Long) {
        sessionId = currentSessionId
        try {
            connectSocket()
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun connectSocket() {
        check(!closed && selected() && sessionId == currentSession()) { "设备连接已取消，未发起授权。" }
        require(endpoint.kind == AdbServiceKind.LEGACY) { "L06 兼容模式只支持传统 ADB 连接服务。" }
        val address = AdbNetworkPolicy.numericAddress(endpoint.host, endpoint.interfaceIndex)
        socket.tcpNoDelay = true
        when {
            network != null -> network.bindSocket(socket)
            localBindAddress != null -> socket.bind(InetSocketAddress(localBindAddress, 0))
        }
        socket.connect(InetSocketAddress(address, endpoint.port), connectTimeoutMs)
        input = DataInputStream(socket.getInputStream())
        writeFrame(AdbWireCodec.CNXN, 0x01000000, AdbWireCodec.LOCAL_MAX_DATA, "host::features=cmd\u0000".toByteArray())
        val identity by lazy { AdbHostIdentity.load(keyDirectory) }
        socket.soTimeout = 15_000
        var authStep = 0
        while (authStep < 3) {
            val frame = nextFrame()
            when (frame.command) {
                AdbWireCodec.CNXN -> {
                    socket.soTimeout = 15_000
                    require(frame.arg1 > 0) { "设备公布的 ADB 帧上限无效。" }
                    peerMaxData = AdbWireCodec.maxFramePayload(frame.arg1)
                    check(selected() && sessionId == currentSession()) { "设备连接已过期，旧会话已关闭。" }
                    connected = true
                    return
                }
                AdbWireCodec.STLS -> throw IllegalStateException("设备要求标准 ADB 无线配对，请使用标准 ADB 模式。")
                AdbWireCodec.AUTH -> {
                    require(frame.arg0 == 1 && frame.payload.size == 20) { "设备 ADB 授权请求无效。" }
                    if (authStep == 1) {
                        onAwaitingDeviceAuth?.invoke()
                        socket.soTimeout = authConfirmTimeoutMs
                    }
                    val (type, payload) = if (authStep == 0) 2 to identity.sign(frame.payload) else 3 to identity.publicPayload()
                    writeFrame(AdbWireCodec.AUTH, type, 0, payload)
                    authStep++
                }
                AdbWireCodec.CLSE -> throw IllegalStateException("设备关闭了 ADB 连接。")
                else -> throw IllegalStateException("设备返回了未知 ADB 授权结果。")
            }
        }
        throw IllegalStateException("设备尚未确认本机生成的调试密钥，请在设备授权提示中确认后重试。")
    }

    fun install(apk: File, verification: CharArray?, progress: (String, Int) -> Unit): String =
        install(
            apk = apk,
            verification = verification,
            autoSubmitDefaultOnPrompt = false,
            relaunchComponentOnSelfUpdate = null,
            onBeforeInstallCommand = null,
            progress = progress
        )

    fun install(
        apk: File,
        verification: CharArray?,
        autoSubmitDefaultOnPrompt: Boolean,
        relaunchComponentOnSelfUpdate: String? = null,
        onBeforeInstallCommand: (() -> Unit)? = null,
        progress: (String, Int) -> Unit
    ): String {
        check(installInProgress.compareAndSet(false, true)) { "当前设备正在执行安装操作。" }
        try {
            return installLocked(
                apk = apk,
                verification = verification,
                autoSubmitDefaultOnPrompt = autoSubmitDefaultOnPrompt,
                relaunchComponentOnSelfUpdate = relaunchComponentOnSelfUpdate,
                onBeforeInstallCommand = onBeforeInstallCommand,
                progress = progress
            )
        } finally {
            installInProgress.set(false)
        }
    }

    private fun installLocked(
        apk: File,
        verification: CharArray?,
        autoSubmitDefaultOnPrompt: Boolean,
        relaunchComponentOnSelfUpdate: String?,
        onBeforeInstallCommand: (() -> Unit)?,
        progress: (String, Int) -> Unit
    ): String {
        check(connected && !closed) { "请先连接已选中的设备。" }
        require(apk.isFile && apk.extension.equals("apk", true) && apk.length() > 0) { "所选 APK 不可用。" }
        var shell = pendingVerificationChannel ?: authorizedShellChannel
        if (shell == null) shell = openChannel("shell:")
        val temporary = "/data/local/tmp/deepal-toolbox-${UUID.randomUUID().toString().replace("-", "")}.apk"
        val retryVerification = verification?.copyOf()
        var transferStarted = false
        var cleanupHandledInCommand = false
        var success = false
        try {
            val promptText = readQuiet(shell, 1500)
            if (!autoSubmitDefaultOnPrompt && AdbPasswordPrompt.isPrompt(promptText) && verification == null) {
                pendingVerificationPromptObserved = true
                pendingVerificationChannel = shell
                throw AdbVerificationRequiredException(promptObserved = true)
            }
            val shellPort = object : L06ShellAuthorizationPort {
                override fun submitVerification(value: CharArray): String {
                    checkCurrentSession("设备选择已改变，未发送认证内容。")
                    val encoded = Charsets.UTF_8.encode(CharBuffer.wrap(value))
                    val payload = ByteArray(encoded.remaining() + 1)
                    encoded.get(payload, 0, payload.size - 1)
                    payload[payload.lastIndex] = 10
                    try {
                        writeChannel(shell, payload)
                    } finally {
                        payload.fill(0)
                    }
                    return readQuiet(shell, 1500)
                }

                override fun proveShellAuthorization(): Boolean {
                    checkCurrentSession("设备选择已改变，未执行 shell 验证。")
                    val result = command(shell, ":", 3000)
                    return AdbShellProof.isSuccessful(result.output, result.marker)
                }
            }
            val executeInstallBody: () -> String = {
                checkCurrentSession("设备连接已取消，未上传 APK。")
                checkCurrentSession("设备选择已改变，未上传 APK。")
                pendingVerificationPromptObserved = false
                pendingVerificationChannel = null
                authorizedShellChannel = shell
                progress("正在确认设备文件传输…", 0)
                checkCurrentSession("设备连接已取消，未上传 APK。")
                val syncCodec = detectSyncCodec()
                checkCurrentSession("设备连接已取消，未上传 APK。")
                checkCurrentSession("设备选择已改变，未上传 APK。")
                transferStarted = true
                val sync = openChannel("sync:")
                progress("sync_opened", 0)
                try {
                    checkCurrentSession("设备连接已取消，未上传 APK。")
                    progress("正在传送 APK…", 0)
                    upload(sync, apk, temporary, syncCodec) { percent -> progress("正在传送 APK…", percent) }
                } finally { closeChannel(sync) }
                progress("正在安装应用…", 100)
                val commandText = LocalAdbPolicy.buildInstallCommand(temporary, relaunchComponentOnSelfUpdate)
                checkCurrentSession("设备连接已取消，未执行安装命令。")
                checkCurrentSession("设备选择已改变，未执行安装命令。")
                onBeforeInstallCommand?.invoke()
                val result = command(shell, commandText, 180_000)
                if (relaunchComponentOnSelfUpdate != null) {
                    cleanupHandledInCommand = true
                }
                if (!AdbNetworkPolicy.isExplicitSuccess(result.output, 0)) {
                    val failureCode = LocalAdbPolicy.extractPackageFailureCode(result.output)
                    if (failureCode != null) {
                        throw LocalAdbPackageRejectedException(
                            LocalAdbPolicy.describePackageFailure(failureCode),
                            failureCode
                        )
                    }
                    throw IllegalStateException("所选设备未返回 Success 安装标记。")
                }
                success = true
                "Success"
            }
            val maxAuthAttempts = if (autoSubmitDefaultOnPrompt) 2 else 1
            for (attempt in 1..maxAuthAttempts) {
                val promptObservedBeforeAttempt = pendingVerificationPromptObserved || AdbPasswordPrompt.isPrompt(promptText)
                val attemptVerification = if (attempt == 1) verification else retryVerification
                try {
                    return L06AuthorizationGate(defaultVerification).authorizeThen(
                        promptText,
                        selectedDevice = selected(),
                        connectedSession = connected,
                        selectedSessionId = sessionId,
                        currentSessionId = currentSession(),
                        port = shellPort,
                        previousPromptObserved = pendingVerificationPromptObserved,
                        suppliedVerification = attemptVerification,
                        afterAuthorization = executeInstallBody
                    )
                } catch (error: AdbVerificationRequiredException) {
                    pendingVerificationPromptObserved = error.promptObserved || pendingVerificationPromptObserved
                    pendingVerificationChannel = shell
                    authorizedShellChannel = null
                    val canRetryDelayedPrompt = autoSubmitDefaultOnPrompt &&
                        attempt == 1 &&
                        !promptObservedBeforeAttempt &&
                        error.promptObserved
                    if (!canRetryDelayedPrompt) {
                        throw error
                    }
                } catch (error: AdbVerificationRejectedException) {
                    pendingVerificationChannel = shell
                    authorizedShellChannel = null
                    throw error
                }
            }
            throw AdbVerificationRequiredException(promptObserved = pendingVerificationPromptObserved)
        } finally {
            retryVerification?.fill('\u0000')
            verification?.fill('\u0000')
            if (!cleanupHandledInCommand &&
                AdbUploadCleanupPolicy.shouldRemoveTemporaryFile(transferStarted, connected, closed)
            ) {
                runCatching { command(shell, "rm -f -- '$temporary'", 5_000) }
            }
            if (authorizedShellChannel != shell && pendingVerificationChannel != shell) runCatching { closeChannel(shell) }
            if (!success && pendingVerificationChannel == null && authorizedShellChannel == null) close()
        }
    }

    fun authorizeShell(
        verification: CharArray? = null,
        autoSubmitDefaultOnPrompt: Boolean = true
    ): Int {
        check(connected && !closed) { "请先连接本机 ADB。" }
        authorizedShellChannel?.takeIf { it !in closedChannels }?.let {
            verification?.fill('\u0000')
            return it
        }
        val shell = pendingVerificationChannel ?: openChannel("shell:")
        val retryVerification = verification?.copyOf()
        var success = false
        try {
            val promptText = readQuiet(
                shell,
                1_200,
                stopOnPasswordPrompt = true,
                stopOnShellPrompt = true
            )
            if (!autoSubmitDefaultOnPrompt && AdbPasswordPrompt.isPrompt(promptText) && verification == null) {
                pendingVerificationPromptObserved = true
                pendingVerificationChannel = shell
                throw AdbVerificationRequiredException(promptObserved = true)
            }
            val shellPort = createShellAuthPort(shell, "设备连接已失效，未执行命令。")
            val maxAuthAttempts = if (autoSubmitDefaultOnPrompt) 2 else 1
            for (attempt in 1..maxAuthAttempts) {
                val promptObservedBeforeAttempt = pendingVerificationPromptObserved || AdbPasswordPrompt.isPrompt(promptText)
                val attemptVerification = if (attempt == 1) verification else retryVerification
                try {
                    L06AuthorizationGate(defaultVerification).authorize(
                        promptText = promptText,
                        selectedDevice = selected(),
                        connectedSession = connected,
                        selectedSessionId = sessionId,
                        currentSessionId = currentSession(),
                        port = shellPort,
                        previousPromptObserved = pendingVerificationPromptObserved,
                        suppliedVerification = attemptVerification
                    )
                    pendingVerificationPromptObserved = false
                    pendingVerificationChannel = null
                    authorizedShellChannel = shell
                    success = true
                    return shell
                } catch (error: AdbVerificationRequiredException) {
                    pendingVerificationPromptObserved = error.promptObserved || pendingVerificationPromptObserved
                    pendingVerificationChannel = shell
                    authorizedShellChannel = null
                    val canRetryDelayedPrompt = autoSubmitDefaultOnPrompt &&
                        attempt == 1 &&
                        !promptObservedBeforeAttempt &&
                        error.promptObserved
                    if (!canRetryDelayedPrompt) throw error
                } catch (error: AdbVerificationRejectedException) {
                    pendingVerificationChannel = shell
                    authorizedShellChannel = null
                    throw error
                }
            }
            throw AdbVerificationRequiredException(promptObserved = pendingVerificationPromptObserved)
        } finally {
            retryVerification?.fill('\u0000')
            verification?.fill('\u0000')
            if (!success && authorizedShellChannel != shell && pendingVerificationChannel != shell) {
                runCatching { closeChannel(shell) }
            }
        }
    }

    fun execShell(
        shellCommand: String,
        timeoutMs: Int = 15_000,
        verification: CharArray? = null,
        autoSubmitDefaultOnPrompt: Boolean = true
    ): LocalShellResult {
        val output = StringBuilder()
        val exitCode = streamShell(
            shellCommand = shellCommand,
            timeoutMs = timeoutMs,
            verification = verification,
            autoSubmitDefaultOnPrompt = autoSubmitDefaultOnPrompt
        ) { line ->
            if (output.isNotEmpty()) output.append('\n')
            output.append(line)
        }
        return LocalShellResult(
            exitCode = exitCode,
            stdout = output.toString().trimEnd('\n'),
            transport = LocalAdbTransportKind.DIRECT_5555
        )
    }

    fun streamShell(
        shellCommand: String,
        timeoutMs: Int = 20_000,
        verification: CharArray? = null,
        autoSubmitDefaultOnPrompt: Boolean = true,
        onLine: (String) -> Unit
    ): Int {
        val shell = authorizeShell(verification, autoSubmitDefaultOnPrompt)
        val token = UUID.randomUUID().toString().replace("-", "")
        val startMarker = "__DEEPAL_S_$token"
        val endMarker = "__DEEPAL_E_$token"
        val wrapped = LocalAdbPolicy.buildMarkedShellCommand(shellCommand, startMarker, endMarker)
        writeChannel(shell, wrapped.toByteArray(Charsets.UTF_8))

        val lineBytes = ByteArrayOutputStream(512)
        var capturing = false
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        while (System.nanoTime() < deadline) {
            val remaining = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1).toInt()
            val chunk = readChannelBytesAvailable(shell, remaining)
            for (b in chunk) {
                if (b == '\n'.code.toByte()) {
                    val rawLine = lineBytes.toByteArray().toString(Charsets.UTF_8).trimEnd('\r')
                    lineBytes.reset()
                    if (!capturing) {
                        if (rawLine == startMarker) capturing = true
                    } else if (rawLine.startsWith("$endMarker:")) {
                        val code = rawLine.substring(endMarker.length + 1).trim().toIntOrNull()
                            ?: throw IllegalStateException("本机 ADB 命令返回了无效退出码。")
                        return code
                    } else {
                        onLine(rawLine)
                    }
                } else {
                    lineBytes.write(b.toInt() and 0xff)
                }
            }
            if (!capturing && lineBytes.size() > 0) {
                val partial = lineBytes.toByteArray().toString(Charsets.UTF_8)
                if (AdbPasswordPrompt.isPrompt(partial)) {
                    pendingVerificationPromptObserved = true
                    pendingVerificationChannel = shell
                    authorizedShellChannel = null
                    throw AdbVerificationRequiredException(promptObserved = true)
                }
            }
        }
        throw java.util.concurrent.TimeoutException("等待本机 ADB 执行命令超时。")
    }

    private fun createShellAuthPort(shell: Int, staleMessage: String): L06ShellAuthorizationPort =
        object : L06ShellAuthorizationPort {
            override fun submitVerification(value: CharArray): String {
                checkCurrentSession(staleMessage)
                val encoded = Charsets.UTF_8.encode(CharBuffer.wrap(value))
                val payload = ByteArray(encoded.remaining() + 1)
                encoded.get(payload, 0, payload.size - 1)
                payload[payload.lastIndex] = 10
                try {
                    writeChannel(shell, payload)
                } finally {
                    payload.fill(0)
                }
                return readQuiet(
                    shell,
                    1500,
                    stopOnPasswordPrompt = true,
                    stopOnShellPrompt = true
                )
            }

            override fun proveShellAuthorization(): Boolean {
                checkCurrentSession(staleMessage)
                val result = command(shell, ":", 3000)
                return AdbShellProof.isSuccessful(result.output, result.marker)
            }
        }

    fun cancelInstall() {
        close()
    }

    fun isInstallInProgress(): Boolean = installInProgress.get()

    fun syncStat(remotePath: String): L06RemoteStat {
        checkCurrentSession("设备连接已取消，未读取远端文件状态。")
        require(remotePath.isNotBlank() && !remotePath.contains('\u0000')) { "远端文件路径无效。" }
        val codec = detectSyncCodec()
        val channel = openChannel("sync:")
        try {
            writeChannel(channel, syncPacket(codec.stat, remotePath.toByteArray(Charsets.UTF_8)))
            val response = readChannelUInt32(channel, 5_000)
            if (response == codec.fail) throw IllegalStateException("设备拒绝读取远端文件状态。")
            check(response == codec.stat) { "设备返回了无效的文件状态。" }
            val fields = ByteBuffer.wrap(readChannelBytes(channel, 12, 5_000)).order(ByteOrder.LITTLE_ENDIAN)
            return L06RemoteStat(fields.int, fields.int.toLong() and 0xffff_ffffL, fields.int.toLong() and 0xffff_ffffL).also {
                check(it.mode != 0) { "远端文件不存在或无法读取。" }
            }
        } finally { runCatching { closeChannel(channel) } }
    }

    fun syncRecv(
        remotePath: String,
        output: java.io.OutputStream,
        expectedBytes: Long? = null,
        progress: (Long, Long?) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ) {
        checkCurrentSession("设备连接已取消，未读取远端文件。")
        require(remotePath.isNotBlank() && !remotePath.contains('\u0000')) { "远端文件路径无效。" }
        require(expectedBytes == null || expectedBytes >= 0L) { "预期文件大小无效。" }
        check(!isCancelled()) { "文件传输已取消。" }
        val codec = detectSyncCodec()
        val channel = openChannel("sync:")
        var received = 0L
        try {
            writeChannel(channel, syncPacket(codec.recv, remotePath.toByteArray(Charsets.UTF_8)))
            while (true) {
                check(!isCancelled()) { "文件传输已取消。" }
                when (val id = readChannelUInt32(channel, 15_000)) {
                    codec.data -> {
                        val length = readChannelUInt32(channel, 15_000)
                        require(length in 0..1_048_576) { "设备返回的数据块大小无效。" }
                        require(expectedBytes == null || length <= expectedBytes - received) { "设备返回的文件超过预期大小。" }
                        val bytes = readChannelBytes(channel, length, 15_000)
                        output.write(bytes)
                        received += bytes.size
                        progress(received, expectedBytes)
                    }
                    codec.done -> {
                        readChannelUInt32(channel, 5_000)
                        require(expectedBytes == null || received == expectedBytes) { "设备返回的文件不完整。" }
                        progress(received, expectedBytes)
                        return
                    }
                    codec.fail -> {
                        val length = readChannelUInt32(channel, 5_000)
                        require(length in 0..64 * 1024) { "设备返回的错误响应大小无效。" }
                        if (length > 0) readChannelBytes(channel, length, 5_000)
                        throw IllegalStateException("设备拒绝读取远端文件。")
                    }
                    else -> throw IllegalStateException("设备返回了无效的文件传输响应：$id。")
                }
            }
        } finally { runCatching { closeChannel(channel) } }
    }

    fun syncPush(
        input: java.io.InputStream,
        remotePath: String,
        fileMode: Int = 0x81B4,
        totalBytes: Long? = null,
        progress: (Long, Long?) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ) {
        checkCurrentSession("设备连接已取消，未上传文件。")
        require(remotePath.isNotBlank() && !remotePath.contains('\u0000')) { "远端文件路径无效。" }
        require(totalBytes == null || totalBytes >= 0L) { "预期文件大小无效。" }
        check(!isCancelled()) { "文件传输已取消。" }
        // 包括拆分 APK 在内的流式上传同样必须先完成 shell 认证。
        authorizeShell()
        val codec = detectSyncCodec()
        val channel = openChannel("sync:")
        var sent = 0L
        try {
            writeChannel(channel, syncPacket(codec.send, "$remotePath,$fileMode".toByteArray(Charsets.UTF_8)))
            val buffer = ByteArray(64 * 1024)
            while (true) {
                check(!isCancelled()) { "文件传输已取消。" }
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                require(totalBytes == null || count <= totalBytes - sent) { "待上传文件超过预期大小。" }
                val packet = syncPacket(codec.data, buffer.copyOf(count))
                writeChannel(channel, packet, transferAckTimeoutMs) { check(!isCancelled()) }
                packet.fill(0)
                sent += count
                progress(sent, totalBytes)
            }
            check(!isCancelled()) { "文件传输已取消。" }
            require(totalBytes == null || sent == totalBytes) { "待上传文件不完整。" }
            writeChannel(channel, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(codec.done).putInt((System.currentTimeMillis() / 1000).toInt()).array(), transferAckTimeoutMs)
            val reply = readChannelUInt32(channel, transferAckTimeoutMs)
            val size = readChannelUInt32(channel, transferAckTimeoutMs)
            if (reply == codec.fail) {
                val errorSize = size.coerceAtMost(64 * 1024)
                if (errorSize > 0) readChannelBytes(channel, errorSize, transferAckTimeoutMs)
                throw IllegalStateException("设备拒绝接收文件。")
            }
            check(reply == codec.okay && size == 0) { "设备未确认文件传送完成。" }
            progress(sent, totalBytes)
        } finally { runCatching { closeChannel(channel) } }
    }

    private fun openChannel(service: String): Int {
        val local = nextLocalId++
        writeFrame(AdbWireCodec.OPEN, local, 0, (service + '\u0000').toByteArray())
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CONTROL_ACK_TIMEOUT_MS.toLong())
        while (true) {
            if (local in closedChannels) throw java.io.IOException("设备拒绝打开调试通道。")
            if (local in acknowledgedChannels) {
                acknowledgedChannels.remove(local)
                return local
            }
            val remaining = ((deadline - System.nanoTime()) / 1_000_000).toInt()
            if (remaining <= 0) throw java.net.SocketTimeoutException("等待车机打开调试通道超时。")
            socket.soTimeout = remaining
            try {
                readOneFrameIntoQueues()
            } catch (_: java.net.SocketTimeoutException) {
                if (System.nanoTime() >= deadline) throw java.net.SocketTimeoutException("等待车机打开调试通道超时。")
            }
        }
    }

    private fun writeChannel(
        local: Int,
        bytes: ByteArray,
        ackTimeoutMs: Int = CONTROL_ACK_TIMEOUT_MS,
        beforeEachChunk: (() -> Unit)? = null
    ) {
        if (local in closedChannels) throw java.io.IOException("设备关闭了调试通道。")
        val chunkSize = AdbWireCodec.maxFramePayload(peerMaxData)
        var offset = 0
        do {
            beforeEachChunk?.invoke()
            val end = minOf(offset + chunkSize, bytes.size)
            writeFrame(AdbWireCodec.WRTE, local, remoteIds[local] ?: 0, bytes.copyOfRange(offset, end))
            awaitWriteAcknowledgement(local, ackTimeoutMs)
            offset = end
        } while (offset < bytes.size)
    }

    private fun awaitWriteAcknowledgement(local: Int, timeoutMs: Int) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        while (local !in acknowledgedChannels) {
            if (local in closedChannels) throw java.io.IOException("设备关闭了调试通道。")
            val remaining = ((deadline - System.nanoTime()) / 1_000_000).toInt()
            if (remaining <= 0) throw java.net.SocketTimeoutException("等待车机确认写入超时。")
            socket.soTimeout = remaining
            try {
                readOneFrameIntoQueues()
            } catch (_: java.net.SocketTimeoutException) {
                if (System.nanoTime() >= deadline) throw java.net.SocketTimeoutException("等待车机确认写入超时。")
            }
        }
        acknowledgedChannels.remove(local)
    }

    private fun readChannelBytesAvailable(local: Int, timeout: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffered = pendingPayloads.remove(local)
        if (buffered != null) output.write(buffered.toByteArray())
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout.toLong())
        while (output.size() == 0 && System.nanoTime() < deadline) {
            if (local in closedChannels) throw java.io.IOException("设备关闭了调试通道。")
            val remaining = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1).toInt()
            socket.soTimeout = remaining
            readOneFrameIntoQueues()
            pendingPayloads.remove(local)?.let { output.write(it.toByteArray()) }
        }
        if (output.size() == 0) throw java.net.SocketTimeoutException("设备没有返回 shell 内容。")
        return output.toByteArray()
    }

    private fun readChannel(local: Int, timeout: Int): String =
        readChannelBytesAvailable(local, timeout).toString(Charsets.UTF_8)

    private fun readQuiet(
        local: Int,
        timeout: Int,
        stopOnPasswordPrompt: Boolean = false,
        stopOnShellPrompt: Boolean = false
    ): String {
        val output = StringBuilder()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout.toLong())
        while (System.nanoTime() < deadline) {
            val remaining = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1).toInt()
            try {
                output.append(readChannel(local, remaining))
                val current = output.toString()
                if (stopOnPasswordPrompt && AdbPasswordPrompt.isPrompt(current)) break
                if (stopOnShellPrompt && LocalAdbPolicy.isLikelyShellPrompt(current)) break
            } catch (_: java.net.SocketTimeoutException) {
                break
            }
        }
        return output.toString()
    }

    private fun command(local: Int, shellCommand: String, timeout: Int): AdbShellCommandResult {
        val marker = "__DEEPAL_${UUID.randomUUID().toString().replace("-", "")}"
        val wrapped = "$shellCommand; __dt_rc=\$?; printf '\\n%s:%d\\n' '$marker' \"\$__dt_rc\"\n"
        writeChannel(local, wrapped.toByteArray())
        val output = StringBuilder()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout.toLong())
        while (System.nanoTime() < deadline) {
            val remaining = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1).toInt()
            val chunk = readChannel(local, remaining)
            output.append(chunk)
            if (Regex("(?m)^${Regex.escape(marker)}:[0-9]+\\r?$").containsMatchIn(output)) {
                return AdbShellCommandResult(marker, output.toString())
            }
            if (AdbPasswordPrompt.isPrompt(output.toString())) throw AdbVerificationRequiredException(promptObserved = true)
        }
        throw java.util.concurrent.TimeoutException("等待设备确认调试命令超时。")
    }

    private fun detectSyncCodec(): L06SyncCodec {
        val failures = mutableListOf<Throwable>()
        for (codec in listOf(L06SyncCodecs.numeric, L06SyncCodecs.ascii)) {
            val channel = openChannel("sync:")
            try {
                writeChannel(channel, syncPacket(codec.stat, "/data/local/tmp".toByteArray()))
                val responseId = readChannelUInt32(channel, probeTimeoutMs)
                if (responseId == codec.fail) throw IllegalStateException("sync stat returned failure")
                if (responseId == codec.stat) {
                    readChannelBytes(channel, 12, probeTimeoutMs)
                    return codec
                }
                throw IllegalStateException("sync stat response did not match")
            } catch (error: Exception) {
                failures += error
            } finally {
                runCatching { closeChannel(channel) }
            }
        }
        throw IllegalStateException("设备文件传输协议未能确认，未上传 APK。", failures.lastOrNull())
    }

    private fun upload(channel: Int, apk: File, remote: String, codec: L06SyncCodec, progress: (Int) -> Unit) {
        checkCurrentSession("设备选择已改变，未上传 APK。")
        writeChannel(channel, syncPacket(codec.send, "$remote,33206".toByteArray()), transferAckTimeoutMs)
        apk.inputStream().buffered().use { input ->
            val bytes = ByteArray(65536)
            var sent = 0L
            while (true) {
                val size = input.read(bytes)
                if (size < 0) break
                checkCurrentSession("设备选择已改变，已停止 APK 上传。")
                val frame = syncPacket(codec.data, bytes.copyOf(size))
                writeChannel(channel, frame, transferAckTimeoutMs) {
                    checkCurrentSession("设备连接已取消，已停止 APK 上传。")
                    checkCurrentSession("设备选择已改变，已停止 APK 上传。")
                }
                frame.fill(0)
                sent += size
                progress((sent * 100 / apk.length()).toInt().coerceIn(0, 99))
            }
        }
        checkCurrentSession("设备选择已改变，已停止 APK 上传。")
        writeChannel(channel, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(codec.done)
            .putInt((System.currentTimeMillis() / 1000).toInt()).array(), transferAckTimeoutMs)
        val replyId = readChannelUInt32(channel, transferAckTimeoutMs)
        val replySize = readChannelUInt32(channel, transferAckTimeoutMs)
        if (replyId == codec.fail) {
            val errorSize = replySize.coerceAtMost(64 * 1024)
            readChannelBytes(channel, errorSize, transferAckTimeoutMs)
            throw IllegalStateException("设备拒绝接收 APK 文件。")
        }
        if (replyId != codec.okay || replySize != 0) {
            throw IllegalStateException("设备未确认 APK 传送完成。")
        }
    }

    private fun syncPacket(id: Int, bytes: ByteArray) = L06SyncPackets.encode(id, bytes)

    private fun syncPacket(id: String, bytes: ByteArray) = L06SyncPackets.encode(id, bytes)

    private fun checkCurrentSession(message: String) {
        check(selected() && connected && !closed && sessionId == currentSession()) { message }
    }

    private fun readChannelBytes(local: Int, expectedBytes: Int, timeout: Int): ByteArray {
        require(expectedBytes in 0..AdbWireCodec.MAX_PAYLOAD)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout.toLong())
        val buffer = ByteArrayOutputStream(expectedBytes.coerceAtMost(1024))
        while (buffer.size() < expectedBytes) {
            val pending = pendingPayloads[local]
            if (pending != null && pending.size() > 0) {
                val bytes = pending.toByteArray()
                val consumed = minOf(expectedBytes - buffer.size(), bytes.size)
                buffer.write(bytes, 0, consumed)
                val remaining = if (consumed >= bytes.size) byteArrayOf() else bytes.copyOfRange(consumed, bytes.size)
                if (remaining.isEmpty()) pendingPayloads.remove(local)
                else pendingPayloads[local] = ByteArrayOutputStream().apply { write(remaining) }
                continue
            }
            if (local in closedChannels) throw java.io.IOException("设备关闭了调试通道。")
            socket.soTimeout = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1).toInt()
            readOneFrameIntoQueues()
        }
        val received = buffer.toByteArray()
        if (received.size > expectedBytes) {
            val remaining = received.copyOfRange(expectedBytes, received.size)
            pendingPayloads[local] = ByteArrayOutputStream().apply { write(remaining) }
        }
        return received.copyOf(expectedBytes)
    }

    private fun readOneFrameIntoQueues() {
        val frame = nextFrame()
        when (frame.command) {
            AdbWireCodec.OKAY -> {
                remoteIds[frame.arg1] = frame.arg0
                acknowledgedChannels += frame.arg1
            }
            AdbWireCodec.WRTE -> {
                writeFrame(AdbWireCodec.OKAY, frame.arg1, frame.arg0)
                pendingPayloads.getOrPut(frame.arg1) { ByteArrayOutputStream() }.write(frame.payload)
            }
            AdbWireCodec.CLSE -> {
                closedChannels += frame.arg1
                acknowledgedChannels -= frame.arg1
                if (authorizedShellChannel == frame.arg1) authorizedShellChannel = null
                if (pendingVerificationChannel == frame.arg1) {
                    pendingVerificationChannel = null
                    pendingVerificationPromptObserved = false
                }
            }
            else -> throw IllegalStateException("设备返回无效的通道帧。")
        }
    }

    private fun readChannelUInt32(local: Int, timeout: Int): Int =
        ByteBuffer.wrap(readChannelBytes(local, 4, timeout)).order(ByteOrder.LITTLE_ENDIAN).int

    private fun closeChannel(local: Int) {
        if (!socket.isClosed) writeFrame(AdbWireCodec.CLSE, local, remoteIds[local] ?: 0)
    }

    private fun nextFrame() = AdbWireCodec.read(input)
    private fun writeFrame(command: Int, arg0: Int, arg1: Int, payload: ByteArray = byteArrayOf()) {
        require(payload.size <= AdbWireCodec.maxFramePayload(peerMaxData)) { "ADB 帧超过本地或设备公布的上限。" }
        socket.getOutputStream().apply { write(AdbWireCodec.encode(command, arg0, arg1, payload)); flush() }
    }

    override fun close() {
        if (closed) return
        closed = true
        connected = false
        runCatching { socket.close() }
        pendingVerificationChannel = null
        pendingVerificationPromptObserved = false
        authorizedShellChannel = null
        pendingPayloads.clear()
        acknowledgedChannels.clear()
        closedChannels.clear()
    }

    private companion object {
        const val CONTROL_ACK_TIMEOUT_MS = 30_000
        const val TRANSFER_ACK_TIMEOUT_MS = 60_000
        const val PROBE_TIMEOUT_MS = 3_000
    }
}
