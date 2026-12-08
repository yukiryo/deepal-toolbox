package dev.deepal.toolbox.installer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicBoolean

enum class InstallChannel {
    SHIZUKU_DIRECT,
    LOCAL_ADB,
    SYSTEM_INSTALLER
}

enum class DirectInstallFailureKind {
    SHIZUKU_NOT_INSTALLED,
    SHIZUKU_NOT_RUNNING,
    SHIZUKU_NOT_GRANTED,
    CHANNEL_UNAVAILABLE,
    USER_ACTION_REQUIRED,
    PACKAGE_REJECTED,
    TIMEOUT,
    CANCELLED,
    BUSY
}

data class InstallOutcome(
    val channel: InstallChannel,
    val confirmedInstalled: Boolean,
    val message: String,
    val fallbackFromShizuku: Boolean = false,
    val fallbackReason: String? = null
)

class SystemInstallerUnavailableException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

class DirectInstallFailureException(
    val kind: DirectInstallFailureKind,
    message: String,
    val statusCode: Int? = null,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

data class DirectInstallCallback(
    val sessionId: Int,
    val status: Int,
    val message: String
)

sealed class DirectInstallPreflight {
    data class Ready(val uid: Int, val userId: Int) : DirectInstallPreflight()
    data class Unavailable(val kind: DirectInstallFailureKind, val reason: String) : DirectInstallPreflight()
}

interface DirectInstallSession : Closeable {
    fun openWrite(expectedSize: Long): OutputStream
    fun fsync(output: OutputStream)
    suspend fun commitAndAwait(
        sessionId: Int,
        timeoutMs: Long,
        onCommitStarted: () -> Unit
    ): DirectInstallCallback?
}

interface DirectInstallPort {
    fun preflight(): DirectInstallPreflight
    fun createSession(expectedSize: Long): Int
    fun openSession(sessionId: Int): DirectInstallSession
    fun abandonSession(sessionId: Int)
}

interface DirectInstallEventSink {
    fun onStageLog(stage: String, success: Boolean, detail: String, error: Throwable? = null)
    fun flushBeforeCommit(sessionId: Int, expectedSize: Long)
}

enum class UpdateInstallMode {
    AUTO,
    LOCAL_ADB_ONLY
}

enum class UpdateInstallPlan {
    SHIZUKU_DIRECT,
    LOCAL_ADB_FALLBACK,
    LOCAL_ADB_ONLY
}

object DirectInstallStatusPolicy {
    const val STATUS_PENDING_USER_ACTION = -1
    const val STATUS_SUCCESS = 0
    const val STATUS_FAILURE = 1
    const val STATUS_FAILURE_BLOCKED = 2
    const val STATUS_FAILURE_ABORTED = 3
    const val STATUS_FAILURE_INVALID = 4
    const val STATUS_FAILURE_CONFLICT = 5
    const val STATUS_FAILURE_STORAGE = 6
    const val STATUS_FAILURE_INCOMPATIBLE = 7
    const val STATUS_FAILURE_TIMEOUT = 8

    fun classifyStatus(status: Int): DirectInstallFailureKind? = when (status) {
        STATUS_SUCCESS -> null
        STATUS_PENDING_USER_ACTION -> DirectInstallFailureKind.USER_ACTION_REQUIRED
        STATUS_FAILURE_BLOCKED, STATUS_FAILURE_ABORTED -> DirectInstallFailureKind.CHANNEL_UNAVAILABLE
        STATUS_FAILURE_TIMEOUT -> DirectInstallFailureKind.TIMEOUT
        STATUS_FAILURE,
        STATUS_FAILURE_INVALID,
        STATUS_FAILURE_CONFLICT,
        STATUS_FAILURE_STORAGE,
        STATUS_FAILURE_INCOMPATIBLE -> DirectInstallFailureKind.PACKAGE_REJECTED
        else -> DirectInstallFailureKind.PACKAGE_REJECTED
    }

    fun shouldFallbackToSystemInstaller(kind: DirectInstallFailureKind): Boolean = when (kind) {
        DirectInstallFailureKind.SHIZUKU_NOT_INSTALLED,
        DirectInstallFailureKind.SHIZUKU_NOT_RUNNING,
        DirectInstallFailureKind.SHIZUKU_NOT_GRANTED,
        DirectInstallFailureKind.CHANNEL_UNAVAILABLE,
        DirectInstallFailureKind.USER_ACTION_REQUIRED -> true
        DirectInstallFailureKind.PACKAGE_REJECTED,
        DirectInstallFailureKind.TIMEOUT,
        DirectInstallFailureKind.CANCELLED,
        DirectInstallFailureKind.BUSY -> false
    }

    fun describeFailure(status: Int, rawMessage: String): String {
        val summary = when (status) {
            STATUS_PENDING_USER_ACTION -> "系统要求额外人工确认"
            STATUS_FAILURE_BLOCKED -> "系统策略阻止了静默安装（状态 $status）"
            STATUS_FAILURE_ABORTED -> "系统中止了本次安装（状态 $status）"
            STATUS_FAILURE_INVALID -> "安装包无效或版本号低于当前版本（状态 $status）"
            STATUS_FAILURE_CONFLICT -> "安装包签名或组件与已安装版本冲突（状态 $status）"
            STATUS_FAILURE_STORAGE -> "设备存储空间不足，无法完成安装（状态 $status）"
            STATUS_FAILURE_INCOMPATIBLE -> "安装包与当前系统版本或架构不兼容（状态 $status）"
            STATUS_FAILURE_TIMEOUT -> "系统安装处理超时（状态 $status）"
            STATUS_FAILURE -> "系统拒绝安装此 APK（状态 $status）"
            else -> "系统安装失败（状态 $status）"
        }
        val cleanDetail = sanitizeMessage(rawMessage)
        return if (cleanDetail.isEmpty()) summary else "$summary：$cleanDetail"
    }

    fun sanitizeMessage(rawMessage: String): String = rawMessage
        .replace('\r', ' ')
        .replace('\n', ' ')
        .trim()
        .take(240)
}

object UpdateInstallPolicy {
    fun decidePlan(
        mode: UpdateInstallMode,
        installed: Boolean,
        running: Boolean,
        granted: Boolean,
        directCapable: Boolean
    ): UpdateInstallPlan = when {
        mode == UpdateInstallMode.LOCAL_ADB_ONLY -> UpdateInstallPlan.LOCAL_ADB_ONLY
        directCapable && running && granted -> UpdateInstallPlan.SHIZUKU_DIRECT
        else -> UpdateInstallPlan.LOCAL_ADB_FALLBACK
    }

    fun dialogChannelHint(
        mode: UpdateInstallMode,
        installed: Boolean,
        running: Boolean,
        granted: Boolean,
        directCapable: Boolean
    ): String = when {
        mode == UpdateInstallMode.LOCAL_ADB_ONLY ->
            "更新安装方式：始终使用本机 ADB（不可用时回退系统安装界面）"
        directCapable && running && granted ->
            "优先使用内置 Shizuku 直接更新，不可用时自动回退本机 ADB"
        running && !granted ->
            "Shizuku 尚未授权，更新时将自动回退本机 ADB"
        running && !directCapable ->
            "Shizuku 版本过低，更新时将自动回退本机 ADB"
        installed && !running ->
            "Shizuku 未启动，更新时将自动回退本机 ADB"
        else ->
            "未检测到 Shizuku，更新时将自动回退本机 ADB"
    }

    fun formatRouteLogDetail(plan: UpdateInstallPlan, stateMessage: String): String =
        "更新安装策略=${plan.name}；安装器状态=${DirectInstallStatusPolicy.sanitizeMessage(stateMessage)}"

    fun formatOutcomeLogDetail(outcome: InstallOutcome): String {
        val reasonPart = outcome.fallbackReason?.takeIf { it.isNotBlank() }?.let { "；回退原因=$it" }.orEmpty()
        return "更新安装通道=${outcome.channel.name}；确认完成=${outcome.confirmedInstalled}；发生回退=${outcome.fallbackFromShizuku}$reasonPart"
    }

    fun formatUpdateCompleteMessage(outcome: InstallOutcome): String = when {
        outcome.channel == InstallChannel.SHIZUKU_DIRECT -> outcome.message
        outcome.channel == InstallChannel.LOCAL_ADB -> {
            if (outcome.fallbackFromShizuku && !outcome.fallbackReason.isNullOrBlank()) {
                "Shizuku 不可用（${outcome.fallbackReason}），已自动通过本机 ADB 完成更新"
            } else {
                outcome.message
            }
        }
        outcome.fallbackFromShizuku && !outcome.fallbackReason.isNullOrBlank() ->
            "Shizuku 与本机 ADB 均未就绪（${outcome.fallbackReason}），已打开系统安装界面"
        !outcome.fallbackReason.isNullOrBlank() ->
            "${outcome.fallbackReason}，已打开系统安装界面"
        else -> outcome.message
    }
}

class DirectInstallCoordinator(
    private val port: DirectInstallPort,
    private val eventSink: DirectInstallEventSink,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val inFlight: AtomicBoolean = AtomicBoolean(false)
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS = 120_000L
        private const val STREAM_BUFFER_BYTES = 64 * 1024
    }

    suspend fun install(
        apkSize: Long,
        openInput: () -> InputStream,
        preferShizuku: Boolean,
        launchSystemInstaller: () -> Unit,
        onStage: (String) -> Unit = {},
        fallbackOnChannelFailure: Boolean = true
    ): Result<InstallOutcome> {
        return try {
            if (apkSize <= 0L) {
                throw IllegalStateException("安装包文件不存在或为空")
            }
            if (!preferShizuku) {
                return Result.success(
                    launchFallback(
                        launchSystemInstaller = launchSystemInstaller,
                        fallbackFromShizuku = false,
                        fallbackReason = null,
                        onStage = onStage
                    )
                )
            }
            when (val directResult = tryDirectInstall(apkSize, openInput, onStage)) {
                is DirectAttempt.Success -> Result.success(directResult.outcome)
                is DirectAttempt.Failure -> {
                    if (!fallbackOnChannelFailure ||
                        !DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(directResult.kind)
                    ) {
                        throw DirectInstallFailureException(
                            kind = directResult.kind,
                            message = directResult.reason,
                            statusCode = directResult.statusCode,
                            cause = directResult.cause
                        )
                    }
                    eventSink.onStageLog(
                        stage = "direct_fallback",
                        success = false,
                        detail = "内置 Shizuku 安装改用系统安装界面；分类=${directResult.kind.name}；原因=${directResult.reason}",
                        error = directResult.cause
                    )
                    Result.success(
                        launchFallback(
                            launchSystemInstaller = launchSystemInstaller,
                            fallbackFromShizuku = true,
                            fallbackReason = directResult.reason,
                            onStage = onStage
                        )
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }
    }

    private sealed class DirectAttempt {
        data class Success(val outcome: InstallOutcome) : DirectAttempt()
        data class Failure(
            val kind: DirectInstallFailureKind,
            val reason: String,
            val statusCode: Int? = null,
            val cause: Throwable? = null
        ) : DirectAttempt()
    }

    private suspend fun tryDirectInstall(
        apkSize: Long,
        openInput: () -> InputStream,
        onStage: (String) -> Unit
    ): DirectAttempt {
        if (!inFlight.compareAndSet(false, true)) {
            eventSink.onStageLog("direct_busy", false, "已有内置安装任务正在进行")
            return DirectAttempt.Failure(
                kind = DirectInstallFailureKind.BUSY,
                reason = "已有安装任务正在进行，请等待完成后重试"
            )
        }
        var sessionId = -1
        var commitStarted = false
        var session: DirectInstallSession? = null
        var input: InputStream? = null
        var output: OutputStream? = null
        try {
            val preflight = port.preflight()
            if (preflight is DirectInstallPreflight.Unavailable) {
                eventSink.onStageLog(
                    "direct_preflight",
                    false,
                    "内置安装预检未就绪；分类=${preflight.kind.name}；原因=${preflight.reason}"
                )
                return DirectAttempt.Failure(preflight.kind, preflight.reason)
            }
            val ready = preflight as DirectInstallPreflight.Ready
            eventSink.onStageLog(
                "direct_preflight",
                true,
                "内置安装预检通过；uid=${ready.uid}；user=${ready.userId}；字节=$apkSize"
            )

            currentCoroutineContext().ensureActive()
            onStage("正在通过内置 Shizuku 安装器创建会话…")
            sessionId = port.createSession(apkSize)
            eventSink.onStageLog("direct_session", true, "创建系统安装会话成功；session=$sessionId；字节=$apkSize")

            currentCoroutineContext().ensureActive()
            session = port.openSession(sessionId)
            onStage("正在写入安装包…")

            input = openInput()
            output = session.openWrite(apkSize)
            streamApkBytes(input, output, apkSize, onStage)

            currentCoroutineContext().ensureActive()
            session.fsync(output)

            output.close()
            output = null
            input.close()
            input = null
            eventSink.onStageLog("direct_write", true, "安装包写入并同步完成；session=$sessionId；字节=$apkSize")

            currentCoroutineContext().ensureActive()
            onStage("正在提交系统安装，等待系统结果…")
            eventSink.flushBeforeCommit(sessionId, apkSize)

            val callback = session.commitAndAwait(sessionId, timeoutMs) {
                commitStarted = true
            }
            if (callback == null) {
                eventSink.onStageLog("direct_callback", false, "等待系统安装结果超时；session=$sessionId")
                return DirectAttempt.Failure(
                    kind = DirectInstallFailureKind.TIMEOUT,
                    reason = "等待系统安装结果超时；安装可能已完成，请检查应用列表后再决定是否重试"
                )
            }

            val failureKind = DirectInstallStatusPolicy.classifyStatus(callback.status)
            if (failureKind == null) {
                eventSink.onStageLog("direct_callback", true, "内置 Shizuku 安装成功；session=$sessionId")
                return DirectAttempt.Success(
                    InstallOutcome(
                        channel = InstallChannel.SHIZUKU_DIRECT,
                        confirmedInstalled = true,
                        message = "已通过内置 Shizuku 安装器完成安装"
                    )
                )
            }

            val reason = DirectInstallStatusPolicy.describeFailure(callback.status, callback.message)
            eventSink.onStageLog(
                "direct_callback",
                false,
                "系统安装回调失败；session=$sessionId；status=${callback.status}；分类=${failureKind.name}；说明=$reason"
            )
            if (callback.status == DirectInstallStatusPolicy.STATUS_PENDING_USER_ACTION) {
                abandonSafely(sessionId, "pending_user_action")
            }
            return DirectAttempt.Failure(
                kind = failureKind,
                reason = reason,
                statusCode = callback.status
            )
        } catch (cancelled: CancellationException) {
            eventSink.onStageLog(
                "direct_cancel",
                false,
                "用户取消内置安装等待；session=$sessionId；已提交=$commitStarted"
            )
            if (!commitStarted && sessionId >= 0) {
                abandonSafely(sessionId, "cancelled")
            }
            throw cancelled
        } catch (error: Throwable) {
            val realError = unwrapReflectiveError(error)
            eventSink.onStageLog(
                "direct_error",
                false,
                "内置 Shizuku 安装异常；session=$sessionId；已提交=$commitStarted；类型=${realError.javaClass.simpleName}",
                realError
            )
            if (!commitStarted && sessionId >= 0) {
                abandonSafely(sessionId, "error")
            }
            if (commitStarted) {
                val baseMessage = realError.message?.takeIf { it.isNotBlank() } ?: "提交安装时通道异常"
                return DirectAttempt.Failure(
                    kind = DirectInstallFailureKind.TIMEOUT,
                    reason = "$baseMessage；安装可能已完成，请检查应用列表后再决定是否重试",
                    cause = realError
                )
            }
            val reason = realError.message?.takeIf { it.isNotBlank() } ?: "Shizuku 直连安装通道异常"
            return DirectAttempt.Failure(
                kind = DirectInstallFailureKind.CHANNEL_UNAVAILABLE,
                reason = reason,
                cause = realError
            )
        } finally {
            runCatching { output?.close() }
            runCatching { input?.close() }
            runCatching { session?.close() }
            inFlight.set(false)
        }
    }

    private suspend fun streamApkBytes(
        input: InputStream,
        output: OutputStream,
        expectedSize: Long,
        onStage: (String) -> Unit
    ) {
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var remaining = expectedSize
        var written = 0L
        var lastPercent = -1
        while (remaining > 0L) {
            currentCoroutineContext().ensureActive()
            val maxRead = minOf(buffer.size.toLong(), remaining).toInt()
            val count = input.read(buffer, 0, maxRead)
            if (count < 0) {
                throw IOException("安装包文件提前结束")
            }
            if (count == 0) continue
            output.write(buffer, 0, count)
            remaining -= count
            written += count
            val percent = ((written * 100L) / expectedSize).toInt().coerceIn(0, 100)
            if (percent != lastPercent && (percent == 100 || percent - lastPercent >= 10)) {
                lastPercent = percent
                onStage("正在写入安装包 $percent%…")
            }
        }
        currentCoroutineContext().ensureActive()
        if (input.read() != -1) {
            throw IOException("安装包大小发生变化")
        }
    }

    private suspend fun abandonSafely(sessionId: Int, trigger: String) {
        withContext(NonCancellable) {
            runCatching { port.abandonSession(sessionId) }
                .onSuccess {
                    eventSink.onStageLog("direct_abandon", true, "已清理未完成安装会话；session=$sessionId；原因=$trigger")
                }
                .onFailure { error ->
                    val realError = unwrapReflectiveError(error)
                    eventSink.onStageLog(
                        "direct_abandon",
                        false,
                        "清理安装会话失败；session=$sessionId；原因=$trigger",
                        realError
                    )
                }
        }
    }

    private fun launchFallback(
        launchSystemInstaller: () -> Unit,
        fallbackFromShizuku: Boolean,
        fallbackReason: String?,
        onStage: (String) -> Unit
    ): InstallOutcome {
        onStage("正在打开系统安装界面…")
        eventSink.onStageLog(
            "system_installer",
            true,
            "准备打开系统安装界面；来自Shizuku回退=$fallbackFromShizuku"
        )
        runCatching { launchSystemInstaller() }
            .getOrElse { error ->
                eventSink.onStageLog("system_installer", false, "无法打开系统安装界面", error)
                throw SystemInstallerUnavailableException("无法打开系统安装界面", error)
            }
        val message = if (fallbackFromShizuku && !fallbackReason.isNullOrBlank()) {
            "内置 Shizuku 安装不可用（$fallbackReason），已打开系统安装界面；安装结果由系统回调决定"
        } else {
            "已打开系统安装界面；安装结果由系统回调决定，工具箱不提前宣称成功"
        }
        return InstallOutcome(
            channel = InstallChannel.SYSTEM_INSTALLER,
            confirmedInstalled = false,
            message = message,
            fallbackFromShizuku = fallbackFromShizuku,
            fallbackReason = fallbackReason
        )
    }

    private fun unwrapReflectiveError(error: Throwable): Throwable =
        if (error is InvocationTargetException && error.targetException != null) {
            error.targetException
        } else {
            error
        }
}
