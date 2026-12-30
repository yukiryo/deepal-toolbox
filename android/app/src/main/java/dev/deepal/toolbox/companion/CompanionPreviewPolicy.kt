package dev.deepal.toolbox.companion

import androidx.lifecycle.ViewModel
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.OverviewState
import dev.deepal.toolbox.ui.home.CarHomeLayout
import dev.deepal.toolbox.ui.layout.PanePolicy

internal data class PreviewCarHomeCanvasSpec(
    val useColumns: Boolean,
    val narrow: Boolean,
    val unit: Float,
    /** 非 null 时为横屏多列预览保留完整车机总览自然高度（dp），配合外层 ScrollView 纵向顺滑滚动，杜绝压扁裁字。 */
    val homeHeightDp: Float?
)

internal fun previewCarHomeCanvasSpec(
    screenWidthDp: Int,
    screenHeightDp: Int,
    fontScale: Float
): PreviewCarHomeCanvasSpec {
    val availWidth = (minOf(screenWidthDp, 1040) - 48).coerceAtLeast(280).toFloat()
    val useColumns = PanePolicy.overviewColumns(availWidth, screenHeightDp.toFloat(), fontScale)
    val narrow = availWidth < 460f * fontScale
    if (!useColumns) {
        return PreviewCarHomeCanvasSpec(
            useColumns = false,
            narrow = narrow,
            unit = 0.94f,
            homeHeightDp = null
        )
    }
    // 严格按 L06 实机总览区（832×468 基准比例，150% 档 765×418dp）分配完整等比高度，
    // 杜绝在手机横屏（如 914×411dp）下把多列预览硬压进 300dp 导致 2×2 媒体磁贴裁字。
    val unit = (availWidth / 832f).coerceIn(0.84f, 0.96f)
    val homeHeightDp = (468f * unit).coerceAtLeast(424f)
    return PreviewCarHomeCanvasSpec(
        useColumns = true,
        narrow = narrow,
        unit = unit,
        homeHeightDp = homeHeightDp
    )
}

internal fun previewColumns(widthDp: Int, heightDp: Int, fontScale: Float): Int =
    if (widthDp > heightDp && widthDp >= 800 && heightDp >= 360 && fontScale <= 1.3f) 2 else 1

internal fun previewTopBarExit(widthDp: Int, heightDp: Int): Boolean = widthDp > heightDp

internal fun previewCompactDetailActions(widthDp: Int, heightDp: Int, fontScale: Float): Boolean =
    widthDp > heightDp && widthDp >= 560 && fontScale <= 1.3f

/**
 * 横屏目录按行测量时使用同一个固定行高，避免一侧出现完成说明后把另一侧挤到下一行。
 * 横屏两列只在普通字号下启用，因此这两个高度足以容纳对应的标题和完成说明。
 */
internal fun previewCatalogRowHeightDp(completedCount: Int): Int = if (completedCount > 0) 69 else 48

internal fun previewCatalogRowHeightDp(completed: Set<PreviewTool>, row: List<PreviewTool>): Int =
    previewCatalogRowHeightDp(row.count { it in completed })

internal enum class PreviewTool {
    APP_SCALING,
    LANDSCAPE_LOCK,
    MEDIA_ENHANCEMENT,
    MODIFY_APK,
    INSTALL_APK,
    BACKGROUND_BOOT
}

internal fun PreviewTool.hasAdjustableControls(): Boolean =
    this == PreviewTool.APP_SCALING || PreviewOption.entries.any { it.tool == this }

internal fun previewCompletedReclickMessage(tool: PreviewTool): String =
    if (tool.hasAdjustableControls()) "当前示例已完成，调整下方选项后可重新试用"
    else "安装示例已完成，退出预览后可重置"

internal enum class PreviewOption(val tool: PreviewTool, val label: String) {
    SPLIT(PreviewTool.MODIFY_APK, "允许分屏"),
    DPI(PreviewTool.MODIFY_APK, "加入应用内 DPI 调节"),
    MAP(PreviewTool.LANDSCAPE_LOCK, "地图助手"),
    MUSIC(PreviewTool.LANDSCAPE_LOCK, "音乐播放器"),
    LYRICS(PreviewTool.MEDIA_ENHANCEMENT, "显示歌词"),
    CARD(PreviewTool.MEDIA_ENHANCEMENT, "主页媒体卡片"),
    RHYTHM(PreviewTool.MEDIA_ENHANCEMENT, "氛围灯音乐律动"),
    BACKGROUND(PreviewTool.BACKGROUND_BOOT, "保持后台运行"),
    RESTORE(PreviewTool.BACKGROUND_BOOT, "开机后恢复")
}

internal data class CompanionPreviewState(
    val tool: PreviewTool? = null,
    val scalePercent: Int = 100,
    val enabled: Set<PreviewOption> = emptySet(),
    // 修改选项后仍要保留已展开的控件，但目录不能再显示旧结果。
    val tried: Set<PreviewTool> = emptySet(),
    val completed: Set<PreviewTool> = emptySet(),
    val homeLayout: CarHomeLayout = CarHomeLayout.DEFAULT
)

internal fun buildPreviewOverviewState(state: CompanionPreviewState): OverviewState {
    val autoOn = if (PreviewTool.APP_SCALING in state.tried) {
        PreviewTool.APP_SCALING in state.completed
    } else true
    val percents = if (autoOn) {
        val percent = if (PreviewTool.APP_SCALING in state.tried) state.scalePercent else 125
        listOf(percent, percent, percent)
    } else emptyList()

    val landscapeOn = if (PreviewTool.LANDSCAPE_LOCK in state.tried) {
        PreviewOption.MAP in state.enabled || PreviewOption.MUSIC in state.enabled
    } else true
    val landscapeCount = if (PreviewTool.LANDSCAPE_LOCK in state.tried) {
        listOf(PreviewOption.MAP, PreviewOption.MUSIC).count { it in state.enabled }
    } else 2

    val mediaFlags = if (PreviewTool.MEDIA_ENHANCEMENT in state.tried) {
        listOf(
            PreviewOption.LYRICS in state.enabled,
            PreviewOption.CARD in state.enabled,
            true,
            PreviewOption.RHYTHM in state.enabled
        )
    } else {
        listOf(true, false, true, true)
    }

    val backgroundOn = if (PreviewTool.BACKGROUND_BOOT in state.tried) {
        PreviewOption.BACKGROUND in state.enabled
    } else true
    val bootOn = if (PreviewTool.BACKGROUND_BOOT in state.tried) {
        PreviewOption.RESTORE in state.enabled
    } else true

    return OverviewState(
        auto = autoOn,
        landscape = landscapeOn,
        media = mediaFlags,
        background = backgroundOn,
        boot = bootOn,
        percents = percents,
        landscapeCount = landscapeCount,
        cardInstalled = if (mediaFlags[1]) true else null,
        running = backgroundOn,
        backend = "本机 ADB",
        detection = "上次检测已就绪"
    )
}

internal class CompanionPreviewPolicy(
    private val writeEvent: (String, String, DiagnosticResult, String) -> Unit = { module, stage, result, detail ->
        ToolboxDiagnostics.event(module, stage, result, detail)
    }
) : ViewModel() {
    var state: CompanionPreviewState? = null
        private set
    val active get() = state != null
    private var returningToPhone = false

    fun useCompanion(normalPhone: Boolean): Boolean {
        if (normalPhone) returningToPhone = false
        return active || returningToPhone || normalPhone
    }

    fun enter(initialLayout: CarHomeLayout = CarHomeLayout.DEFAULT) {
        if (active) return
        state = CompanionPreviewState(homeLayout = initialLayout)
        record("enter", DiagnosticResult.START)
    }

    fun setHomeLayout(layout: CarHomeLayout) {
        val current = state ?: return
        if (current.tool != null || current.homeLayout == layout) return
        state = current.copy(homeLayout = layout)
        writeEvent(
            "companion_preview",
            "layout",
            DiagnosticResult.SUCCESS,
            "mode=offline page=HOME car_home_layout=${layout.key}"
        )
    }

    fun open(tool: PreviewTool) {
        val current = state ?: return
        if (current.tool != null) return
        state = current.copy(tool = tool)
        record("open")
    }

    fun setScale(percent: Int) {
        val current = state ?: return
        val tool = PreviewTool.APP_SCALING
        val value = percent.coerceIn(25, 200)
        if (current.tool != tool || tool !in current.tried || value == current.scalePercent) return
        state = current.copy(scalePercent = value, completed = current.completed - tool)
        if (tool in current.completed) record("adjust_scale")
    }

    fun setOption(option: PreviewOption, enabled: Boolean) {
        val current = state ?: return
        if (current.tool != option.tool || option.tool !in current.tried || (option in current.enabled) == enabled) return
        state = current.copy(enabled = if (enabled) current.enabled + option else current.enabled - option,
            completed = current.completed - option.tool)
        record(if (enabled) "enable" else "disable")
    }

    fun runExample(tool: PreviewTool) {
        val current = state ?: return
        if (current.tool != tool || tool in current.completed) return
        state = current.copy(tried = current.tried + tool, completed = current.completed + tool)
        record("simulate")
    }

    fun notifyCompletedReclick(tool: PreviewTool): String? {
        val current = state ?: return null
        if (current.tool != tool || tool !in current.completed) return null
        record("already_completed")
        return previewCompletedReclickMessage(tool)
    }

    fun goHome(): Boolean {
        val current = state ?: return false
        if (current.tool == null) return false
        record("back")
        state = current.copy(tool = null)
        return true
    }

    fun exit() {
        if (!active) return
        record("exit")
        state = null
        returningToPhone = true
    }

    fun shown() = record("shown")

    private fun record(stage: String, result: DiagnosticResult = DiagnosticResult.SUCCESS) {
        writeEvent("companion_preview", stage, result, "mode=offline page=${state?.tool?.name ?: "HOME"}")
    }
}
