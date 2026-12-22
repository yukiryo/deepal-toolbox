package dev.deepal.toolbox.ambient

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.hud.HudLyricsSettings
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
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setTextImmediate
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.updateBadge

/**
 * 「媒体增强」页内的「氛围灯音乐律动」独立卡片面板。
 * 结构对齐 MediaCardPanel 与 ViewKit：M3 Filled Card + addListRow 开关 + ExpandableOptionView，
 * 通过 PageRefreshPolicy 去抖，避免每秒轮询导致文字与徽章闪烁。
 */
class AmbientRhythmPanel(
    private val context: Context,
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
    private var state = AmbientRhythmSettings.state(appContext)
    private var lastSnapshot: PageRefreshSnapshot? = null

    private var chip: MaterialTextView? = null
    private var toggle: MaterialSwitch? = null
    private var qqTakeOverToggle: MaterialSwitch? = null
    private var styleOptionView: ExpandableOptionView? = null
    private var brightnessOptionView: ExpandableOptionView? = null
    private var colorOptionView: ExpandableOptionView? = null
    private var audioSourceOptionView: ExpandableOptionView? = null
    private var grantPermissionButton: MaterialButton? = null
    private var openSettingsButton: MaterialButton? = null
    private var statusView: MaterialTextView? = null
    private var errorView: MaterialTextView? = null

    val view: View = buildCard()

    fun refresh() {
        if (disposed) return
        state = AmbientRhythmSettings.state(appContext)
        render()
    }

    fun collapseOptions() {
        styleOptionView?.collapse()
        brightnessOptionView?.collapse()
        colorOptionView?.collapse()
        audioSourceOptionView?.collapse()
    }

    fun dispose() {
        disposed = true
    }

    private fun buildCard(): View {
        val content = context.column(16)
        chip = context.statusBadge("已关闭", BadgeTone.NEUTRAL)
        context.addCardHeader(content, "氛围灯音乐律动", chip, titleAppearance = TextStyles.TitleMedium)
        context.addSpace(content, 6)
        content.addView(
            context.text(
                "读取车机全局音频节拍驱动氛围灯，无音源或暂停时自动柔和呼吸兜底。仅分析音频节拍，不录音、不存盘、不上传。",
                TextStyles.BodyMedium,
                TextTone.SECONDARY
            )
        )
        context.addSpace(content, 8)

        toggle = context.materialSwitch("", state.enabled) { value ->
            onToggle(value)
        }.apply { contentDescription = "开启或关闭氛围灯音乐律动" }
        context.addListRow(content, "开启氛围灯音乐律动", trailing = toggle)
        context.addDivider(content, verticalMarginDp = 8)
        context.addCardInset(content, context.text("灯光效果", TextStyles.TitleSmall, TextTone.ACCENT))

        val styles = AmbientRhythmEngine.Style.entries
        styleOptionView = ExpandableOptionView(context).apply {
            contentDescription = "选择氛围灯律动风格"
            setHeaderText(state.style.shortTitle)
            setItems(
                styles.map { "${it.shortTitle} · ${it.description.substringAfter("：")}" },
                styles.indexOf(state.style)
            ) { which ->
                val selected = styles.getOrNull(which) ?: return@setItems
                handleStyleSelected(selected)
            }
            onExpandListener = {
                brightnessOptionView?.collapse()
                colorOptionView?.collapse()
                audioSourceOptionView?.collapse()
                host.onOptionExpanded()
            }
        }
        context.addCardInset(content, context.text("律动风格", TextStyles.TitleSmall, TextTone.SECONDARY))
        context.addCardInset(content, styleOptionView!!)

        val brightnessModes = AmbientRhythmEngine.BrightnessMode.entries
        brightnessOptionView = ExpandableOptionView(context).apply {
            contentDescription = "选择氛围灯亮度方式"
            setHeaderText(state.brightnessMode.label)
            setItems(
                brightnessModes.map { it.summaryLabel },
                brightnessModes.indexOf(state.brightnessMode)
            ) { which ->
                val selected = brightnessModes.getOrNull(which) ?: return@setItems
                handleBrightnessModeSelected(selected)
            }
            onExpandListener = {
                styleOptionView?.collapse()
                colorOptionView?.collapse()
                audioSourceOptionView?.collapse()
                host.onOptionExpanded()
            }
        }
        context.addCardInset(content, context.text("亮度方式", TextStyles.TitleSmall, TextTone.SECONDARY))
        context.addCardInset(content, brightnessOptionView!!)

        val colorModes = AmbientRhythmEngine.ColorTransitionMode.entries
        colorOptionView = ExpandableOptionView(context).apply {
            contentDescription = "选择氛围灯换色过渡"
            setHeaderText(state.colorTransitionMode.label)
            setItems(
                colorModes.map { it.summaryLabel },
                colorModes.indexOf(state.colorTransitionMode)
            ) { which ->
                val selected = colorModes.getOrNull(which) ?: return@setItems
                handleColorTransitionSelected(selected)
            }
            onExpandListener = {
                styleOptionView?.collapse()
                brightnessOptionView?.collapse()
                audioSourceOptionView?.collapse()
                host.onOptionExpanded()
            }
        }
        context.addCardInset(content, context.text("换色过渡", TextStyles.TitleSmall, TextTone.SECONDARY))
        context.addCardInset(content, colorOptionView!!)

        context.addDivider(content, verticalMarginDp = 8)
        context.addCardInset(content, context.text("音源与避让", TextStyles.TitleSmall, TextTone.ACCENT))

        val audioSources = AmbientAudioSourceMode.entries
        audioSourceOptionView = ExpandableOptionView(context).apply {
            contentDescription = "选择氛围灯音频采集来源"
            setHeaderText(state.audioSourceMode.label)
            setItems(
                audioSources.map { "${it.label} · ${it.description}" },
                audioSources.indexOf(state.audioSourceMode)
            ) { which ->
                val selected = audioSources.getOrNull(which) ?: return@setItems
                handleAudioSourceSelected(selected)
            }
            onExpandListener = {
                styleOptionView?.collapse()
                brightnessOptionView?.collapse()
                colorOptionView?.collapse()
                host.onOptionExpanded()
            }
        }
        context.addCardInset(content, context.text("采集音源", TextStyles.TitleSmall, TextTone.SECONDARY))
        context.addCardInset(content, audioSourceOptionView!!)

        qqTakeOverToggle = context.materialSwitch("", state.takeOverQqMusic) { value ->
            onToggleQqTakeOver(value)
        }.apply { contentDescription = "切换是否接管车机 QQ 音乐氛围灯" }
        context.addListRow(
            content,
            "接管 QQ 音乐",
            subtitle = "默认避让原车 QQ 音乐；开启时建议关闭原厂律动防冲突",
            trailing = qqTakeOverToggle
        )

        grantPermissionButton = context.button("允许音频节拍权限（录音权限）", style = ButtonStyle.FILLED) {
            requestPermissionAndStartIfNeeded(autoEnableOnGrant = false)
        }
        context.addCardInset(content, grantPermissionButton!!)

        openSettingsButton = context.button("前往系统应用设置开启权限", style = ButtonStyle.OUTLINED) {
            host.openAppSettings()
        }.apply { visibility = View.GONE }
        context.addCardInset(content, openSettingsButton!!)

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
        val hasPerm = AmbientRhythmSettings.hasRecordAudioPermission(appContext)
        if (hasPerm) permissionDeniedOnce = false

        updating = true
        try {
            toggle?.isChecked = state.enabled
            qqTakeOverToggle?.isChecked = state.takeOverQqMusic
        } finally {
            updating = false
        }

        styleOptionView?.setHeaderText(state.style.shortTitle)
        styleOptionView?.setSelectedIndex(AmbientRhythmEngine.Style.entries.indexOf(state.style))

        brightnessOptionView?.setHeaderText(state.brightnessMode.label)
        brightnessOptionView?.setSelectedIndex(AmbientRhythmEngine.BrightnessMode.entries.indexOf(state.brightnessMode))

        colorOptionView?.setHeaderText(state.colorTransitionMode.label)
        colorOptionView?.setSelectedIndex(AmbientRhythmEngine.ColorTransitionMode.entries.indexOf(state.colorTransitionMode))

        audioSourceOptionView?.setHeaderText(state.audioSourceMode.label)
        audioSourceOptionView?.setSelectedIndex(AmbientAudioSourceMode.entries.indexOf(state.audioSourceMode))

        grantPermissionButton?.setVisibilityAnimated(!hasPerm)
        openSettingsButton?.setVisibilityAnimated(!hasPerm && permissionDeniedOnce)

        val hasNotifAccess = HudLyricsSettings.notificationAccess(appContext)
        val badgeSpec = AmbientRhythmPolicy.badgeFor(
            state = state,
            hasAudioPermission = hasPerm,
            serviceRunning = AmbientRhythmService.isRunning
        )
        chip?.updateBadge(badgeSpec.label, mapTone(badgeSpec.tone))

        val snapshot = PageRefreshSnapshot(
            trackKey = "${state.styleId}|${state.brightnessModeId}|${state.colorTransitionId}|${state.audioSourceModeId}|${state.takeOverQqMusic}",
            playState = listOf(state.enabled, hasPerm, hasNotifAccess, state.lastAlbumColorActive, state.running, AmbientRhythmService.isRunning, state.lastOutcome).joinToString("|"),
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

    private fun handleStyleSelected(style: AmbientRhythmEngine.Style) {
        if (disposed) return
        if (!AmbientRhythmSettings.writeStyleId(appContext, style.id)) {
            host.showError("律动风格没能保存，请重试。")
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        val tip = if (style == AmbientRhythmEngine.Style.ALBUM_COVER &&
            !HudLyricsSettings.notificationAccess(appContext)
        ) {
            "已切换为「${style.shortTitle}」：请顺手在上方开启通知使用权以读取歌曲封面。"
        } else {
            "已切换风格：${style.shortTitle}"
        }
        host.showMessage(tip)
        refresh()
    }

    private fun handleAudioSourceSelected(mode: AmbientAudioSourceMode) {
        if (disposed) return
        if (!AmbientRhythmSettings.writeAudioSourceModeId(appContext, mode.id)) {
            host.showError("采集音源没能保存，请重试。")
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        host.showMessage(
            if (mode == AmbientAudioSourceMode.CABIN_MIC) {
                "已切换采集音源：车内麦克风（已开启 100Hz 抗胎噪降噪；通话与语音交互时自动让麦）"
            } else {
                "已切换采集音源：系统混音"
            }
        )
        refresh()
    }

    private fun handleBrightnessModeSelected(mode: AmbientRhythmEngine.BrightnessMode) {
        if (disposed) return
        if (!AmbientRhythmSettings.writeBrightnessModeId(appContext, mode.id)) {
            host.showError("亮度方式没能保存，请重试。")
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        host.showMessage("已切换亮度方式：${mode.label}")
        refresh()
    }

    private fun handleColorTransitionSelected(mode: AmbientRhythmEngine.ColorTransitionMode) {
        if (disposed) return
        if (!AmbientRhythmSettings.writeColorTransitionId(appContext, mode.id)) {
            host.showError("换色过渡没能保存，请重试。")
            return
        }
        if (AmbientRhythmSettings.enabled(appContext) && AmbientRhythmService.isRunning) {
            AmbientRhythmService.refreshConfig(appContext)
        }
        host.showMessage("已切换换色过渡：${mode.label}")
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
