package dev.deepal.toolbox.tools

import android.view.View
import android.widget.LinearLayout
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.ui.*

class AboutPage(private val activity: MainActivity) : ToolPage {
    override val isBusy: Boolean = false
    override lateinit var view: View
        private set

    private val updateSettingsState = UpdateSettingsPanel.State()
    private var updates: UpdateSettingsPanel? = null
    private var info: AboutInfoSections? = null
    private var disposed = false

    init {
        refreshLayout()
    }

    override fun refreshLayout() {
        if (disposed) return
        releaseSections()
        val context = activity.uiContext
        val panel = UpdateSettingsPanel(activity, updateSettingsState, compact = false)
        val sections = AboutInfoSections(activity, compact = false, onExport = { activity.exportDiagnostics() })
        updates = panel
        info = sections
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            focusContent = { focus ->
                sections.addBrandTo(focus)
                val backendCard = context.addPaneCard(focus, "执行方式")
                context.styleM3ePaneCard(backendCard, Glyph.TUNE, R.color.overview_ice)
                context.addSpace(backendCard, 8)
                backendCard.addView(PrivilegeBackendChoicePanel(activity))
                panel.addTo(focus)
            },
            supportingContent = { supporting -> sections.addTo(supporting, ::addGuide) }
        )
    }

    private fun addGuide(supporting: LinearLayout) {
        val context = activity.uiContext
        val guideSection = context.addM3eSupportingSection(supporting, "新手引导", Glyph.INFO)
        context.addSpace(guideSection, 6)
        guideSection.addView(
            context.text("快速回顾 6 大工具说明与系统操作执行方式等常用环境状态。", TextStyles.BodyMedium)
        )
        context.addSpace(guideSection, 12)
        val replayOnboardingButton = context.button("重新查看新手引导", style = ButtonStyle.TONAL) {
            logAction("about", "replay_onboarding", "用户在关于页手动重新查看新手引导", DiagnosticResult.START)
            activity.showOnboarding(manual = true)
        }
        guideSection.addView(
            replayOnboardingButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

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
