package dev.deepal.toolbox.adb

import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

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

/** 手机伴侣共用的已认证会话；一键装机和伴侣操作通过同一个互斥门。 */
class RemoteAdbSessionManager(
    private val installer: AdbInstaller,
    private val recentDevices: RecentAdbDeviceStore = RecentAdbDeviceStore(),
    private val diagnostic: (String, DiagnosticResult, String, Throwable?) -> Unit = { stage, result, detail, error ->
        ToolboxDiagnostics.event("companion_adb", stage, result, detail, error)
    }
) : AutoCloseable {
    private val lock = Any()
    private val lifecycleLock = Any()
    private val operationGateOwner = Any()
    private val listeners = CopyOnWriteArrayList<(RemoteAdbSessionSnapshot) -> Unit>()
    @Volatile private var current = RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED)
    @Volatile private var disconnecting = false
    @Volatile private var closed = false

    val snapshot: RemoteAdbSessionSnapshot get() = current

    fun addListener(listener: (RemoteAdbSessionSnapshot) -> Unit): AutoCloseable {
        listeners += listener
        runCatching { listener(current) }
        return AutoCloseable { listeners -= listener }
    }

    fun connect(endpoint: AdbEndpoint, mode: AdbMode = AdbMode.L06_COMPATIBLE, label: String = ""): RemoteAdbSessionSnapshot =
        withOperation("connect") { connectSelected(endpoint, mode, label) }

    private fun connectSelected(endpoint: AdbEndpoint, mode: AdbMode, label: String): RemoteAdbSessionSnapshot {
        check(!installer.isOperationInProgress()) { "当前 ADB 操作尚未结束。" }
        publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTING, endpoint, mode, "正在连接车机…", true))
        try {
            installer.switchMode(mode)
            installer.selectCandidate(endpoint)
            installer.connect(endpoint, mode) { publish(current.copy(message = "等待车机确认调试授权…")) }
            // 最近设备记录失败不应把已经建立的连接变成失败。
            runCatching {
                recentDevices.record(RecentAdbDevice(endpoint.host, endpoint.port, mode, label.take(80), System.currentTimeMillis()))
            }.onFailure { record("recent_device", DiagnosticResult.FAILURE, error = it) }
            publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, endpoint, mode, "车机已连接", true))
            return current.copy(operationBusy = false)
        } catch (error: Throwable) {
            if (!disconnecting && !closed) publish(RemoteAdbSessionSnapshot(
                RemoteSessionPhase.ERROR, endpoint, mode, "车机连接失败，请检查网络和调试授权。", true))
            throw error
        }
    }

    fun autoReconnectIfEligible(now: Long = System.currentTimeMillis()): Boolean {
        if (current.connected || current.operationBusy || closed || disconnecting) return false
        val device = recentDevices.list().firstOrNull { SessionReconnectPolicy.isEligible(it, now) } ?: return false
        return runCatching {
            withOperation("auto_reconnect") {
                if (current.connected) return@withOperation true
                val endpoint = AdbEndpoint(device.host, device.port,
                    kind = if (device.mode == AdbMode.L06_COMPATIBLE) AdbServiceKind.LEGACY else AdbServiceKind.TLS_CONNECT,
                    name = device.label)
                publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.RECONNECTING, endpoint, device.mode, "正在静默重连最近车机…", true))
                connectSelected(endpoint, device.mode, device.label).connected
            }
        }.getOrDefault(false)
    }

    /** 先关闭正在等待网络的连接，再等待收尾；取消不能被会话锁挡住。 */
    fun disconnect() = disconnectSession(close = false)

    private fun disconnectSession(close: Boolean) {
        synchronized(lifecycleLock) {
            if (close) closed = true
            disconnecting = true
            installer.cancelInstall()
        }
        try {
            synchronized(lock) {
                installer.disconnect()
                publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED, message = "车机已断开"))
                record("disconnect", DiagnosticResult.SUCCESS)
            }
        } finally {
            synchronized(lifecycleLock) { disconnecting = false }
        }
    }

    fun executeShell(command: String, timeoutMs: Int = 30_000): LocalShellResult = withOperation("shell") {
        requireConnected()
        installer.executeShell(command, timeoutMs).also {
            record("shell_result", if (it.exitCode == 0) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                "exit_code=${it.exitCode.coerceIn(-1, 255)}")
        }
    }

    fun install(apk: File, verification: CharArray? = null, progress: (String, Int) -> Unit = { _, _ -> }): String =
        try {
            withOperation("install") { requireConnected(); installer.install(apk, verification, true, progress) }
        } finally { verification?.fill('\u0000') }

    fun installSplitApks(
        pieces: List<File>,
        progress: (stage: String, index: Int, total: Int, percent: Int) -> Unit = { _, _, _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): String = withOperation("install_split") {
        requireConnected()
        val files = MultiApkInstallPolicy.validatePieces(pieces).getOrThrow()
        val remotes = files.map { MultiApkInstallPolicy.temporaryPath() }
        var sessionId: String? = null
        try {
            check(!isCancelled()) { "安装已取消。" }
            val created = installer.executeShell(MultiApkInstallPolicy.createCommand())
            check(created.exitCode == 0) { "车机未能创建拆分安装会话。" }
            sessionId = created.stdout.substringAfterLast('[', "").substringBefore(']').trim()
            require(sessionId.isNotEmpty() && sessionId.all { it.isDigit() }) { "车机返回的安装会话编号无效。" }
            files.forEachIndexed { index, file ->
                check(!isCancelled()) { "安装已取消。" }
                file.inputStream().use { input -> installer.pushStream(input, remotes[index], file.length(),
                    { sent, total -> progress("upload", index, files.size,
                        if (total == null || total == 0L) 0 else ((sent * 100) / total).toInt().coerceIn(0, 100)) }, isCancelled) }
                check(!isCancelled()) { "安装已取消。" }
                val written = installer.executeShell(MultiApkInstallPolicy.writeCommand(sessionId, remotes[index], index, file.length()))
                check(written.exitCode == 0) { "车机未能写入第 ${index + 1} 个 APK 分片。" }
                progress("write", index, files.size, ((index + 1) * 100 / files.size))
            }
            check(!isCancelled()) { "安装已取消。" }
            val committed = installer.executeShell(MultiApkInstallPolicy.commitCommand(sessionId), 180_000)
            check(committed.exitCode == 0 && committed.stdout.contains("Success", true)) {
                "车机未能完成安装，请检查安装包、签名和剩余空间。"
            }
            progress("commit", files.size, files.size, 100)
            "Success"
        } catch (error: Throwable) {
            sessionId?.let { runCatching { installer.executeShell(MultiApkInstallPolicy.abandonCommand(it)) } }
            throw error
        } finally {
            runCatching { installer.executeShell(MultiApkInstallPolicy.cleanupCommand(remotes)) }
        }
    }

    fun pushStream(input: java.io.InputStream, remotePath: String, totalBytes: Long? = null,
        progress: (Long, Long?) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }) = withOperation("push") {
        requireConnected()
        installer.pushStream(input, remotePath, totalBytes, progress, isCancelled)
    }

    fun receiveStream(remotePath: String, output: java.io.OutputStream, expectedBytes: Long? = null,
        progress: (Long, Long?) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }) = withOperation("recv") {
        requireConnected()
        installer.receiveStream(remotePath, output, expectedBytes, progress, isCancelled)
    }

    fun remoteStat(remotePath: String): L06RemoteStat = withOperation("stat") {
        requireConnected()
        installer.remoteStat(remotePath)
    }

    private fun requireConnected() { check(current.connected && installer.isConnected()) { "请先连接车机。" } }

    private fun publish(next: RemoteAdbSessionSnapshot) {
        current = next
        listeners.forEach { listener -> runCatching { listener(next) } }
    }

    private inline fun <T> withOperation(stage: String, block: () -> T): T {
        synchronized(lifecycleLock) {
            check(!closed && !disconnecting) { "车机会话已关闭，请重新连接。" }
            if (!AdbCompanionOperationGate.tryBegin(operationGateOwner)) {
                record(stage, DiagnosticResult.FAILURE, "reason=busy")
                throw IllegalStateException("另一项车机 ADB 操作仍在进行，请稍后再试。")
            }
        }
        val started = System.nanoTime()
        try {
            return synchronized(lock) {
                check(!closed && !disconnecting) { "车机会话已关闭，请重新连接。" }
                publish(current.copy(operationBusy = true))
                record(stage, DiagnosticResult.START)
                try {
                    block().also { record(stage, DiagnosticResult.SUCCESS, elapsedDetail(started)) }
                } catch (error: Throwable) {
                    if (current.connected && !disconnecting && !closed &&
                        (error is java.io.IOException || error is java.util.concurrent.TimeoutException || !installer.isConnected())) {
                        runCatching { installer.disconnect() }
                        publish(current.copy(phase = RemoteSessionPhase.ERROR, message = "车机连接已中断，请重新连接。"))
                    }
                    record(stage, DiagnosticResult.FAILURE, elapsedDetail(started), error)
                    throw error
                } finally { publish(current.copy(operationBusy = false)) }
            }
        } finally { AdbCompanionOperationGate.end(operationGateOwner) }
    }

    private fun elapsedDetail(started: Long): String = "elapsed_ms=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)}"

    private fun record(stage: String, result: DiagnosticResult, detail: String = "", error: Throwable? = null) {
        runCatching { diagnostic(stage, result,
            "phase=${current.phase.name.lowercase()} mode=${current.mode?.name?.lowercase().orEmpty()} $detail".trim(), error) }
    }

    override fun close() { disconnectSession(close = true); installer.close() }
}
