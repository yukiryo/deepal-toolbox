package dev.deepal.toolbox.adb

import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

enum class RemoteSessionPhase { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, ERROR }

data class RemoteAdbSessionSnapshot(
    val phase: RemoteSessionPhase,
    val endpoint: AdbEndpoint? = null,
    val mode: AdbMode? = null,
    val message: String = "",
    val operationBusy: Boolean = false
) {
    val connected: Boolean get() = phase == RemoteSessionPhase.CONNECTED
}

/** 应用级唯一 ADB 会话。所有车机能力都从此入口取得已认证连接。 */
class RemoteAdbSessionManager(
    private val installer: AdbInstaller,
    private val recentDevices: RecentAdbDeviceStore = RecentAdbDeviceStore()
) : AutoCloseable {
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(RemoteAdbSessionSnapshot) -> Unit>()
    @Volatile private var current = RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED)

    val snapshot: RemoteAdbSessionSnapshot get() = current

    fun addListener(listener: (RemoteAdbSessionSnapshot) -> Unit): AutoCloseable {
        listeners += listener
        listener(current)
        return AutoCloseable { listeners -= listener }
    }

    fun connect(endpoint: AdbEndpoint, mode: AdbMode = AdbMode.L06_COMPATIBLE, label: String = ""): RemoteAdbSessionSnapshot {
        synchronized(lock) {
            check(!installer.isOperationInProgress()) { "当前 ADB 操作尚未结束。" }
            publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTING, endpoint, mode, "正在连接车机…"))
            try {
                installer.switchMode(mode)
                installer.selectCandidate(endpoint)
                installer.connect(endpoint, mode) { publish(current.copy(message = "等待车机确认调试授权…")) }
                recentDevices.record(RecentAdbDevice(endpoint.host, endpoint.port, mode, label.take(80), System.currentTimeMillis()))
                publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, endpoint, mode, "车机已连接"))
            } catch (error: Throwable) {
                publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.ERROR, endpoint, mode, error.message ?: "车机连接失败"))
                throw error
            }
            return current
        }
    }

    fun autoReconnectIfEligible(now: Long = System.currentTimeMillis()): Boolean {
        synchronized(lock) {
            if (current.connected || installer.isOperationInProgress()) return false
            val device = recentDevices.list().firstOrNull { SessionReconnectPolicy.isEligible(it, now) } ?: return false
            val endpoint = AdbEndpoint(device.host, device.port, kind = if (device.mode == AdbMode.L06_COMPATIBLE) AdbServiceKind.LEGACY else AdbServiceKind.TLS_CONNECT, name = device.label)
            publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.RECONNECTING, endpoint, device.mode, "正在静默重连最近车机…"))
            runCatching { connect(endpoint, device.mode, device.label) }
                .onFailure { ToolboxDiagnostics.event("companion_adb", "auto_reconnect", DiagnosticResult.FAILURE, "window=30m", it) }
            return current.connected
        }
    }

    fun disconnect() = synchronized(lock) {
        installer.disconnect()
        publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED, message = "车机已断开"))
    }

    fun executeShell(command: String, timeoutMs: Int = 30_000): LocalShellResult = synchronized(lock) {
        requireConnected()
        installer.executeShell(command, timeoutMs).also { result ->
            ToolboxDiagnostics.event("companion_adb", "shell", if (result.exitCode == 0) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                "exit_code=${result.exitCode.coerceIn(-1, 255)}")
        }
    }

    fun install(apk: File, verification: CharArray? = null, progress: (String, Int) -> Unit = { _, _ -> }): String =
        synchronized(lock) { requireConnected(); installer.install(apk, verification, true, progress) }

    fun installSplitApks(
        pieces: List<File>,
        progress: (stage: String, index: Int, total: Int, percent: Int) -> Unit = { _, _, _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): String = synchronized(lock) {
        requireConnected()
        val files = MultiApkInstallPolicy.validatePieces(pieces).getOrThrow()
        val remotes = files.indices.map { "/data/local/tmp/deepal-split-${System.currentTimeMillis()}-$it.apk" }
        var sessionId: String? = null
        try {
            check(!isCancelled()) { "安装已取消。" }
            val created = installer.executeShell(MultiApkInstallPolicy.createCommand())
            check(created.exitCode == 0) { "车机未能创建拆分安装会话。" }
            sessionId = created.stdout.substringAfterLast('[', "").substringBefore(']').trim()
            require(sessionId.orEmpty().all { it.isDigit() } && sessionId!!.isNotEmpty()) { "车机返回的安装会话编号无效。" }
            files.forEachIndexed { index, file ->
                check(!isCancelled()) { "安装已取消。" }
                file.inputStream().use { input -> installer.pushStream(input, remotes[index], file.length(),
                    { sent, total -> progress("upload", index, files.size, if (total == null || total == 0L) 0 else ((sent * 100) / total).toInt()) }, isCancelled) }
                val written = installer.executeShell(MultiApkInstallPolicy.writeCommand(sessionId!!, remotes[index], index, file.length()))
                check(written.exitCode == 0) { "车机未能写入第 ${index + 1} 个 APK 分片。" }
                progress("write", index, files.size, ((index + 1) * 100 / files.size))
            }
            check(!isCancelled()) { "安装已取消。" }
            val committed = installer.executeShell(MultiApkInstallPolicy.commitCommand(sessionId!!), 180_000)
            check(committed.exitCode == 0 && committed.stdout.contains("Success", true)) { AdbFailureCodeMapper.describe(committed.stdout) }
            progress("commit", files.size, files.size, 100)
            return "Success"
        } catch (error: Throwable) {
            sessionId?.let { runCatching { installer.executeShell(MultiApkInstallPolicy.abandonCommand(it)) } }
            throw error
        } finally {
            runCatching { installer.executeShell(MultiApkInstallPolicy.cleanupCommand(remotes)) }
        }
    }

    fun pushStream(input: java.io.InputStream, remotePath: String, totalBytes: Long? = null,
        progress: (Long, Long?) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }) = synchronized(lock) {
        requireConnected(); installer.pushStream(input, remotePath, totalBytes, progress, isCancelled)
        ToolboxDiagnostics.event("companion_adb", "push", DiagnosticResult.SUCCESS, "bytes=${totalBytes?.coerceAtLeast(0L) ?: 0L}")
    }

    fun receiveStream(remotePath: String, output: java.io.OutputStream, expectedBytes: Long? = null,
        progress: (Long, Long?) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }) = synchronized(lock) {
        requireConnected(); installer.receiveStream(remotePath, output, expectedBytes, progress, isCancelled)
        ToolboxDiagnostics.event("companion_adb", "recv", DiagnosticResult.SUCCESS, "bytes=${expectedBytes?.coerceAtLeast(0L) ?: 0L}")
    }

    fun remoteStat(remotePath: String): L06RemoteStat = synchronized(lock) { requireConnected(); installer.remoteStat(remotePath) }

    private fun requireConnected() { check(current.connected && installer.isConnected()) { "请先连接车机。" } }

    private fun publish(next: RemoteAdbSessionSnapshot) {
        current = next.copy(operationBusy = installer.isOperationInProgress())
        listeners.forEach { listener -> runCatching { listener(current) } }
        ToolboxDiagnostics.event("companion_adb", "session", if (next.phase == RemoteSessionPhase.ERROR) DiagnosticResult.FAILURE else DiagnosticResult.SUCCESS,
            "phase=${next.phase.name.lowercase()} mode=${next.mode?.name?.lowercase().orEmpty()}")
    }

    override fun close() { runCatching { disconnect() }; installer.close() }
}
