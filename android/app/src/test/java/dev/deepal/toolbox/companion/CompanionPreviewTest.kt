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
        assertEquals(6, PreviewTool.entries.size)
        for (tool in PreviewTool.entries) {
            preview.open(tool)
            assertEquals(tool, preview.state?.tool)
            assertTrue(preview.goHome())
            assertNull(preview.state?.tool)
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

    @Test fun rotationKeepsSubpageAndExitingInLandscapeReturnsToPhone() {
        preview.enter()
        preview.open(PreviewTool.APP_SCALING)
        preview.setScale(145)
        for (portrait in listOf(false, true, false)) {
            assertTrue(preview.useCompanion(normalPhone = portrait))
            assertEquals(PreviewTool.APP_SCALING, preview.state?.tool)
            assertEquals(145, preview.state?.scalePercent)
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
        assertEquals(CompanionPreviewState(tool = PreviewTool.APP_SCALING), preview.state)
        preview.setScale(1)
        assertEquals(25, preview.state?.scalePercent)
        preview.setScale(230)
        assertEquals(200, preview.state?.scalePercent)
        preview.goHome()
        PreviewTool.entries.forEach { tool ->
            preview.open(tool)
            PreviewOption.entries.filter { it.tool == tool }.forEach { option -> preview.setOption(option, true) }
            preview.runExample(tool)
            preview.goHome()
        }
        assertEquals(PreviewOption.entries.toSet(), preview.state?.enabled)
        assertEquals(setOf(PreviewTool.INSTALL_APK, PreviewTool.MODIFY_APK), preview.state?.completed)
        preview.exit()
        preview.enter()
        assertEquals(CompanionPreviewState(), preview.state)
    }

    @Test fun previewEventsRoundTripThroughDiagnosticsWithoutAnyInputOrExampleData() {
        val events = temporary.newFile("events.current.txt")
        val session = CompanionPreviewPolicy { module, stage, result, detail ->
            events.appendText(requireNotNull(ToolboxDiagnostics.formatEventLine(module, stage, result, detail, null)))
        }
        session.enter()
        session.shown()
        session.open(PreviewTool.MODIFY_APK)
        session.setOption(PreviewOption.DPI, true)
        session.runExample(PreviewTool.MODIFY_APK)
        session.exit()
        val report = ToolboxDiagnostics.readReportContent(temporary.root, "header\n")
        val lines = report.lineSequence().filter { it.startsWith("{") }.map(::JSONObject).toList()
        assertEquals(listOf("enter", "shown", "open", "enable", "simulate", "exit"), lines.map { it.getString("stage") })
        lines.forEach { event ->
            assertEquals("companion_preview", event.getString("module"))
            assertTrue(event.getString("detail") in setOf("mode=offline page=HOME", "mode=offline page=MODIFY_APK"))
        }
        assertFalse(report.contains(".apk"))
        assertFalse(report.contains(PreviewOption.DPI.label))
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
