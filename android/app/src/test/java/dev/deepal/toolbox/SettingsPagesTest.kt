package dev.deepal.toolbox

import dev.deepal.toolbox.tools.BootDisplay
import dev.deepal.toolbox.tools.MaskedInput
import dev.deepal.toolbox.tools.UpdateSettingsPanel
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SettingsPagesTest {
    private val idle = BootDisplay(false, false, false, 0, false, false, false, false,
        false, false, null, null, null, null)
    private fun source(path: String) = File("src/main/java/dev/deepal/toolbox/$path.kt").readText()

    @Test fun waitingAndRuntimeAreIndependentOfPersistedSwitches() {
        assertTrue(idle.backgroundHint(true, false).contains("仍在运行"))
        val enabled = idle.copy(background = true)
        assertTrue(enabled.backgroundHint(false, false).contains("等待"))
        assertTrue(enabled.backgroundHint(true, true).contains("已隐藏"))
        assertFalse(enabled.backgroundHint(true, false).contains("已隐藏"))
        assertTrue(idle.restoreSummary(true).contains("进行中"))
        assertTrue(idle.restoreSummary(false).contains("关闭"))
        assertTrue(idle.history().contains("尚未记录"))
        assertNull(idle.failure())
    }

    @Test fun partialRestoreAndPendingLedgerStayVisibleEvenWithAutostartOff() {
        val mixed = idle.copy(resets = 2, scale = true, hud = true, island = true, card = true, ambient = true,
            report = "HUD 歌词桥=已请求；桌面灵动岛=请求失败", live = "等待执行方式", signal = "设备启动")
        assertTrue(mixed.needsBackend)
        assertTrue(mixed.restoreSummary(false).contains("待还原 2 项"))
        assertTrue(mixed.features().contains("当前已开 · 未设自启"))
        assertTrue(mixed.features().contains("已开 · 未自启"))
        assertEquals(7, mixed.features().lines().size)
        assertNotNull(mixed.failure())
        for (label in listOf("已请求", "请求失败", "等待执行方式", "设备启动")) assertTrue(mixed.history().contains(label))
        assertTrue(idle.copy(stage = "restore_wait_timeout").failure()!!.contains("超时"))
        assertNotNull(idle.copy(stage = "restore_failed").failure())
        val ready = idle.copy(boot = true, landscape = true, scaleRequested = true)
        assertTrue(ready.restoreSummary(false).contains("待校对"))
        assertTrue(ready.features().contains("待同步"))
        assertTrue(ready.needsBackend)
    }

    @Test fun expansionDoesNotDispatchConfigurationAndFailedReadsNeverWrite() {
        val ui = source("ui/SettingsDisclosure")
        for (command in listOf("switchAsync(", "requestPermission(", "testSpeed(", "checkManualUpdate(", "setToken(")) {
            assertFalse(ui.contains(command))
        }
        val boot = source("tools/BackgroundBootPage")
        val update = boot.substringAfter("private fun update()").substringBefore("override fun cancel")
        assertFalse(update.contains("setBootStartEnabled("))
        assertFalse(update.contains("setBackgroundEnabled("))
        assertTrue(update.contains("读取失败"))
        assertTrue(update.contains("stop.visibility = if (restoring)"))
        assertTrue(update.contains("waitingCard.visibility = stop.visibility"))
        assertTrue(boot.contains("BootRestoreService.stop(activity)"))
        val waiting = boot.indexOf("waitingCard.addView(waiting)")
        val stop = boot.indexOf("waitingCard.addView(stop")
        val card = boot.indexOf("left.addView(waitingCard")
        val settings = boot.indexOf("settings = context.toolGroup(left)")
        assertTrue("等待提示和停止操作必须独立于设置的读取结果", waiting >= 0 && waiting < stop && stop < card && card < settings)
        assertTrue(boot.contains("if (saved) {"))
    }

    @Test fun bootNoticesAndActionsUseTheSharedSettingsComponents() {
        val boot = source("tools/BackgroundBootPage")
        assertTrue(boot.contains("warning = errorBanner(context)"))
        val warning = source("ui/ViewKit").substringAfter("internal fun errorBanner(").substringBefore("internal fun showStyledSnackbar")
        assertTrue(warning.contains("R.color.deepal_error_container"))
        assertTrue(warning.contains("R.color.deepal_on_error_container"))
        assertTrue(warning.contains("Glyph.ALERT.drawable("))
        assertTrue(boot.contains("waitingCard = context.cardColumn()"))
        assertTrue(boot.contains("R.color.tool_container"))
        for (label in listOf("停止本次开机等待", "前往关闭电池优化", "打开通知设置", "打开系统应用设置", "配置本机 ADB")) {
            assertTrue(label, boot.contains("context.toolButton(\"$label\""))
        }
        for (key in listOf("background.permissions", "boot.restore_details", "boot.history")) {
            assertTrue(key, boot.lineSequence().any { it.contains("SettingsDisclosure(") && it.contains(key) })
        }
    }

    @Test fun commonErrorBannersKeepBusinessErrorsVisibleAndSelectable() {
        val kit = source("ui/ViewKit")
        val banner = kit.substringAfter("internal fun errorBanner(").substringBefore("internal fun showStyledSnackbar")
        assertTrue("22f" in banner && "toolPx(14f)" in banner)
        assertTrue("ACCESSIBILITY_LIVE_REGION_POLITE" in banner)
        for (path in listOf("ambient/AmbientRhythmPanel", "mediacard/MediaCardPanel", "island/SceneIslandPanel")) {
            val panel = source(path)
            assertTrue(path, "errorBanner(context).apply { setTextIsSelectable(true) }" in panel)
            assertTrue(path, "errorView?.text = state.lastError" in panel)
            assertTrue(path, "errorView?.setVisibilityAnimated(" in panel)
        }
        val boot = source("tools/BackgroundBootPage")
        assertTrue("warning.visibility = if (error == null) View.GONE else View.VISIBLE" in boot)
        val split = source("tools/SplitApkPage")
        assertTrue("errorBanner(context).apply { text = \"请至少开启一个修改项目。\" }" in split)
        assertTrue("selectionHint?.setVisibilityAnimated(!(enableSplit || includeDpi))" in split)
        assertFalse(kit.contains("styleM3ePaneCard"))
    }

    @Test fun reflowKeepsUpdateAndSpeedWorkSingleAndReleasesAfterCancellationOrFailure() {
        val state = UpdateSettingsPanel.State()
        assertTrue(state.beginRefresh())
        state.expanded.add("update.proxy_details")
        repeat(5) { assertFalse(state.beginRefresh()) }
        repeat(2) {
            assertTrue(state.beginTest())
            assertFalse(state.beginTest())
            state.finishTest()
            assertFalse(state.testing)
        }
        assertTrue("update.proxy_details" in state.expanded)
        val code = source("tools/UpdateSettingsPanel")
        assertTrue(code.substringAfter("private fun testSpeed()").substringBefore("private fun bindProxyOptions")
            .substringAfter("finally {").contains("state.finishTest()"))
        assertTrue(code.contains("throw cancelled"))
        assertTrue(code.contains("state.active?.syncSpeed()"))
        assertTrue(code.contains("activity.checkManualUpdate()"))
    }

    @Test fun speedPromptPointsToTheButtonBelowItAndTheNodeListUsesATonalSurface() {
        val code = source("tools/UpdateSettingsPanel")
        val car = code.substringAfter("carCheck = mediaRow(").substringBefore("state.active = this")
        val prompt = car.indexOf("nodes.addView(proxySummary)")
        val button = car.indexOf("context.addCardInset(nodes, speedButton)")
        val options = car.indexOf("context.addCardInset(nodes, proxyOption)")
        assertTrue(prompt >= 0 && prompt < button && button < options)
        assertTrue(code.contains("点击下方「测速」按真实下载速度择优"))
        assertTrue(code.contains("speedButton = context.toolButton(\"测速\""))
        val proxy = code.substringAfter("proxyOption = ExpandableOptionView(context)").substringBefore("private val proxySummary")
        assertTrue(proxy.contains("strokeWidth = 0"))
        assertTrue(proxy.contains("R.color.tool_low"))
        assertTrue(proxy.contains("setAlwaysExpanded(true)"))
    }

    @Test fun secretsRemainMaskedIncludingEditsAndReplacement() {
        val sample = StringBuilder("sample")
        val transformed = MaskedInput.getTransformation(sample, null)
        assertEquals("••••••", transformed.toString())
        sample.append('X')
        assertEquals('•', transformed.last())
        assertEquals("••", transformed.subSequence(1, 3))
        sample.clear()
        assertEquals("", transformed.toString())
        val src = source("tools/UpdateSettingsPanel")
        assertFalse(src.contains("END_ICON_PASSWORD_TOGGLE"))
        assertFalse(src.contains("transformationMethod = null"))
        assertEquals(2, src.split("transformationMethod = MaskedInput").size - 1)
        assertFalse(src.substringAfter("private fun logTokenChange").substringBefore("private fun togglePatPanel").contains("text.toString()"))
    }

    @Test fun carAndPhoneShareContentButNotTheSettingsLayout() {
        val about = source("tools/AboutPage")
        val more = source("companion/CompanionMoreSection")
        assertTrue(about.contains("groupedActions = true"))
        assertTrue(about.contains("sections.addCarRows("))
        assertFalse(about.contains("sections.addBrandTo("))
        assertTrue(about.contains("activity.showOnboarding(manual = true)"))
        assertTrue(about.contains("LocalAdbConfigDialog.show("))
        assertTrue(more.contains("compact = true"))
        assertTrue(more.contains("info.addTo(this, includeBrand = false, expanded = updateSettingsState.expanded)"))
        assertFalse(more.contains("addCarRows("))
        val common = source("ui/AboutInfoSections")
        assertTrue(common.contains("expanded, \"about.compact_details\", true"))
        assertFalse(common.contains("mutableSetOf()"))
        assertFalse(common.contains("addBrandTo("))
        assertEquals(1, common.split("Indie Developer").size - 1)
        assertTrue(common.contains("\"mtf · Indie Developer\""))
        assertTrue(common.contains("exportDiagnosticsBusy.collect"))
        assertTrue(common.contains("github.com/yukiryo"))
        assertTrue(common.contains("GPL-3.0"))
    }

    @Test fun backendChoiceRowsKeepWholeRowRadioSemantics() {
        val choice = source("ui/PrivilegeBackendChoicePanel")
        assertTrue(choice.contains("RadioGroup(context)"))
        assertTrue(choice.contains("LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT"))
        assertTrue(choice.contains("importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES"))
        assertTrue(choice.contains("buttonTintList ="))
        assertTrue(choice.contains("R.color.tool_primary"))
        assertTrue(choice.contains("R.color.tool_container), 16f"))
        assertTrue(choice.contains("R.color.tool_low), 16f"))
        assertFalse(choice.contains("R.color.overview_"))
        assertTrue(choice.contains("context.toolButton(\"恢复旧执行方式"))
        assertTrue(choice.contains("contentDescription = \"选择${'$'}{option.title}执行方式"))
    }

    @Test fun permissionDenialsExposeSettingsAndMediaRowsExplainMissingAccess() {
        val island = source("island/SceneIslandPanel")
        assertTrue(island.contains("showNotifyOptions()"))
        assertTrue(island.contains("还需媒体读取权限"))
        val ambient = source("ambient/AmbientRhythmPanel")
        assertTrue(ambient.contains("setAdvancedExpanded(true, notifyHost = false)"))
        assertTrue(ambient.contains("前往系统应用设置开启权限"))
    }

    @Test fun cardInstallPromptFollowsSavedEnablePreferenceWithoutChangingInstaller() {
        val card = source("mediacard/MediaCardPanel")
        assertTrue(card.contains("if (state.enabled)"))
        assertTrue(card.contains("重新安装来源后会按当前开关尝试恢复"))
        assertTrue(card.contains("当前开关已关闭，安装后需手动开启主页媒体卡片"))
        assertTrue(card.contains("if (installed) uninstall(target) else install(target)"))
    }
}
