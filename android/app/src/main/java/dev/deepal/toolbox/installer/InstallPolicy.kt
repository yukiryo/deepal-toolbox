package dev.deepal.toolbox.installer

enum class InstallChannel {
    SHIZUKU_DIRECT,
    LOCAL_ADB,
    SYSTEM_INSTALLER
}

data class InstallOutcome(
    val channel: InstallChannel,
    val confirmedInstalled: Boolean,
    val message: String,
    val fallbackFromLocalAdb: Boolean = false,
    val fallbackReason: String? = null
)

class SystemInstallerUnavailableException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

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

data class DirectInstallCallback(
    val sessionId: Int,
    val status: Int,
    val message: String
)

/**
 * Shizuku 直装系统回调的安全结果映射。
 * 兜底只允许进入明确标注的系统安装界面，绝不自动切换到本机 ADB 重新提交。
 */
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
        val cleanDetail = UpdateInstallPolicy.sanitizeMessage(rawMessage)
        return if (cleanDetail.isEmpty()) summary else "$summary：$cleanDetail"
    }
}

object UpdateInstallPolicy {
    fun sanitizeMessage(rawMessage: String): String = rawMessage
        .replace('\r', ' ')
        .replace('\n', ' ')
        .trim()
        .take(240)

    fun dialogChannelHint(adbReady: Boolean, statusMessage: String): String = if (adbReady) {
        "安装通道：将优先通过本机 ADB 静默更新，不可用时自动打开系统安装界面"
    } else {
        val reason = sanitizeMessage(statusMessage)
        if (reason.isEmpty()) {
            "安装通道：当前未检测到本机 ADB，更新时将先重试本机 ADB，不可用时打开系统安装界面"
        } else {
            "安装通道：$reason，更新时仍会先重试本机 ADB，不可用时打开系统安装界面"
        }
    }

    fun formatRouteLogDetail(adbReady: Boolean, statusMessage: String): String =
        "更新安装通道检查；本机ADB就绪=$adbReady；状态=${sanitizeMessage(statusMessage)}"

    fun formatOutcomeLogDetail(outcome: InstallOutcome): String {
        val reasonPart = outcome.fallbackReason?.takeIf { it.isNotBlank() }?.let { "；回退原因=$it" }.orEmpty()
        return "更新安装通道=${outcome.channel.name}；确认完成=${outcome.confirmedInstalled}；发生回退=${outcome.fallbackFromLocalAdb}$reasonPart"
    }

    fun formatUpdateCompleteMessage(outcome: InstallOutcome): String = when {
        outcome.channel == InstallChannel.LOCAL_ADB -> outcome.message
        outcome.fallbackFromLocalAdb && !outcome.fallbackReason.isNullOrBlank() ->
            "本机 ADB 暂不可用（${outcome.fallbackReason}），已打开系统安装界面"
        !outcome.fallbackReason.isNullOrBlank() ->
            "${outcome.fallbackReason}，已打开系统安装界面"
        else -> outcome.message
    }
}
