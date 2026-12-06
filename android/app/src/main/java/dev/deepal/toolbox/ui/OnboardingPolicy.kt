package dev.deepal.toolbox.ui

object OnboardingPolicy {
    const val TOTAL_STEPS = 3
    const val STEP_WELCOME = 1
    const val STEP_TOOLS = 2
    const val STEP_PREREQS = 3

    const val SHIZUKU_RELEASES_URL = "https://github.com/RikkaApps/Shizuku/releases"
    const val SHIZUKU_GUIDE_URL = "https://shizuku.rikka.app/zh-hans/"
    const val SHIZUKU_RELEASES_DISPLAY = "github.com/RikkaApps/Shizuku/releases"
    const val SHIZUKU_GUIDE_DISPLAY = "shizuku.rikka.app/zh-hans/"

    const val REASON_COMPLETED = "completed"
    const val REASON_SKIPPED = "skipped"
    const val REASON_CANCELLED = "cancelled"
    const val REASON_UPGRADE_SKIPPED = "upgrade_skipped"

    const val BOOT_DEVICE_STORE = "boot-start-device"
    val IGNORED_BOOT_DEVICE_KEYS = setOf("lastStage", "lastStageAt")

    enum class LaunchDecision {
        SHOW_ONBOARDING,
        SKIP_ALREADY_COMPLETED,
        SKIP_EXISTING_USER_UPGRADE
    }

    enum class ShizukuStatusKind {
        READY,
        UNAUTHORIZED,
        STOPPED,
        UNINSTALLED
    }

    enum class ShizukuAction {
        NONE,
        DOWNLOAD,
        OPEN_APP,
        AUTHORIZE
    }

    data class ShizukuDisplaySpec(
        val kind: ShizukuStatusKind,
        val badgeLabel: String,
        val primaryAction: ShizukuAction,
        val primaryActionLabel: String?,
        val showGuideLink: Boolean
    )

    data class BackgroundDisplaySpec(
        val ready: Boolean,
        val badgeLabel: String,
        val detailText: String,
        val showBatteryButton: Boolean,
        val showNotificationButton: Boolean
    )

    fun hasLegacyPreferenceKeys(prefKeysByStore: Map<String, Set<String>>): Boolean =
        prefKeysByStore.any { (store, keys) ->
            val effectiveKeys = if (store == BOOT_DEVICE_STORE) {
                keys - IGNORED_BOOT_DEVICE_KEYS
            } else {
                keys
            }
            effectiveKeys.isNotEmpty()
        }

    fun decideOnLaunch(
        completed: Boolean,
        firstInstallTimeMs: Long,
        lastUpdateTimeMs: Long,
        hasExistingUserPrefs: Boolean
    ): LaunchDecision {
        if (completed) return LaunchDecision.SKIP_ALREADY_COMPLETED
        val isUpgradeByTimestamp = firstInstallTimeMs > 0L && lastUpdateTimeMs > firstInstallTimeMs
        if (hasExistingUserPrefs || isUpgradeByTimestamp) {
            return LaunchDecision.SKIP_EXISTING_USER_UPGRADE
        }
        return LaunchDecision.SHOW_ONBOARDING
    }

    fun shouldDeferStartupUpdate(decision: LaunchDecision): Boolean =
        decision == LaunchDecision.SHOW_ONBOARDING

    fun normalizeStep(step: Int): Int = step.coerceIn(STEP_WELCOME, TOTAL_STEPS)

    fun stepTitle(step: Int): String = when (normalizeStep(step)) {
        STEP_WELCOME -> "欢迎使用深蓝L06工具箱"
        STEP_TOOLS -> "6 大核心工具速览"
        else -> "常用前提检查（按需准备）"
    }

    fun stepBadge(step: Int): String = "${normalizeStep(step)} / $TOTAL_STEPS"

    fun primaryButtonLabel(step: Int): String =
        if (normalizeStep(step) < TOTAL_STEPS) "下一步" else "开始使用"

    fun showBackButton(step: Int): Boolean = normalizeStep(step) > STEP_WELCOME

    fun toolGridColumns(dialogWidthDp: Float, scalePercent: Int): Int =
        if (scalePercent >= 175 || dialogWidthDp < 480f) 1 else 2

    fun resolveShizukuDisplay(
        installed: Boolean,
        running: Boolean,
        granted: Boolean,
        preV11: Boolean
    ): ShizukuDisplaySpec = when {
        running && granted && !preV11 -> ShizukuDisplaySpec(
            kind = ShizukuStatusKind.READY,
            badgeLabel = "已就绪",
            primaryAction = ShizukuAction.NONE,
            primaryActionLabel = null,
            showGuideLink = false
        )
        running && preV11 -> ShizukuDisplaySpec(
            kind = ShizukuStatusKind.UNAUTHORIZED,
            badgeLabel = "版本过低",
            primaryAction = ShizukuAction.DOWNLOAD,
            primaryActionLabel = "下载 Shizuku",
            showGuideLink = true
        )
        running && !granted -> ShizukuDisplaySpec(
            kind = ShizukuStatusKind.UNAUTHORIZED,
            badgeLabel = "待授权",
            primaryAction = ShizukuAction.AUTHORIZE,
            primaryActionLabel = "授权 Shizuku",
            showGuideLink = true
        )
        installed && !running -> ShizukuDisplaySpec(
            kind = ShizukuStatusKind.STOPPED,
            badgeLabel = "未启动",
            primaryAction = ShizukuAction.OPEN_APP,
            primaryActionLabel = "打开 Shizuku",
            showGuideLink = true
        )
        else -> ShizukuDisplaySpec(
            kind = ShizukuStatusKind.UNINSTALLED,
            badgeLabel = "未安装",
            primaryAction = ShizukuAction.DOWNLOAD,
            primaryActionLabel = "下载 Shizuku",
            showGuideLink = true
        )
    }

    fun resolveBackgroundDisplay(
        batteryExempt: Boolean,
        notificationsGranted: Boolean
    ): BackgroundDisplaySpec {
        val ready = batteryExempt && notificationsGranted
        val batteryText = if (batteryExempt) "不受限制" else "尚未允许"
        val notifText = if (notificationsGranted) "已允许" else "尚未允许"
        return BackgroundDisplaySpec(
            ready = ready,
            badgeLabel = if (ready) "已就绪" else "待完善",
            detailText = "电池优化：$batteryText · 运行通知：$notifText",
            showBatteryButton = !batteryExempt,
            showNotificationButton = !notificationsGranted
        )
    }
}
