package dev.deepal.toolbox.companion

import androidx.lifecycle.ViewModel
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

internal fun previewColumns(widthDp: Int, heightDp: Int, fontScale: Float): Int =
    if (widthDp > heightDp && widthDp >= 800 && heightDp >= 360 && fontScale <= 1.3f) 2 else 1

internal enum class PreviewTool {
    MODIFY_APK,
    APP_SCALING,
    LANDSCAPE_LOCK,
    MEDIA_ENHANCEMENT,
    INSTALL_APK,
    BACKGROUND_BOOT
}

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
    val completed: Set<PreviewTool> = emptySet()
)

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

    fun enter() {
        if (active) return
        state = CompanionPreviewState()
        record("enter", DiagnosticResult.START)
    }

    fun open(tool: PreviewTool) {
        val current = state ?: return
        if (current.tool != null) return
        state = current.copy(tool = tool)
        record("open")
    }

    fun setScale(percent: Int) {
        val current = state ?: return
        if (current.tool != PreviewTool.APP_SCALING) return
        if (current.scalePercent == 100 && percent != 100) record("adjust_scale")
        state = current.copy(scalePercent = percent.coerceIn(25, 200))
    }

    fun setOption(option: PreviewOption, enabled: Boolean) {
        val current = state ?: return
        if (current.tool != option.tool) return
        state = current.copy(enabled = if (enabled) current.enabled + option else current.enabled - option,
            completed = current.completed - option.tool)
        record(if (enabled) "enable" else "disable")
    }

    fun runExample(tool: PreviewTool) {
        val current = state ?: return
        if (current.tool != tool || (tool != PreviewTool.INSTALL_APK && tool != PreviewTool.MODIFY_APK)) return
        state = current.copy(completed = current.completed + tool)
        record("simulate")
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
