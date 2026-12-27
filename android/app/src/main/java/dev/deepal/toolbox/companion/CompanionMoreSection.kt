package dev.deepal.toolbox.companion

import android.view.View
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
    private val preview = CompanionRow(context, Glyph.SCREEN, "车机界面预览", "无需连接，退出后清空示例", onSelect = enterPreview)

    val view: View = context.scroll(context.paneColumn(horizontalPaddingDp = 16, verticalPaddingDp = 12).apply {
        val brand = android.widget.LinearLayout(context).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(context.iconPlate(R.drawable.ic_toolbox, 44f, 24f, 15f))
            addView(context.column(0).apply {
                addView(context.caption("深蓝L06工具箱", 17f, context.colorOf(R.color.overview_ink), true))
                addView(context.caption("v${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}", 14f, context.colorOf(R.color.overview_muted)))
            }, android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = context.dp(12f) })
        }
        addView(brand)
        addView(preview)
        updates.addTo(this)
        info.addTo(this, includeBrand = false)
    }, maxWidthDp = 600)

    fun bind(state: CompanionState) {
        preview.isEnabled = !state.busy
    }

    fun dispose() {
        preview.setOnClickListener(null)
        updates.dispose()
        info.dispose()
    }
}
