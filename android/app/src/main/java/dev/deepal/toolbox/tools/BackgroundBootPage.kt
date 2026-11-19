package dev.deepal.toolbox.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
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
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.addCard
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.scroll
import dev.deepal.toolbox.ui.text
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
    private var permissions: MaterialTextView? = null
    private var recovery: MaterialTextView? = null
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
        column.addView(context.text("后台与开机", TextStyles.HeadlineMedium))
        context.addSpace(column, 8)
        column.addView(context.text("保持工具箱后台运行，并在车机启动或快速唤醒后恢复已开启的功能。", TextStyles.BodyLarge))
        context.addSpace(column, 20)

        val main = context.column(20)
        main.addView(context.text("后台保护", TextStyles.TitleLarge))
        context.addSpace(main, 12)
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
        context.addSpace(main, 8)
        backgroundStatus = context.text("", TextStyles.BodyLarge).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        main.addView(backgroundStatus)
        context.addSpace(main, 20)
        main.addView(context.text("开机恢复", TextStyles.TitleLarge))
        context.addSpace(main, 12)
        bootToggle = context.materialSwitch("开机自动恢复", bootEnabled) { value ->
            if (updating || disposed) return@materialSwitch
            bootEnabled = value
            if (!ToolboxPreferences.setBootStartEnabled(activity, value)) activity.showError("开机自启设置未能保存，请重试。")
            logAction("boot", "toggle", "开机自动恢复=$value", DiagnosticResult.SUCCESS)
            update()
            if (value) activity.requestBackgroundPermissions()
        }.apply { contentDescription = "开机后恢复已开启功能并重连 Shizuku" }
        main.addView(bootToggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addCard(column, main)

        context.addSpace(column, 20)
        val recoveryCard = context.column(20)
        recoveryCard.addView(context.text("将恢复的功能", TextStyles.TitleLarge))
        context.addSpace(recoveryCard, 12)
        recovery = context.text("", TextStyles.BodyLarge).apply { setTextIsSelectable(true) }
        recoveryCard.addView(recovery)
        context.addCard(column, recoveryCard)

        context.addSpace(column, 20)
        val shizukuCard = context.column(20)
        shizukuCard.addView(context.text("Shizuku 自动重连", TextStyles.TitleLarge))
        context.addSpace(shizukuCard, 12)
        shizuku = context.text("", TextStyles.BodyLarge).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextIsSelectable(true)
        }
        shizukuCard.addView(shizuku)
        context.addSpace(shizukuCard, 12)
        openShizuku = context.button("打开 Shizuku", outlined = true) { openShizukuApp() }
        shizukuCard.addView(openShizuku, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(shizukuCard, 8)
        stopHost = context.button("停止本次开机等待", outlined = true) {
            BootRestoreService.stop(activity)
            logAction("boot", "stop", "用户停止本次开机等待", DiagnosticResult.SUCCESS)
            update()
        }
        shizukuCard.addView(stopHost, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addCard(column, shizukuCard)

        context.addSpace(column, 20)
        val authorization = context.column(20)
        authorization.addView(context.text("后台权限", TextStyles.TitleLarge))
        context.addSpace(authorization, 12)
        permissions = context.text("", TextStyles.BodyLarge)
        authorization.addView(permissions)
        context.addSpace(authorization, 12)
        requestPermissions = context.button("申请后台权限") {
            logAction("background", "permission", "申请后台权限")
            activity.requestBackgroundPermissions()
        }
        authorization.addView(requestPermissions, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(authorization, 8)
        notificationSettings = context.button("通知设置", outlined = true) {
            logAction("background", "notification_settings", "打开通知设置")
            activity.openBackgroundNotificationSettings()
        }
        authorization.addView(notificationSettings, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(authorization, 8)
        val appSettings = context.button("打开系统应用设置", outlined = true) {
            logAction("background", "app_settings", "打开系统应用设置")
            activity.openAppSettings()
        }
        authorization.addView(appSettings, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(authorization, 12)
        authorization.addView(context.text("请允许通知和电池优化；车机另有“自启动/后台运行”开关时，也请允许深蓝工具箱。", TextStyles.BodyMedium))
        context.addCard(column, authorization)

        context.addSpace(column, 20)
        history = context.text("", TextStyles.BodyMedium).apply { setTextIsSelectable(true) }
        column.addView(history)
        context.addSpace(column, 12)
        column.addView(context.text("工具箱会连接已经启动的 Shizuku，但不能代替它启动服务或重新授权。系统强制停止、厂商深度清理和车机自启动限制仍可能阻止恢复。", TextStyles.BodyMedium))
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
            val snapshot = ToolboxPreferences.readLegacySnapshot(activity)
            backgroundEnabled = ToolboxPreferences.background(activity).getBoolean("enabled", false)
            bootEnabled = ToolboxPreferences.boot(activity).getBoolean("enabled", false)
            backgroundToggle?.isChecked = backgroundEnabled
            bootToggle?.isChecked = bootEnabled
            backgroundStatus?.text = if (backgroundEnabled) "正在保持后台，后台卡片已隐藏。" else "保持后台已关闭。"
            recovery?.text = buildString {
                appendLine("保持后台：${featureText(bootEnabled, backgroundEnabled, "将恢复")}")
                appendLine("强制锁定横屏：${featureText(bootEnabled, snapshot.landscapeEnabled, "将恢复")}")
                appendLine("应用自动缩放：${featureText(bootEnabled, snapshot.autoScaleEnabled, "将恢复并连接 Shizuku")}")
                append("HUD 歌词桥：${featureText(bootEnabled, snapshot.hudLyricsEnabled, "将恢复")}")
            }
            shizuku?.text = snapshot.bootLiveStatus ?: if (snapshot.bootAutoScaleDesired) {
                "开机后会等待 Shizuku 并自动重连。Shizuku 必须先运行。"
            } else "开启自动缩放后，这里会显示开机自动重连状态。"
            openShizuku?.visibility = if (snapshot.bootAutoScaleDesired) View.VISIBLE else View.GONE
            stopHost?.visibility = if (snapshot.bootLiveStatus != null) View.VISIBLE else View.GONE
            val batteryExempt = isIgnoringBatteryOptimizations(activity)
            val notificationsGranted = NotificationManagerCompat.from(activity).areNotificationsEnabled()
            permissions?.text = "电池优化：${if (batteryExempt) "已允许不受限制" else "尚未允许"}\n运行通知：${if (notificationsGranted) "已允许" else "尚未允许"}"
            requestPermissions?.isEnabled = !batteryExempt || !notificationsGranted
            notificationSettings?.visibility = if (notificationsGranted) View.GONE else View.VISIBLE
            history?.text = buildList {
                snapshot.bootLastReport?.takeIf { it.isNotBlank() }?.let { add("最近开机恢复：$it") }
                snapshot.bootLastSignal?.takeIf { it.isNotBlank() }?.let { add("最近启动信号：$it") }
            }.joinToString("\n\n").ifBlank { "尚未记录开机恢复结果。" }
        } finally {
            updating = false
        }
    }

    private fun featureText(startOnBoot: Boolean, requested: Boolean, restoreText: String): String =
        if (!requested) "未开启" else if (startOnBoot) restoreText else "已开启，开机自启关闭"

    private fun openShizukuApp() {
        val intent = activity.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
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
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || power.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    override fun cancel() = dispose()

    override fun dispose() {
        if (disposed) return
        disposed = true
        scope.cancel(CancellationException("页面已关闭"))
    }

    private companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
