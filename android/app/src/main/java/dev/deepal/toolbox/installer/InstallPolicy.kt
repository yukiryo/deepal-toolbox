package dev.deepal.toolbox.installer

enum class InstallChannel {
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
