package dev.deepal.toolbox.tools

import android.content.Context
import android.os.PowerManager
import android.view.View
import android.widget.LinearLayout
import androidx.core.app.NotificationManagerCompat
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ambient.AmbientRhythmSettings
import dev.deepal.toolbox.background.BackgroundProtectionService
import dev.deepal.toolbox.background.BootRestoreService
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.island.SceneIslandSettings
import dev.deepal.toolbox.landscape.LandscapeSyncPolicy
import dev.deepal.toolbox.mediacard.MediaCardSettings
import dev.deepal.toolbox.prefs.BootPolicy
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.ui.*
import kotlinx.coroutines.*

/** 配置意图、当前服务、上次报告分别展示。没有报告时不推断恢复结果。 */
internal data class BootDisplay(
    val background: Boolean,
    val boot: Boolean,
    val landscape: Boolean,
    val resets: Int,
    val scale: Boolean,
    val scaleRequested: Boolean,
    val hud: Boolean,
    val card: Boolean,
    val island: Boolean,
    val ambient: Boolean,
    val live: String?,
    val report: String?,
    val signal: String?,
    val stage: String?
) {
    fun backgroundHint(running: Boolean, hidden: Boolean) = when {
        !background && running -> "开关已关 · 服务仍在运行"
        !background -> "同时隐藏后台卡片"
        !running -> "已开启 · 等待系统启动"
        hidden -> "运行中 · 后台卡片已隐藏"
        else -> "后台运行中"
    }

    val needsBackend get() = scaleRequested || landscape || resets > 0
    private val count get() = listOf(background, landscape || resets > 0, scaleRequested, hud, card, island, ambient).count { it }

    fun restoreSummary(waiting: Boolean): String {
        val state = when {
            waiting -> "开机恢复进行中"
            !boot -> "自动恢复已关闭"
            count == 0 -> "暂无待恢复功能"
            else -> "开机恢复 $count 项"
        }
        return when {
            resets > 0 -> "$state · 横屏待还原 $resets 项"
            landscape -> "$state · 横屏待校对"
            scale && !scaleRequested -> "$state · 缩放未设自启"
            else -> state
        }
    }

    fun features(): String {
        fun label(wanted: Boolean, action: String = "将恢复") = when {
            !wanted -> "未开启"
            !boot -> "已开 · 未自启"
            else -> action
        }
        val wide = if (resets > 0) "待还原 $resets 项" else label(landscape, "待校对")
        val auto = if (scale && !scaleRequested) "当前已开 · 未设自启" else label(scaleRequested, "待同步")
        return listOf(
            "保持后台　${label(background)}", "强制锁定横屏　$wide", "应用自动缩放　$auto",
            "HUD 歌词桥　${label(hud)}", "主页媒体卡片　${label(card)}",
            "桌面灵动岛　${label(island)}", "氛围灯音乐律动　${label(ambient)}"
        ).joinToString("\n")
    }

    fun history() = listOfNotNull(
        report?.takeIf { it.isNotBlank() }?.let { "最近开机恢复\n$it" },
        signal?.takeIf { it.isNotBlank() }?.let { "最近启动信号\n$it" },
        live?.takeIf { it.isNotBlank() }?.let { "最近进度\n$it" }
    ).joinToString("\n\n").ifBlank { "尚未记录开机恢复结果。" }

    fun failure(): String? = when {
        stage == "restore_wait_timeout" -> "上次开机等待超时，请检查所选执行方式。"
        stage?.endsWith("_failed") == true -> "上次开机恢复异常，请查看最近恢复记录。"
        listOfNotNull(report, live).any { text -> listOf("失败", "异常", "超时").any { it in text } } ->
            "最近恢复记录中有异常，请展开核对各项结果。"
        else -> null
    }
}

class BackgroundBootPage(private val activity: MainActivity) : ToolPage {
    override val isBusy: Boolean = false
    override lateinit var view: View
    private val context get() = activity.uiContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val expanded = mutableSetOf<String>()
    private var disposed = false
    private var current: BootDisplay? = null
    private var lastLog: String? = null
    private var writeError: String? = null
    private lateinit var warning: MaterialTextView
    private lateinit var heroCount: MaterialTextView
    private lateinit var heroTitle: MaterialTextView
    private lateinit var heroSub: MaterialTextView
    private lateinit var heroPill: MaterialTextView
    private lateinit var settings: LinearLayout
    private lateinit var backgroundToggle: ToolStateSwitch
    private lateinit var bootToggle: ToolStateSwitch
    private lateinit var permissions: MaterialTextView
    private lateinit var permissionDetails: MaterialTextView
    private lateinit var batteryAction: View
    private lateinit var notificationAction: View
    private lateinit var backend: ToolStatusRow
    private lateinit var configure: View
    private lateinit var stop: View
    private lateinit var waiting: MaterialTextView
    private lateinit var waitingCard: LinearLayout
    private lateinit var restore: MaterialTextView
    private lateinit var featureDetails: MaterialTextView
    private lateinit var history: MaterialTextView

    init {
        refreshLayout()
        scope.launch {
            BackgroundProtectionService.runningState.collect {
                if (!disposed && view.isAttachedToWindow) update()
            }
        }
        scope.launch {
            while (isActive) {
                delay(1000)
                if (view.isAttachedToWindow) update()
            }
        }
    }

    override fun refreshLayout() {
        if (disposed) return
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp, groupedActions = true,
            focusContent = ::buildSettingsPane, supportingContent = ::buildStatusPane
        )
        update()
    }

    private fun detail() = context.caption("", 14f, context.colorOf(R.color.tool_muted))

    private fun buildSettingsPane(focus: LinearLayout) {
        val left = context.cardColumn().also { focus.addView(it) }
        val pad = context.toolPx(14f)
        warning = errorBanner(context)
        left.addView(warning, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = context.toolPx(12f) })
        waitingCard = context.cardColumn().apply {
            background = context.face(context.colorOf(R.color.tool_container), 22f)
            setPadding(pad, pad, pad, pad)
        }
        waiting = context.caption("", 14f, context.colorOf(R.color.tool_on_container)).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        waitingCard.addView(waiting)
        stop = context.toolButton("停止本次开机等待", Glyph.DISMISS, ButtonStyle.OUTLINED) {
            if (!disposed && BootRestoreService.isRunning) {
                BootRestoreService.stop(activity)
                logAction("boot", "stop", "用户停止本次开机等待", DiagnosticResult.SUCCESS)
                update()
            }
        }
        waitingCard.addView(stop, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(10f) })
        left.addView(waitingCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = context.toolPx(12f) })
        left.addView(buildProtectionHero(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = context.toolPx(12f) })
        settings = context.toolGroup(left)
        backgroundToggle = ToolStateSwitch(settings, "保持后台", "同时隐藏后台卡片", glyph = Glyph.BOOT) {
            current?.let { save(true, !it.background) }
        }
        bootToggle = ToolStateSwitch(settings, "开机自动恢复", "恢复已开启的功能", glyph = Glyph.RETRY) {
            current?.let { save(false, !it.boot) }
        }
        permissions = detail()
        val group = SettingsDisclosure(settings, "后台权限", Glyph.INFO, permissions, expanded, "background.permissions", true).details
        permissionDetails = detail()
        group.addView(permissionDetails)
        batteryAction = context.toolButton("前往关闭电池优化", Glyph.BOOT, ButtonStyle.FILLED) {
            logAction("background", "permission", "申请后台权限")
            activity.requestBackgroundPermissions()
        }
        notificationAction = context.toolButton("打开通知设置", Glyph.TUNE, ButtonStyle.TONAL) {
            logAction("background", "notification_settings", "打开通知设置")
            activity.openBackgroundNotificationSettings()
        }
        context.addCardInset(group, batteryAction)
        context.addCardInset(group, notificationAction)
        context.addCardInset(group, context.toolButton("打开系统应用设置", Glyph.APP, ButtonStyle.OUTLINED) {
            logAction("background", "app_settings", "打开系统应用设置")
            activity.openAppSettings()
        })
        context.addCardInset(group, context.text("如车机另有自启动或后台运行开关，请允许工具箱运行。系统强制停止、厂商深度清理或自启动限制仍可能中断后台与恢复。", TextStyles.BodyMedium))
    }

    private fun buildStatusPane(supporting: LinearLayout) {
        val right = context.cardColumn().also { supporting.addView(it) }
        backend = ToolStatusRow(activity, right, "background")
        backend.details.addView(PrivilegeBackendStatusPanel(activity, compact = true))
        configure = context.toolButton("配置本机 ADB", Glyph.WIFI, ButtonStyle.TONAL) {
            LocalAdbConfigDialog.show(activity) { if (!disposed) update() }
        }
        context.addCardInset(backend.details, configure)
        context.addSpace(right, 12)
        val group = context.toolGroup(right)
        restore = detail()
        val items = SettingsDisclosure(group, "将恢复的功能", Glyph.RETRY, restore, expanded, "boot.restore_details").details
        featureDetails = detail()
        items.addView(featureDetails)
        context.addCardInset(items, context.text("开机或唤醒后按已开启的功能恢复。缩放与横屏会等待所选执行方式就绪，再同步或校对。", TextStyles.BodyMedium))
        history = detail().apply { setTextIsSelectable(true) }
        SettingsDisclosure(group, "最近恢复记录", Glyph.CARD, null, expanded, "boot.history", true).details.addView(history)
        context.addSpace(right, 12)
        right.addView(context.toolNotice("车机冷启动后自动按顺序恢复缩放、横屏与媒体增强，无需手动重开。"))
    }

    private fun buildProtectionHero(): View {
        val onTer = context.colorOf(R.color.home_m3e_on_tertiary_container)
        val badgeSize = context.toolPx(52f)
        val cookieBg = dev.deepal.toolbox.ui.home.ExpressiveScallopDrawable(
            context.colorOf(R.color.home_m3e_tertiary_active),
            dev.deepal.toolbox.ui.home.HomeExpressiveGeometry.COOKIE_9_LOBES,
            dev.deepal.toolbox.ui.home.HomeExpressiveGeometry.COOKIE_9_AMPLITUDE,
            dev.deepal.toolbox.ui.home.HomeExpressiveGeometry.COOKIE_9_PHASE
        )
        heroCount = context.caption("0", 19f, context.colorOf(R.color.home_m3e_on_tertiary_active), true).apply {
            gravity = android.view.Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            background = cookieBg
        }
        heroTitle = context.caption("后台与开机保护", 15.5f, onTer, true)
        heroSub = context.caption("正在读取状态…", 12.5f, onTer).apply { alpha = 0.86f }
        heroPill = context.caption("待开启", 12f, context.colorOf(R.color.tool_muted), true).apply {
            gravity = android.view.Gravity.CENTER
            setPadding(context.toolPx(10f), context.toolPx(4f), context.toolPx(10f), context.toolPx(4f))
            background = context.face(context.colorOf(R.color.tool_panel), 999f)
        }
        val texts = context.cardColumn().apply {
            addView(heroTitle)
            addView(heroSub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(2f) })
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            background = context.face(context.colorOf(R.color.home_m3e_tertiary_container), 32f)
            setPadding(context.toolPx(16f), context.toolPx(14f), context.toolPx(16f), context.toolPx(14f))
            addView(heroCount, LinearLayout.LayoutParams(badgeSize, badgeSize).apply { marginEnd = context.toolPx(12f) })
            // allow-two-column: 保护状态头卡摘要与右侧状态胶囊横排
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.toolPx(8f) })
            addView(heroPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun save(protection: Boolean, enabled: Boolean) {
        if (disposed) return
        val saved = runCatching {
            if (protection) ToolboxPreferences.setBackgroundEnabled(activity, enabled)
            else ToolboxPreferences.setBootStartEnabled(activity, enabled)
        }.getOrDefault(false)
        logAction(if (protection) "background" else "boot", "toggle", "enabled=$enabled",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE)
        writeError = if (saved) null else "设置未能完整保存，请核对开关后重试。"
        if (saved) {
            if (protection) {
                if (enabled) BackgroundProtectionService.start(activity) else BackgroundProtectionService.stop(activity)
            }
            if (enabled) activity.requestBackgroundPermissions()
        }
        update()
    }

    // 独立读取本页所需的键。全局快照在读取失败时返回全关，不能据此更新可操作的开关。
    private fun readDisplay(): BootDisplay = with(ToolboxPreferences) {
        val boot = boot(activity)
        val device = bootDevice(activity)
        val wide = landscape(activity)
        val scale = autoScale(activity).getBoolean("enabled", false)
        BootDisplay(
            background(activity).getBoolean("enabled", false),
            boot.getBoolean("enabled", device.getBoolean("enabled", false)),
            wide.getBoolean("desiredEnabled", false) && readLandscapeApps(wide).isNotEmpty(),
            readLandscapeLedger(wide).count {
                it.status == LandscapeSyncPolicy.LedgerStatus.PENDING_RESET || it.status == LandscapeSyncPolicy.LedgerStatus.PARTIAL
            },
            scale, boot.getBoolean("autoScaleDesired", scale),
            hudLyrics(activity).getBoolean("enabled", false), MediaCardSettings.enabled(activity),
            SceneIslandSettings.enabled(activity), AmbientRhythmSettings.enabled(activity),
            boot.getString("liveStatus", null), boot.getString("lastReport", null),
            BootPolicy.formatSignal(device.getString("lastSignalAction", null), device.getLong("lastSignalAt", 0)),
            device.getString("lastStage", null)
        )
    }

    private fun MaterialTextView.showText(value: String) {
        if (text.toString() != value) text = value
    }

    private fun update() {
        if (disposed) return
        val data = runCatching { readDisplay() }
        val state = data.getOrNull()
        current = state
        val running = BackgroundProtectionService.isRunning
        val restoring = BootRestoreService.isRunning
        val power = runCatching {
            (activity.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(activity.packageName)
        }.getOrNull()
        val notify = runCatching { NotificationManagerCompat.from(activity).areNotificationsEnabled() }.getOrNull()
        val error = when {
            state == null -> "后台设置读取失败，正在重试。"
            writeError != null -> writeError
            power == null || notify == null -> "后台权限读取失败，正在重试。"
            else -> state.failure()
        }
        val status = "read=${state != null} background=${state?.background} service=$running boot=${state?.boot} " +
            "restoring=$restoring battery=$power notifications=$notify pending=${state?.resets} " +
            "error=${error != null} type=${data.exceptionOrNull()?.javaClass?.simpleName}"
        if (lastLog != status) {
            logAction("background", "display", status, if (error == null) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE)
            lastLog = status
        }
        warning.visibility = if (error == null) View.GONE else View.VISIBLE
        if (warning.text.toString() != error.orEmpty()) warning.text = error
        stop.visibility = if (restoring) View.VISIBLE else View.GONE
        waitingCard.visibility = stop.visibility
        waiting.showText(if (restoring) state?.live?.takeIf { it.isNotBlank() } ?: "正在执行开机恢复" else "")
        settings.visibility = if (state == null) View.GONE else View.VISIBLE
        val selected = PrivilegeRuntime.cachedState(activity.applicationContext)
        val available = when {
            selected.recoveryPending -> "待恢复"
            selected.ready -> "已就绪"
            else -> "未就绪"
        }
        backend.bindSummary("${selected.backend.label} · $available", !selected.ready || selected.recoveryPending, configure)
        configure.visibility = if (selected.backend == PrivilegeBackend.LOCAL_ADB) View.VISIBLE else View.GONE
        configure.isEnabled = PrivilegeRuntime.operationState == PrivilegeOperationState.IDLE
        if (state == null) {
            heroCount.showText("0")
            heroTitle.showText("保护状态待读取")
            heroSub.showText("后台设置读取失败，正在重试")
            heroPill.showText("异常")
            restore.showText("读取失败")
            featureDetails.showText("无法读取恢复清单")
            history.showText("无法读取恢复记录")
            return
        }
        val activeSwitches = (if (state.background) 1 else 0) + (if (state.boot) 1 else 0)
        heroCount.showText(activeSwitches.toString())
        heroTitle.showText(if (activeSwitches > 0) "后台与开机保护运行中" else "后台与开机保护未启动")
        heroSub.showText("保持后台 ${if (state.background) "开" else "关"} · 开机自动恢复 ${if (state.boot) "开" else "关"}")
        heroPill.showText(if (activeSwitches > 0) "已就绪" else "待开启")
        heroPill.setTextColor(context.colorOf(if (activeSwitches > 0) R.color.home_m3e_on_live_container else R.color.tool_muted))
        heroPill.background = context.face(
            context.colorOf(if (activeSwitches > 0) R.color.home_m3e_live_container else R.color.tool_panel),
            999f
        )
        backgroundToggle.render(state.background, true)
        bootToggle.render(state.boot, true)
        backgroundToggle.setHint(state.backgroundHint(running, BackgroundProtectionService.isTaskHidden == true))
        fun statusOf(value: Boolean?, yes: String, no: String) = when (value) {
            null -> "读取失败"
            true -> yes
            false -> no
        }
        val battery = statusOf(power, "不受限制", "受限")
        val notification = statusOf(notify, "已允许", "未允许")
        permissions.showText("电池$battery · 通知$notification")
        permissionDetails.showText("电池优化白名单　$battery\n运行状态通知　$notification")
        batteryAction.visibility = if (power == false) View.VISIBLE else View.GONE
        notificationAction.visibility = if (notify == false) View.VISIBLE else View.GONE
        restore.showText(state.restoreSummary(restoring))
        featureDetails.showText(state.features())
        history.showText(state.history())
    }

    override fun cancel() = dispose()
    override fun dispose() {
        disposed = true
        scope.cancel()
    }
}
