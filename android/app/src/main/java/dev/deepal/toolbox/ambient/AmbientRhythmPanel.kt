package dev.deepal.toolbox.ambient

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.hud.HudLyricsSettings
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.PageRefreshPolicy
import dev.deepal.toolbox.ui.PageRefreshSnapshot
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.twoPanePageRoot
import dev.deepal.toolbox.ui.caption
import dev.deepal.toolbox.ui.addCardInset
import dev.deepal.toolbox.ui.addDivider
import dev.deepal.toolbox.ui.addListRow
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.roundedRipple
import dev.deepal.toolbox.ui.segmentedGroup
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setTextImmediate
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.updateBadge

/**
 * 「媒体增强」页内的「氛围灯音乐律动」独立卡片面板。
 *
 * 遵循 Material Design 3 规范：
 * - 外层采用 Filled Card + 主开关；
 * - 顶部嵌入「实车暗槽光刃」实时效果预览卡（支持未开模拟演示 / 已开实时镜像 / 轻点切换）；
 * - 1. 律动效果：标准 M3 单选 Filter Chip 组（4 项一键直点）；
 * - 2. 灯光颜色：标准 M3 Segmented Button（3 项互斥直点）；
 * - 3. 高级设置：标准 M3 分隔线 + 默认折叠双行列表项（收纳「采集音源」与「接管 QQ 音乐」）。
 */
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
    private var updating = false
    private var permissionDeniedOnce = false
    private var advancedExpanded = false
    private var state = AmbientRhythmSettings.state(appContext)
    private var lastSnapshot: PageRefreshSnapshot? = null

    private var chip: MaterialTextView? = null
    private var toggle: MaterialSwitch? = null
    private var previewView: AmbientRhythmPreviewView? = null
    private var effectChipGroup: ChipGroup? = null
    private val effectChipIds = linkedMapOf<AmbientEffectPreset, Int>()
    private var colorSegmentGroup: MaterialButtonToggleGroup? = null
    private val colorSegmentButtonIds = linkedMapOf<AmbientColorPreset, Int>()
    private var albumPermissionBanner: MaterialTextView? = null
    private var advancedSummaryView: MaterialTextView? = null
    private var advancedChevronView: ImageView? = null
    private var advancedBodyContainer: LinearLayout? = null
    private var audioSourceSegmentGroup: MaterialButtonToggleGroup? = null
    private val audioSourceButtonIds = linkedMapOf<AmbientAudioSourceMode, Int>()
    private var qqTakeOverToggle: MaterialSwitch? = null
    private var grantPermissionButton: MaterialButton? = null
    private var openSettingsButton: MaterialButton? = null
    private var statusView: MaterialTextView? = null
    private var errorView: MaterialTextView? = null

    internal fun rebind(next: Context, widthDp: Float): View {
        previewView?.dispose()
        context = next
        lastSnapshot = null
        val root = context.twoPanePageRoot(
            widthDp, mediaPreview = true, focusContent = ::buildPreview, supportingContent = ::buildOptions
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
        val content = context.column(14)
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(56f)
        }
        val heading = context.column(0).apply {
            addView(context.caption("氛围灯音乐律动", 18f, Color.WHITE, true))
            chip = context.statusBadge("已关闭", BadgeTone.NEUTRAL)
            context.addSpace(this, 5)
            addView(chip)
        }
        row.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        toggle = context.materialSwitch("", state.enabled) { onToggle(it) }.apply {
            contentDescription = "开启或关闭氛围灯音乐律动"
            minimumHeight = context.dp(48f)
        }
        row.addView(toggle)
        row.setOnClickListener { toggle?.performClick() }
        row.isFocusable = false
        row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        content.addView(row)
        previewView = AmbientRhythmPreviewView(context)
        context.addCardInset(content, previewView!!)
        context.addCardInset(content, context.caption("仅分析节拍，无音源自动呼吸，原车关灯自动待机", 13f, 0xffdce5ff.toInt()))
        focus.addView(context.card(content, CardStyle.FILLED).apply {
            setCardBackgroundColor(0xff111b32.toInt())
            radius = context.dp(26f).toFloat()
        })
    }

    private fun buildOptions(content: LinearLayout) {
        // 1. 律动效果（标准 M3 单选 Filter Chip 组）
        context.addSpace(content, 4)
        context.addCardInset(
            content,
            context.text("律动效果", TextStyles.TitleSmall, TextTone.SECONDARY)
        )
        effectChipGroup = buildEffectChipGroup()
        context.addCardInset(content, effectChipGroup!!)

        // 2. 灯光颜色（标准 M3 三项分段按钮）
        context.addSpace(content, 4)
        context.addCardInset(
            content,
            context.text("灯光颜色", TextStyles.TitleSmall, TextTone.SECONDARY)
        )
        val colorPresets = AmbientColorPreset.entries
        val colorGroup = context.segmentedGroup(
            options = colorPresets.map { it.label },
            selectedIndex = colorPresets.indexOf(state.colorPreset).coerceAtLeast(0)
        ) { idx ->
            val selected = colorPresets.getOrNull(idx) ?: return@segmentedGroup
            handleColorPresetSelected(selected)
        }.apply {
            contentDescription = "选择氛围灯灯光颜色模式"
        }
        colorPresets.forEachIndexed { index, preset ->
            val child = colorGroup.getChildAt(index)
            if (child is MaterialButton) {
                child.setPadding(context.dp(4f), context.dp(6f), context.dp(4f), context.dp(6f))
                child.maxLines = 3
                colorSegmentButtonIds[preset] = child.id
            }
        }
        colorSegmentGroup = colorGroup
        context.addCardInset(content, colorGroup)

        // 专辑封面色未授权「通知使用权」时的 M3 轻量提醒条
        albumPermissionBanner = context.text(
            "需授权",
            TextStyles.BodySmall,
            TextTone.PRIMARY
        ).apply {
            contentDescription = "请在「媒体读取权限」中开启通知使用权以读取歌曲封面，未授权时自动回退原车色。"
            setTextColor(context.colorOf(R.color.deepal_on_warning_container))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = context.dp(12f).toFloat()
                setColor(context.colorOf(R.color.deepal_warning_container))
            }
            setPadding(context.dp(12f), context.dp(9f), context.dp(12f), context.dp(9f))
            visibility = View.GONE
        }
        context.addCardInset(content, albumPermissionBanner!!)
        albumPermissionBanner!!.layoutParams = (albumPermissionBanner!!.layoutParams as LinearLayout.LayoutParams).apply {
            width = LinearLayout.LayoutParams.WRAP_CONTENT
        }

        // 录音权限引导按钮（仅缺权限时显示）
        grantPermissionButton = context.button("允许音频节拍权限（录音权限）", style = ButtonStyle.FILLED) {
            requestPermissionAndStartIfNeeded(autoEnableOnGrant = false)
        }
        context.addCardInset(content, grantPermissionButton!!)

        openSettingsButton = context.button("前往系统应用设置开启权限", style = ButtonStyle.OUTLINED) {
            host.openAppSettings()
        }.apply { visibility = View.GONE }
        context.addCardInset(content, openSettingsButton!!)

        // 3. 默认折叠的「高级设置」（标准 M3 分隔线 + 双行可展开列表项，无嵌套方框）
        context.addDivider(content, verticalMarginDp = 12)
        content.addView(buildAdvancedHeaderRow())

        val advBody = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        context.addCardInset(
            advBody,
            context.text("采集音源", TextStyles.TitleSmall, TextTone.SECONDARY)
        )
        val audioSources = AmbientAudioSourceMode.entries
        val sourceGroup = context.segmentedGroup(
            options = listOf("系统混音（推荐）", "车内麦克风"),
            selectedIndex = audioSources.indexOf(state.audioSourceMode).coerceAtLeast(0)
        ) { idx ->
            val selected = audioSources.getOrNull(idx) ?: return@segmentedGroup
            handleAudioSourceSelected(selected)
        }.apply {
            contentDescription = "选择氛围灯音频采集来源"
        }
        audioSources.forEachIndexed { index, mode ->
            val child = sourceGroup.getChildAt(index)
            if (child != null) audioSourceButtonIds[mode] = child.id
        }
        audioSourceSegmentGroup = sourceGroup
        context.addCardInset(advBody, sourceGroup)

        qqTakeOverToggle = context.materialSwitch("", state.takeOverQqMusic) { value ->
            onToggleQqTakeOver(value)
        }.apply { contentDescription = "切换是否接管车机 QQ 音乐氛围灯" }
        context.addSpace(advBody, 4)
        context.addListRow(
            advBody,
            "接管 QQ 音乐原生律动",
            subtitle = "默认避让 QQ 音乐，开启后建议关闭原厂律动",
            trailing = qqTakeOverToggle
        )
        advancedBodyContainer = advBody
        advBody.visibility = if (advancedExpanded) View.VISIBLE else View.GONE
        advancedChevronView?.rotation = if (advancedExpanded) 180f else 0f
        content.addView(advBody)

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

    }

    private fun buildEffectChipGroup(): ChipGroup {
        val group = object : ChipGroup(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = MeasureSpec.getSize(widthMeasureSpec)
                val half = (available - chipSpacingHorizontal) / 2
                val itemWidth = if (half >= context.dp(136f * resources.configuration.fontScale)) half else available
                for (i in 0 until childCount) getChildAt(i).layoutParams.width = itemWidth
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = context.dp(8f)
            chipSpacingVertical = context.dp(4f)
            contentDescription = "选择氛围灯律动效果"
        }

        val checkedStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        val bgColors = ColorStateList(
            checkedStates,
            intArrayOf(
                context.colorOf(R.color.deepal_secondary_container),
                context.colorOf(R.color.deepal_surface_container_high)
            )
        )
        val textColors = ColorStateList(
            checkedStates,
            intArrayOf(
                context.colorOf(R.color.deepal_on_secondary_container),
                context.colorOf(R.color.deepal_on_surface_variant)
            )
        )
        val strokeColors = ColorStateList(
            checkedStates,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT
            )
        )
        val checkIcon = ContextCompat.getDrawable(context, R.drawable.ic_check)
        val checkTint = ColorStateList.valueOf(context.colorOf(R.color.deepal_on_secondary_container))

        AmbientEffectPreset.entries.forEach { preset ->
            val chipId = View.generateViewId()
            effectChipIds[preset] = chipId
            val filterChip = Chip(context).apply {
                id = chipId
                text = preset.label
                isCheckable = true
                isClickable = true
                isCheckedIconVisible = true
                checkedIcon = checkIcon?.constantState?.newDrawable()?.mutate()
                checkedIconTint = checkTint
                shapeAppearanceModel = shapeAppearanceModel.toBuilder()
                    .setAllCornerSizes(context.dp(20f).toFloat())
                    .build()
                chipStrokeWidth = 0f
                chipStrokeColor = strokeColors
                chipBackgroundColor = bgColors
                setTextColor(textColors)
                chipMinHeight = context.dp(48f).toFloat()
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                text?.let { setPadding(context.dp(8f), context.dp(4f), context.dp(8f), context.dp(4f)) }
                setEnsureMinTouchTargetSize(true)
                ensureAccessibleTouchTarget(context.dp(48f))
            }
            group.addView(filterChip)
        }

        effectChipIds[state.effectPreset]?.let { group.check(it) }
        group.setOnCheckedStateChangeListener { _, checkedIds ->
            if (updating || disposed) return@setOnCheckedStateChangeListener
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val preset = effectChipIds.entries.firstOrNull { it.value == checkedId }?.key ?: return@setOnCheckedStateChangeListener
            handleEffectPresetSelected(preset)
        }
        return group
    }

    private fun buildAdvancedHeaderRow(): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(52f)
            setPadding(context.dp(4f), context.dp(6f), context.dp(4f), context.dp(6f))
            background = context.roundedRipple(Color.TRANSPARENT, cornerDp = 12f)
            isClickable = true
            isFocusable = true
            contentDescription = "展开或收起氛围灯高级设置"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(context.text("高级设置", TextStyles.TitleSmall, TextTone.PRIMARY))
        advancedSummaryView = context.text("", TextStyles.BodySmall, TextTone.SECONDARY).apply {
            setPadding(0, context.dp(2f), 0, 0)
        }
        textCol.addView(advancedSummaryView)
        row.addView(textCol)

        advancedChevronView = ImageView(context).apply {
            setImageResource(R.drawable.ic_expand_more)
            imageTintList = ColorStateList.valueOf(context.colorOf(R.color.deepal_on_surface_variant))
            layoutParams = LinearLayout.LayoutParams(context.dp(22f), context.dp(22f))
        }
        row.addView(advancedChevronView)

        row.setOnClickListener {
            if (disposed) return@setOnClickListener
            setAdvancedExpanded(!advancedExpanded, notifyHost = true)
        }
        return row
    }

    private fun setAdvancedExpanded(expanded: Boolean, notifyHost: Boolean) {
        advancedExpanded = expanded
        advancedBodyContainer?.setVisibilityAnimated(expanded)
        advancedChevronView?.animate()
            ?.rotation(if (expanded) 180f else 0f)
            ?.setDuration(180L)
            ?.start()
        if (expanded && notifyHost) {
            host.onOptionExpanded()
        }
    }

    private fun render() {
        if (disposed) return
        val hasPerm = AmbientRhythmSettings.hasRecordAudioPermission(appContext)
        if (hasPerm) permissionDeniedOnce = false
        val hasNotifAccess = HudLyricsSettings.notificationAccess(appContext)

        updating = true
        try {
            toggle?.isChecked = state.enabled
            qqTakeOverToggle?.isChecked = state.takeOverQqMusic

            val targetEffectId = effectChipIds[state.effectPreset]
            if (targetEffectId != null && effectChipGroup?.checkedChipId != targetEffectId) {
                effectChipGroup?.check(targetEffectId)
            }

            val targetColorId = colorSegmentButtonIds[state.colorPreset]
            if (targetColorId != null && colorSegmentGroup?.checkedButtonId != targetColorId) {
                colorSegmentGroup?.check(targetColorId)
            }

            val targetSourceId = audioSourceButtonIds[state.audioSourceMode]
            if (targetSourceId != null && audioSourceSegmentGroup?.checkedButtonId != targetSourceId) {
                audioSourceSegmentGroup?.check(targetSourceId)
            }
        } finally {
            updating = false
        }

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
        albumPermissionBanner?.setVisibilityAnimated(showAlbumNotice)

        val qqSummary = if (state.takeOverQqMusic) "接管 QQ 音乐" else "不接管 QQ 音乐"
        advancedSummaryView?.text = "${state.audioSourceMode.shortLabel} · $qqSummary"

        grantPermissionButton?.setVisibilityAnimated(!hasPerm)
        openSettingsButton?.setVisibilityAnimated(!hasPerm && permissionDeniedOnce)

        val badgeSpec = AmbientRhythmPolicy.badgeFor(
            state = state,
            hasAudioPermission = hasPerm,
            serviceRunning = AmbientRhythmService.isRunning
        )
        chip?.updateBadge(badgeSpec.label, mapTone(badgeSpec.tone))

        val snapshot = PageRefreshSnapshot(
            trackKey = "${state.effectPreset.id}|${state.colorPreset.id}|${state.audioSourceModeId}|${state.takeOverQqMusic}",
            playState = listOf(
                state.enabled,
                hasPerm,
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
        if (decision.updateText || decision.updateProgress) {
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
        }
        val showErr = state.lastError.isNotBlank() && state.lastOutcome == AmbientRhythmSettings.OUTCOME_ERROR
        errorView?.text = state.lastError
        errorView?.setVisibilityAnimated(showErr)
    }

    private fun onToggle(value: Boolean) {
        if (updating || disposed) return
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
                host.showError("需要允许录音权限用于分析音频节拍；若不再弹窗，请点「前往系统应用设置开启权限」。")
                refresh()
            }
        }
    }

    private fun handleEffectPresetSelected(effect: AmbientEffectPreset) {
        if (updating || disposed) return
        if (effect == state.effectPreset) return
        if (!AmbientRhythmSettings.writePreset(appContext, effect, state.colorPreset)) {
            host.showError("律动效果没能保存，请重试。")
            refresh()
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        host.showMessage("已切换律动效果：${effect.label}")
        refresh()
    }

    private fun handleColorPresetSelected(color: AmbientColorPreset) {
        if (updating || disposed) return
        if (color == state.colorPreset) return
        if (!AmbientRhythmSettings.writePreset(appContext, state.effectPreset, color)) {
            host.showError("灯光颜色没能保存，请重试。")
            refresh()
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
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
        if (updating || disposed) return
        if (mode == state.audioSourceMode) return
        if (!AmbientRhythmSettings.writeAudioSourceModeId(appContext, mode.id)) {
            host.showError("采集音源没能保存，请重试。")
            refresh()
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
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
        if (updating || disposed) return
        if (!AmbientRhythmSettings.writeTakeOverQqMusic(appContext, value)) {
            host.showError("接管 QQ 音乐设置没能保存，请重试。")
            refresh()
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        host.showMessage(
            if (value) "已开启「接管 QQ 音乐」：建议顺手关闭车机原厂音乐律动防闪烁冲突。"
            else "已恢复自动避让车机 QQ 音乐。"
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

    private fun mapTone(tone: AmbientRhythmPolicy.AmbientBadgeTone): BadgeTone = when (tone) {
        AmbientRhythmPolicy.AmbientBadgeTone.NEUTRAL -> BadgeTone.NEUTRAL
        AmbientRhythmPolicy.AmbientBadgeTone.ACTIVE -> BadgeTone.ACTIVE
        AmbientRhythmPolicy.AmbientBadgeTone.SUCCESS -> BadgeTone.SUCCESS
        AmbientRhythmPolicy.AmbientBadgeTone.WARNING -> BadgeTone.WARNING
        AmbientRhythmPolicy.AmbientBadgeTone.ERROR -> BadgeTone.ERROR
    }
}
