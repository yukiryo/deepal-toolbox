package dev.deepal.toolbox.mediacard

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.hud.HudLyricsBridge
import dev.deepal.toolbox.landscape.LandscapeCompatController
import dev.deepal.toolbox.ui.AppEntry
import dev.deepal.toolbox.ui.AppPickerDialog
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.PageRefreshPolicy
import dev.deepal.toolbox.ui.PageRefreshSnapshot
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.addCardHeader
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setTextImmediate
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.updateBadge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「主页媒体卡片」区块：总开关、卡片来源（未安装时选槽位并安装，已安装时显示“已安装 + 卸载”）、
 * 点卡片跳转和一行状态。页面只负责挂载和每秒刷新，安装、卸载、媒体会话与诊断都在 mediacard 模块内。
 */
class MediaCardPanel(
    private var context: Context,
    private val host: Host
) {
    interface Host {
        fun showMessage(message: String)
        fun showError(message: String)
        fun fitDialog(dialog: AlertDialog)
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var disposed = false
    private var toggle: MaterialSwitch? = null
    private var chip: MaterialTextView? = null
    private var status: MaterialTextView? = null
    private var slotRow: LinearLayout? = null
    private var slotValue: MaterialTextView? = null
    private var chooseSlotButton: MaterialButton? = null
    private var installButton: MaterialButton? = null
    private var installedLine: MaterialTextView? = null
    private var installedHint: MaterialTextView? = null
    private var uninstallButton: MaterialButton? = null
    private var jumpButton: MaterialButton? = null
    private var errorView: MaterialTextView? = null
    private var slots: List<MediaCardSlot> = emptyList()
    private var options: List<MediaCardSlot> = emptyList()
    private var lastSnapshot: PageRefreshSnapshot? = null
    private var state: MediaCardState = MediaCardSettings.state(appContext)
    private var busy = false
    private var updating = false
    private var actionJob: Job? = null
    private var dialog: AlertDialog? = null
    private val appLabels = HashMap<String, String>()

    internal val operationPending get() = busy || pickerJob?.isActive == true
    private var pickerJob: Job? = null
    private var cardView: View = buildCard()
    val view: View get() = cardView

    internal fun rebind(next: Context): View {
        if (context !== next) {
            context = next
            lastSnapshot = null
            cardView = buildCard()
        }
        return cardView
    }

    private var presentCheckInFlight: String? = null
    private var lastVerifiedMissingPackage: String? = null

    fun refresh() {
        if (disposed) return
        state = MediaCardSettings.state(appContext)
        val installedPkg = state.installedPackage
        if (installedPkg.isNotBlank()) {
            if (MediaCardSlots.visibleInstalled(appContext, installedPkg)) {
                lastVerifiedMissingPackage = null
            } else {
                verifyInstalledAsync(installedPkg)
            }
        }
        render()
    }

    private fun verifyInstalledAsync(packageName: String) {
        if (presentCheckInFlight == packageName || lastVerifiedMissingPackage == packageName) return
        presentCheckInFlight = packageName
        scope.launch {
            val present = withContext(Dispatchers.IO) {
                MediaCardSlots.isInstalled(appContext, packageName)
            }
            if (presentCheckInFlight == packageName) presentCheckInFlight = null
            if (disposed) return@launch
            val latest = MediaCardSettings.state(appContext)
            if (latest.installedPackage == packageName && !present) {
                lastVerifiedMissingPackage = packageName
                MediaCardSettings.clearInstalled(appContext)
                MediaCardSettings.writeError(appContext, "卡片来源已不在本机，请重新安装。")
                logAction(
                    "mediacard",
                    "installed_missing",
                    "已安装的卡片来源不在本机，清理状态",
                    DiagnosticResult.FAILURE
                )
                state = MediaCardSettings.state(appContext)
                options = computeOptions()
                render()
            } else if (present) {
                lastVerifiedMissingPackage = null
            }
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        actionJob?.cancel()
        dialog?.dismiss()
        dialog = null
        scope.cancel(java.util.concurrent.CancellationException("页面已关闭"))
    }

    private fun buildCard(): View {
        slots = MediaCardSlots.load(appContext)
        state = MediaCardSettings.state(appContext)
        options = computeOptions()
        lastSnapshot = null

        val content = context.column(16)
        chip = context.statusBadge("未安装", BadgeTone.NEUTRAL)
        context.addCardHeader(content, "主页媒体卡片", chip, titleAppearance = TextStyles.TitleMedium)
        context.addSpace(content, 6)
        content.addView(
            context.text(
                "把正在播放的音乐信息显示在车机主页卡片。选择卡片来源并安装后，打开开关生效。",
                TextStyles.BodyMedium,
                TextTone.SECONDARY
            )
        )
        context.addSpace(content, 12)
        toggle = context.materialSwitch("开启主页媒体卡片", state.enabled) { value ->
            onToggle(value)
        }.apply { contentDescription = "开启或关闭主页媒体卡片" }
        content.addView(
            toggle,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(content, 12)
        val slotRowView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        slotRow = slotRowView
        val slotMeta = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val slotTitle = context.text("卡片来源", TextStyles.TitleMedium)
        slotMeta.addView(slotTitle)
        context.addSpace(slotMeta, 4)
        val slotValueView = context.text("未选择", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            setTextIsSelectable(true)
        }
        slotValue = slotValueView
        slotMeta.addView(slotValueView)
        slotRowView.addView(
            slotMeta,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val chooseButton = context.button("选择", style = ButtonStyle.TONAL) { chooseSlot() }.apply {
            contentDescription = "选择主页卡片来源"
            minWidth = 0
            minimumWidth = 0
        }
        chooseSlotButton = chooseButton
        slotRowView.addView(
            chooseButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(12f) }
        )
        content.addView(
            slotRowView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(content, 10)
        installButton = context.button("安装", style = ButtonStyle.TONAL) { install() }
        content.addView(
            installButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        installedLine = context.text("", TextStyles.TitleMedium).apply {
            setTextIsSelectable(true)
        }
        content.addView(installedLine)
        installedHint = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY)
        content.addView(installedHint)
        context.addSpace(content, 10)
        uninstallButton = context.button("卸载", style = ButtonStyle.OUTLINED) { uninstall() }
        content.addView(
            uninstallButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(content, 10)
        jumpButton = context.button("点卡片跳转到", style = ButtonStyle.OUTLINED) { chooseJumpTarget() }
        content.addView(
            jumpButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(content, 10)
        status = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            setTextIsSelectable(true)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(status)
        errorView = context.text("", TextStyles.BodyMedium, TextTone.ERROR).apply {
            setTextIsSelectable(true)
            visibility = View.GONE
        }
        content.addView(errorView)
        render()
        return context.card(content, CardStyle.FILLED)
    }

    private fun computeOptions(): List<MediaCardSlot> {
        val installed = state.installedPackage
        return slots.filter { slot ->
            slot.packageName == installed ||
                !MediaCardSlots.visibleInstalled(appContext, slot.packageName)
        }
    }

    private fun render() {
        if (disposed) return
        updating = true
        try {
            toggle?.isChecked = state.enabled
        } finally {
            updating = false
        }
        val installed = state.installedPackage.isNotBlank()
        val installedLabel = MediaCardSlots.label(state.installedPackage)
        installedLine?.let { view ->
            val value = if (installed) "已安装：$installedLabel（${state.installedPackage}）" else ""
            if (view.text?.toString() != value) view.text = value
        }
        installedHint?.let { view ->
            val value = if (installed) "已安装 $installedLabel，先卸载才能换" else ""
            if (view.text?.toString() != value) view.text = value
        }
        slotValue?.let { view ->
            val value = when {
                state.slotPackage.isBlank() -> "未选择"
                state.slotPackage == state.installedPackage ->
                    "${MediaCardSlots.displayName(state.slotPackage)} · 已安装"
                else -> "${MediaCardSlots.label(state.slotPackage)} · 待安装"
            }
            if (view.text?.toString() != value) view.text = value
        }
        slotRow?.setVisibilityAnimated(!installed)
        installButton?.setVisibilityAnimated(!installed)
        installedLine?.setVisibilityAnimated(installed)
        installedHint?.setVisibilityAnimated(installed)
        uninstallButton?.setVisibilityAnimated(installed)
        installButton?.let { button ->
            button.isEnabled = !busy && state.slotPackage.isNotBlank()
            button.text = if (busy) "正在安装…" else "安装"
        }
        chooseSlotButton?.let { button ->
            button.isEnabled = !busy && !installed
            button.text = "选择"
        }
        uninstallButton?.let { button ->
            button.isEnabled = !busy
            button.text = if (busy) "正在卸载…" else "卸载"
        }
        val jumpText = "点卡片跳转到：${jumpLabel(state.jumpTargetPackage)}"
        if (jumpButton?.text?.toString() != jumpText) jumpButton?.text = jumpText
        jumpButton?.isEnabled = !busy
        val (badgeLabel, tone) = badge()
        chip?.updateBadge(badgeLabel, tone)
        // 状态行只在关键字段变化时更新，不再每秒触发读屏播报。
        val snapshot = panelSnapshot()
        val decision = PageRefreshPolicy.compare(lastSnapshot, snapshot)
        lastSnapshot = snapshot
        if (decision.updateText) {
            val nextStatus = statusText()
            status?.let { if (decision.animate) it.setTextAnimated(nextStatus) else it.setTextImmediate(nextStatus) }
        }
        errorView?.text = state.lastError
        errorView?.setVisibilityAnimated(state.lastError.isNotBlank())
    }

    /** 每秒刷新的状态快照：切歌、播放态、匹配/错误状态才允许动画。 */
    private fun panelSnapshot(): PageRefreshSnapshot = PageRefreshSnapshot(
        trackKey = state.lastTitle,
        playState = listOf(state.enabled, state.running, state.lastOutcome).joinToString("|"),
        matchState = listOf(state.installedPackage, state.lastYieldReason, state.lastError).joinToString("|"),
        textKey = listOf(state.slotPackage, state.jumpTargetPackage, busy, options.size).joinToString("|")
    )

    private fun badge(): Pair<String, BadgeTone> = when {
        state.installedPackage.isBlank() -> "未安装" to if (state.enabled) BadgeTone.WARNING else BadgeTone.NEUTRAL
        !state.enabled -> "已关闭" to BadgeTone.NEUTRAL
        state.lastError.isNotBlank() -> "异常" to BadgeTone.ERROR
        !state.running && !MediaCardService.isRunning -> "待启动" to BadgeTone.WARNING
        state.lastOutcome == MediaCardSettings.OUTCOME_YIELDED -> "已让位" to BadgeTone.ACTIVE
        state.lastOutcome == MediaCardSettings.OUTCOME_PLAYING -> "运行中" to BadgeTone.SUCCESS
        state.lastOutcome == MediaCardSettings.OUTCOME_PAUSED -> "已暂停" to BadgeTone.ACTIVE
        else -> "运行中" to BadgeTone.ACTIVE
    }

    private fun statusText(): String {
        val base = when {
            state.installedPackage.isBlank() && options.isEmpty() ->
                "26 个卡片来源都已被真实应用占用，暂时没有可装的槽位。"
            state.installedPackage.isBlank() -> "未安装：点「选择」挑一个卡片来源，再点「安装」。"
            !state.enabled -> "已安装：${MediaCardSlots.label(state.installedPackage)}。打开开关后生效。"
            state.lastOutcome == MediaCardSettings.OUTCOME_YIELDED ->
                "已让位（${state.lastYieldReason.ifBlank { "车机原生来源" }}）"
            state.lastOutcome == MediaCardSettings.OUTCOME_PLAYING ->
                "运行中 · 最近：${state.lastTitle.ifBlank { "读取中" }}"
            state.lastOutcome == MediaCardSettings.OUTCOME_PAUSED ->
                "已暂停 · 最近：${state.lastTitle.ifBlank { "未读取到曲目" }}"
            state.running -> "运行中（等待播放）"
            else -> "已安装，等待服务启动。"
        }
        return if (jumpTargetUnavailable()) {
            "$base（跳转目标 ${state.jumpTargetPackage} 不可用，点卡片不会有反应）"
        } else {
            base
        }
    }

    private fun jumpLabel(packageName: String): String {
        val target = packageName.trim()
        if (target.isEmpty()) return "跟随正在播放"
        appLabels[target]?.let { return it }
        val label = runCatching {
            val manager = appContext.packageManager
            manager.getApplicationInfo(target, 0).loadLabel(manager).toString()
        }.getOrDefault(target)
        appLabels[target] = label
        return label
    }

    private fun jumpTargetUnavailable(): Boolean {
        val target = state.jumpTargetPackage.trim()
        if (target.isEmpty()) return false
        return runCatching { appContext.packageManager.getLaunchIntentForPackage(target) }.getOrNull() == null
    }

    /** 已装来源是否可见：用于主线程零阻塞判断，不可见时走异步 shell 复核。 */
    private fun bridgePresent(packageName: String): Boolean =
        MediaCardSlots.visibleInstalled(appContext, packageName) ||
            MediaCardSlots.isInstalled(appContext, packageName)

    private fun onToggle(value: Boolean) {
        if (updating || disposed) return
        if (busy) {
            revertToggle()
            return
        }
        if (value) {
            if (state.installedPackage.isBlank()) {
                revertToggle()
                host.showError("请先选择卡片来源并完成安装。")
                return
            }
            if (!HudLyricsBridge.hasAccess(appContext)) {
                revertToggle()
                host.showError("请先允许媒体读取权限，再开启主页媒体卡片。")
                return
            }
            if (!MediaCardSettings.writeEnabled(appContext, true)) {
                revertToggle()
                host.showError("主页媒体卡片设置没能保存，请重试。")
                return
            }
            if (!MediaCardService.start(appContext)) {
                MediaCardSettings.writeEnabled(appContext, false)
                revertToggle()
                host.showError("主页媒体卡片没能启动，请确认已允许媒体读取权限。")
                return
            }
            logAction("mediacard", "toggle", "用户开启主页媒体卡片", DiagnosticResult.SUCCESS)
            host.showMessage("已开启主页媒体卡片。")
        } else {
            MediaCardSettings.writeEnabled(appContext, false)
            MediaCardService.stop(appContext)
            logAction("mediacard", "toggle", "用户关闭主页媒体卡片", DiagnosticResult.SUCCESS)
            host.showMessage("已关闭主页媒体卡片。")
        }
        refresh()
    }

    private fun revertToggle() {
        updating = true
        try {
            toggle?.isChecked = false
        } finally {
            updating = false
        }
    }

    /** 打开卡片来源弹窗：26 个槽位放进可滚动列表，已占用置灰不可点。 */
    private fun chooseSlot() {
        if (disposed || busy) return
        if (state.installedPackage.isNotBlank()) {
            host.showMessage("已安装 ${MediaCardSlots.label(state.installedPackage)}，先卸载才能换")
            return
        }
        if (pickerJob?.isActive == true) return
        pickerJob = scope.launch {
            val occupied = withContext(Dispatchers.IO) {
                slots.filter { slot -> MediaCardSlots.visibleInstalled(appContext, slot.packageName) }
                    .map { it.packageName }
                    .toSet()
            }
            if (disposed) return@launch
            val choices = MediaCardSlotPicker.choices(slots, occupied, state.slotPackage)
            logAction(
                "mediacard",
                "slot_picker",
                "打开卡片来源弹窗：可用 ${choices.count { !it.occupied }} / 共 ${choices.size}",
                DiagnosticResult.SUCCESS
            )
            val picker = MediaCardSlotChooserDialog.create(context, choices) { slot -> selectSlot(slot) }
            showDialog(picker)
        }
    }

    private fun selectSlot(slot: MediaCardSlot) {
        if (disposed || busy) return
        if (state.installedPackage.isNotBlank()) {
            host.showMessage("已安装 ${MediaCardSlots.label(state.installedPackage)}，先卸载才能换")
            render()
            return
        }
        if (slot.packageName == state.slotPackage) return
        if (!MediaCardSettings.writeSlot(appContext, slot.packageName)) {
            host.showError("卡片来源没能保存，请重试。")
            return
        }
        logAction(
            "mediacard",
            "slot",
            "选择卡片来源=${slot.packageName}",
            DiagnosticResult.SUCCESS
        )
        state = MediaCardSettings.state(appContext)
        host.showMessage("已选择卡片来源：${slot.label}。")
        render()
    }

    private fun install() {
        if (disposed || busy) return
        state = MediaCardSettings.state(appContext)
        val target = state.slotPackage
        if (target.isBlank()) {
            host.showError("请先选择卡片来源。")
            return
        }
        if (!HudLyricsBridge.hasAccess(appContext)) {
            host.showError("请先允许媒体读取权限，才能读取正在播放的音乐。")
            return
        }
        busy = true
        render()
        logAction("mediacard", "install", "用户点击安装卡片来源=$target", DiagnosticResult.START)
        actionJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                MediaCardInstaller.install(appContext, target) { stage ->
                    logAction("mediacard", "install", stage, DiagnosticResult.START)
                }
            }
            if (disposed) return@launch
            busy = false
            result.onSuccess { outcome ->
                slots = MediaCardSlots.load(appContext)
                state = MediaCardSettings.state(appContext)
                options = computeOptions()
                render()
                logAction(
                    "mediacard",
                    "install",
                    "卡片来源安装完成=${outcome.packageName} 版本=${outcome.versionName.ifBlank { "未知" }} 通道=${outcome.channel}",
                    DiagnosticResult.SUCCESS
                )
                host.showMessage("已安装卡片来源：${MediaCardSlots.displayName(outcome.packageName)}。")
            }.onFailure { error ->
                val message = error.message?.takeIf { it.isNotBlank() }
                    ?: "安装没有完成，请确认系统安装界面后重新点「安装」。"
                refresh()
                logAction("mediacard", "install", message, DiagnosticResult.FAILURE)
                host.showError(message)
            }
        }
    }

    private fun uninstall() {
        if (disposed || busy) return
        state = MediaCardSettings.state(appContext)
        val target = state.installedPackage
        if (target.isBlank()) {
            host.showError("当前没有已安装的卡片来源。")
            return
        }
        busy = true
        render()
        logAction("mediacard", "uninstall", "用户点击卸载卡片来源=$target", DiagnosticResult.START)
        actionJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                MediaCardInstaller.uninstall(appContext, target) { stage ->
                    logAction("mediacard", "uninstall", stage, DiagnosticResult.START)
                }
            }
            if (disposed) return@launch
            busy = false
            result.onSuccess { outcome ->
                slots = MediaCardSlots.load(appContext)
                state = MediaCardSettings.state(appContext)
                options = computeOptions()
                render()
                if (outcome.removed) {
                    logAction(
                        "mediacard",
                        "uninstall",
                        "卡片来源已卸载=$target 通道=${outcome.channel}",
                        DiagnosticResult.SUCCESS
                    )
                    host.showMessage("已卸载卡片来源：${MediaCardSlots.displayName(target)}。")
                } else {
                    logAction(
                        "mediacard",
                        "uninstall",
                        "本机 ADB 不可用，已打开应用详情页手动卸载=$target",
                        DiagnosticResult.START
                    )
                    openAppDetails(target)
                    host.showMessage(
                        "本机 ADB 不可用，请在系统应用详情页卸载 ${MediaCardSlots.displayName(target)}，返回后自动刷新。"
                    )
                }
            }.onFailure { error ->
                refresh()
                val message = error.message?.takeIf { it.isNotBlank() }
                    ?: "卸载没有完成，请到应用详情页手动卸载。"
                logAction("mediacard", "uninstall", message, DiagnosticResult.FAILURE)
                host.showError(message)
            }
        }
    }

    private fun openAppDetails(packageName: String) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { appContext.startActivity(intent) }.isSuccess
        if (!opened) {
            host.showError("没能打开系统应用详情页，请在系统设置里手动卸载 $packageName。")
        }
    }

    private fun chooseJumpTarget() {
        if (disposed || busy) return
        if (pickerJob?.isActive == true) return
        pickerJob = scope.launch {
            val apps = withContext(Dispatchers.IO) { LandscapeCompatController.launchableApps(appContext) }
            if (disposed) return@launch
            val entries = ArrayList<AppEntry>(apps.size + 1)
            entries.add(AppEntry("", JUMP_FOLLOW_PLAYING))
            apps.forEach { entries.add(AppEntry(it.first, it.second)) }
            val picker = AppPickerDialog.create(
                context = context,
                title = "点卡片跳转到",
                apps = entries
            ) { selected ->
                if (disposed) return@create
                if (!MediaCardSettings.writeJumpTarget(appContext, selected.packageName)) {
                    host.showError("跳转应用没能保存，请重试。")
                    return@create
                }
                if (selected.packageName.isBlank()) {
                    appLabels.clear()
                    state = MediaCardSettings.state(appContext)
                    render()
                    host.showMessage("点卡片会打开正在播放的那个应用。")
                    return@create
                }
                appLabels[selected.packageName] = selected.label
                state = MediaCardSettings.state(appContext)
                render()
                host.showMessage("点卡片将跳转到：${selected.label}。")
            }
            showDialog(picker)
        }
    }

    private fun showDialog(next: AlertDialog) {
        if (disposed) return
        dialog?.dismiss()
        dialog = next
        next.setOnDismissListener {
            if (dialog === next) dialog = null
            if (!disposed) refresh()
        }
        next.show()
        host.fitDialog(next)
    }

    private companion object {
        const val JUMP_FOLLOW_PLAYING = "自动：跟随正在播放"
    }
}
