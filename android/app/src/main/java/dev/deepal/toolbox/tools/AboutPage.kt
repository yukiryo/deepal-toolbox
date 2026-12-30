package dev.deepal.toolbox.tools

import android.view.View
import android.widget.LinearLayout
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.ui.home.CarHomeLayoutPicker

class AboutPage(private val activity: MainActivity) : ToolPage {
    override val isBusy: Boolean = false
    override lateinit var view: View
        private set

    private val updateSettingsState = UpdateSettingsPanel.State()
    private val expanded = mutableSetOf<String>()
    private var updates: UpdateSettingsPanel? = null
    private var info: AboutInfoSections? = null
    private var disposed = false

    init { refreshLayout() }

    override fun refreshLayout() {
        if (disposed) return
        releaseSections()
        val context = activity.uiContext
        val panel = UpdateSettingsPanel(activity, updateSettingsState, compact = false)
        val sections = AboutInfoSections(activity, compact = false, onExport = { activity.exportDiagnostics() })
        updates = panel
        info = sections
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp, groupedActions = true,
            focusContent = ::buildSettings,
            supportingContent = { supporting ->
                val column = context.cardColumn().also { supporting.addView(it) }
                panel.addTo(column)
                context.addSpace(column, 12)
                sections.addCarRows(column, expanded)
            }
        )
    }

    private fun buildSettings(focus: LinearLayout) {
        val context = activity.uiContext
        val column = context.cardColumn().also { focus.addView(it) }
        val group = context.toolGroup(column)
        val selected = context.caption("正在读取…", 14f, context.colorOf(R.color.tool_muted))
        val backend = SettingsDisclosure(group, "执行方式", Glyph.TUNE, selected, expanded, "about.backend_details")
        val choice = PrivilegeBackendChoicePanel(activity)
        backend.details.addView(choice)
        val configure = group.mediaRow("本机 ADB 与无线调试", Glyph.WIFI) {
            if (!disposed && PrivilegeRuntime.operationState == PrivilegeOperationState.IDLE) {
                logAction("about", "local_adb", "打开配置", DiagnosticResult.START)
                LocalAdbConfigDialog.show(activity) { choice.refreshAfterConfig() }
            }
        }
        choice.bindSummary { label, available ->
            if (selected.text.toString() != label) selected.text = label
            if (configure.isEnabled != available) configure.setToolAvailable(available)
        }
        group.mediaRow("重新查看新手引导", Glyph.INFO, last = true) {
            logAction("about", "replay_onboarding", "用户在关于页手动重新查看新手引导", DiagnosticResult.START)
            activity.showOnboarding(manual = true)
        }
        context.addSpace(column, 12)
        column.addView(CarHomeLayoutPicker(activity))
        context.addSpace(column, 12)
        column.addView(context.toolNotice("请在车辆静止并挂入 P 档后配置。"))
    }

    private fun releaseSections() {
        updates?.dispose()
        updates = null
        info?.dispose()
        info = null
    }

    override fun cancel() = dispose()

    override fun dispose() {
        disposed = true
        releaseSections()
    }
}
