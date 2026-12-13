package dev.deepal.toolbox.companion

import android.view.View
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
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
    private val preview = context.materialSwitch("车机界面预览") { enabled ->
        if (enabled) enterPreview()
    }.apply {
        setTextAppearance(TextStyles.TitleMedium)
        setTextColor(context.colorOf(R.color.deepal_on_primary_container))
        setSingleLine(false)
        isSaveEnabled = false
    }

    val view: View = context.scroll(context.paneColumn(horizontalPaddingDp = 16, verticalPaddingDp = 16).apply {
        val card = context.column(16).apply {
            addView(preview)
            addView(context.text("无需连接，体验六个车机工具。退出后清空示例。", TextStyles.BodyMedium, TextTone.ON_PRIMARY_CONTAINER))
        }
        context.addCard(this, card, CardStyle.TONAL)
        updates.addTo(this)
        info.addTo(this)
    }, maxWidthDp = 600)

    fun bind(state: CompanionState) {
        preview.isEnabled = !state.busy
    }

    fun dispose() {
        preview.setOnCheckedChangeListener(null)
        updates.dispose()
        info.dispose()
    }
}
