package dev.deepal.toolbox.tools

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.view.View
import android.widget.LinearLayout
import androidx.core.app.NotificationManagerCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.background.BackgroundProtectionService
import dev.deepal.toolbox.background.BootRestoreService
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.addDivider
import dev.deepal.toolbox.ui.addPageHeader
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.keyValueRow
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.noticeCard
import dev.deepal.toolbox.ui.scroll
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.twoColumnPanels
import dev.deepal.toolbox.ui.updateBadge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class BackgroundBootPage(private val activity: MainActivity) : ToolPage {
    override val isBusy: Boolean = false
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var disposed = false
    private var updating = false
    private var backgroundEnabled = ToolboxPreferences.background(activity).getBoolean("enabled", false)
    private var bootEnabled = ToolboxPreferences.boot(activity).getBoolean("enabled", false)
    private var backgroundStatus: MaterialTextView? = null
    private var bgRestoreBadge: MaterialTextView? = null
    private var landscapeRestoreBadge: MaterialTextView? = null
    private var autoScaleRestoreBadge: MaterialTextView? = null
    private var hudRestoreBadge: MaterialTextView? = null
    private var batteryBadge: MaterialTextView? = null
    private var notifBadge: MaterialTextView? = null
    private var shizuku: MaterialTextView? = null
    private var history: MaterialTextView? = null
    private var backgroundToggle: MaterialSwitch? = null
    private var bootToggle: MaterialSwitch? = null
    private var requestPermissions: com.google.android.material.button.MaterialButton? = null
    private var notificationSettings: com.google.android.material.button.MaterialButton? = null
    private var openShizuku: com.google.android.material.button.MaterialButton? = null
    private var stopHost: com.google.android.material.button.MaterialButton? = null

    init {
        refreshLayout()
        startPolling()
    }

    override fun refreshLayout() {
        if (disposed) return
        val context = activity.uiContext
        updating = false
        val column = context.column()
        context.addPageHeader(column, "后台与开机", "保持工具箱在后台稳定运行，并在车机启动或快速唤醒后自动恢复已开启的功能。")

        val leftCol = context.column(0)

        val main = context.column(20)
        main.addView(context.text("后台保护", TextStyles.TitleLarge))
        context.addSpace(main, 8)
        backgroundToggle = context.materialSwitch("保持后台", backgroundEnabled) { value ->
            if (updating || disposed) return@materialSwitch
            backgroundEnabled = value
            val saved = ToolboxPreferences.setBackgroundEnabled(activity, value)
            if (saved) {
                if (value) BackgroundProtectionService.start(activity) else BackgroundProtectionService.stop(activity)
                logAction("background", "toggle", "保持后台=$value", DiagnosticResult.SUCCESS)
                if (value) activity.requestBackgroundPermissions()
            } else activity.showError("未能保存保持后台设置，请重试。")
            update()
        }.apply { contentDescription = "保持后台并隐藏后台卡片" }
        main.addView(backgroundToggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        backgroundStatus = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        main.addView(backgroundStatus)
        context.addDivider(main, verticalMarginDp = 16)
        main.addView(context.text("开机恢复", TextStyles.TitleLarge))
        context.addSpace(main, 8)
        bootToggle = context.materialSwitch("开机自动恢复", bootEnabled) { value ->
            if (updating || disposed) return@materialSwitch
            bootEnabled = value
            if (!ToolboxPreferences.setBootStartEnabled(activity, value)) activity.showError("开机自启设置未能保存，请重试。")
            logAction("boot", "toggle", "开机自动恢复=$value", DiagnosticResult.SUCCESS)
            update()
            if (value) activity.requestBackgroundPermissions()
        }.apply { contentDescription = "开机后恢复已开启功能并重连 Shizuku" }
        main.addView(bootToggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        leftCol.addView(context.card(main, CardStyle.FILLED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        context.addSpace(leftCol, 16)
        val recoveryCard = context.column(20)
        recoveryCard.addView(context.text("将恢复的功能", TextStyles.TitleLarge))
        context.addSpace(recoveryCard, 12)
        val (bgRow, bgBadge) = context.keyValueRow("保持后台", "未开启")
        bgRestoreBadge = bgBadge
        recoveryCard.addView(bgRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val (lsRow, lsBadge) = context.keyValueRow("强制锁定横屏", "未开启")
        landscapeRestoreBadge = lsBadge
        recoveryCard.addView(lsRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val (asRow, asBadge) = context.keyValueRow("应用自动缩放", "未开启")
        autoScaleRestoreBadge = asBadge
        recoveryCard.addView(asRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val (hudRow, hudBadge) = context.keyValueRow("HUD 歌词桥", "未开启")
        hudRestoreBadge = hudBadge
        recoveryCard.addView(hudRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        leftCol.addView(context.card(recoveryCard, CardStyle.FILLED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        context.addSpace(leftCol, 16)
        val historyCard = context.column(20)
        historyCard.addView(context.text("最近恢复记录", TextStyles.TitleMedium))
        context.addSpace(historyCard, 8)
        history = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply { setTextIsSelectable(true) }
        historyCard.addView(history)
        leftCol.addView(context.card(historyCard, CardStyle.SUBTLE), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val rightCol = context.column(0)

        val shizukuCard = context.column(20)
        shizukuCard.addView(context.text("Shizuku 自动重连", TextStyles.TitleLarge))
        context.addSpace(shizukuCard, 12)
        shizuku = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextIsSelectable(true)
        }
        shizukuCard.addView(shizuku)
        context.addSpace(shizukuCard, 12)
        openShizuku = context.button("打开 Shizuku", style = ButtonStyle.TONAL) { openShizukuApp() }
        shizukuCard.addView(openShizuku, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(shizukuCard, 8)
        stopHost = context.button("停止本次开机等待", style = ButtonStyle.OUTLINED) {
            BootRestoreService.stop(activity)
            logAction("boot", "stop", "用户停止本次开机等待", DiagnosticResult.SUCCESS)
            update()
        }
        shizukuCard.addView(stopHost, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        rightCol.addView(context.card(shizukuCard, CardStyle.FILLED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        context.addSpace(rightCol, 16)
        val authorization = context.column(20)
        authorization.addView(context.text("后台权限", TextStyles.TitleLarge))
        context.addSpace(authorization, 12)
        val (batRow, batBadge) = context.keyValueRow("电池优化白名单", "检查中")
        batteryBadge = batBadge
        authorization.addView(batRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val (notRow, nBadge) = context.keyValueRow("运行状态通知", "检查中")
        notifBadge = nBadge
        authorization.addView(notRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(authorization, 12)
        requestPermissions = context.button("前往关闭电池优化", style = ButtonStyle.FILLED) {
            logAction("background", "permission", "申请后台权限")
            activity.requestBackgroundPermissions()
        }
        authorization.addView(requestPermissions, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(authorization, 8)
        notificationSettings = context.button("打开通知设置", style = ButtonStyle.TONAL) {
            logAction("background", "notification_settings", "打开通知设置")
            activity.openBackgroundNotificationSettings()
        }
        authorization.addView(notificationSettings, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(authorization, 8)
        val appSettings = context.button("打开系统应用设置", style = ButtonStyle.OUTLINED) {
            logAction("background", "app_settings", "打开系统应用设置")
            activity.openAppSettings()
        }
        authorization.addView(appSettings, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(authorization, 12)
        authorization.addView(context.text("请允许通知和电池优化；车机另有“自启动/后台运行”开关时，也请允许深蓝工具箱。", TextStyles.BodyMedium))
        rightCol.addView(context.card(authorization, CardStyle.FILLED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        column.addView(
            context.twoColumnPanels(activity.wideLayout, leftCol, rightCol),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        context.addSpace(column, 20)
        column.addView(
            context.noticeCard(
                "运行边界说明",
                listOf(
                    "工具箱会自动连接已启动的 Shizuku，但无法代替它启动服务或重新授权。",
                    "系统强制停止、厂商深度清理或车机自启动限制仍可能中断后台与恢复流程。"
                )
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        view = context.scroll(column)
        update()
    }

    private fun startPolling() {
        scope.launch {
            while (true) {
                delay(1000)
                if (disposed) break
                update()
            }
        }
    }

    private fun update() {
        if (disposed) return
        updating = true
        try {
            val snapshot = ToolboxPreferences.readSnapshot(activity)
            backgroundEnabled = ToolboxPreferences.background(activity).getBoolean("enabled", false)
            bootEnabled = ToolboxPreferences.boot(activity).getBoolean("enabled", false)
            backgroundToggle?.isChecked = backgroundEnabled
            bootToggle?.isChecked = bootEnabled
            backgroundStatus?.setTextAnimated(when {
                !backgroundEnabled -> "保持后台已关闭。"
                BackgroundProtectionService.isRunning && BackgroundProtectionService.isTaskHidden == true ->
                    "正在保持后台，后台卡片已隐藏。"
                BackgroundProtectionService.isRunning ->
                    "正在保持后台运行中。"
                else ->
                    "已开启保持后台，正在等待系统启动前台会话。"
            })
            updateFeatureBadge(bgRestoreBadge, bootEnabled, backgroundEnabled, "将恢复")
            updateFeatureBadge(landscapeRestoreBadge, bootEnabled, snapshot.landscapeEnabled, "将恢复")
            updateFeatureBadge(autoScaleRestoreBadge, bootEnabled, snapshot.autoScaleEnabled || snapshot.bootAutoScaleDesired, "将恢复并连 Shizuku")
            updateFeatureBadge(hudRestoreBadge, bootEnabled, snapshot.hudLyricsEnabled, "将恢复")
            shizuku?.text = snapshot.bootLiveStatus ?: if (snapshot.bootAutoScaleDesired) {
                "开机后会等待 Shizuku 并自动重连。Shizuku 必须先运行。"
            } else "开启自动缩放后，这里会显示开机自动重连状态。"
            openShizuku?.setVisibilityAnimated(snapshot.bootAutoScaleDesired)
            stopHost?.setVisibilityAnimated(BootRestoreService.isRunning)
            val batteryExempt = isIgnoringBatteryOptimizations(activity)
            val notificationsGranted = NotificationManagerCompat.from(activity).areNotificationsEnabled()
            batteryBadge?.updateBadge(if (batteryExempt) "不受限制" else "尚未允许", if (batteryExempt) BadgeTone.SUCCESS else BadgeTone.WARNING)
            notifBadge?.updateBadge(if (notificationsGranted) "已允许" else "尚未允许", if (notificationsGranted) BadgeTone.SUCCESS else BadgeTone.WARNING)
            requestPermissions?.setVisibilityAnimated(!batteryExempt)
            notificationSettings?.setVisibilityAnimated(!notificationsGranted)
            history?.text = buildList {
                snapshot.bootLastReport?.takeIf { it.isNotBlank() }?.let { add("最近开机恢复：$it") }
                snapshot.bootLastSignal?.takeIf { it.isNotBlank() }?.let { add("最近启动信号：$it") }
            }.joinToString("\n\n").ifBlank { "尚未记录开机恢复结果。" }
        } finally {
            updating = false
        }
    }

    private fun updateFeatureBadge(badge: MaterialTextView?, startOnBoot: Boolean, requested: Boolean, restoreText: String) {
        when {
            !requested -> badge?.updateBadge("未开启", BadgeTone.NEUTRAL)
            startOnBoot -> badge?.updateBadge(restoreText, BadgeTone.SUCCESS)
            else -> badge?.updateBadge("已开 · 未自启", BadgeTone.WARNING)
        }
    }

    private fun openShizukuApp() {
        val intent = activity.packageManager.getLaunchIntentForPackage(ToolboxPreferences.SHIZUKU_PACKAGE)
        if (intent == null) {
            activity.showError("未找到 Shizuku，请先安装 Shizuku。")
            return
        }
        runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
        }.onFailure { activity.showError("无法打开 Shizuku，请在桌面启动它。") }
    }

    private fun isIgnoringBatteryOptimizations(context: Context): Boolean = runCatching {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        power.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    override fun cancel() = dispose()

    override fun dispose() {
        if (disposed) return
        disposed = true
        scope.cancel(CancellationException("页面已关闭"))
    }
}
