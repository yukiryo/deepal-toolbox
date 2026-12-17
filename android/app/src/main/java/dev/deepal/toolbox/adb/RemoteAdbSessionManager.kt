package dev.deepal.toolbox.adb

import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.File
import java.util.ArrayDeque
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
    @Volatile private var generation = 0L
    private var disconnectCount = 0
    private data class Operation(val generation: Long)
    private val operation = ThreadLocal<Operation>()
    private data class Notification(val state: RemoteAdbSessionSnapshot, val generation: Long,
        val recipients: List<(RemoteAdbSessionSnapshot) -> Unit>)
    private val notifications = ArrayDeque<Notification>()
    private var notifying = false

    val snapshot: RemoteAdbSessionSnapshot get() = current

    fun addListener(listener: (RemoteAdbSessionSnapshot) -> Unit): AutoCloseable {
        synchronized(lifecycleLock) {
            listeners += listener
            notifications.add(Notification(current, generation, listOf(listener)))
        }
        drainNotifications()
        return AutoCloseable { listeners -= listener }
    }

    fun connect(endpoint: AdbEndpoint, mode: AdbMode = AdbMode.L06_COMPATIBLE, label: String = ""): RemoteAdbSessionSnapshot =
        withOperation("connect") { connectSelected(endpoint, mode, label) }

    private fun connectSelected(endpoint: AdbEndpoint, mode: AdbMode, label: String): RemoteAdbSessionSnapshot {
        checkOperationCurrent()
        if (current.connected && current.endpoint == endpoint && current.mode == mode && probeConnection()) {
            return current.copy(operationBusy = false)
        }
        check(!installer.isOperationInProgress()) { "当前 ADB 操作尚未结束。" }
        publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTING, endpoint, mode, "正在连接车机…", true))
        try {
            checkOperationCurrent()
            installer.disconnect()
            installer.switchMode(mode)
            installer.selectCandidate(endpoint)
            checkOperationCurrent()
            val expected = checkNotNull(operation.get()).generation
            installer.connect(endpoint, mode,
                onAwaitingDeviceAuth = {
                    checkOperationCurrent()
                    publish(current.copy(message = "等待车机确认调试授权…"))
                    checkOperationCurrent()
                },
                isCancelled = { expected != generation || closed || disconnecting })
            checkOperationCurrent()
            // 最近设备记录失败不应把已经建立的连接变成失败。
            runCatching {
                recentDevices.record(RecentAdbDevice(endpoint.host, endpoint.port, mode, label.take(80), System.currentTimeMillis()))
            }.onFailure { record("recent_device", DiagnosticResult.FAILURE, error = it) }
            publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, endpoint, mode, "车机已连接", true))
            return current.copy(operationBusy = false)
        } catch (error: Throwable) {
            if (operation.get()?.generation == generation && !disconnecting && !closed) publish(RemoteAdbSessionSnapshot(
                RemoteSessionPhase.ERROR, endpoint, mode, "车机连接失败，请检查网络和调试授权。", true))
            throw error
        }
    }

    /** 保留底层恢复能力；伴侣进程重建后由用户点击最近设备重连，避免静默恢复远程控制，因此界面不调用。 */
    fun autoReconnectIfEligible(now: Long = System.currentTimeMillis()): Boolean {
        if (current.operationBusy || closed || disconnecting) return false
        return runCatching {
            withOperation("auto_reconnect") {
                if (current.connected && probeConnection()) return@withOperation false
                val device = recentDevices.list().firstOrNull { SessionReconnectPolicy.isEligible(it, now) } ?: return@withOperation false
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
            generation++
            disconnectCount++
            disconnecting = true
            setSnapshotLocked(RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED,
                message = "车机已断开", operationBusy = current.operationBusy))
            record("disconnect", DiagnosticResult.START)
            installer.cancelInstall()
        }
        try {
            synchronized(lock) {
                installer.disconnect()
                publish(RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED, message = "车机已断开"))
                record("disconnect", DiagnosticResult.SUCCESS)
            }
        } finally {
            synchronized(lifecycleLock) { disconnectCount--; disconnecting = disconnectCount > 0 }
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
        install(apk, verification, autoSubmitDefaultOnPrompt = false, relaunchComponent = null, progress = progress)

    fun install(
        apk: File,
        verification: CharArray?,
        autoSubmitDefaultOnPrompt: Boolean,
        relaunchComponent: String?,
        progress: (String, Int) -> Unit
    ): String =
        try {
            withOperation("install") {
                requireConnected()
                installer.install(apk, verification, true, autoSubmitDefaultOnPrompt, relaunchComponent, progress)
            }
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
                if (written.exitCode != 0) {
                    val failureCode = LocalAdbPolicy.extractPackageFailureCode(written.stdout + "\n" + written.stderr)
                    if (failureCode != null) {
                        throw LocalAdbPackageRejectedException(
                            LocalAdbPolicy.describePackageFailure(failureCode),
                            failureCode
                        )
                    }
                    throw IllegalStateException("车机未能写入第 ${index + 1} 个 APK 分片。")
                }
                progress("write", index, files.size, ((index + 1) * 100 / files.size))
            }
            check(!isCancelled()) { "安装已取消。" }
            val committed = installer.executeShell(MultiApkInstallPolicy.commitCommand(sessionId), 180_000)
            if (!(committed.exitCode == 0 && committed.stdout.contains("Success", true))) {
                val failureCode = LocalAdbPolicy.extractPackageFailureCode(committed.stdout + "\n" + committed.stderr)
                if (failureCode != null) {
                    throw LocalAdbPackageRejectedException(
                        LocalAdbPolicy.describePackageFailure(failureCode),
                        failureCode
                    )
                }
                throw IllegalStateException("车机未能完成安装，请检查安装包、签名和剩余空间。")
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

    private fun probeConnection(): Boolean {
        checkOperationCurrent()
        val result = runCatching { check(installer.executeShell("true", 3_000).exitCode == 0) { "车机连接探测失败。" } }
        checkOperationCurrent()
        record("connection_probe", if (result.isSuccess) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE, error = result.exceptionOrNull())
        if (result.isSuccess) return true
        installer.disconnect()
        publish(current.copy(phase = RemoteSessionPhase.ERROR, message = "车机连接已中断，正在重新连接。"))
        return false
    }

    private fun publish(next: RemoteAdbSessionSnapshot) {
        synchronized(lifecycleLock) {
            // 与取消代次在同一个同步边界提交，不能在最近设备落盘返回后发布过期 CONNECTED。
            if (operation.get()?.let { it.generation != generation || closed || disconnecting } == true) return
            setSnapshotLocked(next)
        }
        drainNotifications()
    }

    private fun setSnapshotLocked(next: RemoteAdbSessionSnapshot) {
        current = next
        // 只保留最新状态，慢监听器不能导致无界通知积压。
        notifications.clear()
        notifications.add(Notification(next, generation, listeners.toList()))
    }

    private fun drainNotifications() {
        synchronized(lifecycleLock) {
            if (notifying) return
            notifying = true
        }
        while (true) {
            val next = synchronized(lifecycleLock) {
                notifications.pollFirst() ?: run { notifying = false; return }
            }
            next.recipients.forEach { listener ->
                val valid = synchronized(lifecycleLock) {
                    next.generation == generation && current === next.state && listener in listeners
                }
                if (valid) runCatching { listener(next.state) }
            }
        }
    }

    internal fun <T> transaction(stage: String, block: () -> T): T = withOperation(stage, block)

    private fun checkOperationCurrent() {
        check(operation.get()?.generation == generation && !closed && !disconnecting) { "车机操作已取消。" }
    }

    private fun <T> withOperation(stage: String, block: () -> T): T {
        // 只有同一执行线程可以嵌套事务；同一会话的其他线程仍须取得原子门。
        if (operation.get() != null) {
            checkOperationCurrent()
            return block()
        }
        val expected = synchronized(lifecycleLock) {
            check(!closed && !disconnecting) { "车机会话已关闭，请重新连接。" }
            if (!AdbCompanionOperationGate.tryBegin(operationGateOwner)) {
                record(stage, DiagnosticResult.FAILURE, "reason=busy")
                throw IllegalStateException("另一项车机 ADB 操作仍在进行，请稍后再试。")
            }
            generation
        }
        val started = System.nanoTime()
        try {
            return synchronized(lock) {
                operation.set(Operation(expected))
                try {
                    checkOperationCurrent()
                    publish(current.copy(operationBusy = true))
                    record(stage, DiagnosticResult.START)
                    block().also { checkOperationCurrent(); record(stage, DiagnosticResult.SUCCESS, elapsedDetail(started)) }
                } catch (error: Throwable) {
                    if (current.connected && !disconnecting && !closed &&
                        (error is java.io.IOException || error is java.util.concurrent.TimeoutException || !installer.isConnected())) {
                        runCatching { installer.disconnect() }
                        publish(current.copy(phase = RemoteSessionPhase.ERROR, message = "车机连接已中断，请重新连接。"))
                    }
                    record(stage, DiagnosticResult.FAILURE, elapsedDetail(started), error)
                    throw error
                } finally {
                    synchronized(lifecycleLock) {
                        operation.remove()
                        setSnapshotLocked(current.copy(operationBusy = false))
                        AdbCompanionOperationGate.end(operationGateOwner)
                    }
                }
            }
        } finally {
            // 此时原子门和会话锁均已释放，空闲回调可以直接发起下一项操作。
            drainNotifications()
        }
    }

    private fun elapsedDetail(started: Long): String = "elapsed_ms=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)}"

    private fun record(stage: String, result: DiagnosticResult, detail: String = "", error: Throwable? = null) {
        val failureCode = (error as? LocalAdbPackageRejectedException)
            ?.failureCode?.let(LocalAdbPolicy::formatPackageFailureToken).orEmpty()
        val text = listOf(
            "phase=${current.phase.name.lowercase()}",
            "mode=${current.mode?.name?.lowercase().orEmpty()}",
            detail,
            if (failureCode.isNotEmpty()) "failure_code=$failureCode" else ""
        ).filter { it.isNotBlank() }.joinToString(" ")
        runCatching { diagnostic(stage, result, text, error) }
    }

    override fun close() { disconnectSession(close = true); installer.close() }
}
