package dev.deepal.toolbox.mediacard

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.hud.HudLyricsBridge
import dev.deepal.toolbox.landscape.LandscapeCompatController
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.*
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
    private lateinit var toggle: ToolStateSwitch
    private lateinit var permission: MediaReadRow
    private var previewBadge: MaterialTextView? = null
    private var previewTitle: MaterialTextView? = null
    private var previewBody: MaterialTextView? = null
    private lateinit var operationProgress: LinearProgressIndicator
    private lateinit var notice: MediaNotice
    private var status: MaterialTextView? = null
    private lateinit var slotRow: View
    private lateinit var slotValue: MaterialTextView
    private lateinit var manageRow: View
    private lateinit var manageValue: MaterialTextView
    private lateinit var jumpRow: View
    private lateinit var jumpValue: MaterialTextView
    private var errorView: MaterialTextView? = null
    private var slots: List<MediaCardSlot> = emptyList()
    private var options: List<MediaCardSlot> = emptyList()
    private var lastSnapshot: PageRefreshSnapshot? = null
    private var state: MediaCardState = MediaCardSettings.state(appContext)
    private var busy = false
    private var actionJob: Job? = null
    private var dialog: AlertDialog? = null
    private val appLabels = HashMap<String, String>()

    internal val operationPending get() = busy || pickerJob?.isActive == true
    private var pickerJob: Job? = null
    private var cardView: View? = null
    val view: View get() = cardView ?: rebind(context, context.resources.configuration.screenWidthDp.toFloat()) {
        host.showMessage("请在 HUD 歌词页打开媒体读取权限。")
    }

    internal fun rebind(next: Context, widthDp: Float, openAccess: () -> Unit): View {
        context = next
        slots = MediaCardSlots.load(appContext)
        state = MediaCardSettings.state(appContext)
        options = computeOptions()
        lastSnapshot = null
        val root = context.twoPanePageRoot(widthDp, groupedActions = true,
            focusContent = { buildStatus(it, openAccess) }, supportingContent = ::buildActions)
        cardView = root
        render()
        return root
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

    private fun buildStatus(pane: LinearLayout, openAccess: () -> Unit) {
        val column = context.cardColumn().apply { markMotionRoot() }
        pane.addView(column)
        val group = context.toolGroup(column)
        toggle = ToolStateSwitch(group, "主页媒体卡片", null, glyph = Glyph.CARD) { onToggle(!state.enabled) }
        permission = MediaReadRow(group, openAccess)
        operationProgress = context.progress()
        context.addCardInset(column, operationProgress)
        column.addView(buildSummaryPreviewCard(), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = context.toolPx(8f)
        })
        notice = MediaNotice(column, "仅选择空闲的卡片来源。", "mediacard")
        status = context.caption("", 14f, context.colorOf(R.color.tool_muted)).apply {
            setTextIsSelectable(true)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        notice.details.addView(status)
        errorView = errorBanner(context).apply { setTextIsSelectable(true) }
        pane.addView(errorView)
    }

    private fun buildActions(pane: LinearLayout) {
        val group = context.toolGroup(pane)
        slotValue = context.caption("", 14f, context.colorOf(R.color.tool_muted))
        slotRow = group.mediaRow("卡片来源", Glyph.APP, slotValue, action = ::chooseSlot)
        manageValue = context.caption("", 14f, context.colorOf(R.color.tool_muted))
        manageRow = group.mediaRow("安装与卸载", Glyph.INSTALL, manageValue, action = ::confirmAction)
        jumpValue = context.caption("", 14f, context.colorOf(R.color.tool_muted))
        jumpRow = group.mediaRow("点卡片跳转到", Glyph.NEXT, jumpValue, last = true, action = ::chooseJumpTarget)
    }

    private fun confirmAction() {
        if (disposed || operationPending || dialog?.isShowing == true) return
        refresh()
        val installed = state.installedPackage.isNotBlank()
        val target = if (installed) state.installedPackage else state.slotPackage
        if (target.isBlank()) {
            host.showMessage(if (options.isEmpty()) "暂无空闲来源，请查看卡片来源列表。" else "请先选择卡片来源。")
            return
        }
        val action = if (installed) "卸载" else "安装"
        val label = MediaCardSlots.displayName(target)
        val note = if (installed) {
            if (state.enabled) {
                "当前已开启主页媒体卡片，卸载会先停止显示；重新安装来源后会按当前开关尝试恢复。"
            } else {
                "当前开关已关闭，卸载后可重新选择卡片来源。"
            }
        } else if (state.enabled) {
            "当前开关已开启，安装完成后会按当前偏好尝试恢复；若未就绪可在本页重试。"
        } else {
            "当前开关已关闭，安装后需手动开启主页媒体卡片。"
        }
        logAction("mediacard", "confirm", "uninstall=$installed", DiagnosticResult.START)
        showDialog(MaterialAlertDialogBuilder(context)
            .setTitle("${action}卡片来源？")
            .setMessage("$label\n$target\n\n$note")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认$action") { _, _ ->
                if (!disposed && !operationPending) {
                    if (installed) uninstall(target) else install(target)
                }
            }.create())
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
        if (cardView == null) return
        val installed = state.installedPackage.isNotBlank()
        val available = !operationPending
        val access = HudLyricsBridge.hasAccess(appContext)
        val targetMissing = jumpTargetUnavailable()
        val snapshot = panelSnapshot(access, targetMissing)
        val decision = PageRefreshPolicy.compare(lastSnapshot, snapshot)
        lastSnapshot = snapshot
        if (!decision.updateText) return
        toggle.render(state.enabled, available)
        permission.render(access, available)
        operationProgress.setVisibilityAnimated(busy)
        val slot = when {
            installed -> "${MediaCardSlots.label(state.installedPackage)} · 已安装，先卸载才能换"
            options.isEmpty() -> "暂无空闲来源"
            state.slotPackage.isBlank() -> "从可用来源中选择"
            else -> "${MediaCardSlots.label(state.slotPackage)} · 待安装"
        }
        if (slotValue.text.toString() != slot) slotValue.text = slot
        val action = cardActionSummary(state.installedPackage, state.slotPackage)
        if (manageValue.text.toString() != action) manageValue.text = action
        slotRow.setToolAvailable(available)
        manageRow.setToolAvailable(available)
        jumpRow.setToolAvailable(available)
        val jump = jumpLabel(state.jumpTargetPackage)
        if (jumpValue.text.toString() != jump) jumpValue.text = jump
        notice.render(when {
            busy -> if (installed) "卸载中" else "安装中"
            targetMissing -> "跳转目标不可用"
            else -> statusLabel()
        })
        val labelNow = when {
            busy -> if (installed) "卸载中" else "安装中"
            targetMissing -> "目标不可用"
            else -> statusLabel()
        }
        previewBadge?.updateBadge(labelNow, when {
            state.enabled && installed && state.lastError.isBlank() && !targetMissing -> BadgeTone.SUCCESS
            state.lastError.isNotBlank() || targetMissing -> BadgeTone.WARNING
            else -> BadgeTone.ACTIVE
        })
        previewTitle?.setTextImmediate(when {
            installed -> MediaCardSlots.label(state.installedPackage)
            state.slotPackage.isNotBlank() -> "${MediaCardSlots.label(state.slotPackage)}（待安装）"
            else -> "尚未选择卡片来源"
        })
        val nextStatus = statusText()
        previewBody?.setTextImmediate(nextStatus)
        status?.let { if (decision.animate) it.setTextAnimated(nextStatus) else it.setTextImmediate(nextStatus) }
        errorView?.text = state.lastError
        errorView?.setVisibilityAnimated(state.lastError.isNotBlank())
    }

    private fun buildSummaryPreviewCard(): View {
        val onTer = context.colorOf(R.color.home_m3e_on_tertiary_container)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            addView(android.widget.ImageView(context).apply {
                setImageDrawable(Glyph.CARD.drawable(context, onTer, 18))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(context.toolPx(18f), context.toolPx(18f)).apply {
                marginEnd = context.toolPx(6f)
            })
            addView(context.caption("卡片运行摘要", 13f, onTer, true),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            previewBadge = context.statusBadge("未安装", BadgeTone.ACTIVE)
            addView(previewBadge)
        }
        previewTitle = context.caption("尚未选择卡片来源", 15.5f, onTer, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        previewBody = context.caption("", 13f, context.colorOf(R.color.tool_ink)).apply {
            background = context.face(context.colorOf(R.color.tool_panel), 16f)
            setPadding(context.toolPx(12f), context.toolPx(7f), context.toolPx(12f), context.toolPx(7f))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        return context.cardColumn().apply {
            background = context.face(context.colorOf(R.color.home_m3e_tertiary_container), 32f)
            setPadding(context.toolPx(14f), context.toolPx(10f), context.toolPx(14f), context.toolPx(10f))
            addView(header, LinearLayout.LayoutParams(-1, -2))
            addView(previewTitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(5f) })
            addView(previewBody, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(6f) })
        }
    }

    /** 每秒刷新的状态快照：切歌、播放态、匹配/错误状态才允许动画。 */
    private fun panelSnapshot(access: Boolean, targetMissing: Boolean): PageRefreshSnapshot = PageRefreshSnapshot(
        trackKey = state.lastTitle,
        playState = listOf(state.enabled, state.running, state.lastOutcome).joinToString("|"),
        matchState = listOf(state.installedPackage, state.lastYieldReason, state.lastError).joinToString("|"),
        textKey = listOf(state.slotPackage, state.jumpTargetPackage, busy, options.size, access, targetMissing,
            operationPending, MediaCardService.isRunning).joinToString("|")
    )

    private fun statusLabel(): String = when {
        state.installedPackage.isBlank() -> "未安装"
        !state.enabled -> "已关闭"
        state.lastError.isNotBlank() -> "异常"
        !state.running && !MediaCardService.isRunning -> "待启动"
        state.lastOutcome == MediaCardSettings.OUTCOME_YIELDED -> "已让位"
        state.lastOutcome == MediaCardSettings.OUTCOME_PLAYING -> "运行中"
        state.lastOutcome == MediaCardSettings.OUTCOME_PAUSED -> "已暂停"
        else -> "运行中"
    }

    private fun statusText(): String {
        val base = when {
            state.installedPackage.isBlank() && options.isEmpty() ->
                "26 个卡片来源都已被真实应用占用，暂时没有可装的槽位。"
            state.installedPackage.isBlank() -> "未安装。先选择空闲的卡片来源，再点「安装与卸载」确认安装。"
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
        if (disposed) return
        if (operationPending) {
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
        toggle.render(state.enabled, !operationPending)
    }

    /** 打开卡片来源弹窗：26 个槽位放进可滚动列表，已占用置灰不可点。 */
    private fun chooseSlot() {
        if (disposed || operationPending) return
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
        if (disposed || operationPending) return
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

    private fun install(confirmed: String) {
        if (disposed || busy) return
        state = MediaCardSettings.state(appContext)
        val target = state.slotPackage
        if (!matchesCardConfirmation(confirmed, false, state.slotPackage, state.installedPackage)) {
            logAction("mediacard", "confirm", "reason=target_changed", DiagnosticResult.FAILURE)
            host.showError("卡片来源已变化，请重新确认。")
            render()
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

    private fun uninstall(confirmed: String) {
        if (disposed || busy) return
        state = MediaCardSettings.state(appContext)
        val target = state.installedPackage
        if (!matchesCardConfirmation(confirmed, true, state.slotPackage, state.installedPackage)) {
            logAction("mediacard", "confirm", "reason=target_changed", DiagnosticResult.FAILURE)
            host.showError("卡片来源已变化，请重新确认。")
            render()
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
        logAction("mediacard", "jump_picker", "open=true", DiagnosticResult.START)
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

internal fun cardActionSummary(installed: String, slot: String): String = when {
    installed.isNotBlank() -> "卸载已安装的 ${MediaCardSlots.label(installed)}"
    slot.isNotBlank() -> "安装已选来源"
    else -> "请先选择卡片来源"
}

/** 只执行用户刚确认过的操作。轮询、外部卸载或换来源后旧确认失效。 */
internal fun matchesCardConfirmation(confirmed: String, uninstall: Boolean, slot: String, installed: String): Boolean =
    confirmed.isNotBlank() && if (uninstall) installed == confirmed else installed.isBlank() && slot == confirmed
