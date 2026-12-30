package dev.deepal.toolbox.tools

import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import dev.deepal.toolbox.R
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
    private var toggle: ToolStateSwitch? = null
    private var status: MaterialTextView? = null
    private lateinit var notice: MediaNotice
    private var songTitleView: MaterialTextView? = null
    private var nowPlaying: MaterialTextView? = null
    private var currentLyricView: MaterialTextView? = null
    private var nextLyricsView: MaterialTextView? = null
    private var previewBadge: MaterialTextView? = null
    private var previewTitle: MaterialTextView? = null
    private var previewMeta: MaterialTextView? = null
    private var previewLyric: MaterialTextView? = null
    private var lyricSourceChip: MaterialTextView? = null
    private lateinit var refreshButton: View
    private lateinit var refreshLabel: MaterialTextView
    private var connection: MaterialTextView? = null
    private lateinit var permission: MediaReadRow
    private var errorCard: MaterialCardView? = null
    private var error: MaterialTextView? = null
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
    private var showIconToggle: ToolStateSwitch? = null
    private var unmatchedDisplayOptionView: ExpandableOptionView? = null
    private var unmatchedCustomInput: InlineInputField? = null
    private var unmatchedSaveJob: Job? = null
    private var mediaCardPanel: MediaCardPanel? = null
    private var sceneIslandPanel: SceneIslandPanel? = null
    private var ambientRhythmPanel: AmbientRhythmPanel? = null
    private var lastSnapshot: PageRefreshSnapshot? = null

    private lateinit var tabs: SectionTabBar
    private lateinit var pages: FrameLayout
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
        val context = activity.uiContext
        tabs = SectionTabBar(context, MediaTab.entries.map { it.label }, tab.ordinal, activity.pageWidthDp) {
            select(MediaTab.entries[it])
        }
        pages = FrameLayout(context)
        view = context.withTabs(tabs, pages)
        mount(next, false, tab, source)
    }

    private fun mount(next: View, animate: Boolean, tab: MediaTab, source: String) {
        val offset = if (animate && pages.isLaidOut && ToolboxMotion.isMotionEnabled(pages.context)) {
            HudLyricsPagePolicy.tabOffsetDp(selected, tab)
        } else 0f
        // 动画只作用于常驻正文容器，快速切回时缓存的子页不会残留位移或透明度。
        pages.animate().cancel()
        pages.removeAllViews()
        pages.addView(next, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        selected = tab
        tabs.select(tab.ordinal)
        positions.getValue(selected).restore(next)
        pages.translationX = pages.context.toolPx(offset).toFloat()
        pages.alpha = if (offset == 0f) 1f else 0f
        if (offset != 0f) {
            pages.animate().translationX(0f).alpha(1f).setDuration(240L)
                .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE).start()
        }
        ToolboxDiagnostics.event("media_ui", "mount", DiagnosticResult.SUCCESS,
            "page=media tab=$selected source=$source offsetDp=$offset")
    }

    private fun body(tab: MediaTab) = bodies.getOrPut(tab) {
        val context = activity.uiContext
        when (tab) {
            MediaTab.HUD -> {
                state = HudGateway.state(activity)
                lastSnapshot = null
                val root = context.twoPanePageRoot(widthDp = activity.pageWidthDp,
                    groupedActions = true, focusContent = ::buildStatusPane, supportingContent = ::buildSettingsPane)
                applyState(state)
                triggerInitialSpeedTest()
                root
            }
            MediaTab.AMBIENT -> (ambientRhythmPanel ?: createAmbientRhythmPanel().also { ambientRhythmPanel = it })
                .rebind(context, activity.pageWidthDp)
            MediaTab.CARD -> (mediaCardPanel ?: createMediaCardPanel().also { mediaCardPanel = it })
                .rebind(context, activity.pageWidthDp, ::openMediaAccess)
            MediaTab.ISLAND -> (sceneIslandPanel ?: createSceneIslandPanel().also { sceneIslandPanel = it })
                .rebind(context, activity.pageWidthDp)
        }
    }

    private fun openMediaAccess() {
        val result = HudGateway.openAccessSettings(activity)
        if (result.isFailure) activity.showError("未能打开媒体读取权限页面，请在系统设置中进入通知使用权。")
    }

    private fun createMediaCardPanel() = MediaCardPanel(activity.uiContext, object : MediaCardPanel.Host {
            override fun showMessage(message: String) = activity.showMessage(message)
            override fun showError(message: String) = activity.showError(message)
            override fun fitDialog(dialog: AlertDialog) = activity.fitDialogWindow(dialog)
        })

    private fun createSceneIslandPanel() = SceneIslandPanel(activity.uiContext, object : SceneIslandPanel.Host {
            override fun showMessage(message: String) = activity.showMessage(message)
            override fun showError(message: String) = activity.showError(message)
            override fun openNotificationAccessSettings() = openMediaAccess()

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

    private fun buildStatusPane(pane: LinearLayout) {
        val context = activity.uiContext
        val column = context.cardColumn().also { pane.addView(it) }
        val group = context.toolGroup(column)
        toggle = ToolStateSwitch(group, "同步歌词到 HUD", null, glyph = Glyph.HUD) {
            if (!disposed && !updating) {
                val value = !state.enabled
                logAction("hud", "toggle", "enabled=$value")
                applyState(HudGateway.setEnabled(activity, value))
            }
        }
        permission = MediaReadRow(group, ::openMediaAccess)
        column.addView(buildNowPlayingPreviewCard(context), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = context.toolPx(8f)
        })
        notice = MediaNotice(column, "原生和蓝牙音乐优先。", "hud")
        val details = notice.details
        // 明细已提供分组底色、衔接圆角和内边距，内部只排内容。
        val current = context.addSupportingSection(details, "正在播放")
        status = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        current.addView(status)
        lyricSourceChip = context.statusBadge("待机", BadgeTone.NEUTRAL)
        context.addCardInset(current, lyricSourceChip!!)
        songTitleView = context.text("", TextStyles.TitleMedium, TextTone.PRIMARY)
        nowPlaying = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY)
        currentLyricView = context.text("", TextStyles.TitleMedium, TextTone.ACCENT).apply {
            typeface = Typeface.DEFAULT_BOLD
        }
        nextLyricsView = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY)
        connection = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY)
        listOfNotNull(songTitleView, nowPlaying, currentLyricView, nextLyricsView, connection).forEach {
            it.setTextIsSelectable(true)
            context.addCardInset(current, it)
        }
        val backend = context.addSupportingSection(details, "系统操作状态")
        backend.addView(PrivilegeBackendStatusPanel(activity))
        context.addSupportingNotice(details, "匹配与避让说明", listOf(
            "在系统通知使用权中允许工具箱后，可读取媒体标题、歌手、专辑、播放状态和进度，不读取通知正文。",
            "自动选择会同时匹配多个来源。指定来源未命中时，自动尝试其他来源。匹配期间不显示占位内容。",
            "切歌进度滞后或导航、语音打断后，可点「刷新 HUD 连接」重连并重新匹配。弱网时保留已有歌词。",
            "原车 QQ 音乐或蓝牙音乐播放时自动避让，优先由原车显示。"
        ))
        error = context.text("", TextStyles.BodyMedium, TextTone.ON_ERROR_CONTAINER).apply {
            setTextIsSelectable(true)
        }
        errorCard = context.card(context.column(16).apply { addView(error) }, CardStyle.ERROR).apply {
            visibility = View.GONE
        }
        pane.addView(errorCard)
    }

    private fun buildSettingsPane(pane: LinearLayout) {
        val context = activity.uiContext
        val group = context.toolGroup(pane).apply { markMotionRoot() }
        val speed = context.cardColumn().apply {
            styleOptionPanel()
            visibility = View.GONE
        }
        speedTestButton = context.toolButton(HudLyricsPagePolicy.speedTestButtonLabel(isTestingSpeed),
            Glyph.CLOCK, ButtonStyle.TONAL) { runSourceSpeedTest(manual = true) }.apply {
            isEnabled = !isTestingSpeed
            contentDescription = "测试各歌词源延迟"
        }
        speed.addView(speedTestButton)
        sourceSummaryText = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY)
        context.addCardInset(speed, sourceSummaryText!!)
        renderedSourceItems = emptyList()
        sourceOptionView = ExpandableOptionView(context).apply {
            attachTo(group, "歌词来源", Glyph.MUSIC, "source_options")
            // 测速操作跟随展开，摆在候选项之前，避免小屏滚动多次才能找到。
            group.addView(speed, group.indexOfChild(this))
            val disclose = onDisclosure
            onDisclosure = { open ->
                speed.visibility = if (open) View.VISIBLE else View.GONE
                disclose?.invoke(open)
            }
            onExpandListener = {
                pureDisplayOptionView?.collapse()
                unmatchedDisplayOptionView?.collapse()
            }
        }

        showIconToggle = ToolStateSwitch(group, "显示歌词前图标", null, glyph = Glyph.TYPE) {
            if (!updating && !disposed) {
                val value = !state.showIcon
                logAction("hud", "hud_icon", "enabled=$value")
                val next = HudGateway.setShowIcon(activity, value)
                applyState(next)
                if (next.showIcon != value) activity.showError("图标显示设置未能保存，请重试。")
                else activity.showMessage(if (value) "已开启 HUD 歌词前图标" else "已关闭 HUD 歌词前图标")
            }
        }
        pureDisplayOptionView = displayOptions(group, true)
        pureCustomInput = customInput(group, true, pureDraft ?: state.pureMusicCustom)
        unmatchedDisplayOptionView = displayOptions(group, false)
        unmatchedCustomInput = customInput(group, false, unmatchedDraft ?: state.unmatchedCustom)
        refreshLabel = context.caption("", 16f, context.colorOf(R.color.tool_ink), true)
        refreshButton = context.addToolRow(group, refreshLabel, glyph = Glyph.RETRY,
            last = true, action = ::triggerManualRefresh)
    }

    private fun displayOptions(group: LinearLayout, pure: Boolean) = ExpandableOptionView(group.context).apply {
        attachTo(group, if (pure) "纯音乐时显示" else "未匹配歌词时显示", Glyph.TYPE,
            if (pure) "pure_options" else "unmatched_options")
        val default = if (pure) HudDisplayOptions.PURE_MUSIC_DEFAULT else HudDisplayOptions.UNMATCHED_DEFAULT
        setItems(listOf(default, "歌名", "自定义", "不显示"), -1) { which ->
            if (disposed || which !in displayModes.indices) return@setItems
            val mode = displayModes[which]
            if (pure) {
                pureSaveJob?.cancel()
                pureDraft = null
            } else {
                unmatchedSaveJob?.cancel()
                unmatchedDraft = null
            }
            val input = if (pure) pureCustomInput else unmatchedCustomInput
            val custom = mode == HudDisplayOptions.MODE_CUSTOM
            if (!custom) input?.editText?.clearFocus()
            saveDisplay(pure, mode, if (custom) input?.text.orEmpty() else "")
            val savedMode = if (pure) state.pureMusicDisplay else state.unmatchedDisplay
            if (custom && savedMode == mode) input?.requestFocusAndKeyboard()
        }
        onExpandListener = {
            sourceOptionView?.collapse()
            (if (pure) unmatchedDisplayOptionView else pureDisplayOptionView)?.collapse()
        }
    }

    private fun View.styleOptionPanel() {
        background = context.face(context.colorOf(R.color.tool_panel), 8f)
        val pad = context.toolPx(12f)
        setPadding(pad, pad, pad, pad)
    }

    private fun buildNowPlayingPreviewCard(context: android.content.Context): View {
        val onTer = context.colorOf(R.color.home_m3e_on_tertiary_container)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            addView(android.widget.ImageView(context).apply {
                setImageDrawable(Glyph.MUSIC.drawable(context, onTer, 18))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(context.toolPx(18f), context.toolPx(18f)).apply {
                marginEnd = context.toolPx(6f)
            })
            addView(
                context.caption("正在播放", 13f, onTer, true),
                // allow-two-column: 预览卡标题与来源徽章横排
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            previewBadge = context.statusBadge("待机", BadgeTone.ACTIVE)
            addView(previewBadge, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        previewTitle = context.caption("尚未检测到正在播放的音乐", 16f, onTer, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        previewMeta = context.caption("播放音乐后将自动同步歌词到车机 HUD", 12.5f, onTer).apply {
            alpha = 0.84f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        previewLyric = context.caption("等待播放…", 13.5f, context.colorOf(R.color.tool_primary), true).apply {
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
            addView(previewMeta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(2f) })
            addView(previewLyric, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(6f) })
        }
    }

    private fun customInput(group: LinearLayout, pure: Boolean, value: String) = group.context.inlineInput(
        group,
        hint = if (pure) "自定义纯音乐显示内容" else "自定义未匹配显示内容",
        value = value,
        maxLength = HudDisplayOptions.MAX_CUSTOM_LENGTH,
        helperText = "最多 ${HudDisplayOptions.MAX_CUSTOM_LENGTH} 个字符，实时保存"
    ) { text ->
        val mode = if (pure) state.pureMusicDisplay else state.unmatchedDisplay
        if (!disposed && !updating && mode == HudDisplayOptions.MODE_CUSTOM) scheduleSaveCustom(pure, text)
    }.apply {
        layout.styleOptionPanel()
        (layout.layoutParams as LinearLayout.LayoutParams).apply {
            topMargin = 0
            bottomMargin = 0
        }
        val mode = if (pure) state.pureMusicDisplay else state.unmatchedDisplay
        visibility = if (mode == HudDisplayOptions.MODE_CUSTOM) View.VISIBLE else View.GONE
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
            toggle?.render(next.enabled, !disposed)
            updateStatusNotice(next)
            updateRefreshButton(next)
            updateSourceViews(next)
            // 关键字段没变就完全不碰文本：每秒轮询不再反复触发文字动画，滑动也不会被打断。
            if (decision.updateText) {
                applyKeyTexts(next, animate = decision.animate)
            }
            updateDisplaySettings(next)
            permission.render(next.notificationAccess)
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
        showIconToggle?.render(next.showIcon, !disposed)
        if (HudLyricsPagePolicy.canFillInput(pureDraft, pureCustomInput?.isFocused == true)) {
            pureDisplayOptionView?.setHeaderText(HudDisplayOptions.summary(
                next.pureMusicDisplay,
                next.pureMusicCustom,
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            ).compact())
            pureDisplayOptionView?.setSelectedIndex(displayModes.indexOf(HudDisplayOptions.mode(next.pureMusicDisplay)))
            pureCustomInput?.setVisibleAnimated(next.pureMusicDisplay == HudDisplayOptions.MODE_CUSTOM)
            setInputText(pureCustomInput, next.pureMusicCustom)
        }
        if (HudLyricsPagePolicy.canFillInput(unmatchedDraft, unmatchedCustomInput?.isFocused == true)) {
            unmatchedDisplayOptionView?.setHeaderText(HudDisplayOptions.summary(
                next.unmatchedDisplay,
                next.unmatchedCustom,
                HudDisplayOptions.UNMATCHED_DEFAULT
            ).compact())
            unmatchedDisplayOptionView?.setSelectedIndex(displayModes.indexOf(HudDisplayOptions.mode(next.unmatchedDisplay)))
            unmatchedCustomInput?.setVisibleAnimated(next.unmatchedDisplay == HudDisplayOptions.MODE_CUSTOM)
            setInputText(unmatchedCustomInput, next.unmatchedCustom)
        }
    }

    private fun setInputText(input: InlineInputField?, value: String) {
        if (input == null || input.text == value) return
        input.text = value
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
        refreshButton.setToolAvailable(HudLyricsPagePolicy.isRefreshEnabled(
            current.enabled, current.notificationAccess, isRefreshing))
        val label = if (isRefreshing) HudLyricsPagePolicy.refreshButtonLabel(true) else "刷新 HUD 连接"
        if (refreshLabel.text.toString() != label) refreshLabel.text = label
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
            HudLyricSources.label(current.preferredSource) + " · " + HudLyricsPagePolicy.speedTestButtonLabel(isTestingSpeed)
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
            val message = HudLyricsPagePolicy.refreshResultMessage(latest)
            logAction("hud", "refresh_feedback",
                "running=${latest.running} connected=${latest.dsiConnected} access=${latest.notificationAccess} error=${latest.lastError.isNotBlank()}",
                if (message.failure) DiagnosticResult.FAILURE else DiagnosticResult.SUCCESS)
            if (message.failure) activity.showError(message.text) else activity.showMessage(message.text)
        }
    }

    private fun updateStatusNotice(state: HudState) {
        notice.render(when {
            !state.enabled -> "已关闭"
            !state.notificationAccess -> "需授权"
            state.lyricState == "native" || state.lyricState == "bluetooth" -> "已避让"
            state.lyricState == "error" || state.lyricState == "blocked" -> "异常"
            state.focusGranted -> "推送中"
            state.running -> if (state.songTitle.isBlank()) "等待播放" else "运行中"
            else -> "启动中"
        })
    }

    private fun updateNowPlayingViews(state: HudState, animate: Boolean) {
        if (state.songTitle.isBlank()) {
            applyText(songTitleView, "尚未检测到正在播放的音乐", animate, slideDp = 5f)
            nowPlaying?.setVisibilityAnimated(false)
            previewTitle?.setTextImmediate("尚未检测到正在播放的音乐")
            previewMeta?.setTextImmediate("打开音乐播放器后自动同步至 HUD")
        } else {
            applyText(songTitleView, state.songTitle, animate, slideDp = 5f)
            val app = state.appLabel.ifBlank { state.packageName }
            val meta = listOfNotNull(
                state.artist.takeIf { it.isNotBlank() },
                app.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            applyText(nowPlaying, meta, animate)
            nowPlaying?.setVisibilityAnimated(meta.isNotBlank())
            previewTitle?.setTextImmediate(state.songTitle)
            previewMeta?.setTextImmediate(meta.ifBlank { "正在读取曲目信息" })
        }

        if (state.currentLyric.isNotBlank()) {
            // 歌词换句属于关键文本更新，但不动画，避免逐句闪烁。
            applyText(currentLyricView, state.currentLyric, animate, slideDp = 8f)
            val upcoming = listOf(state.nextLyric, state.next2Lyric).filter { it.isNotBlank() }.joinToString("\n")
            applyText(nextLyricsView, upcoming, animate, slideDp = 4f)
            nextLyricsView?.setVisibilityAnimated(upcoming.isNotBlank())
            val source = HudStatusPolicy.sourceChipLabel(state.cached, state.matchSource, state.lyricsMessage)
            lyricSourceChip?.updateBadge(source.compact(14), BadgeTone.SUCCESS)
            previewBadge?.updateBadge(source.compact(14), BadgeTone.SUCCESS)
            previewLyric?.setTextImmediate(state.currentLyric)
        } else {
            val fallbackLine = lyricHeadlineFallback(state)
            applyText(currentLyricView, fallbackLine, animate, slideDp = 5f)
            previewLyric?.setTextImmediate(fallbackLine)
            previewBadge?.updateBadge(when {
                !state.enabled -> "已关闭"
                !state.notificationAccess -> "需授权"
                state.lyricState == "native" || state.lyricState == "bluetooth" -> "已避让"
                state.lyricState == "searching" -> "匹配中"
                else -> "待机"
            }, if (state.enabled && state.notificationAccess) BadgeTone.ACTIVE else BadgeTone.NEUTRAL)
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
        optionView?.setHeaderText(HudDisplayOptions.summary(HudDisplayOptions.MODE_CUSTOM, text, defaultText).compact())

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
        logAction("hud", "placeholder_save", "pure=$pureMusic mode=$mode",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE)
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
        private val displayModes = arrayOf(
            HudDisplayOptions.MODE_DEFAULT,
            HudDisplayOptions.MODE_TITLE,
            HudDisplayOptions.MODE_CUSTOM,
            HudDisplayOptions.MODE_OFF
        )
    }
}

object HudLyricsPagePolicy {
    internal fun tabOffsetDp(from: MediaTab, to: MediaTab) = 16f * to.ordinal.compareTo(from.ordinal)

    internal fun canFillInput(draft: String?, focused: Boolean) = draft == null && !focused

    fun isRefreshEnabled(
        enabled: Boolean,
        notificationAccess: Boolean,
        refreshing: Boolean
    ): Boolean = enabled && notificationAccess && !refreshing

    fun refreshButtonLabel(refreshing: Boolean): String =
        if (refreshing) "刷新中…" else "刷新"

    data class RefreshResultMessage(val text: String, val failure: Boolean)

    fun refreshResultMessage(state: HudState): RefreshResultMessage = when {
        state.lastError.isNotBlank() -> RefreshResultMessage("刷新失败：${state.lastError}", true)
        !state.enabled -> RefreshResultMessage("刷新未完成：HUD 歌词桥已关闭。", true)
        !state.notificationAccess -> RefreshResultMessage("刷新未完成：尚未允许媒体读取权限。", true)
        state.lyricState == "error" || state.lyricState == "blocked" -> RefreshResultMessage(
            "刷新已触发，但当前歌词暂不可用：${state.lyricsMessage.ifBlank { "请稍后重试。" }}", true
        )
        !state.running -> RefreshResultMessage("刷新未完成，HUD 歌词服务尚未运行。", true)
        state.lyricState == "native" || state.lyricState == "bluetooth" ->
            RefreshResultMessage("已请求刷新，当前正在避让原生歌词或蓝牙播放。", false)
        state.songTitle.isBlank() -> RefreshResultMessage("已请求刷新，当前没有正在播放的音乐。", false)
        !state.dsiConnected -> RefreshResultMessage("已请求刷新，HUD 通道尚未连接。", true)
        state.lyricState == "searching" -> RefreshResultMessage("HUD 通道已连接，正在匹配歌词。", false)
        else -> RefreshResultMessage("已请求刷新，当前 HUD 通道已连接。", false)
    }

    /** 兼容纯逻辑调用方，页面实际反馈使用带完整状态的重载。 */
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
