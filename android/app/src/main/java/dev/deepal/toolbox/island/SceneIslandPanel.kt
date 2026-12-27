package dev.deepal.toolbox.island

import android.content.Context
import android.view.View
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.ExpandableOptionView
import dev.deepal.toolbox.ui.PageRefreshPolicy
import dev.deepal.toolbox.ui.PageRefreshSnapshot
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.addCardHeader
import dev.deepal.toolbox.ui.addCardInset
import dev.deepal.toolbox.ui.addDivider
import dev.deepal.toolbox.ui.addListRow
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setTextImmediate
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.updateBadge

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
    private var updating = false
    private var notifyDeniedOnce = false
    private var state = SceneIslandSettings.state(appContext)
    private var lastSnapshot: PageRefreshSnapshot? = null

    private var chip: MaterialTextView? = null
    private var toggle: MaterialSwitch? = null
    private var modeOptionView: ExpandableOptionView? = null
    private var grantAccessButton: MaterialButton? = null
    private var grantNotifyButton: MaterialButton? = null
    private var openNotifySettingsButton: MaterialButton? = null
    private var statusView: MaterialTextView? = null
    private var errorView: MaterialTextView? = null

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

    private fun buildCard(): View {
        val content = context.column(16)
        chip = context.statusBadge("已关闭", BadgeTone.NEUTRAL)
        context.addCardHeader(content, "桌面灵动岛", chip, titleAppearance = TextStyles.TitleMedium)
        context.addSpace(content, 6)
        content.addView(
            context.text(
                "直接通过车机顶部灵动岛展示正在播放的音乐歌名或实时歌词，点开可直接拉起对应音乐应用。自动避让通话、蓝牙音乐及原车 QQ 音乐，暂停立即收起。",
                TextStyles.BodyMedium,
                TextTone.SECONDARY
            )
        )
        context.addSpace(content, 8)

        toggle = context.materialSwitch("", state.enabled) { value ->
            onToggle(value)
        }.apply { contentDescription = "开启或关闭桌面灵动岛" }
        context.addListRow(content, "开启桌面灵动岛", trailing = toggle)
        context.addDivider(content, verticalMarginDp = 8)

        val modes = SceneIslandDisplayMode.entries
        modeOptionView = ExpandableOptionView(context).apply {
            contentDescription = "选择桌面灵动岛显示内容"
            setHeaderText(state.displayMode.label)
            setItems(
                modes.map { "${it.label} · ${it.description}" },
                modes.indexOf(state.displayMode)
            ) { which ->
                val selected = modes.getOrNull(which) ?: return@setItems
                handleModeSelected(selected)
            }
            onExpandListener = {
                host.onOptionExpanded()
            }
        }
        context.addCardInset(content, context.text("显示内容", TextStyles.TitleSmall, TextTone.ACCENT))
        context.addCardInset(content, modeOptionView!!)

        grantAccessButton = context.button("前往允许媒体读取权限", style = ButtonStyle.FILLED) {
            host.openNotificationAccessSettings()
        }.apply { visibility = View.GONE }
        context.addCardInset(content, grantAccessButton!!)

        grantNotifyButton = context.button("允许通知发送权限", style = ButtonStyle.FILLED) {
            requestPostNotificationsAndStartIfNeeded(autoEnableOnGrant = false)
        }.apply { visibility = View.GONE }
        context.addCardInset(content, grantNotifyButton!!)

        openNotifySettingsButton = context.button("前往系统通知设置开启开关", style = ButtonStyle.OUTLINED) {
            host.openNotificationSettings()
        }.apply { visibility = View.GONE }
        context.addCardInset(content, openNotifySettingsButton!!)

        statusView = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            setTextIsSelectable(true)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        context.addCardInset(content, statusView!!)

        errorView = context.text("", TextStyles.BodyMedium, TextTone.ERROR).apply {
            setTextIsSelectable(true)
            visibility = View.GONE
        }
        context.addCardInset(content, errorView!!)

        render()
        return context.card(content, CardStyle.FILLED)
    }

    private fun render() {
        if (disposed) return
        val hasAccess = SceneIslandSettings.hasNotificationAccess(appContext)
        val hasRuntimeNotify = SceneIslandSettings.hasRuntimeNotificationPermission(appContext)
        val systemNotifyEnabled = SceneIslandSettings.areSystemNotificationsEnabled(appContext)
        val hasNotify = hasRuntimeNotify && systemNotifyEnabled
        if (hasNotify) notifyDeniedOnce = false

        updating = true
        try {
            toggle?.isChecked = state.enabled
        } finally {
            updating = false
        }

        modeOptionView?.setHeaderText(state.displayMode.label)
        modeOptionView?.setSelectedIndex(SceneIslandDisplayMode.entries.indexOf(state.displayMode))

        grantAccessButton?.setVisibilityAnimated(!hasAccess)
        grantNotifyButton?.setVisibilityAnimated(!hasRuntimeNotify)
        val needNotifySettings = !systemNotifyEnabled || (!hasRuntimeNotify && notifyDeniedOnce)
        openNotifySettingsButton?.setVisibilityAnimated(needNotifySettings)

        val badgeSpec = SceneIslandPolicy.badgeFor(
            state = state,
            hasNotificationAccess = hasAccess,
            hasPostNotifications = hasNotify,
            serviceRunning = SceneIslandService.isRunning
        )
        chip?.updateBadge(badgeSpec.label, mapTone(badgeSpec.tone))

        val snapshot = PageRefreshSnapshot(
            trackKey = "${state.displayModeId}|${state.lastPackage}|${state.lastIconKey}",
            playState = listOf(
                state.enabled,
                hasAccess,
                hasNotify,
                state.running,
                SceneIslandService.isRunning,
                state.lastOutcome
            ).joinToString("|"),
            matchState = listOf(state.lastYieldReason, state.lastError, state.lastTitle).joinToString("|"),
            textKey = state.lastDisplayText
        )
        val decision = PageRefreshPolicy.compare(lastSnapshot, snapshot)
        lastSnapshot = snapshot
        if (decision.updateText) {
            val nextText = SceneIslandPolicy.statusSummary(
                state = state,
                hasNotificationAccess = hasAccess,
                hasPostNotifications = hasNotify,
                serviceRunning = SceneIslandService.isRunning
            )
            statusView?.let {
                if (decision.animate) it.setTextAnimated(nextText) else it.setTextImmediate(nextText)
            }
        }
        val showErr = state.lastError.isNotBlank() && state.lastOutcome == SceneIslandSettings.OUTCOME_ERROR
        errorView?.text = state.lastError
        errorView?.setVisibilityAnimated(showErr)
    }

    private fun onToggle(value: Boolean) {
        if (updating || disposed) return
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
            host.showError("请先在下方授予「媒体读取权限（通知使用权）」，再开启桌面灵动岛。")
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
                host.showError("系统通知总开关仍处于关闭状态，请点「前往系统通知设置开启开关」。")
                refresh()
            } else {
                notifyDeniedOnce = true
                logAction("island", "permission", "用户未允许通知发送权限", DiagnosticResult.FAILURE)
                host.showError("需要通知权限才能显示车机灵动岛；若未弹窗，请前往系统通知设置开启。")
                refresh()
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
        updating = true
        try {
            toggle?.isChecked = false
        } finally {
            updating = false
        }
    }

    private fun mapTone(tone: IslandBadgeTone): BadgeTone = when (tone) {
        IslandBadgeTone.NEUTRAL -> BadgeTone.NEUTRAL
        IslandBadgeTone.ACTIVE -> BadgeTone.ACTIVE
        IslandBadgeTone.SUCCESS -> BadgeTone.SUCCESS
        IslandBadgeTone.WARNING -> BadgeTone.WARNING
        IslandBadgeTone.ERROR -> BadgeTone.ERROR
    }
}
