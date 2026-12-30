package dev.deepal.toolbox.island

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.doOnPreDraw
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.ui.*

/**
 * 「媒体增强」页内的「桌面灵动岛」独立卡片面板。
 * 免 root、免安装桥，通过车机 SystemUI 标准场景窗在顶部灵动岛展示歌名或实时歌词。
 */
class SceneIslandPanel(
    private var context: Context,
    private val host: Host
) {
    interface Host {
        fun showMessage(message: String)
        fun showError(message: String)
        fun openNotificationAccessSettings()
        fun requestPostNotificationsPermission(onResult: (Boolean) -> Unit)
        fun openNotificationSettings()
        fun onOptionExpanded()
    }

    private val appContext = context.applicationContext
    private var disposed = false
    private var notifyDeniedOnce = false
    private var state = SceneIslandSettings.state(appContext)
    private var lastSnapshot: PageRefreshSnapshot? = null

    private lateinit var notice: MediaNotice
    private lateinit var toggle: ToolStateSwitch
    private var previewBadge: MaterialTextView? = null
    private var previewTitle: MaterialTextView? = null
    private var previewBody: MaterialTextView? = null
    private var modeOptionView: ExpandableOptionView? = null
    private lateinit var readPermission: MediaReadRow
    private lateinit var notifyValue: MaterialTextView
    private lateinit var notifyOptions: DisclosureDetails
    private lateinit var grantNotifyButton: View
    private lateinit var openNotifySettingsButton: View
    private var statusView: MaterialTextView? = null
    private var errorView: MaterialTextView? = null

    private var cardView: View? = null
    val view: View get() = cardView ?: rebind(context, context.resources.configuration.screenWidthDp.toFloat())

    internal fun rebind(next: Context, widthDp: Float): View {
        context = next
        lastSnapshot = null
        val root = context.twoPanePageRoot(widthDp, groupedActions = true,
            focusContent = ::buildStatus, supportingContent = ::buildOptions)
        cardView = root
        refresh()
        return root
    }

    fun refresh() {
        if (disposed) return
        state = SceneIslandSettings.state(appContext)
        render()
    }

    fun collapseOptions() {
        modeOptionView?.collapse()
    }

    fun dispose() {
        disposed = true
    }

    private fun buildStatus(pane: LinearLayout) {
        val column = context.cardColumn().also { pane.addView(it) }
        val group = context.toolGroup(column)
        toggle = ToolStateSwitch(group, "桌面灵动岛", null, glyph = Glyph.ISLAND) { onToggle(!state.enabled) }
        readPermission = MediaReadRow(group, host::openNotificationAccessSettings)
        column.addView(buildSummaryPreviewCard(), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = context.toolPx(12f)
        })
        notice = MediaNotice(column, "实时歌词换句触发系统动效。", "island")
        statusView = context.caption("", 14f, context.colorOf(R.color.tool_muted)).apply {
            setTextIsSelectable(true)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        notice.details.addView(statusView)
        notice.details.addView(context.toolNotice("点击灵动岛可打开播放器。通话、蓝牙音乐和原车 QQ 音乐优先，暂停时收起。"),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(8f) })
        errorView = errorBanner(context).apply { setTextIsSelectable(true) }
        pane.addView(errorView)
    }

    private fun buildOptions(pane: LinearLayout) {
        val group = context.toolGroup(pane)
        val modes = SceneIslandDisplayMode.entries
        modeOptionView = ExpandableOptionView(context).apply {
            attachTo(group, "显示内容", Glyph.TYPE, "island_display")
            setItems(modes.map { "${it.label} · ${it.description}" }, modes.indexOf(state.displayMode)) { which ->
                modes.getOrNull(which)?.let(::handleModeSelected)
            }
            onExpandListener = {
                hideNotifyOptions()
                host.onOptionExpanded()
            }
        }
        notifyValue = context.caption("", 14f, context.colorOf(R.color.tool_muted))
        val notifyRow = group.mediaRow("通知发送权限", Glyph.INFO, notifyValue, last = true) {
            if (!disposed) {
                val show = !notifyOptions.expanded
                if (show) showNotifyOptions() else hideNotifyOptions()
                logAction("island", "notify_details", "expanded=$show", DiagnosticResult.SUCCESS)
            }
        } as LinearLayout
        notifyOptions = DisclosureDetails(context, last = true)
        grantNotifyButton = context.toolButton("允许通知发送权限", Glyph.OK, ButtonStyle.FILLED) {
            requestPostNotificationsAndStartIfNeeded(autoEnableOnGrant = false)
        }
        openNotifySettingsButton = context.toolButton("前往系统通知设置", Glyph.TUNE, ButtonStyle.OUTLINED) {
            host.openNotificationSettings()
        }
        context.addCardInset(notifyOptions, grantNotifyButton)
        context.addCardInset(notifyOptions, openNotifySettingsButton)
        group.addView(notifyOptions, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = context.toolPx(4f)
        })
        notifyOptions.bind(notifyRow)
    }

    private fun buildSummaryPreviewCard(): View {
        val onTer = context.colorOf(R.color.home_m3e_on_tertiary_container)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            addView(android.widget.ImageView(context).apply {
                setImageDrawable(Glyph.ISLAND.drawable(context, onTer, 18))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(context.toolPx(18f), context.toolPx(18f)).apply {
                marginEnd = context.toolPx(6f)
            })
            addView(context.caption("灵动岛运行摘要", 13f, onTer, true),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            previewBadge = context.statusBadge("已关闭", BadgeTone.ACTIVE)
            addView(previewBadge)
        }
        previewTitle = context.caption(state.displayMode.label, 15.5f, onTer, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        previewBody = context.caption("", 13f, context.colorOf(R.color.tool_ink)).apply {
            background = context.face(context.colorOf(R.color.tool_panel), 16f)
            setPadding(context.toolPx(12f), context.toolPx(9f), context.toolPx(12f), context.toolPx(9f))
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        return context.cardColumn().apply {
            background = context.face(context.colorOf(R.color.home_m3e_tertiary_container), 32f)
            setPadding(context.toolPx(16f), context.toolPx(14f), context.toolPx(16f), context.toolPx(14f))
            addView(header, LinearLayout.LayoutParams(-1, -2))
            addView(previewTitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(8f) })
            addView(previewBody, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(10f) })
        }
    }

    private fun render() {
        if (disposed) return
        val hasAccess = SceneIslandSettings.hasNotificationAccess(appContext)
        val hasRuntimeNotify = SceneIslandSettings.hasRuntimeNotificationPermission(appContext)
        val systemNotifyEnabled = SceneIslandSettings.areSystemNotificationsEnabled(appContext)
        val hasNotify = hasRuntimeNotify && systemNotifyEnabled
        if (hasNotify) notifyDeniedOnce = false

        if (cardView == null) return
        val snapshot = PageRefreshSnapshot(
            trackKey = "${state.displayModeId}|${state.lastPackage}|${state.lastIconKey}",
            playState = listOf(
                state.enabled,
                hasAccess,
                hasRuntimeNotify, systemNotifyEnabled, notifyDeniedOnce,
                state.running,
                SceneIslandService.isRunning,
                state.lastOutcome
            ).joinToString("|"),
            matchState = listOf(state.lastYieldReason, state.lastError, state.lastTitle).joinToString("|"),
            textKey = state.lastDisplayText
        )
        val decision = PageRefreshPolicy.compare(lastSnapshot, snapshot)
        lastSnapshot = snapshot
        if (!decision.updateText) return
        toggle.render(state.enabled, !disposed)
        modeOptionView?.setHeaderText(state.displayMode.label)
        modeOptionView?.setSelectedIndex(SceneIslandDisplayMode.entries.indexOf(state.displayMode))
        readPermission.render(hasAccess)
        val label = islandNotificationLabel(hasRuntimeNotify, systemNotifyEnabled) +
            if (!hasAccess) " · 还需媒体读取权限" else ""
        if (notifyValue.text.toString() != label) notifyValue.text = label
        grantNotifyButton.visibility = if (hasRuntimeNotify) View.GONE else View.VISIBLE
        openNotifySettingsButton.visibility = if (hasRuntimeNotify || !systemNotifyEnabled || notifyDeniedOnce)
            View.VISIBLE else View.GONE
        val gap = if (hasRuntimeNotify) 0 else context.toolPx(12f)
        val params = openNotifySettingsButton.layoutParams as LinearLayout.LayoutParams
        if (params.topMargin != gap) {
            params.topMargin = gap
            openNotifySettingsButton.layoutParams = params
        }

        val badgeSpec = SceneIslandPolicy.badgeFor(
            state = state,
            hasNotificationAccess = hasAccess,
            hasPostNotifications = hasNotify,
            serviceRunning = SceneIslandService.isRunning
        )
        notice.render(badgeSpec.label)

        val nextText = SceneIslandPolicy.statusSummary(
            state = state,
            hasNotificationAccess = hasAccess,
            hasPostNotifications = hasNotify,
            serviceRunning = SceneIslandService.isRunning
        )
        val detail = when {
            !hasAccess && !hasNotify -> "需要分别允许媒体读取和通知发送。"
            !hasAccess -> "请在「媒体读取权限」中允许通知使用权。"
            !hasNotify -> "请在「通知发送权限」中检查系统通知开关和授权。"
            else -> nextText
        }
        val previewTone = when (badgeSpec.tone) {
            IslandBadgeTone.NEUTRAL -> BadgeTone.NEUTRAL
            IslandBadgeTone.ACTIVE -> BadgeTone.ACTIVE
            IslandBadgeTone.SUCCESS -> BadgeTone.SUCCESS
            IslandBadgeTone.WARNING -> BadgeTone.WARNING
            IslandBadgeTone.ERROR -> BadgeTone.ERROR
        }
        previewBadge?.updateBadge(badgeSpec.label, previewTone)
        previewTitle?.setTextImmediate("当前模式：${state.displayMode.label}")
        previewBody?.setTextImmediate(detail)
        statusView?.let {
            if (decision.animate) it.setTextAnimated(detail) else it.setTextImmediate(detail)
        }
        val showErr = state.lastError.isNotBlank() && state.lastOutcome == SceneIslandSettings.OUTCOME_ERROR
        errorView?.text = state.lastError
        errorView?.setVisibilityAnimated(showErr)
    }

    private fun onToggle(value: Boolean) {
        if (disposed) return
        if (!value) {
            SceneIslandSettings.writeEnabled(appContext, false)
            SceneIslandService.stop(appContext)
            logAction("island", "toggle", "用户关闭桌面灵动岛", DiagnosticResult.SUCCESS)
            host.showMessage("已关闭桌面灵动岛。")
            refresh()
            return
        }

        if (!SceneIslandSettings.hasNotificationAccess(appContext)) {
            revertToggle()
            host.showError("请先授予「媒体读取权限（通知使用权）」，再开启桌面灵动岛。")
            host.openNotificationAccessSettings()
            refresh()
            return
        }

        if (!SceneIslandSettings.hasRuntimeNotificationPermission(appContext)) {
            revertToggle()
            requestPostNotificationsAndStartIfNeeded(autoEnableOnGrant = true)
            return
        }

        if (!SceneIslandSettings.areSystemNotificationsEnabled(appContext)) {
            revertToggle()
            host.showError("应用通知总开关未开启，请在系统通知设置中打开后再试。")
            host.openNotificationSettings()
            refresh()
            return
        }

        enableAndStart()
    }

    private fun enableAndStart() {
        if (!SceneIslandSettings.writeEnabled(appContext, true)) {
            revertToggle()
            host.showError("桌面灵动岛设置未能保存，请重试。")
            return
        }
        if (!SceneIslandService.start(appContext)) {
            SceneIslandSettings.writeEnabled(appContext, false)
            revertToggle()
            host.showError("未能启动桌面灵动岛服务，请检查通知或后台限制。")
            return
        }
        logAction("island", "toggle", "用户开启桌面灵动岛", DiagnosticResult.SUCCESS)
        host.showMessage("已开启桌面灵动岛（${state.displayMode.label}）。")
        refresh()
    }

    private fun requestPostNotificationsAndStartIfNeeded(autoEnableOnGrant: Boolean) {
        logAction("island", "permission", "申请通知发送权限（POST_NOTIFICATIONS）", DiagnosticResult.START)
        host.requestPostNotificationsPermission { granted ->
            if (disposed) return@requestPostNotificationsPermission
            if (granted && SceneIslandSettings.areSystemNotificationsEnabled(appContext)) {
                notifyDeniedOnce = false
                logAction("island", "permission", "已允许通知发送权限", DiagnosticResult.SUCCESS)
                if (autoEnableOnGrant && SceneIslandSettings.hasNotificationAccess(appContext)) {
                    enableAndStart()
                } else {
                    host.showMessage("已允许通知发送权限，现在可开启桌面灵动岛。")
                    refresh()
                }
            } else if (granted) {
                logAction("island", "permission", "系统通知总开关仍关闭", DiagnosticResult.FAILURE)
                showNotifyOptions()
                host.showError("系统通知总开关仍处于关闭状态，请在「通知发送权限」中前往系统通知设置。")
                refresh()
            } else {
                notifyDeniedOnce = true
                logAction("island", "permission", "用户未允许通知发送权限", DiagnosticResult.FAILURE)
                showNotifyOptions()
                host.showError("需要通知权限才能显示车机灵动岛；若未弹窗，请前往系统通知设置开启。")
                refresh()
            }
        }
    }

    private fun hideNotifyOptions() {
        notifyOptions.setExpanded(false)
    }

    private fun showNotifyOptions() {
        if (!::notifyOptions.isInitialized) return
        modeOptionView?.collapse()
        if (!notifyOptions.expanded) {
            notifyOptions.setExpanded(true, scroll = true)
        } else if (notifyOptions.isShown) {
            // 在展开区申请权限后被拒绝，下一帧才有新显示的设置按钮的实际位置。
            openNotifySettingsButton.doOnPreDraw { button ->
                if (!disposed && notifyOptions.expanded && button.isShown) {
                    button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)
                }
            }
        }
    }

    private fun handleModeSelected(mode: SceneIslandDisplayMode) {
        if (disposed) return
        if (!SceneIslandSettings.writeDisplayMode(appContext, mode)) {
            host.showError("显示模式未能保存，请重试。")
            return
        }
        if (SceneIslandSettings.enabled(appContext) && SceneIslandService.isRunning) {
            SceneIslandService.refreshConfig(appContext)
        }
        host.showMessage(
            if (mode == SceneIslandDisplayMode.LYRICS) {
                "已切换为「实时歌词」（注意：每次换句系统都会弹跳刷新）"
            } else {
                "已切换为「显示歌名」（切歌时弹一次，最像原厂）"
            }
        )
        refresh()
    }

    private fun revertToggle() {
        toggle.render(state.enabled, !disposed)
    }

}

internal fun islandNotificationLabel(runtime: Boolean, system: Boolean): String = when {
    !runtime && !system -> "未授权 · 通知已关闭"
    !runtime -> "未授权"
    !system -> "系统通知已关闭"
    else -> "已允许"
}
