package dev.deepal.toolbox.companion

import android.view.View
import android.widget.LinearLayout
import android.view.Gravity
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.tools.UpdateSettingsPanel
import dev.deepal.toolbox.ui.*

internal class CompanionMoreSection(
    activity: MainActivity,
    updateSettingsState: UpdateSettingsPanel.State,
    enterPreview: () -> Unit
) {
    private val context = activity.uiContext
    private val updates = UpdateSettingsPanel(activity, updateSettingsState, compact = true)
    private val info = AboutInfoSections(activity, compact = true, onExport = { activity.exportDiagnostics() })
    private val preview = CompanionRow(
        context, Glyph.SCREEN, "车机界面预览", "无需连接，同步体验 4 套 M3E 主页",
        onSelect = enterPreview, highlightPrimary = true
    )

    val view: View = context.scroll(context.phoneColumn().apply {
        val brand = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val padH = context.toolPx(16f)
            val padV = context.toolPx(16f)
            setPadding(padH, padV, padH, padV)
            minimumHeight = context.toolPx(80f)
            background = context.face(context.colorOf(R.color.tool_panel), 32f)
            addView(context.iconPlate(R.drawable.ic_toolbox, 42f, 24f, 999f,
                backgroundColor = R.color.home_m3e_primary, iconTint = R.color.home_m3e_on_primary))
            addView(context.column(0).apply {
                addView(context.caption("深蓝L06工具箱", 16f, context.colorOf(R.color.tool_ink), true))
                context.addSpace(this, 3)
                addView(context.caption("v${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}", 14f, context.colorOf(R.color.tool_muted)))
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = context.toolPx(12f) })
        }
        phoneItem(brand)
        phoneItem(preview)
        updates.addTo(this)
        info.addTo(this, includeBrand = false, expanded = updateSettingsState.expanded)
    }, maxWidthDp = 600)

    fun bind(state: CompanionState) {
        preview.setToolAvailable(!state.busy)
    }

    fun dispose() {
        preview.setOnClickListener(null)
        updates.dispose()
        info.dispose()
    }
}
