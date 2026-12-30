package dev.deepal.toolbox.companion

import dev.deepal.toolbox.adb.RemoteAdbSessionSnapshot
import dev.deepal.toolbox.adb.RemoteSessionPhase
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CompanionPreviewTest {
    @get:Rule val temporary = TemporaryFolder()
    private val preview = CompanionPreviewPolicy { _, _, _, _ -> }

    @Test fun normalLaunchKeepsExistingFormFactorAndStartsWithNoExample() {
        assertNull(CompanionPreviewPolicy::class.java.getConstructor().newInstance().state)
        assertFalse(preview.active)
        assertFalse(preview.useCompanion(normalPhone = false))
        assertTrue(preview.useCompanion(normalPhone = true))
        preview.open(PreviewTool.MODIFY_APK)
        preview.setOption(PreviewOption.DPI, true)
        preview.runExample(PreviewTool.MODIFY_APK)
        preview.setScale(125)
        assertNull(preview.state)
    }

    @Test fun everyToolCanOpenAndReturnWithoutClosingPreview() {
        preview.enter()
        assertEquals(listOf(PreviewTool.APP_SCALING, PreviewTool.LANDSCAPE_LOCK, PreviewTool.MEDIA_ENHANCEMENT,
            PreviewTool.MODIFY_APK, PreviewTool.INSTALL_APK, PreviewTool.BACKGROUND_BOOT), PreviewTool.entries)
        for (tool in PreviewTool.entries) {
            preview.open(tool)
            assertEquals(tool, preview.state?.tool)
            assertTrue(preview.goHome())
            assertEquals(CompanionPreviewState(), preview.state)
            assertTrue(preview.active)
            assertFalse(preview.goHome())
        }
        preview.exit()
        assertFalse(preview.active)
    }

    @Test fun widePreviewUsesCarGridAndKeepsLargeTextOrNarrowScreensInOneColumn() {
        assertEquals(1, previewColumns(320, 640, 1f))
        assertEquals(1, previewColumns(393, 851, 2f))
        assertEquals(1, previewColumns(740, 360, 1f))
        assertEquals(1, previewColumns(900, 320, 1f))
        assertEquals(1, previewColumns(851, 393, 2f))
        assertEquals(2, previewColumns(851, 393, 1f))
    }

    @Test fun everyLandscapeCatalogCompletionCombinationUsesOneRowHeightForBothColumns() {
        val tools = PreviewTool.entries
        for (mask in 0 until (1 shl tools.size)) {
            val completed = tools.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()
            tools.chunked(2).forEach { row ->
                val expected = previewCatalogRowHeightDp(completed, row)
                assertEquals(expected, previewCatalogRowHeightDp(row.count { it in completed }))
            }
        }
        assertEquals(48, previewCatalogRowHeightDp(0))
        assertEquals(69, previewCatalogRowHeightDp(1))
        assertEquals(69, previewCatalogRowHeightDp(2))
    }

    @Test fun landscapeDetailKeepsExitInToolbarAndUsesCompactActionRow() {
        assertTrue(previewTopBarExit(844, 390))
        assertFalse(previewTopBarExit(390, 844))
        assertTrue(previewCompactDetailActions(844, 390, 1f))
        assertFalse(previewCompactDetailActions(500, 390, 1f))
    }

    @Test fun completedReclickHasVisibleMessageAndDoesNotClearCompletion() {
        val stages = mutableListOf<String>()
        val session = CompanionPreviewPolicy { _, stage, _, _ -> stages += stage }
        session.enter()
        session.open(PreviewTool.INSTALL_APK)
        session.runExample(PreviewTool.INSTALL_APK)
        val message = session.notifyCompletedReclick(PreviewTool.INSTALL_APK)
        assertEquals("安装示例已完成，退出预览后可重置", message)
        assertEquals(setOf(PreviewTool.INSTALL_APK), session.state?.completed)
        assertEquals(listOf("enter", "open", "simulate", "already_completed"), stages)
        assertNull(session.notifyCompletedReclick(PreviewTool.MODIFY_APK))
    }

    @Test fun rotationKeepsSubpageAndExitingInLandscapeReturnsToPhone() {
        preview.enter()
        preview.open(PreviewTool.APP_SCALING)
        preview.runExample(PreviewTool.APP_SCALING)
        preview.setScale(145)
        for (portrait in listOf(false, true, false)) {
            assertTrue(preview.useCompanion(normalPhone = portrait))
            assertEquals(PreviewTool.APP_SCALING, preview.state?.tool)
            assertEquals(145, preview.state?.scalePercent)
            assertEquals(setOf(PreviewTool.APP_SCALING), preview.state?.tried)
            assertTrue(preview.state!!.completed.isEmpty())
        }
        preview.exit()
        assertNull(preview.state)
        assertTrue(preview.useCompanion(normalPhone = false))
        assertTrue(preview.useCompanion(normalPhone = true))
        assertFalse(preview.useCompanion(normalPhone = false))
    }

    @Test fun onlyVisibleExampleAcceptsChangesAndExitForgetsEverything() {
        preview.enter()
        preview.open(PreviewTool.APP_SCALING)
        preview.setOption(PreviewOption.CARD, true)
        preview.runExample(PreviewTool.INSTALL_APK)
        preview.setScale(125)
        assertEquals(CompanionPreviewState(tool = PreviewTool.APP_SCALING), preview.state)
        preview.runExample(PreviewTool.APP_SCALING)
        preview.setScale(1)
        assertEquals(25, preview.state?.scalePercent)
        preview.setScale(230)
        assertEquals(200, preview.state?.scalePercent)
        preview.goHome()
        PreviewTool.entries.forEach { tool ->
            preview.open(tool)
            preview.runExample(tool)
            PreviewOption.entries.filter { it.tool == tool }.forEach { option -> preview.setOption(option, true) }
            preview.runExample(tool)
            preview.goHome()
        }
        assertEquals(PreviewOption.entries.toSet(), preview.state?.enabled)
        assertEquals(PreviewTool.entries.toSet(), preview.state?.completed)
        preview.exit()
        preview.enter()
        assertEquals(CompanionPreviewState(), preview.state)
    }

    @Test fun trialRequiresAnExplicitActionAndOnlyRealChangesExpireItsOwnResult() {
        preview.enter()
        val done = mutableSetOf<PreviewTool>()
        for (tool in PreviewTool.entries) {
            preview.open(tool)
            preview.shown()
            val options = PreviewOption.entries.filter { it.tool == tool }
            options.forEach { preview.setOption(it, true) }
            assertTrue(preview.state!!.enabled.none { it.tool == tool })
            assertEquals(done, preview.state?.tried)
            assertEquals(done, preview.state?.completed)
            preview.runExample(tool)
            done += tool
            assertEquals(done, preview.state?.completed)
            for (option in options) {
                preview.setOption(option, false)
                assertEquals(done, preview.state?.completed)
                preview.setOption(option, true)
                assertEquals(done - tool, preview.state?.completed)
                assertTrue(preview.goHome())
                val home = preview.state!!
                assertEquals(done, home.tried)
                assertEquals(done - tool, home.completed)
                assertTrue(option in home.enabled)
                preview.open(tool)
                assertEquals(home.copy(tool = tool), preview.state)
                preview.runExample(tool)
                preview.setOption(option, true)
                assertEquals(done, preview.state?.completed)
                preview.setOption(option, false)
                assertEquals(done - tool, preview.state?.completed)
                preview.runExample(tool)
            }
            preview.goHome()
            preview.open(tool)
            assertEquals(done, preview.state?.completed)
            preview.goHome()
        }
        preview.exit()
        preview.enter()
        assertEquals(CompanionPreviewState(), preview.state)
    }

    @Test fun scaleUsesItsClampedValueAndIgnoresLateCallbacks() {
        preview.enter()
        val tool = PreviewTool.APP_SCALING
        preview.open(tool)
        preview.runExample(tool)
        preview.setScale(100)
        assertEquals(setOf(tool), preview.state?.completed)
        preview.setScale(210)
        assertTrue(preview.state!!.completed.isEmpty())
        preview.goHome()
        preview.setScale(25)
        preview.open(tool)
        assertEquals(200, preview.state?.scalePercent)
        preview.runExample(tool)
        preview.setScale(201)
        assertEquals(setOf(tool), preview.state?.completed)
        preview.exit()
        preview.setScale(80)
        preview.runExample(tool)
        assertNull(preview.state)
    }

    @Test fun previewEventsRoundTripThroughDiagnosticsWithoutAnyInputOrExampleData() {
        val events = temporary.newFile("events.current.txt")
        val session = CompanionPreviewPolicy { module, stage, result, detail ->
            events.appendText(requireNotNull(ToolboxDiagnostics.formatEventLine(module, stage, result, detail, null)))
        }
        session.enter()
        session.shown()
        session.open(PreviewTool.MODIFY_APK)
        session.runExample(PreviewTool.MODIFY_APK)
        session.runExample(PreviewTool.MODIFY_APK)
        session.setOption(PreviewOption.DPI, true)
        session.runExample(PreviewTool.MODIFY_APK)
        session.exit()
        val report = ToolboxDiagnostics.readReportContent(temporary.root, "header\n")
        val lines = report.lineSequence().filter { it.startsWith("{") }.map(::JSONObject).toList()
        assertEquals(listOf("enter", "shown", "open", "simulate", "enable", "simulate", "exit"), lines.map { it.getString("stage") })
        lines.forEach { event ->
            assertEquals("companion_preview", event.getString("module"))
            assertTrue(event.getString("detail") in setOf("mode=offline page=HOME", "mode=offline page=MODIFY_APK"))
        }
        assertFalse(report.contains(".apk"))
        assertFalse(report.contains(PreviewOption.DPI.label))
    }

    @Test fun touchTargetsAndCatalogGrowWithLargeText() {
        val view = File("src/main/java/dev/deepal/toolbox/companion/CarPreviewScreen.kt").readText()
        for ((button, end) in listOf("toolbarExitButton =" to "toolbar.apply {",
            "trial = context.toolButton" to "val backHome =", "val backHome =" to "val actions =")) {
            assertTrue(button, button in view && view.substringAfter(button).substringBefore(end)
                .contains("minimumHeight = context.toolPx(48f)"))
        }
        assertTrue(view.contains("LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)"))
        assertFalse(view.contains("LinearLayout.LayoutParams(-1, rowHeight)"))
        assertEquals(2, view.split("minimumHeight = rowHeight").size - 1)
    }

    @Test fun exampleExpandsInPlaceAndRebuildReleasesOnlyTheOldViews() {
        val sources = File("src/main/java/dev/deepal/toolbox")
        val view = sources.resolve("companion/CarPreviewScreen.kt").readText()
        val detail = view.substringAfter("private fun detail(")
        assertTrue(detail.contains("preview.runExample(tool)"))
        assertTrue(detail.contains("beginSmoothLayoutChange(220L)"))
        assertTrue(detail.contains("example.visibility = View.VISIBLE"))
        assertFalse(detail.contains("render(PageDirection.NONE)"))
        assertTrue(detail.contains("R.color.tool_primary") && detail.contains("R.color.tool_high"))
        val dispose = view.substringAfter("fun dispose() {").substringBefore("private fun showFeedback")
        assertTrue(dispose.contains("removeCallback(feedbackCallback)") && dispose.contains("dismiss()"))
        assertTrue(dispose.contains("setOnApplyWindowInsetsListener(root, null)"))
        assertFalse(dispose.contains("preview.exit()"))
        assertTrue(view.contains("showStyledSnackbar(root, message, duration = Snackbar.LENGTH_LONG)"))
        val activity = sources.resolve("MainActivity.kt").readText()
        val startup = activity.substringAfter("override fun onCreate(").substringAfter("companionMode = usePhoneCompanion()")
            .substringBefore("rebuildShell()")
        assertTrue(startup.contains("requestedScale = ToolboxPreferences.getDisplayScalePercent(this)"))
        assertTrue(startup.contains("requestedNightMode = ToolboxPreferences.getNightMode(this)"))
        assertFalse(startup.contains("if (!companionPreview.active)"))
        assertTrue(activity.substringAfter("override fun onDestroy()").substringBefore("super.onDestroy()").contains("previewScreen?.dispose()"))
        assertTrue(activity.substringAfter("private fun rebuildShell(").substringBefore("previewScreen = screen").contains("previewScreen?.dispose()"))
    }

    @Test fun previewHasNoRealToolSessionPermissionOrPickerDependencies() {
        val sources = File("src/main/java/dev/deepal/toolbox")
        val code = listOf("CarPreviewScreen.kt", "CompanionPreviewPolicy.kt").joinToString("\n") {
            sources.resolve("companion/$it").readText()
        }
        listOf("MainActivity", "CompanionViewModel", "adb.", "shizuku", "ToolboxPreferences", "getSharedPreferences",
            "startActivity", "startService", "bindService", "registerForActivityResult", "contentResolver", "requestPermissions",
            "toolbox.tools.", "toolbox.background.", "toolbox.hud.", "java.io.", "java.net.").forEach { dependency ->
            assertFalse(dependency, code.contains(dependency, ignoreCase = true))
        }
        val activity = sources.resolve("MainActivity.kt").readText()
        val routing = activity.substringAfter("private fun usePhoneCompanion(): Boolean {").substringBefore("val config")
        assertTrue(routing.contains("if (companionPreview.active) return true"))
        assertTrue(activity.substringAfter("override fun onResume() {").substringBefore("if (companionMode)")
            .contains("if (companionPreview.active) return"))
        assertTrue(activity.contains("companionScreen.returnToMore()"))
        assertTrue(activity.contains("previewScreen?.let { it.back(); return }"))
    }

    @Test fun exitingPreviewViaMorePreservesPriorPrimaryTab() {
        for (sourceTab in listOf(CompanionDestination.INSTALL, CompanionDestination.TOOLS)) {
            val inMore = CompanionNavState(tab = sourceTab).openMore()
            val afterPreview = inMore.returnToMore()
            assertTrue(afterPreview.showingMore)
            assertEquals(sourceTab, afterPreview.tab)
            val afterBack = afterPreview.back()
            assertEquals(CompanionNavState(tab = sourceTab), afterBack)
        }
    }

    @Test fun scanAndCompletionUseTheSameSessionProjectionWithoutAnOldFailure() {
        val session = RemoteAdbSessionSnapshot(RemoteSessionPhase.ERROR, message = "上次失败")
        val failed = CompanionState(session = session)
        assertEquals(CompanionUiPolicy.connection(session).title, failed.status().title)
        val retry = failed.copy(session = session.copy(message = ""), action = CompanionAction.SCAN,
            message = CompanionUiPolicy.scanProgressMessage(2, 8, 0))
        val complete = retry.copy(action = null, message = "搜索完成，点击设备连接")
        assertNotEquals(retry.status().message, complete.status().message)
        for (state in listOf(retry, complete)) {
            assertEquals(CompanionUiPolicy.connection(state.session).title, state.status().title)
            assertEquals(state.message, state.status().message)
            assertFalse(state.status().message.contains("上次失败"))
        }
        val connected = retry.copy(session = RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED))
        assertEquals(CompanionUiPolicy.connection(connected.session).title, connected.status().title)
    }
}
