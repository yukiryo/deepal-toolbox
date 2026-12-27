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
import dev.deepal.toolbox.ambient.AmbientRhythmSettings
import dev.deepal.toolbox.background.BackgroundProtectionService
import dev.deepal.toolbox.background.BootRestoreService
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.island.SceneIslandSettings
import dev.deepal.toolbox.mediacard.MediaCardSettings
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.PrivilegeBackendStatusPanel
import dev.deepal.toolbox.ui.addCardInset
import dev.deepal.toolbox.ui.addDivider
import dev.deepal.toolbox.ui.addListRow
import dev.deepal.toolbox.ui.addPaneCard
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.addSupportingNotice
import dev.deepal.toolbox.ui.addSupportingSection
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.twoPanePageRoot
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
    private var mediaCardRestoreBadge: MaterialTextView? = null
    private var islandRestoreBadge: MaterialTextView? = null
    private var ambientRestoreBadge: MaterialTextView? = null
    private var batteryBadge: MaterialTextView? = null
    private var notifBadge: MaterialTextView? = null
    private var localAdbStatusText: MaterialTextView? = null
    private var history: MaterialTextView? = null
    private var backgroundToggle: MaterialSwitch? = null
    private var bootToggle: MaterialSwitch? = null
    private var requestPermissions: com.google.android.material.button.MaterialButton? = null
    private var notificationSettings: com.google.android.material.button.MaterialButton? = null
    private var configLocalAdb: com.google.android.material.button.MaterialButton? = null
    private var stopHost: com.google.android.material.button.MaterialButton? = null

    init {
        refreshLayout()
        startPolling()
    }

    override fun refreshLayout() {
        if (disposed) return
        val context = activity.uiContext
        updating = false
        // 修正版 M3 两窗格：主窗格放后台与开机开关、恢复项目与权限，支持窗格固定 360dp 满高承接重连状态、记录与边界说明。
        // 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            title = "后台与开机",
            subtitle = "保持工具箱在后台稳定运行，并在车机启动或快速唤醒后自动恢复已开启的功能。",
            focusContent = { focus -> buildSettingsPane(focus) },
            supportingContent = { supporting -> buildStatusPane(supporting) }
        )
        update()
    }

    /** 主窗格：后台与开机开关、将恢复的功能清单与后台权限。 */
    private fun buildSettingsPane(focus: LinearLayout) {
        val context = activity.uiContext
        val protectCard = context.addPaneCard(focus, "后台与开机")
        backgroundToggle = context.materialSwitch("", backgroundEnabled) { value ->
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
        context.addListRow(protectCard, "保持后台", trailing = backgroundToggle)
        backgroundStatus = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        context.addCardInset(protectCard, backgroundStatus!!)
        context.addDivider(protectCard, verticalMarginDp = 4)
        bootToggle = context.materialSwitch("", bootEnabled) { value ->
            if (updating || disposed) return@materialSwitch
            bootEnabled = value
            if (!ToolboxPreferences.setBootStartEnabled(activity, value)) activity.showError("开机自启设置未能保存，请重试。")
            logAction("boot", "toggle", "开机自动恢复=$value", DiagnosticResult.SUCCESS)
            update()
            if (value) activity.requestBackgroundPermissions()
        }.apply { contentDescription = "开机后恢复已开启功能，并在所选执行方式就绪时恢复规则" }
        context.addListRow(protectCard, "开机自动恢复", "开机后恢复已开启功能，并在所选执行方式就绪时自动恢复监测与横屏规则。", trailing = bootToggle)

        val restoreCard = context.addPaneCard(focus, "将恢复的功能")
        bgRestoreBadge = context.statusBadge("未开启")
        context.addListRow(restoreCard, "保持后台", trailing = bgRestoreBadge)
        landscapeRestoreBadge = context.statusBadge("未开启")
        context.addListRow(restoreCard, "强制锁定横屏", trailing = landscapeRestoreBadge)
        autoScaleRestoreBadge = context.statusBadge("未开启")
        context.addListRow(restoreCard, "应用自动缩放", trailing = autoScaleRestoreBadge)
        hudRestoreBadge = context.statusBadge("未开启")
        context.addListRow(restoreCard, "HUD 歌词桥", trailing = hudRestoreBadge)
        mediaCardRestoreBadge = context.statusBadge("未开启")
        context.addListRow(restoreCard, "主页媒体卡片", trailing = mediaCardRestoreBadge)
        islandRestoreBadge = context.statusBadge("未开启")
        context.addListRow(restoreCard, "桌面灵动岛", trailing = islandRestoreBadge)
        ambientRestoreBadge = context.statusBadge("未开启")
        context.addListRow(restoreCard, "氛围灯音乐律动", trailing = ambientRestoreBadge)

        val permissionCard = context.addPaneCard(focus, "后台权限")
        batteryBadge = context.statusBadge("检查中")
        context.addListRow(permissionCard, "电池优化白名单", trailing = batteryBadge)
        notifBadge = context.statusBadge("检查中")
        context.addListRow(permissionCard, "运行状态通知", trailing = notifBadge)
        requestPermissions = context.button("前往关闭电池优化", style = ButtonStyle.FILLED) {
            logAction("background", "permission", "申请后台权限")
            activity.requestBackgroundPermissions()
        }
        context.addCardInset(permissionCard, requestPermissions!!)
        notificationSettings = context.button("打开通知设置", style = ButtonStyle.TONAL) {
            logAction("background", "notification_settings", "打开通知设置")
            activity.openBackgroundNotificationSettings()
        }
        context.addCardInset(permissionCard, notificationSettings!!)
        val appSettings = context.button("打开系统应用设置", style = ButtonStyle.OUTLINED) {
            logAction("background", "app_settings", "打开系统应用设置")
            activity.openAppSettings()
        }
        context.addCardInset(permissionCard, appSettings)
        context.addCardInset(
            permissionCard,
            context.text("请允许通知和电池优化；车机另有“自启动/后台运行”开关时，也请允许深蓝L06工具箱。", TextStyles.BodyMedium)
        )
    }

    /** 支持窗格：所选执行方式同步状态、最近恢复记录与运行边界说明（无嵌套卡片）。 */
    private fun buildStatusPane(supporting: LinearLayout) {
        val context = activity.uiContext
        val backendStatus = context.addSupportingSection(supporting, "系统操作状态")
        backendStatus.addView(PrivilegeBackendStatusPanel(activity))
        val adbSec = context.addSupportingSection(supporting, "所选执行方式开机恢复")
        context.addSpace(adbSec, 12)
        localAdbStatusText = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextIsSelectable(true)
        }
        adbSec.addView(localAdbStatusText)
        context.addSpace(adbSec, 12)
        configLocalAdb = context.button("配置本机 ADB", style = ButtonStyle.TONAL) {
            dev.deepal.toolbox.ui.LocalAdbConfigDialog.show(activity) {
                if (!disposed) update()
            }
        }
        adbSec.addView(
            configLocalAdb,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(adbSec, 8)
        stopHost = context.button("停止本次开机等待", style = ButtonStyle.OUTLINED) {
            BootRestoreService.stop(activity)
            logAction("boot", "stop", "用户停止本次开机等待", DiagnosticResult.SUCCESS)
            update()
        }
        adbSec.addView(
            stopHost,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val historySec = context.addSupportingSection(supporting, "最近恢复记录")
        context.addSpace(historySec, 8)
        history = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply { setTextIsSelectable(true) }
        historySec.addView(history)

        context.addSupportingNotice(
            supporting,
            "运行边界说明",
            listOf(
                "开机后工具箱会按已选方式等待服务就绪，并自动同步「应用自动缩放」与「强制锁定横屏」。",
                "系统强制停止、厂商深度清理或车机自启动限制仍可能中断后台与恢复流程。"
            )
        )
    }

    private fun startPolling() {
        scope.launch {
            while (true) {
                delay(1000)
                if (disposed) break
                if (view.isAttachedToWindow) update()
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
            when {
                snapshot.landscapePendingResetCount > 0 ->
                    landscapeRestoreBadge?.updateBadge(
                        if (bootEnabled) "将自动还原" else "待自动还原",
                        if (bootEnabled) BadgeTone.SUCCESS else BadgeTone.WARNING
                    )
                snapshot.landscapeEnabled && snapshot.landscapeApps.isNotEmpty() ->
                    updateFeatureBadge(landscapeRestoreBadge, bootEnabled, true, "将连 ADB 校对")
                else ->
                    updateFeatureBadge(landscapeRestoreBadge, bootEnabled, false, "将连 ADB 校对")
            }
            val landscapeNeedsAdb = (snapshot.landscapeEnabled && snapshot.landscapeApps.isNotEmpty()) ||
                snapshot.landscapePendingResetCount > 0
            val anyNeedsAdb = snapshot.bootAutoScaleDesired || landscapeNeedsAdb
            updateFeatureBadge(autoScaleRestoreBadge, bootEnabled, snapshot.autoScaleEnabled || snapshot.bootAutoScaleDesired, "将连 ADB 恢复")
            updateFeatureBadge(hudRestoreBadge, bootEnabled, snapshot.hudLyricsEnabled, "将恢复")
            updateFeatureBadge(mediaCardRestoreBadge, bootEnabled, MediaCardSettings.enabled(activity), "将恢复")
            updateFeatureBadge(islandRestoreBadge, bootEnabled, SceneIslandSettings.enabled(activity), "将恢复")
            updateFeatureBadge(ambientRestoreBadge, bootEnabled, AmbientRhythmSettings.enabled(activity), "将恢复")
            val backendState = PrivilegeRuntime.cachedState(activity.applicationContext)
            localAdbStatusText?.text = snapshot.bootLiveStatus ?: if (anyNeedsAdb) {
                "开机后会等待${backendState.backend.label}就绪并自动同步（自动缩放 / 强制横屏）。当前状态：${backendState.message}"
            } else "开启自动缩放或强制横屏后，这里会显示所选执行方式的开机自动同步与校对状态。"
            configLocalAdb?.setVisibilityAnimated(anyNeedsAdb && PrivilegeRuntime.selected(activity.applicationContext) == PrivilegeBackend.LOCAL_ADB)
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
