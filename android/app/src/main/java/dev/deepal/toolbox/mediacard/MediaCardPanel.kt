package dev.deepal.toolbox.mediacard

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.hud.HudLyricsBridge
import dev.deepal.toolbox.landscape.ForceLandscapeService
import dev.deepal.toolbox.ui.AppEntry
import dev.deepal.toolbox.ui.AppPickerDialog
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.ExpandableOptionView
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.setTextAnimated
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
 * 「主页媒体卡片」区块：总开关、卡片来源下拉、安装/更换、点卡片跳转和一行状态。
 * 页面只负责挂载和每秒刷新，安装、媒体会话与诊断都在 mediacard 模块内。
 */
class MediaCardPanel(
    private val context: Context,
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
    private var optionView: ExpandableOptionView? = null
    private var installButton: MaterialButton? = null
    private var jumpButton: MaterialButton? = null
    private var errorView: MaterialTextView? = null
    private var slots: List<MediaCardSlot> = emptyList()
    private var options: List<MediaCardSlot> = emptyList()
    private var renderedItems: List<String> = emptyList()
    private var state: MediaCardState = MediaCardSettings.state(appContext)
    private var busy = false
    private var updating = false
    private var installJob: Job? = null
    private var dialog: AlertDialog? = null
    private val appLabels = HashMap<String, String>()

    val view: View = buildCard()

    fun refresh() {
        if (disposed) return
        state = MediaCardSettings.state(appContext)
        if (state.installedPackage.isNotBlank() &&
            !MediaCardSlots.isInstalled(appContext, state.installedPackage)
        ) {
            MediaCardSettings.clearInstalled(appContext)
            MediaCardSettings.writeError(appContext, "卡片来源已不在本机，请重新安装。")
            logAction(
                "mediacard",
                "installed_missing",
                "已安装的卡片来源不在本机，清理状态",
                DiagnosticResult.FAILURE
            )
            state = MediaCardSettings.state(appContext)
        }
        render()
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        installJob?.cancel()
        dialog?.dismiss()
        dialog = null
        scope.cancel(java.util.concurrent.CancellationException("页面已关闭"))
    }

    private fun buildCard(): View {
        slots = MediaCardSlots.load(appContext)
        state = MediaCardSettings.state(appContext)
        options = computeOptions()
        renderedItems = emptyList()

        val content = context.column(20)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(context.text("主页媒体卡片", TextStyles.TitleLarge))
        chip = context.statusBadge("未安装", BadgeTone.NEUTRAL)
        header.addView(
            chip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(10f) }
        )
        content.addView(
            header,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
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
        content.addView(context.text("卡片来源", TextStyles.TitleMedium))
        context.addSpace(content, 6)
        optionView = ExpandableOptionView(context).apply {
            contentDescription = "选择主页卡片来源"
        }
        content.addView(
            optionView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(content, 10)
        installButton = context.button("安装", style = ButtonStyle.TONAL) { install() }
        content.addView(
            installButton,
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
            slot.packageName == installed || !MediaCardSlots.isInstalled(appContext, slot.packageName)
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
        val items = options.map { slot ->
            val suffix = if (slot.packageName == state.installedPackage) " · 已安装" else ""
            slot.displayName + suffix
        }
        val selected = options.indexOfFirst { it.packageName == state.slotPackage }
        optionView?.setHeaderText(
            when {
                state.slotPackage.isBlank() -> "卡片来源：未选择"
                state.slotPackage == state.installedPackage ->
                    "卡片来源：${MediaCardSlots.displayName(state.slotPackage)} · 已安装"
                else -> "卡片来源：${MediaCardSlots.displayName(state.slotPackage)} · 待安装"
            }
        )
        if (items != renderedItems) {
            renderedItems = items
            optionView?.setItems(items, selected) { which -> onSlotSelected(which) }
        } else {
            optionView?.setSelectedIndex(selected)
        }
        installButton?.let { button ->
            button.isEnabled = !busy && state.slotPackage.isNotBlank()
            button.text = when {
                busy -> "正在安装…"
                state.installedPackage.isBlank() -> "安装"
                state.slotPackage != state.installedPackage -> "更换"
                else -> "重新安装"
            }
        }
        val jumpText = "点卡片跳转到：${jumpLabel(state.jumpTargetPackage)}"
        if (jumpButton?.text?.toString() != jumpText) jumpButton?.text = jumpText
        jumpButton?.isEnabled = !busy
        val (label, tone) = badge()
        chip?.updateBadge(label, tone)
        status?.setTextAnimated(statusText())
        errorView?.text = state.lastError
        errorView?.setVisibilityAnimated(state.lastError.isNotBlank())
    }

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

    private fun statusText(): String = when {
        state.installedPackage.isBlank() -> "未安装：先选择卡片来源并点击安装。"
        !state.enabled -> "已安装：${MediaCardSlots.displayName(state.installedPackage)}。打开开关后生效。"
        state.slotPackage.isNotBlank() && state.slotPackage != state.installedPackage ->
            "来源已更改，点击「更换」后生效。"
        state.lastOutcome == MediaCardSettings.OUTCOME_YIELDED ->
            "已让位（${state.lastYieldReason.ifBlank { "车机原生来源" }}）"
        state.lastOutcome == MediaCardSettings.OUTCOME_PLAYING ->
            "运行中 · 最近：${state.lastTitle.ifBlank { "读取中" }}"
        state.lastOutcome == MediaCardSettings.OUTCOME_PAUSED ->
            "已暂停 · 最近：${state.lastTitle.ifBlank { "未读取到曲目" }}"
        state.running -> "运行中（等待播放）"
        else -> "已安装，等待服务启动。"
    }

    private fun jumpLabel(packageName: String): String {
        val target = packageName.trim()
        if (target.isEmpty()) return "未选择"
        appLabels[target]?.let { return it }
        val label = runCatching {
            val manager = appContext.packageManager
            manager.getApplicationInfo(target, 0).loadLabel(manager).toString()
        }.getOrDefault(target)
        appLabels[target] = label
        return label
    }

    private fun onToggle(value: Boolean) {
        if (updating || disposed) return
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
                host.showError("主页媒体卡片设置未能保存，请重试。")
                return
            }
            if (!MediaCardService.start(appContext)) {
                MediaCardSettings.writeEnabled(appContext, false)
                revertToggle()
                host.showError("主页媒体卡片未能启动，请重试。")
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

    private fun onSlotSelected(which: Int) {
        if (disposed) return
        val slot = options.getOrNull(which) ?: return
        if (slot.packageName == state.slotPackage) return
        if (!MediaCardSettings.writeSlot(appContext, slot.packageName)) {
            host.showError("卡片来源未能保存，请重试。")
            return
        }
        logAction(
            "mediacard",
            "slot",
            "选择卡片来源=${slot.packageName}",
            DiagnosticResult.SUCCESS
        )
        state = MediaCardSettings.state(appContext)
        if (state.installedPackage.isNotBlank() && state.installedPackage != slot.packageName) {
            host.showMessage("已选择 ${slot.label}，点击「更换」后生效。")
        } else {
            host.showMessage("已选择卡片来源：${slot.label}。")
        }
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
        installJob = scope.launch {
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
                    ?: "安装卡片来源失败，请重试。"
                refresh()
                logAction("mediacard", "install", message, DiagnosticResult.FAILURE)
                host.showError(message)
            }
        }
    }

    private fun chooseJumpTarget() {
        if (disposed || busy) return
        scope.launch {
            val apps = withContext(Dispatchers.IO) { ForceLandscapeService.launchableApps(appContext) }
            if (disposed) return@launch
            if (apps.isEmpty()) {
                host.showError("没有找到可跳转的应用。")
                return@launch
            }
            val entries = apps.map { AppEntry(it.first, it.second) }
            val picker = AppPickerDialog.create(
                context = context,
                title = "点卡片跳转到",
                apps = entries
            ) { selected ->
                if (disposed) return@create
                if (!MediaCardSettings.writeJumpTarget(appContext, selected.packageName)) {
                    host.showError("跳转应用未能保存，请重试。")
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
}
