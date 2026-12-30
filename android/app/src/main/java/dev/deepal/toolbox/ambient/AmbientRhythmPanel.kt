package dev.deepal.toolbox.ambient

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.hud.HudLyricsSettings
import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.ui.layout.PanePolicy
import kotlin.math.ceil

/** 开关、节拍预览与设置共用一个控制器，布局重排不重新申请权限。 */
class AmbientRhythmPanel(
    private var context: Context,
    private val host: Host
) {
    interface Host {
        fun showMessage(message: String)
        fun showError(message: String)
        fun requestAudioPermission(onResult: (Boolean) -> Unit)
        fun openAppSettings()
        fun onOptionExpanded()
    }

    private val appContext = context.applicationContext
    private var disposed = false
    private var permissionDeniedOnce = false
    private var advancedExpanded = false
    private var state = AmbientRhythmSettings.state(appContext)
    private var lastSnapshot: PageRefreshSnapshot? = null

    private lateinit var size: PanePolicy.Size
    private lateinit var effectSummary: MaterialTextView
    private lateinit var toggle: MaterialSwitch
    private var previewView: AmbientRhythmPreviewView? = null
    private lateinit var effects: PresetGrid
    private lateinit var colors: PresetGrid
    private lateinit var albumPermissionBanner: View
    private lateinit var advancedHeader: LinearLayout
    private lateinit var advancedSummaryView: MaterialTextView
    private lateinit var advancedBody: DisclosureDetails
    private lateinit var sources: LinearLayout
    private lateinit var microphone: ToolStateSwitch
    private lateinit var takeOver: ToolStateSwitch
    private lateinit var grantPermissionButton: View
    private lateinit var openSettingsButton: View
    private var statusView: MaterialTextView? = null
    private var errorView: MaterialTextView? = null

    internal fun rebind(next: Context, widthDp: Float): View {
        previewView?.dispose()
        context = next
        lastSnapshot = null
        size = context.toolSize(widthDp)
        state = AmbientRhythmSettings.state(appContext)
        val root = context.twoPanePageRoot(
            widthDp, mediaPreview = true, groupedActions = true,
            focusContent = ::buildPreview, supportingContent = ::buildOptions
        )
        render()
        return root
    }

    fun refresh() {
        if (disposed) return
        state = AmbientRhythmSettings.state(appContext)
        render()
    }

    fun collapseOptions() {
        if (advancedExpanded) {
            setAdvancedExpanded(false, notifyHost = false)
        }
    }

    fun dispose() {
        disposed = true
        previewView?.dispose()
    }

    private fun buildPreview(focus: LinearLayout) {
        val heading = context.caption("氛围灯音乐律动", 16f, context.colorOf(R.color.ambient_chamber_title), true)
        effectSummary = context.caption("", 14f, context.colorOf(R.color.ambient_chamber_detail))
        fun tint(on: Int, off: Int) = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(on, off))
        toggle = MaterialSwitch(context).apply {
            val blue = context.colorOf(R.color.ambient_chamber_switch_active)
            val navy = context.colorOf(R.color.ambient_chamber_switch_on_active)
            minHeight = 0
            minimumHeight = 0
            trackTintList = tint(blue, context.colorOf(R.color.ambient_chamber_switch_track))
            trackDecorationTintList = tint(blue, context.colorOf(R.color.ambient_chamber_switch_outline))
            thumbTintList = tint(navy, context.colorOf(R.color.ambient_chamber_switch_thumb))
            thumbIconTintList = ColorStateList.valueOf(blue)
            thumbIconDrawable = null
        }
        val group = context.cardColumn()
        val row = context.addToolRow(group, heading, effectSummary, toggle = toggle) {
            onToggle(!state.enabled)
        }
        row.background = null
        row.updateTapShape(context.face(android.graphics.Color.TRANSPARENT, 32f, 32f, 0f, 0f))
        row.minimumHeight = context.toolPx(78f)
        row.setPadding(context.toolPx(18f), context.toolPx(8f), context.toolPx(18f), context.toolPx(8f))
        val compact = size == PanePolicy.Size.SHORT && context.resources.configuration.fontScale <= 1.2f
        previewView = AmbientRhythmPreviewView(context, group, compact)
        // allow-bare-pane: 预览本身绘制整张纯平圆角暗槽卡。
        focus.addView(previewView)
    }

    private fun buildOptions(content: LinearLayout) {
        val wide = size == PanePolicy.Size.WIDE
        val cardPadH = context.toolPx(16f)
        val cardPadV = context.toolPx(if (wide) 16f else 13f)
        val segGap = context.toolPx(4f)
        val group = context.toolGroup(content)
        fun heading(title: String) = context.caption(title, 13.5f, context.colorOf(R.color.tool_muted), true).apply {
            minimumHeight = context.toolPx(20f)
            gravity = Gravity.CENTER_VERTICAL
        }
        val effectSlice = context.cardColumn().apply {
            background = context.face(context.colorOf(R.color.tool_panel), 30f, 30f, 8f, 8f)
            setPadding(cardPadH, cardPadV, cardPadH, cardPadV)
            addView(heading("律动效果"))
            effects = PresetGrid(context, AmbientEffectPreset.entries.map { it.label }, size, true) {
                handleEffectPresetSelected(AmbientEffectPreset.entries[it])
            }
            addView(effects, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(10f) })
        }
        group.addView(effectSlice, LinearLayout.LayoutParams(-1, -2))

        val colorSlice = context.cardColumn().apply {
            background = context.face(context.colorOf(R.color.tool_panel), 8f, 8f, 8f, 8f)
            setPadding(cardPadH, cardPadV, cardPadH, cardPadV)
            addView(heading("灯光颜色"))
            colors = PresetGrid(context, AmbientColorPreset.entries.map { it.label }, size, false) {
                handleColorPresetSelected(AmbientColorPreset.entries[it])
            }
            addView(colors, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(10f) })
            albumPermissionBanner = context.toolNotice("专辑封面色需要媒体读取权限。未允许时回退到原车色。")
            addView(albumPermissionBanner, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(10f) })
        }
        group.addView(colorSlice, LinearLayout.LayoutParams(-1, -2).apply { topMargin = segGap })

        advancedHeader = buildAdvancedHeader()
        group.addView(advancedHeader, LinearLayout.LayoutParams(-1, -2).apply { topMargin = segGap })
        advancedBody = DisclosureDetails(context, last = true)
        sources = context.toolGroup(advancedBody)
        microphone = ToolStateSwitch(sources, "使用车内麦克风",
            if (size == PanePolicy.Size.SHORT) null else "关闭时使用系统混音", glyph = Glyph.MUSIC) {
            handleAudioSourceSelected(if (state.audioSourceMode == AmbientAudioSourceMode.CABIN_MIC)
                AmbientAudioSourceMode.SYSTEM_MIX else AmbientAudioSourceMode.CABIN_MIC)
        }
        takeOver = ToolStateSwitch(sources, "接管 QQ 音乐原生律动", null, glyph = Glyph.AMBIENT, last = true) {
            onToggleQqTakeOver(!state.takeOverQqMusic)
        }
        for (index in 0 until sources.childCount) {
            val row = sources.getChildAt(index)
            val top = if (index == 0) 18f else 8f
            val bottom = if (index == sources.childCount - 1) 18f else 8f
            row.background = context.face(context.colorOf(R.color.tool_low), top, top, bottom, bottom)
            row.updateTapShape()
        }
        grantPermissionButton = context.toolButton("允许音频节拍权限（录音权限）", Glyph.MUSIC, ButtonStyle.FILLED) {
            requestPermissionAndStartIfNeeded(autoEnableOnGrant = false)
        }
        context.addCardInset(advancedBody, grantPermissionButton)
        openSettingsButton = context.toolButton("前往系统应用设置开启权限", Glyph.TUNE, ButtonStyle.OUTLINED) {
            host.openAppSettings()
        }
        context.addCardInset(advancedBody, openSettingsButton)
        context.addCardInset(advancedBody, context.toolNotice(
            "仅分析节拍，关闭麦克风即使用系统混音。无音源时自动呼吸，原车关灯时待机。接管 QQ 音乐前建议关闭原厂律动。"))
        statusView = context.caption("", 14f, context.colorOf(R.color.tool_muted)).apply {
            setTextIsSelectable(true)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        context.addCardInset(advancedBody, statusView!!)
        group.addView(advancedBody, LinearLayout.LayoutParams(-1, -2).apply { topMargin = segGap })
        advancedBody.bind(advancedHeader, advancedExpanded)
        errorView = errorBanner(context).apply { setTextIsSelectable(true) }
        content.addView(errorView!!, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(12f) })
    }

    private fun buildAdvancedHeader(): LinearLayout {
        advancedSummaryView = context.caption("", 14f, context.colorOf(R.color.tool_muted))
        val row = context.buildToolRow(
            context.caption("高级设置", 16f, context.colorOf(R.color.tool_ink), true),
            advancedSummaryView, Glyph.TUNE, first = false, last = true) {
            if (!disposed) setAdvancedExpanded(!advancedExpanded, true)
        } as LinearLayout
        row.minimumHeight = context.toolPx(68f)
        return row
    }

    private fun setAdvancedExpanded(expanded: Boolean, notifyHost: Boolean) {
        val target = when {
            !expanded -> advancedHeader
            advancedExpanded && permissionDeniedOnce && !notifyHost -> openSettingsButton
            else -> sources
        }
        advancedExpanded = expanded
        advancedBody.setExpanded(expanded)
        if (advancedHeader.isShown) revealAdvancedRows(advancedBody.parent as LinearLayout, expanded, target)
        if (expanded && notifyHost) host.onOptionExpanded()
    }

    private fun revealAdvancedRows(panel: LinearLayout, expanded: Boolean, target: View) {
        panel.doOnPreDraw {
            if (disposed || !panel.isShown || panel !== advancedBody.parent ||
                advancedExpanded != expanded || !target.isShown) return@doOnPreDraw
            // 局部高度过渡期间，ScrollView 会把超出当前内容高度的目标截短。
            val ready = if (expanded) advancedBody.height >= target.bottom else advancedBody.visibility == View.GONE
            if (!ready) {
                revealAdvancedRows(panel, expanded, target)
                return@doOnPreDraw
            }
            val scroll = generateSequence(panel.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull()
                ?: return@doOnPreDraw
            val bounds = Rect(0, 0, target.width, target.height)
            scroll.offsetDescendantRectToMyCoords(target, bounds)
            val headerBounds = Rect(0, 0, advancedHeader.width, advancedHeader.height)
            scroll.offsetDescendantRectToMyCoords(advancedHeader, headerBounds)
            val y = advancedScrollTop(scroll.scrollY, scroll.height, headerBounds.top, bounds.top, bounds.bottom)
            if (ToolboxMotion.isMotionEnabled(context)) scroll.smoothScrollTo(0, y) else scroll.scrollTo(0, y)
            logAction("ambient", "advanced", "expanded=$expanded fits=${bounds.height() <= scroll.height}",
                DiagnosticResult.SUCCESS)
        }
    }

    private fun render() {
        if (disposed) return
        val hasPerm = AmbientRhythmSettings.hasRecordAudioPermission(appContext)
        if (hasPerm) permissionDeniedOnce = false
        val hasNotifAccess = HudLyricsSettings.notificationAccess(appContext)

        val snapshot = PageRefreshSnapshot(
            trackKey = "${state.effectPreset.id}|${state.colorPreset.id}|${state.audioSourceModeId}|${state.takeOverQqMusic}",
            playState = listOf(
                state.enabled,
                hasPerm, permissionDeniedOnce,
                hasNotifAccess,
                state.lastAlbumColorActive,
                state.running,
                AmbientRhythmService.isRunning,
                state.lastOutcome
            ).joinToString("|"),
            matchState = listOf(state.lastYieldReason, state.lastError, state.lastCarModel).joinToString("|"),
            textKey = "",
            progress = "${state.lastBright}|${state.lastColor}"
        )
        val decision = PageRefreshPolicy.compare(lastSnapshot, snapshot)
        lastSnapshot = snapshot
        if (!decision.updateText && !decision.updateProgress) return
        if (toggle.isChecked != state.enabled) {
            toggle.isChecked = state.enabled
            toggle.thumbIconDrawable = if (state.enabled) Glyph.OK.drawable(context, context.colorOf(R.color.ambient_chamber_switch_active), 16) else null
        }
        microphone.render(state.audioSourceMode == AmbientAudioSourceMode.CABIN_MIC, true)
        takeOver.render(state.takeOverQqMusic, true)
        effects.select(state.effectPreset.ordinal)
        colors.select(state.colorPreset.ordinal)

        val liveMirror = state.enabled &&
            (state.running || AmbientRhythmService.isRunning) &&
            (state.lastOutcome == AmbientRhythmSettings.OUTCOME_ACTIVE ||
                state.lastOutcome == AmbientRhythmSettings.OUTCOME_FALLBACK ||
                state.lastOutcome == AmbientRhythmSettings.OUTCOME_PREVIEW) &&
            state.lastBright > 0
        previewView?.bind(
            effect = state.effectPreset,
            color = state.colorPreset,
            liveActive = liveMirror,
            liveBright = state.lastBright,
            liveColor = state.lastColor
        )

        val showAlbumNotice = state.colorPreset == AmbientColorPreset.ALBUM_COVER && !hasNotifAccess
        albumPermissionBanner.visibility = if (showAlbumNotice) View.VISIBLE else View.GONE
        val source = state.audioSourceMode.shortLabel + if (state.takeOverQqMusic) " · 接管 QQ 音乐" else ""
        if (advancedSummaryView.text.toString() != source) advancedSummaryView.text = source
        grantPermissionButton.visibility = if (hasPerm) View.GONE else View.VISIBLE
        openSettingsButton.visibility = if (!hasPerm && permissionDeniedOnce) View.VISIBLE else View.GONE

        val badgeSpec = AmbientRhythmPolicy.badgeFor(
            state = state,
            hasAudioPermission = hasPerm,
            serviceRunning = AmbientRhythmService.isRunning
        )
        val summary = state.effectPreset.label + " · " + when {
            !hasPerm -> "需录音权限"
            else -> badgeSpec.label
        }
        if (effectSummary.text.toString() != summary) effectSummary.text = summary

        val nextText = AmbientRhythmPolicy.statusSummary(
            state = state,
            hasAudioPermission = hasPerm,
            serviceRunning = AmbientRhythmService.isRunning,
            hasNotificationAccess = hasNotifAccess
        )
        statusView?.let {
            if (decision.animate) {
                it.setTextAnimated(nextText)
            } else {
                it.setTextImmediate(nextText)
            }
        }
        val showErr = state.lastError.isNotBlank() && state.lastOutcome == AmbientRhythmSettings.OUTCOME_ERROR
        errorView?.text = state.lastError
        errorView?.setVisibilityAnimated(showErr)
    }

    private fun onToggle(value: Boolean) {
        if (disposed) return
        if (!value) {
            AmbientRhythmSettings.writeEnabled(appContext, false)
            AmbientRhythmService.stop(appContext)
            logAction("ambient", "toggle", "用户关闭氛围灯音乐律动", DiagnosticResult.SUCCESS)
            host.showMessage("已关闭氛围灯音乐律动，正在恢复原车灯光。")
            refresh()
            return
        }
        if (!AmbientRhythmSettings.hasRecordAudioPermission(appContext)) {
            revertToggle()
            requestPermissionAndStartIfNeeded(autoEnableOnGrant = true)
            return
        }
        enableAndStart()
    }

    private fun enableAndStart() {
        if (!AmbientRhythmSettings.writeEnabled(appContext, true)) {
            revertToggle()
            host.showError("氛围灯设置没能保存，请重试。")
            return
        }
        if (!AmbientRhythmService.start(appContext)) {
            AmbientRhythmSettings.writeEnabled(appContext, false)
            revertToggle()
            host.showError("未能启动氛围灯音乐律动服务，请检查通知或后台限制。")
            return
        }
        logAction("ambient", "toggle", "用户开启氛围灯音乐律动", DiagnosticResult.SUCCESS)
        host.showMessage("已开启氛围灯音乐律动。")
        refresh()
    }

    private fun requestPermissionAndStartIfNeeded(autoEnableOnGrant: Boolean) {
        logAction("ambient", "permission", "申请音频节拍权限（RECORD_AUDIO）", DiagnosticResult.START)
        host.requestAudioPermission { granted ->
            if (disposed) return@requestAudioPermission
            if (granted) {
                permissionDeniedOnce = false
                logAction("ambient", "permission", "已允许音频节拍权限", DiagnosticResult.SUCCESS)
                if (autoEnableOnGrant) {
                    enableAndStart()
                } else {
                    host.showMessage("已允许音频节拍权限，现在可开启氛围灯音乐律动。")
                    refresh()
                }
            } else {
                permissionDeniedOnce = true
                logAction("ambient", "permission", "用户未允许音频节拍权限", DiagnosticResult.FAILURE)
                setAdvancedExpanded(true, notifyHost = false)
                host.showError("需要允许录音权限用于分析音频节拍；若不再弹窗，请点「前往系统应用设置开启权限」。")
                refresh()
            }
        }
    }

    private fun handleEffectPresetSelected(effect: AmbientEffectPreset) {
        if (disposed) return
        if (effect == state.effectPreset) return
        if (!AmbientRhythmSettings.writePreset(appContext, effect, state.colorPreset)) {
            host.showError("律动效果没能保存，请重试。")
            refresh()
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        logAction("ambient", "preset", "effect=${effect.id}", DiagnosticResult.SUCCESS)
        host.showMessage("已切换律动效果：${effect.label}")
        refresh()
    }

    private fun handleColorPresetSelected(color: AmbientColorPreset) {
        if (disposed) return
        if (color == state.colorPreset) return
        if (!AmbientRhythmSettings.writePreset(appContext, state.effectPreset, color)) {
            host.showError("灯光颜色没能保存，请重试。")
            refresh()
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        logAction("ambient", "preset", "color=${color.id}", DiagnosticResult.SUCCESS)
        val tip = if (color == AmbientColorPreset.ALBUM_COVER &&
            !HudLyricsSettings.notificationAccess(appContext)
        ) {
            "已切换为「专辑封面色」：请开启通知使用权以读取歌曲封面。"
        } else {
            "已切换灯光颜色：${color.label}"
        }
        host.showMessage(tip)
        refresh()
    }

    private fun handleAudioSourceSelected(mode: AmbientAudioSourceMode) {
        if (disposed) return
        if (mode == state.audioSourceMode) return
        if (!AmbientRhythmSettings.writeAudioSourceModeId(appContext, mode.id)) {
            host.showError("采集音源没能保存，请重试。")
            refresh()
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        logAction("ambient", "preset", "mode=${mode.id}", DiagnosticResult.SUCCESS)
        host.showMessage(
            if (mode == AmbientAudioSourceMode.CABIN_MIC) {
                "已切换采集音源：车内麦克风（已开启抗胎噪滤波；通话与语音交互时自动让麦）"
            } else {
                "已切换采集音源：系统混音"
            }
        )
        refresh()
    }

    private fun onToggleQqTakeOver(value: Boolean) {
        if (disposed) return
        if (!AmbientRhythmSettings.writeTakeOverQqMusic(appContext, value)) {
            host.showError("接管 QQ 音乐设置没能保存，请重试。")
            refresh()
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        logAction("ambient", "preset", "takeover=${value}", DiagnosticResult.SUCCESS)
        host.showMessage(
            if (value) "已开启「接管 QQ 音乐」：建议顺手关闭车机原厂音乐律动防闪烁冲突。"
            else "已恢复自动避让车机 QQ 音乐。"
        )
        refresh()
    }

    private fun revertToggle() {
        toggle.isChecked = false
        toggle.thumbIconDrawable = null
    }

}

/** 能同时看到标题和操作时保留标题。高度极小时优先显示音源和接管，仍可手动滚动。 */
internal fun advancedScrollTop(current: Int, height: Int, header: Int, top: Int, bottom: Int): Int {
    val start = if (bottom - header <= height) header else top
    return current.coerceAtLeast(bottom - height).coerceAtMost(start).coerceAtLeast(0)
}

internal fun presetColumns(count: Int, short: Boolean, available: Int, item: Int, gap: Int): Int = when {
    (count == 3 || short) && available >= count * item + (count - 1) * gap -> count
    count == 4 && available >= 2 * item + gap -> 2
    else -> 1
}

/** 只在容得下最长标签（含勾选图标）时增加列数。按钮收发的仍是原枚举索引。 */
private class PresetGrid(
    context: Context, labels: List<String>, private val size: PanePolicy.Size,
    private val effect: Boolean, action: (Int) -> Unit
) : LinearLayout(context) {
    private val gap = context.toolPx(if (effect) 6f else 3f)
    private val inset = context.toolPx(3f)
    private val iconSize = context.toolPx(19f)
    private val iconGap = context.toolPx(5f)
    private val fill = context.colorOf(R.color.tool_container_surface)
    private val activeFill = context.colorOf(R.color.home_m3e_primary)
    private val ink = context.colorOf(R.color.tool_muted)
    private val activeInk = context.colorOf(R.color.home_m3e_on_primary)
    private val captions = labels.map {
        context.caption(it, 14f, ink, true).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
    private val checks = labels.map {
        ImageView(context).apply {
            setImageDrawable(Glyph.OK.drawable(context, activeInk, 19))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = GONE
        }
    }
    private val layers = List(labels.size) { mutableListOf<GradientDrawable>() }
    private val progress = FloatArray(labels.size)
    private var animator: ValueAnimator? = null
    private var columns = 0
    private val buttons = labels.mapIndexed { index, label ->
        LinearLayout(context).apply {
            isBaselineAligned = false
            gravity = Gravity.CENTER
            contentDescription = label
            val shape = context.face(fill, 28f)
            background = shape
            tap { action(index) }
            layers[index].add(shape)
            updateTapShape(shape, layers[index])
            minimumHeight = context.toolPx(if (size == PanePolicy.Size.WIDE) 56f else 48f)
            setPadding(inset, 0, inset, 0)
            addView(checks[index], LayoutParams(iconSize, iconSize).apply { marginEnd = iconGap })
            addView(captions[index])
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                @Suppress("DEPRECATION")
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.RadioButton"
                    info.isCheckable = true
                    info.isChecked = host.isSelected
                }
            }
        }
    }
    private var selected = -1
    init { orientation = VERTICAL }

    fun select(index: Int) {
        if (selected == index) return
        val animate = selected >= 0 && isLaidOut && isAttachedToWindow && ToolboxMotion.isMotionEnabled(context)
        animator?.cancel()
        animator = null
        selected = index
        buttons.forEachIndexed { i, button ->
            val chosen = index == i
            button.isSelected = chosen
            val check = checks[i]
            check.animate().cancel()
            check.visibility = if (chosen) VISIBLE else GONE
            check.alpha = 1f
            if (chosen && animate) check.crossfadeIn(180L, fromScale = 1f)
            if (!animate) paintButton(i, if (chosen) 1f else 0f)
        }
        if (!animate) return
        // 快速连点从当前颜色和圆角续播，避免旧动画结束时覆盖新选择。
        val from = progress.copyOf()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = ToolboxMotion.EMPHASIZED_DECELERATE
            addUpdateListener {
                for (i in from.indices) {
                    val target = if (i == index) 1f else 0f
                    if (from[i] != target) paintButton(i, from[i] + (target - from[i]) * it.animatedFraction)
                }
            }
            start()
        }
    }

    private fun paintButton(i: Int, amount: Float) {
        progress[i] = amount
        captions[i].setTextColor(ColorUtils.blendARGB(ink, activeInk, amount))
        val shapes = layers[i]
        shapes.first().setColor(ColorUtils.blendARGB(fill, activeFill, amount))
        val density = resources.displayMetrics.density
        val inner = (if (effect) 16f + 12f * amount else 10f + 18f * amount) * density
        val start = if (!effect && i == 0) 28f * density else inner
        val end = if (!effect && i == buttons.lastIndex) 28f * density else inner
        val radii = if (columns == 1) {
            floatArrayOf(start, start, start, start, end, end, end, end)
        } else {
            floatArrayOf(start, start, end, end, end, end, start, start)
        }
        shapes.forEach { it.cornerRadii = radii }
        buttons[i].invalidateOutline()
    }

    override fun onDetachedFromWindow() {
        animator?.end()
        animator = null
        checks.forEach {
            it.animate().cancel()
            it.alpha = 1f
        }
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val required = captions.maxOf { ceil(it.paint.measureText(it.text.toString())).toInt() } +
            iconSize + iconGap + 2 * inset
        val next = presetColumns(buttons.size, size == PanePolicy.Size.SHORT,
            MeasureSpec.getSize(widthMeasureSpec), required, gap)
        if (columns != next) {
            columns = next
            if (!effect) buttons.indices.forEach { paintButton(it, progress[it]) }
            buttons.forEach { (it.parent as? LinearLayout)?.removeView(it) }
            removeAllViews()
            buttons.chunked(columns).forEachIndexed { j, items ->
                val line = LinearLayout(context).apply { isBaselineAligned = false }
                items.forEachIndexed { k, item ->
                    line.addView(item, LayoutParams(0, -2, 1f).apply { if (k > 0) marginStart = gap })
                }
                addView(line, LayoutParams(-1, -2).apply { if (j > 0) topMargin = gap })
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
