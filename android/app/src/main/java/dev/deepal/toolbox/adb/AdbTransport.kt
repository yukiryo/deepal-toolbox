package dev.deepal.toolbox.adb

import android.content.Context
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class AdbCommandResult(val exitCode: Int, val output: String)

internal class AdbCommandCancellation {
    private var generation = 0L
    private var activeCommand: Process? = null

    @Synchronized fun begin(): Long = generation

    @Synchronized fun canContinue(token: Long): Boolean = generation == token

    @Synchronized fun attach(token: Long, command: Process): Boolean {
        if (generation != token) {
            command.destroyForcibly()
            return false
        }
        activeCommand = command
        return true
    }

    @Synchronized fun detach(command: Process) {
        if (activeCommand === command) activeCommand = null
    }

    fun cancel() {
        val command = synchronized(this) {
            generation++
            activeCommand.also { activeCommand = null }
        }
        command?.let {
            if (it.isAlive) {
                it.destroyForcibly()
                runCatching { it.waitFor(3, TimeUnit.SECONDS) }
            }
        }
    }
}

internal class AdbNetworkRelay(
    targetHost: String,
    private val targetPort: Int,
    targetInterfaceIndex: Int = 0,
    private val bindOutbound: (Socket) -> Unit
) : AdbConnectionRelay {
    private val target = AdbNetworkPolicy.numericAddress(targetHost, targetInterfaceIndex)
    private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val closed = AtomicBoolean(false)
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val workers = ConcurrentHashMap.newKeySet<Thread>()
    override val localAddress = "127.0.0.1:${listener.localPort}"

    private val acceptor = Thread({ acceptConnections() }, "deepal-adb-network-relay").apply {
        isDaemon = true
        start()
    }

    private fun acceptConnections() {
        while (!closed.get()) {
            val client = try {
                listener.accept()
            } catch (_: java.io.IOException) {
                break
            }
            sockets += client
            val worker = Thread({ relay(client) }, "deepal-adb-relay-client").apply { isDaemon = true }
            workers += worker
            worker.start()
        }
    }

    private fun relay(client: Socket) {
        var destination: Socket? = null
        try {
            val remote = Socket()
            destination = remote
            try {
                bindOutbound(remote)
            } catch (_: RuntimeException) {
                remote.close()
                return
            }
            remote.connect(InetSocketAddress(target, targetPort), 8_000)
            remote.soTimeout = 0
            sockets += remote

            val towardDevice = Thread({ pump(client, remote) }, "deepal-adb-relay-upstream").apply { isDaemon = true }
            val towardClient = Thread({ pump(remote, client) }, "deepal-adb-relay-downstream").apply { isDaemon = true }
            workers += towardDevice
            workers += towardClient
            towardDevice.start()
            towardClient.start()
            towardDevice.join()
            towardClient.join()
        } catch (_: java.io.IOException) {
            // Closing a client or its selected device ends only this relay connection.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            sockets.remove(client)
            sockets.remove(destination)
            runCatching { client.close() }
            destination?.let { runCatching { it.close() } }
            workers.remove(Thread.currentThread())
        }
    }

    private fun pump(source: Socket, destination: Socket) {
        var failed = false
        try {
            val buffer = ByteArray(16 * 1024)
            while (!closed.get()) {
                val length = source.getInputStream().read(buffer)
                if (length < 0) break
                destination.getOutputStream().apply {
                    write(buffer, 0, length)
                    flush()
                }
            }
        } catch (_: java.io.IOException) {
            failed = true
        } finally {
            if (failed) {
                runCatching { source.close() }
                runCatching { destination.close() }
            } else {
                runCatching { destination.shutdownOutput() }
            }
            workers.remove(Thread.currentThread())
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { listener.close() }
        sockets.forEach { runCatching { it.close() } }
        workers.filter { it !== Thread.currentThread() }.forEach { worker ->
            runCatching { worker.join(250) }
        }
        runCatching { acceptor.join(250) }
    }
}

internal class PrivateAdbServer(context: Context) {
    private val app = context.applicationContext
    private val stateDirectory = File(app.filesDir, "adb-state").apply { mkdirs() }
    private val binary = File(app.applicationInfo.nativeLibraryDir, "libadb.so")
    private val localBindAddress = InetAddress.getByName("127.0.0.1")
    private val localPort = ServerSocket(0, 1, localBindAddress).use { socket -> socket.localPort }
    private var process: Process? = null
    private var readerThread: Thread? = null
    private val commandCancellation = AdbCommandCancellation()
    private val lock = Any()

    init { require(binary.isFile && binary.canExecute()) { "当前设备没有可运行的 ADB 组件。" } }

    fun commandGeneration(): Long = commandCancellation.begin()

    fun run(
        arguments: List<String>,
        stdin: CharArray? = null,
        timeoutSeconds: Long = 30,
        expectedGeneration: Long? = null,
        redactOutput: Boolean = true
    ): AdbCommandResult {
        val output = StringBuilder()
        val exitCode = executeProcess(
            arguments = arguments,
            stdin = stdin,
            timeoutSeconds = timeoutSeconds,
            expectedGeneration = expectedGeneration,
            redactOutput = redactOutput,
            onLine = { line -> output.appendLine(line) }
        )
        return AdbCommandResult(exitCode, output.toString())
    }

    fun stream(
        arguments: List<String>,
        timeoutSeconds: Long = 30,
        expectedGeneration: Long? = null,
        redactOutput: Boolean = false,
        onLine: (String) -> Unit
    ): Int = executeProcess(
        arguments = arguments,
        stdin = null,
        timeoutSeconds = timeoutSeconds,
        expectedGeneration = expectedGeneration,
        redactOutput = redactOutput,
        onLine = onLine
    )

    private fun executeProcess(
        arguments: List<String>,
        stdin: CharArray?,
        timeoutSeconds: Long,
        expectedGeneration: Long?,
        redactOutput: Boolean,
        onLine: (String) -> Unit
    ): Int = synchronized(lock) {
        val generation = expectedGeneration ?: commandCancellation.begin()
        check(commandCancellation.canContinue(generation)) { "无线 ADB 操作已取消。" }
        ensureServer()
        check(commandCancellation.canContinue(generation)) { "无线 ADB 操作已取消。" }
        val command = ProcessBuilder(
            listOf(binary.absolutePath, "-H", loopbackAddress, "-P", localPort.toString()) + arguments
        ).directory(stateDirectory).redirectErrorStream(true).apply { configureEnvironment() }.start()
        check(commandCancellation.attach(generation, command)) { "无线 ADB 操作已取消。" }
        try {
            val reader = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(command.inputStream, Charsets.UTF_8)).useLines { lines ->
                        lines.forEach { raw ->
                            onLine(if (redactOutput) redactNativeOutput(raw) else raw)
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            command.outputStream.use { stream ->
                if (!commandCancellation.canContinue(generation)) {
                    command.destroyForcibly()
                    throw java.util.concurrent.CancellationException("无线 ADB 操作已取消。")
                }
                stdin?.let { value ->
                    val writer = OutputStreamWriter(stream, Charsets.UTF_8)
                    try {
                        writer.write(value)
                        writer.write('\n'.code)
                        writer.flush()
                    } finally {
                        value.fill('\u0000')
                    }
                }
            }
            if (!command.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                command.destroyForcibly()
                reader.join(500)
                throw java.util.concurrent.TimeoutException("无线 ADB 操作超时。")
            }
            check(commandCancellation.canContinue(generation)) { "无线 ADB 操作已取消。" }
            reader.join(1000)
            command.exitValue()
        } finally {
            commandCancellation.detach(command)
        }
    }

    fun cancelCommands() = commandCancellation.cancel()

    private fun ensureServer() {
        if (process?.isAlive == true) return
        val server = ProcessBuilder(
            binary.absolutePath,
            "-L", "tcp:$localPort", "server", "nodaemon"
        ).directory(stateDirectory).redirectErrorStream(true).apply { configureEnvironment() }.start()
        process = server
        readerThread = Thread {
            runCatching { BufferedReader(InputStreamReader(server.inputStream)).useLines { it.forEach { } } }
        }.apply { isDaemon = true; start() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) {
            if (!server.isAlive) throw IllegalStateException("无线 ADB 私有服务无法启动。")
            val ready = runCatching {
                Socket(localBindAddress, localPort).use { socket ->
                    socket.soTimeout = 500
                    socket.getOutputStream().write("000chost:version".toByteArray(Charsets.US_ASCII))
                    val response = ByteArray(4)
                    socket.getInputStream().read(response) == 4 && response.contentEquals("OKAY".toByteArray())
                }
            }.getOrDefault(false)
            if (ready) return
            Thread.sleep(50)
        }
        server.destroyForcibly()
        throw java.util.concurrent.TimeoutException("无线 ADB 私有服务启动超时。")
    }

    private fun ProcessBuilder.configureEnvironment() {
        val temporary = File(stateDirectory, "tmp").apply { mkdirs() }
        environment()["HOME"] = stateDirectory.absolutePath
        environment()["ANDROID_USER_HOME"] = stateDirectory.absolutePath
        environment()["TMPDIR"] = temporary.absolutePath
        environment()["ADB_MDNS_OPENSCREEN"] = "1"
        environment()["ADB_MDNS_AUTO_CONNECT"] = "0"
        environment()["ADB_LOCAL_TRANSPORT_MAX_PORT"] = "0"
        environment()["ADB_TRACE"] = ""
    }

    fun close() = synchronized(lock) {
        cancelCommands()
        process?.let { if (it.isAlive) it.destroyForcibly() }
        process = null
        readerThread?.join(500)
        readerThread = null
        File(stateDirectory, "tmp").listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun redactNativeOutput(value: String): String {
        val password = Regex("(?i)(password|passwd|token|secret|pairing[_ -]?code|verification)\\s*[:=]\\s*\\S+")
        return DiagnosticRedactor.redact(password.replace(value, "$1=[已隐藏]"))
    }

    private val loopbackAddress: String = "127.0.0.1"
}
