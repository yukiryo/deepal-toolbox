package dev.deepal.toolbox.ui

object OnboardingPolicy {
    const val TOTAL_STEPS = 3
    const val STEP_WELCOME = 1
    const val STEP_TOOLS = 2
    const val STEP_PREREQS = 3

    const val REASON_COMPLETED = "completed"
    const val REASON_SKIPPED = "skipped"
    const val REASON_CANCELLED = "cancelled"
    const val REASON_UPGRADE_SKIPPED = "upgrade_skipped"
    const val REASON_PHONE_QUICK_INSTALL = "phone_quick_install"

    const val BOOT_DEVICE_STORE = "boot-start-device"
    val IGNORED_BOOT_DEVICE_KEYS = setOf("lastStage", "lastStageAt")

    enum class LaunchDecision {
        SHOW_ONBOARDING,
        SKIP_ALREADY_COMPLETED,
        SKIP_EXISTING_USER_UPGRADE
    }

    enum class LocalAdbCheckKind {
        CHECKING,
        READY_DIRECT,
        READY_WIRELESS,
        NOT_READY
    }

    data class LocalAdbDisplaySpec(
        val kind: LocalAdbCheckKind,
        val badgeLabel: String,
        val detailText: String,
        val showRetryButton: Boolean = true,
        val showConfigButton: Boolean = true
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

    fun showPhoneQuickInstallBanner(step: Int, isPhoneQuickInstallEligible: Boolean): Boolean =
        normalizeStep(step) == STEP_WELCOME && isPhoneQuickInstallEligible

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

    fun resolveLocalAdbDisplay(
        checked: Boolean,
        ready: Boolean,
        transportName: String,
        directPort: Int,
        statusMessage: String
    ): LocalAdbDisplaySpec = when {
        !checked -> LocalAdbDisplaySpec(
            kind = LocalAdbCheckKind.CHECKING,
            badgeLabel = "检查中",
            detailText = "正在检测本机 ADB 服务（默认端口 $directPort）…"
        )
        ready && transportName == "WIRELESS_DEBUG" -> LocalAdbDisplaySpec(
            kind = LocalAdbCheckKind.READY_WIRELESS,
            badgeLabel = "无线就绪",
            detailText = statusMessage.ifBlank {
                "本机无线调试已就绪，可用于应用自动缩放、强制横屏与静默安装。"
            }
        )
        ready -> LocalAdbDisplaySpec(
            kind = LocalAdbCheckKind.READY_DIRECT,
            badgeLabel = "已就绪",
            detailText = statusMessage.ifBlank {
                "本机 ADB 已就绪（端口 $directPort），可用于应用自动缩放、强制横屏与静默安装。"
            }
        )
        else -> LocalAdbDisplaySpec(
            kind = LocalAdbCheckKind.NOT_READY,
            badgeLabel = "未就绪",
            detailText = statusMessage.ifBlank {
                "未检测到本机 ADB（默认端口 $directPort）。可在确认车机调试可用后点「重新检测」，或点「配置本机 ADB」使用无线调试。"
            }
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
