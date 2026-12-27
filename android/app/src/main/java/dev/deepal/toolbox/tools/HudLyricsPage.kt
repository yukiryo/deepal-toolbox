package dev.deepal.toolbox.tools

import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.ambient.AmbientRhythmPanel
import dev.deepal.toolbox.hud.HudDisplayOptions
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.hud.HudLyricSources
import dev.deepal.toolbox.hud.HudState
import dev.deepal.toolbox.hud.HudStatusPolicy
import dev.deepal.toolbox.island.SceneIslandPanel
import dev.deepal.toolbox.mediacard.MediaCardPanel
import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HudLyricsPage internal constructor(
    private val activity: MainActivity, private var selected: MediaTab
) : ToolPage {
    constructor(activity: MainActivity) : this(activity, MediaTab.HUD)
    override val isBusy: Boolean get() = mediaCardPanel?.operationPending == true
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var disposed = false
    private var updating = false
    private var lastEnsureAt = 0L
    private lateinit var state: HudState
    private var toggle: MaterialSwitch? = null
    private var status: MaterialTextView? = null
    private var statusChip: MaterialTextView? = null
    private var songTitleView: MaterialTextView? = null
    private var nowPlaying: MaterialTextView? = null
    private var currentLyricView: MaterialTextView? = null
    private var nextLyricsView: MaterialTextView? = null
    private var lyricSourceChip: MaterialTextView? = null
    private var refreshButton: MaterialButton? = null
    private var connection: MaterialTextView? = null
    private var permissionChip: MaterialTextView? = null
    private var permission: MaterialTextView? = null
    private var errorCard: MaterialCardView? = null
    private var error: MaterialTextView? = null
    private var openAccess: MaterialButton? = null
    private var sourceSummaryText: MaterialTextView? = null
    private var speedTestButton: MaterialButton? = null
    private var sourceOptionView: ExpandableOptionView? = null
    private var renderedSourceItems: List<String> = emptyList()
    private var initialSpeedTested = false
    private var isTestingSpeed = false
    private var isRefreshing = false
    private var speedTestJob: Job? = null
    private var refreshJob: Job? = null
    private var pureDisplayOptionView: ExpandableOptionView? = null
    private var pureCustomInput: InlineInputField? = null
    private var pureSaveJob: Job? = null
    private var showIconToggle: MaterialSwitch? = null
    private var unmatchedDisplayOptionView: ExpandableOptionView? = null
    private var unmatchedCustomInput: InlineInputField? = null
    private var unmatchedSaveJob: Job? = null
    private var mediaCardPanel: MediaCardPanel? = null
    private var sceneIslandPanel: SceneIslandPanel? = null
    private var ambientRhythmPanel: AmbientRhythmPanel? = null
    private var lastSnapshot: PageRefreshSnapshot? = null

    private val bodies = mutableMapOf<MediaTab, View>()
    private val positions = MediaTab.entries.associateWith { PagePosition() }
    private var pureDraft: String? = null
    private var unmatchedDraft: String? = null

    init {
        refreshLayout()
        startPolling()
    }

    // 切换窗口后直接进入目标视图，避免先加载旧标签触发无关操作。
    internal fun openTab(tab: MediaTab, reflow: Boolean, source: String) {
        if (reflow) {
            rebuild(tab, source)
        } else if (selected != tab) {
            mount(body(tab), false, tab, source)
        }
    }

    internal fun select(tab: MediaTab) {
        if (disposed || selected == tab) return
        val detail = "page=media tab=$tab source=tab"
        if (mediaCardPanel?.operationPending == true && selected == MediaTab.CARD) {
            ToolboxDiagnostics.event("media_ui", "select", DiagnosticResult.FAILURE, "$detail reason=busy")
            activity.showMessage("请等待主页卡片操作完成")
            return
        }
        ToolboxDiagnostics.event("media_ui", "select", DiagnosticResult.START, detail)
        val next = runCatching { body(tab) }.getOrElse {
            ToolboxDiagnostics.event("media_ui", "select", DiagnosticResult.FAILURE, "$detail type=${it.javaClass.simpleName}")
            activity.showError("媒体视图暂时无法打开，请重试。")
            return
        }
        rememberTab()
        mount(next, true, tab, "tab")
    }

    internal fun rememberTab() {
        bodies[selected]?.let { positions.getValue(selected).remember(it) }
    }

    override fun refreshLayout() {
        if (disposed) return
        rememberTab()
        rebuild(selected, "layout")
    }

    private fun rebuild(tab: MediaTab, source: String) {
        bodies.clear()
        val next = body(tab)
        view = activity.uiContext.column(0)
        mount(next, false, tab, source)
    }

    private fun mount(next: View, animate: Boolean, tab: MediaTab, source: String) {
        selected = tab
        val host = view as LinearLayout
        host.removeAllViews()
        val tabs = activity.uiContext.sectionTabs(MediaTab.entries.map { it.label }, selected.ordinal,
            activity.pageWidthDp) { select(MediaTab.entries[it]) }
        host.addView(activity.uiContext.withTabs(tabs, next))
        positions.getValue(selected).restore(next)
        if (animate) next.crossfadeIn()
        ToolboxDiagnostics.event("media_ui", "mount", DiagnosticResult.SUCCESS,
            "page=media tab=$selected source=$source")
    }

    private fun body(tab: MediaTab) = bodies.getOrPut(tab) {
        val context = activity.uiContext
        when (tab) {
            MediaTab.HUD -> {
                state = HudGateway.state(activity)
                lastSnapshot = null
                val root = context.twoPanePageRoot(widthDp = activity.pageWidthDp,
                    focusContent = ::buildSettingsPane, supportingContent = ::buildStatusPane)
                applyState(state)
                triggerInitialSpeedTest()
                root
            }
            MediaTab.AMBIENT -> (ambientRhythmPanel ?: createAmbientRhythmPanel().also { ambientRhythmPanel = it })
                .rebind(context, activity.pageWidthDp)
            else -> {
                val panel = when (tab) {
                    MediaTab.CARD -> (mediaCardPanel ?: createMediaCardPanel().also { mediaCardPanel = it }).rebind(context)
                    MediaTab.ISLAND -> (sceneIslandPanel ?: createSceneIslandPanel().also { sceneIslandPanel = it }).rebind(context)
                    else -> error("该标签使用独立布局")
                }
                (panel.parent as? android.view.ViewGroup)?.removeView(panel)
                context.scroll(context.column(16).apply { addView(panel) })
            }
        }
    }

    private fun createMediaCardPanel() = MediaCardPanel(activity.uiContext, object : MediaCardPanel.Host {
            override fun showMessage(message: String) = activity.showMessage(message)
            override fun showError(message: String) = activity.showError(message)
            override fun fitDialog(dialog: AlertDialog) = activity.fitDialogWindow(dialog)
        })

    private fun createSceneIslandPanel() = SceneIslandPanel(activity.uiContext, object : SceneIslandPanel.Host {
            override fun showMessage(message: String) = activity.showMessage(message)
            override fun showError(message: String) = activity.showError(message)
            override fun openNotificationAccessSettings() {
                val result = HudGateway.openAccessSettings(activity)
                if (result.isFailure) activity.showError("未能打开媒体读取权限页面，请在系统设置中进入通知使用权。")
            }

            override fun requestPostNotificationsPermission(onResult: (Boolean) -> Unit) =
                activity.requestPostNotificationsPermission(onResult)

            override fun openNotificationSettings() = activity.openBackgroundNotificationSettings()
            override fun onOptionExpanded() = Unit
        })

    private fun createAmbientRhythmPanel() = AmbientRhythmPanel(activity.uiContext, object : AmbientRhythmPanel.Host {
            override fun showMessage(message: String) = activity.showMessage(message)
            override fun showError(message: String) = activity.showError(message)
            override fun requestAudioPermission(onResult: (Boolean) -> Unit) =
                activity.requestRecordAudioPermission(onResult)

            override fun openAppSettings() = activity.openAppSettings()
            override fun onOptionExpanded() = Unit
        })

    /** HUD 的同步、歌词来源、自定义显示与读取权限。 */
    private fun buildSettingsPane(focus: LinearLayout) {
        val context = activity.uiContext
        val syncCard = context.addPaneCard(focus, "同步到 HUD")
        toggle = context.materialSwitch("", state.enabled) { value ->
            if (updating || disposed) return@materialSwitch
            if (!value) logAction("hud", "toggle", "用户关闭 HUD 歌词桥")
            else logAction("hud", "toggle", "用户开启 HUD 歌词桥")
            applyState(HudGateway.setEnabled(activity, value))
        }.apply { contentDescription = "开启或关闭 HUD 歌词桥" }
        context.addListRow(syncCard, "同步歌词到 HUD", "把逐句歌词推送到车机 HUD。", trailing = toggle)

        val sourceCard = context.addPaneCard(focus, "歌词来源")
        speedTestButton = context.button(
            HudLyricsPagePolicy.speedTestButtonLabel(isTestingSpeed),
            style = ButtonStyle.TONAL
        ) {
            runSourceSpeedTest(manual = true)
        }.apply {
            minimumHeight = context.dp(48f)
            isEnabled = !isTestingSpeed
            contentDescription = "测试各歌词源延迟"
        }
        context.addListRow(column = sourceCard, title = "歌词来源", trailing = speedTestButton)
        sourceSummaryText = context.text(
            HudLyricSources.formatSpeedStatus(state.sourceLatencies, isTestingSpeed),
            TextStyles.BodyMedium,
            TextTone.SECONDARY
        )
        context.addCardInset(sourceCard, sourceSummaryText!!)
        renderedSourceItems = emptyList()
        val initialSourceItems = HudLyricSources.formatOptionItems(state.sourceLatencies)
        sourceOptionView = ExpandableOptionView(context).apply {
            contentDescription = "选择歌词来源"
            setHeaderText(HudLyricSources.formatHeaderSummary(state.preferredSource, state.sourceLatencies))
            setItems(initialSourceItems, HudLyricSources.optionIndex(state.preferredSource)) { which ->
                handlePreferredSourceSelection(which)
            }
            onExpandListener = {
                pureDisplayOptionView?.collapse()
                unmatchedDisplayOptionView?.collapse()
            }
        }
        renderedSourceItems = initialSourceItems
        context.addCardInset(sourceCard, sourceOptionView!!)

        val displayCard = context.addPaneCard(focus, "歌词显示")
        showIconToggle = context.materialSwitch("", state.showIcon) { value ->
            if (updating || disposed) return@materialSwitch
            logAction("hud", "hud_icon", if (value) "用户开启 HUD 歌词前图标" else "用户关闭 HUD 歌词前图标")
            val next = HudGateway.setShowIcon(activity, value)
            applyState(next)
            if (!disposed) {
                if (next.showIcon == value) {
                    activity.showMessage(if (value) "已开启 HUD 歌词前图标" else "已关闭 HUD 歌词前图标")
                } else {
                    activity.showError("图标显示设置未能保存，请重试。")
                }
            }
        }.apply { contentDescription = "开启或关闭 HUD 歌词前图标" }
        context.addListRow(
            displayCard,
            "显示歌词前图标",
            "开启时在 HUD 歌词前显示音乐图标；关闭时仅显示纯文字歌词。",
            trailing = showIconToggle
        )
        context.addDivider(displayCard, verticalMarginDp = 8)
        context.addCardInset(
            displayCard,
            context.text("设置纯音乐或未匹配歌词时 HUD 的显示内容。", TextStyles.BodyMedium)
        )
        val pureLabels = listOf(HudDisplayOptions.PURE_MUSIC_DEFAULT, "歌名", "自定义", "不显示")
        pureDisplayOptionView = ExpandableOptionView(context).apply {
            contentDescription = "设置纯音乐时显示内容"
            setHeaderText("纯音乐时显示：" + HudDisplayOptions.summary(
                state.pureMusicDisplay,
                state.pureMusicCustom,
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            ).compact())
            setItems(pureLabels, pureModes.indexOf(HudDisplayOptions.mode(state.pureMusicDisplay))) { which ->
                if (disposed || which !in pureModes.indices) return@setItems
                val mode = pureModes[which]
                pureSaveJob?.cancel()
                pureDraft = null
                if (mode == HudDisplayOptions.MODE_CUSTOM) {
                    pureCustomInput?.requestFocusAndKeyboard()
                    val currentText = pureCustomInput?.text.orEmpty()
                    saveDisplay(true, HudDisplayOptions.MODE_CUSTOM, currentText)
                } else {
                    pureCustomInput?.setVisibleAnimated(false)
                    saveDisplay(true, mode, "")
                }
            }
            onExpandListener = {
                sourceOptionView?.collapse()
                unmatchedDisplayOptionView?.collapse()
            }
        }
        context.addCardInset(displayCard, pureDisplayOptionView!!)
        pureCustomInput = context.inlineInput(
            displayCard,
            hint = "自定义纯音乐显示内容",
            value = pureDraft ?: state.pureMusicCustom,
            maxLength = HudDisplayOptions.MAX_CUSTOM_LENGTH,
            helperText = "最多 ${HudDisplayOptions.MAX_CUSTOM_LENGTH} 个字符，实时保存",
            horizontalInsetDp = 0
        ) { text ->
            if (!updating && state.pureMusicDisplay == HudDisplayOptions.MODE_CUSTOM) {
                scheduleSaveCustom(true, text)
            }
        }.apply {
            visibility = if (state.pureMusicDisplay == HudDisplayOptions.MODE_CUSTOM) View.VISIBLE else View.GONE
        }

        val unmatchedLabels = listOf(HudDisplayOptions.UNMATCHED_DEFAULT, "歌名", "自定义", "不显示")
        unmatchedDisplayOptionView = ExpandableOptionView(context).apply {
            contentDescription = "设置未匹配到歌词时显示内容"
            setHeaderText("未匹配到歌词时显示：" + HudDisplayOptions.summary(
                state.unmatchedDisplay,
                state.unmatchedCustom,
                HudDisplayOptions.UNMATCHED_DEFAULT
            ).compact())
            setItems(unmatchedLabels, unmatchedModes.indexOf(HudDisplayOptions.mode(state.unmatchedDisplay))) { which ->
                if (disposed || which !in unmatchedModes.indices) return@setItems
                val mode = unmatchedModes[which]
                unmatchedSaveJob?.cancel()
                unmatchedDraft = null
                if (mode == HudDisplayOptions.MODE_CUSTOM) {
                    unmatchedCustomInput?.requestFocusAndKeyboard()
                    val currentText = unmatchedCustomInput?.text.orEmpty()
                    saveDisplay(false, HudDisplayOptions.MODE_CUSTOM, currentText)
                } else {
                    unmatchedCustomInput?.setVisibleAnimated(false)
                    saveDisplay(false, mode, "")
                }
            }
            onExpandListener = {
                sourceOptionView?.collapse()
                pureDisplayOptionView?.collapse()
            }
        }
        context.addCardInset(displayCard, unmatchedDisplayOptionView!!)
        unmatchedCustomInput = context.inlineInput(
            displayCard,
            hint = "自定义未匹配显示内容",
            value = unmatchedDraft ?: state.unmatchedCustom,
            maxLength = HudDisplayOptions.MAX_CUSTOM_LENGTH,
            helperText = "最多 ${HudDisplayOptions.MAX_CUSTOM_LENGTH} 个字符，实时保存",
            horizontalInsetDp = 0
        ) { text ->
            if (!updating && state.unmatchedDisplay == HudDisplayOptions.MODE_CUSTOM) {
                scheduleSaveCustom(false, text)
            }
        }.apply {
            visibility = if (state.unmatchedDisplay == HudDisplayOptions.MODE_CUSTOM) View.VISIBLE else View.GONE
        }

        val permissionCard = context.addPaneCard(focus, "媒体读取权限")
        permissionChip = context.statusBadge("检查中")
        context.addListRow(column = permissionCard, title = "媒体读取权限", trailing = permissionChip)
        permission = context.text("", TextStyles.BodyMedium)
        context.addCardInset(permissionCard, permission!!)
        openAccess = context.button("前往允许通知使用权", style = ButtonStyle.FILLED) {
            val result = HudGateway.openAccessSettings(activity)
            if (result.isFailure) activity.showError("未能打开媒体读取权限页面，请在系统设置中进入通知使用权。")
            update()
        }
        context.addCardInset(permissionCard, openAccess!!)
        context.addCardInset(
            permissionCard,
            context.text(
                "在系统列表中找到“深蓝L06工具箱”，打开通知使用权。工具箱只读取媒体标题、歌手、专辑、播放状态和进度，不读取通知正文。",
                TextStyles.BodyMedium
            )
        )
    }

    /** 支持窗格：运行状态、正在播放、错误提示与匹配说明（无卡中卡）。 */
    private fun buildStatusPane(supporting: LinearLayout) {
        val context = activity.uiContext
        val backendStatus = context.addSupportingSection(supporting, "系统操作状态")
        backendStatus.addView(PrivilegeBackendStatusPanel(activity))
        statusChip = context.statusBadge("已关闭", BadgeTone.NEUTRAL)
        val main = context.addSupportingSection(supporting, "运行状态", statusChip)
        context.addSpace(main, 8)
        status = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        main.addView(status)

        lyricSourceChip = context.statusBadge("待机", BadgeTone.NEUTRAL)
        val current = context.addSupportingSection(supporting, "正在播放", lyricSourceChip)
        context.addSpace(current, 12)
        songTitleView = context.text("尚未检测到正在播放的音乐", TextStyles.TitleMedium, TextTone.PRIMARY).apply {
            setTextIsSelectable(true)
        }
        current.addView(songTitleView)
        context.addSpace(current, 4)
        nowPlaying = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply { setTextIsSelectable(true) }
        current.addView(nowPlaying)
        context.addSpace(current, 12)
        val lyricBox = context.column(16)
        currentLyricView = context.text("播放音乐后会在这里显示当前同步歌词。", TextStyles.TitleMedium, TextTone.ACCENT).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextIsSelectable(true)
        }
        lyricBox.addView(currentLyricView)
        context.addSpace(lyricBox, 6)
        nextLyricsView = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            setTextIsSelectable(true)
        }
        lyricBox.addView(nextLyricsView)
        current.addView(
            context.card(lyricBox, CardStyle.OUTLINED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(current, 12)
        connection = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply { setTextIsSelectable(true) }
        current.addView(connection)
        context.addSpace(current, 12)
        refreshButton = context.button(
            HudLyricsPagePolicy.refreshButtonLabel(isRefreshing),
            style = ButtonStyle.TONAL
        ) {
            triggerManualRefresh()
        }.apply {
            minimumHeight = context.dp(48f)
            contentDescription = "刷新当前歌词与 HUD 连接"
            isEnabled = HudLyricsPagePolicy.isRefreshEnabled(
                enabled = state.enabled,
                notificationAccess = state.notificationAccess,
                refreshing = isRefreshing
            )
        }
        current.addView(
            refreshButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val errorContent = context.column(16)
        error = context.text("", TextStyles.BodyMedium, TextTone.ON_ERROR_CONTAINER).apply { setTextIsSelectable(true) }
        errorContent.addView(error)
        errorCard = context.card(errorContent, CardStyle.ERROR).apply { visibility = View.GONE }
        supporting.addView(
            errorCard,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(14f)
            }
        )

        context.addSupportingNotice(
            supporting,
            "匹配与避让说明",
            listOf(
                "支持大多数公开系统媒体元数据的音乐播放器；可选自动并发竞速或指定网易云音乐、QQ 音乐、酷狗音乐、LRCLIB（指定来源未命中时自动回退其余来源兜底），支持各源延迟测速与本地缓存。",
                "若遇到切歌进度滞后，或车机导航、语音短暂抢占后 HUD 歌词停滞不动，可点击「正在播放」里的「刷新」一键重连 HUD 焦点并重搜歌词（弱网时自动保留已有歌词）。",
                "切歌或正在匹配歌词期间，HUD 不显示占位内容；匹配成功后立即同步显示。",
                "检测到车机定制 QQ 音乐或蓝牙音乐播放时，工具箱会自动避让，避免与车机原生 HUD 显示冲突。",
                "开启「桌面灵动岛」后（免安装桥），会在第三方音乐播放时于顶栏展示歌名（推荐）或实时歌词，点击直达对应播放器；受车机系统底座限制，实时歌词每次换句会伴随弹跳动效且收起态约显示 3～5 字；通话、蓝牙音乐及原车 QQ 音乐时自动避让，暂停即收起。",
                "开启「氛围灯音乐律动」后，默认随音量快起快收闪烁、相近色平滑流光，无音源或暂停时自动温和呼吸兜底，通话或原车 QQ 音乐（未开接管）时自动避让并恢复原车灯效。"
            )
        )
    }

    private fun startPolling() {
        scope.launch {
            while (!disposed) {
                delay(1000)
                if (disposed) break
                if (view.isAttachedToWindow) update()
            }
        }
    }

    private fun triggerInitialSpeedTest() {
        if (initialSpeedTested || disposed) return
        initialSpeedTested = true
        runSourceSpeedTest(manual = false)
    }

    private fun update() {
        if (disposed) return
        when (selected) {
            MediaTab.CARD -> return mediaCardPanel!!.refresh()
            MediaTab.ISLAND -> return sceneIslandPanel!!.refresh()
            MediaTab.AMBIENT -> return ambientRhythmPanel!!.refresh()
            MediaTab.HUD -> Unit
        }
        val next = HudGateway.state(activity)
        applyState(next)
        val now = SystemClock.elapsedRealtime()
        if (next.enabled && next.notificationAccess && !next.running && now - lastEnsureAt >= 4000) {
            lastEnsureAt = now
            logAction("hud", "ensure", "HUD 服务未运行，尝试自动恢复")
            applyState(HudGateway.ensure(activity))
        }
    }

    private fun applyState(next: HudState) {
        if (disposed) return
        state = next
        val snapshot = hudSnapshot(next)
        val decision = PageRefreshPolicy.compare(lastSnapshot, snapshot)
        lastSnapshot = snapshot
        updating = true
        try {
            toggle?.isChecked = next.enabled
            updateStatusChip(next)
            updateRefreshButton(next)
            updateSourceViews(next)
            // 关键字段没变就完全不碰文本：每秒轮询不再反复触发文字动画，滑动也不会被打断。
            if (decision.updateText) {
                applyKeyTexts(next, animate = decision.animate)
            }
            updateDisplaySettings(next)
            permitViews(next)
            openAccess?.setVisibilityAnimated(!next.notificationAccess)
            errorCard?.setVisibilityAnimated(next.lastError.isNotBlank())
        } finally {
            updating = false
        }
    }

    /** 只保留会被动画影响的关键文本；切歌、播放态变化、匹配状态变化时才允许动画。 */
    private fun applyKeyTexts(next: HudState, animate: Boolean) {
        applyText(status, statusText(next), animate)
        updateNowPlayingViews(next, animate)
        applyText(connection, connectionText(next), animate = false)
        error?.text = next.lastError
    }

    private fun applyText(target: MaterialTextView?, value: CharSequence, animate: Boolean, slideDp: Float = 0f) {
        if (target == null) return
        if (animate) target.setTextAnimated(value, slideDp) else target.setTextImmediate(value)
    }

    /** 歌词显示设置不属于播放态，永远直接赋值，避免设置项每秒参与动画。 */
    private fun updateDisplaySettings(next: HudState) {
        showIconToggle?.isChecked = next.showIcon
        if (pureDraft == null && pureCustomInput?.isFocused != true) {
            pureDisplayOptionView?.setHeaderText("纯音乐时显示：" + HudDisplayOptions.summary(
                next.pureMusicDisplay,
                next.pureMusicCustom,
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            ).compact())
            pureDisplayOptionView?.setSelectedIndex(pureModes.indexOf(HudDisplayOptions.mode(next.pureMusicDisplay)))
            pureCustomInput?.setVisibleAnimated(next.pureMusicDisplay == HudDisplayOptions.MODE_CUSTOM)
            setInputText(pureCustomInput, next.pureMusicCustom)
        }
        if (unmatchedDraft == null && unmatchedCustomInput?.isFocused != true) {
            unmatchedDisplayOptionView?.setHeaderText("未匹配到歌词时显示：" + HudDisplayOptions.summary(
                next.unmatchedDisplay,
                next.unmatchedCustom,
                HudDisplayOptions.UNMATCHED_DEFAULT
            ).compact())
            unmatchedDisplayOptionView?.setSelectedIndex(unmatchedModes.indexOf(HudDisplayOptions.mode(next.unmatchedDisplay)))
            unmatchedCustomInput?.setVisibleAnimated(next.unmatchedDisplay == HudDisplayOptions.MODE_CUSTOM)
            setInputText(unmatchedCustomInput, next.unmatchedCustom)
        }
    }

    private fun setInputText(input: InlineInputField?, value: String) {
        if (input == null || input.text == value) return
        input.text = value
    }

    private fun permitViews(next: HudState) {
        permissionChip?.updateBadge(
            if (next.notificationAccess) "已授权" else "未授权",
            if (next.notificationAccess) BadgeTone.SUCCESS else BadgeTone.WARNING
        )
        val text = if (next.notificationAccess) "已允许读取系统媒体会话。" else if (next.enabled) "尚未允许。开启后需要在这里完成一次系统授权。" else "尚未允许。"
        permission?.let { if (it.text?.toString() != text) it.text = text }
    }

    /** 每秒轮询的状态快照：关键字段进前面几项，进度/位置这类高频字段单列。 */
    private fun hudSnapshot(next: HudState): PageRefreshSnapshot = PageRefreshSnapshot(
        trackKey = next.packageName + '|' + next.songTitle,
        playState = listOf(
            next.enabled,
            next.notificationAccess,
            next.running,
            next.dsiConnected,
            next.focusGranted,
            next.hudVisible,
            next.lyricState
        ).joinToString("|"),
        matchState = listOf(
            next.cached,
            next.matchSource,
            next.lyricsMessage,
            next.matchElapsedMs,
            next.lastError
        ).joinToString("|"),
        textKey = listOf(
            next.artist,
            next.appLabel,
            next.currentLyric,
            next.nextLyric,
            next.next2Lyric,
            next.pureMusicDisplay,
            next.pureMusicCustom,
            next.unmatchedDisplay,
            next.unmatchedCustom,
            next.preferredSource,
            next.sourceLatencies,
            next.showIcon,
            isTestingSpeed,
            isRefreshing
        ).joinToString("|")
        // 当前 HUD 状态没有独立的时间进度字段（歌词进度体现为 currentLyric 变化，属于关键文本），
        // progress 留给后续带进度/位置的状态，保持策略接口完整。
    )

    private fun updateRefreshButton(current: HudState) {
        refreshButton?.let { btn ->
            btn.isEnabled = HudLyricsPagePolicy.isRefreshEnabled(
                enabled = current.enabled,
                notificationAccess = current.notificationAccess,
                refreshing = isRefreshing
            )
            val label = HudLyricsPagePolicy.refreshButtonLabel(isRefreshing)
            if (btn.text?.toString() != label) btn.text = label
        }
    }

    private fun updateSourceViews(current: HudState) {
        // 测速结果是低频状态，直接赋值即可，不参与文字动画。
        sourceSummaryText?.setTextImmediate(
            HudLyricSources.formatSpeedStatus(current.sourceLatencies, isTestingSpeed)
        )
        speedTestButton?.let { btn ->
            btn.isEnabled = !isTestingSpeed
            val label = HudLyricsPagePolicy.speedTestButtonLabel(isTestingSpeed)
            if (btn.text?.toString() != label) btn.text = label
        }
        val nextItems = HudLyricSources.formatOptionItems(current.sourceLatencies)
        val selectedIndex = HudLyricSources.optionIndex(current.preferredSource)
        sourceOptionView?.setHeaderText(
            HudLyricSources.formatHeaderSummary(current.preferredSource, current.sourceLatencies)
        )
        if (HudLyricsPagePolicy.shouldRebuildSourceOptions(renderedSourceItems, nextItems)) {
            renderedSourceItems = nextItems
            sourceOptionView?.setItems(nextItems, selectedIndex) { which ->
                handlePreferredSourceSelection(which)
            }
        } else {
            sourceOptionView?.setSelectedIndex(selectedIndex)
        }
    }

    private fun handlePreferredSourceSelection(which: Int) {
        if (disposed) return
        val selected = HudLyricSources.ALL_OPTIONS.getOrNull(which) ?: return
        logAction("hud", "preferred_source", "切换歌词来源=$selected")
        val next = HudGateway.setPreferredSource(activity, selected)
        applyState(next)
        val saved = next.preferredSource == HudLyricSources.normalize(selected)
        if (saved && !disposed) {
            activity.showMessage("已切换歌词来源：${HudLyricSources.label(selected)}")
        } else if (!saved && !disposed) {
            activity.showError("歌词来源设置未能保存，请重试。")
        }
    }

    private fun runSourceSpeedTest(manual: Boolean) {
        if (disposed || isTestingSpeed) return
        logAction(
            "hud",
            "speed_test",
            if (manual) "用户手动测试歌词源延迟" else "进入页面自动测试歌词源延迟"
        )
        isTestingSpeed = true
        speedTestButton?.let { btn ->
            btn.isEnabled = false
            btn.text = HudLyricsPagePolicy.speedTestButtonLabel(true)
        }
        sourceSummaryText?.setTextImmediate(
            HudLyricSources.formatSpeedStatus(state.sourceLatencies, testing = true)
        )
        speedTestJob = scope.launch {
            val latencies = try {
                HudGateway.testSourceLatencies(activity)
            } finally {
                isTestingSpeed = false
            }
            if (disposed) return@launch
            applyState(HudGateway.state(activity))
            if (manual) {
                activity.showMessage(HudLyricsPagePolicy.speedTestResultMessage(latencies))
            }
        }
    }

    private fun triggerManualRefresh() {
        if (disposed || isRefreshing) return
        if (!HudLyricsPagePolicy.isRefreshEnabled(state.enabled, state.notificationAccess, isRefreshing)) {
            return
        }
        logAction("hud", "refresh", "用户手动刷新歌词与 HUD 通道")
        isRefreshing = true
        updateRefreshButton(state)
        refreshJob = scope.launch {
            val latest = try {
                withContext(Dispatchers.IO) {
                    HudGateway.refresh(activity)
                }
                delay(350)
                if (disposed) return@launch
                HudGateway.state(activity)
            } finally {
                isRefreshing = false
            }
            if (disposed) return@launch
            applyState(latest)
            activity.showMessage(
                HudLyricsPagePolicy.refreshResultMessage(hasTrack = latest.songTitle.isNotBlank())
            )
        }
    }

    private fun updateStatusChip(state: HudState) {
        when {
            !state.enabled -> statusChip?.updateBadge("已关闭", BadgeTone.NEUTRAL)
            !state.notificationAccess -> statusChip?.updateBadge("需授权", BadgeTone.WARNING)
            state.lyricState == "native" || state.lyricState == "bluetooth" -> statusChip?.updateBadge("已避让", BadgeTone.ACTIVE)
            state.lyricState == "error" || state.lyricState == "blocked" -> statusChip?.updateBadge("异常", BadgeTone.ERROR)
            state.focusGranted -> statusChip?.updateBadge("推送中", BadgeTone.SUCCESS)
            state.running -> statusChip?.updateBadge("运行中", BadgeTone.ACTIVE)
            else -> statusChip?.updateBadge("启动中", BadgeTone.NEUTRAL)
        }
    }

    private fun updateNowPlayingViews(state: HudState, animate: Boolean) {
        if (state.songTitle.isBlank()) {
            applyText(songTitleView, "尚未检测到正在播放的音乐", animate, slideDp = 5f)
            nowPlaying?.setVisibilityAnimated(false)
        } else {
            applyText(songTitleView, state.songTitle, animate, slideDp = 5f)
            val app = state.appLabel.ifBlank { state.packageName }
            val meta = listOfNotNull(
                state.artist.takeIf { it.isNotBlank() },
                app.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            applyText(nowPlaying, meta, animate)
            nowPlaying?.setVisibilityAnimated(meta.isNotBlank())
        }

        if (state.currentLyric.isNotBlank()) {
            // 歌词换句属于关键文本更新，但不动画，避免逐句闪烁。
            applyText(currentLyricView, state.currentLyric, animate, slideDp = 8f)
            val upcoming = listOf(state.nextLyric, state.next2Lyric).filter { it.isNotBlank() }.joinToString("\n")
            applyText(nextLyricsView, upcoming, animate, slideDp = 4f)
            nextLyricsView?.setVisibilityAnimated(upcoming.isNotBlank())
            val source = HudStatusPolicy.sourceChipLabel(state.cached, state.matchSource, state.lyricsMessage)
            lyricSourceChip?.updateBadge(source.compact(14), BadgeTone.SUCCESS)
        } else {
            applyText(currentLyricView, lyricHeadlineFallback(state), animate, slideDp = 5f)
            val detail = lyricDetailFallback(state)
            applyText(nextLyricsView, detail, animate, slideDp = 3f)
            nextLyricsView?.setVisibilityAnimated(detail.isNotBlank())
            val (chipLabel, chipTone) = when (state.lyricState) {
                "searching" -> "匹配中" to BadgeTone.ACTIVE
                "instrumental" -> "纯音乐" to BadgeTone.NEUTRAL
                "native" -> "车机原生" to BadgeTone.ACTIVE
                "bluetooth" -> "蓝牙避让" to BadgeTone.ACTIVE
                "missing" -> "无歌词" to BadgeTone.WARNING
                "error", "blocked" -> "受限" to BadgeTone.ERROR
                else -> "待机" to BadgeTone.NEUTRAL
            }
            lyricSourceChip?.updateBadge(chipLabel, chipTone)
        }
    }

    private fun lyricHeadlineFallback(state: HudState): String = when (state.lyricState) {
        "instrumental" -> state.lyricsMessage.ifBlank { "这首歌是纯音乐。" }
        "searching" -> "正在在线匹配同步歌词…"
        "missing" -> state.lyricsMessage.ifBlank { "没有找到同步歌词。" }
        "native" -> "车机定制 QQ 音乐正在自行显示歌词。"
        "bluetooth" -> "正在使用蓝牙播放，HUD 已主动避让。"
        "blocked" -> "需要媒体读取权限。"
        "error" -> state.lyricsMessage.ifBlank { "歌词匹配暂时失败。" }
        else -> "播放音乐后会在这里显示当前同步歌词。"
    }

    private fun lyricDetailFallback(state: HudState): String = when (state.lyricState) {
        "searching" -> HudStatusPolicy.searchingDetail()
        "instrumental" -> "HUD 显示：" + HudDisplayOptions.summary(
            state.pureMusicDisplay,
            state.pureMusicCustom,
            HudDisplayOptions.PURE_MUSIC_DEFAULT
        )
        "missing", "error" -> "HUD 显示：" + HudDisplayOptions.summary(
            state.unmatchedDisplay,
            state.unmatchedCustom,
            HudDisplayOptions.UNMATCHED_DEFAULT
        )
        else -> ""
    }

    private fun statusText(state: HudState): String = when {
        !state.enabled -> "已关闭。"
        !state.notificationAccess -> "已开启，等待媒体读取权限。"
        !state.running -> "正在启动 HUD 歌词桥…"
        state.lyricState == "native" -> "车机 QQ 音乐正在使用原生 HUD 歌词。"
        state.lyricState == "bluetooth" -> "正在使用蓝牙播放，HUD 已主动避让。"
        state.lyricState == "waiting" -> "等待音乐播放。"
        state.songTitle.isBlank() -> "正在读取正在播放的音乐…"
        state.lyricState == "instrumental" -> if (state.pureMusicDisplay == HudDisplayOptions.MODE_OFF) {
            "已识别为纯音乐，HUD 不显示歌词。"
        } else {
            "已识别为纯音乐，HUD 正在显示替代内容。"
        }
        state.lyricState == "searching" -> HudStatusPolicy.searchingStatusText()
        state.lyricState == "missing" -> state.lyricsMessage.ifBlank {
            if (state.unmatchedDisplay == HudDisplayOptions.MODE_OFF) {
                "歌曲已识别，但没有可用的同步歌词，HUD 不显示歌词。"
            } else {
                "歌曲已识别，但没有可用的同步歌词，HUD 正在显示替代内容。"
            }
        }
        state.lyricState == "error" || state.lyricState == "blocked" -> state.lyricsMessage.ifBlank { "歌词暂不可用。" }
        state.focusGranted -> "歌词已发送到 HUD${HudStatusPolicy.matchMetricsSuffix(state.cached, state.matchSource, state.lyricsMessage, state.matchElapsedMs)}。"
        else -> "歌词已匹配${HudStatusPolicy.matchMetricsSuffix(state.cached, state.matchSource, state.lyricsMessage, state.matchElapsedMs)}，正在申请 HUD 显示。"
    }

    private fun scheduleSaveCustom(pureMusic: Boolean, text: String) {
        val optionView = if (pureMusic) pureDisplayOptionView else unmatchedDisplayOptionView
        val defaultText = if (pureMusic) HudDisplayOptions.PURE_MUSIC_DEFAULT else HudDisplayOptions.UNMATCHED_DEFAULT
        val prefix = if (pureMusic) "纯音乐时显示：" else "未匹配到歌词时显示："
        optionView?.setHeaderText(prefix + HudDisplayOptions.summary(HudDisplayOptions.MODE_CUSTOM, text, defaultText).compact())

        if (pureMusic) pureDraft = text else unmatchedDraft = text
        val oldJob = if (pureMusic) pureSaveJob else unmatchedSaveJob
        oldJob?.cancel()
        val newJob = scope.launch {
            delay(180)
            if (disposed) return@launch
            if (pureMusic) pureDraft = null else unmatchedDraft = null
            saveDisplay(pureMusic, HudDisplayOptions.MODE_CUSTOM, text)
        }
        if (pureMusic) pureSaveJob = newJob else unmatchedSaveJob = newJob
    }

    private fun saveDisplay(pureMusic: Boolean, mode: String, custom: String) {
        val next = if (pureMusic) {
            HudGateway.setPureMusicDisplay(activity, mode, custom)
        } else {
            HudGateway.setUnmatchedDisplay(activity, mode, custom)
        }
        applyState(next)
        val savedMode = if (pureMusic) next.pureMusicDisplay else next.unmatchedDisplay
        val savedCustom = if (pureMusic) next.pureMusicCustom else next.unmatchedCustom
        val saved = savedMode == HudDisplayOptions.mode(mode) &&
            HudDisplayOptions.cleanCustom(savedCustom) == HudDisplayOptions.cleanCustom(custom)
        if (!saved && !disposed) activity.showError("歌词显示设置未能保存，请重试。")
    }

    private fun connectionText(state: HudState): String {
        return HudStatusPolicy.connectionText(
            enabled = state.enabled,
            running = state.running,
            lyricState = state.lyricState,
            hudVisible = state.hudVisible,
            dsiConnected = state.dsiConnected,
            focusGranted = state.focusGranted
        )
    }

    override fun cancel() = dispose()

    override fun dispose() {
        if (disposed) return
        disposed = true
        pureSaveJob?.cancel()
        unmatchedSaveJob?.cancel()
        pureDraft?.let { saveDisplay(true, HudDisplayOptions.MODE_CUSTOM, it) }
        unmatchedDraft?.let { saveDisplay(false, HudDisplayOptions.MODE_CUSTOM, it) }
        speedTestJob?.cancel()
        refreshJob?.cancel()
        mediaCardPanel?.dispose()
        sceneIslandPanel?.dispose()
        ambientRhythmPanel?.dispose()
        scope.cancel(CancellationException("页面已关闭"))
    }

    companion object {
        private val pureModes = arrayOf(
            HudDisplayOptions.MODE_DEFAULT,
            HudDisplayOptions.MODE_TITLE,
            HudDisplayOptions.MODE_CUSTOM,
            HudDisplayOptions.MODE_OFF
        )
        private val unmatchedModes = arrayOf(
            HudDisplayOptions.MODE_DEFAULT,
            HudDisplayOptions.MODE_TITLE,
            HudDisplayOptions.MODE_CUSTOM,
            HudDisplayOptions.MODE_OFF
        )
    }
}

object HudLyricsPagePolicy {
    fun isRefreshEnabled(
        enabled: Boolean,
        notificationAccess: Boolean,
        refreshing: Boolean
    ): Boolean = enabled && notificationAccess && !refreshing

    fun refreshButtonLabel(refreshing: Boolean): String =
        if (refreshing) "刷新中…" else "刷新"

    fun refreshResultMessage(hasTrack: Boolean): String =
        if (hasTrack) {
            "已刷新播放进度、HUD 通道并重新匹配歌词"
        } else {
            "已重连 HUD 通道并重新扫描播放器"
        }

    fun speedTestButtonLabel(testing: Boolean): String =
        if (testing) "测速中…" else "测速"

    fun speedTestResultMessage(latencies: Map<String, Long>): String {
        var bestProvider: String? = null
        var bestMs = Long.MAX_VALUE
        for (provider in HudLyricSources.PROVIDERS) {
            val ms = latencies[provider] ?: continue
            if (ms > 0L && ms < bestMs) {
                bestProvider = provider
                bestMs = ms
            }
        }
        return if (bestProvider != null) {
            "测速完成，最快来源：${HudLyricSources.label(bestProvider)}（${bestMs}ms）"
        } else {
            "测速完成，当前各歌词源响应超时"
        }
    }

    fun shouldRebuildSourceOptions(
        renderedItems: List<String>,
        nextItems: List<String>
    ): Boolean = renderedItems != nextItems
}

private fun String.compact(limit: Int = 32): String =
    if (length <= limit) this else take(limit - 1) + "…"
