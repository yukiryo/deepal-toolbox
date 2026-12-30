package dev.deepal.toolbox

import dev.deepal.toolbox.ambient.advancedScrollTop
import dev.deepal.toolbox.ambient.presetColumns
import dev.deepal.toolbox.island.islandNotificationLabel
import dev.deepal.toolbox.mediacard.MediaCardSlotPicker
import dev.deepal.toolbox.mediacard.MediaCardSlots
import dev.deepal.toolbox.mediacard.cardActionSummary
import dev.deepal.toolbox.mediacard.matchesCardConfirmation
import dev.deepal.toolbox.tools.HudLyricsPagePolicy
import dev.deepal.toolbox.tools.ManualField
import dev.deepal.toolbox.hud.HudState
import dev.deepal.toolbox.ui.MediaTab
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MediaViewTest {
    @Test fun tabChangesUseOneFixedStepEvenWhenSkippingPages() {
        for (from in MediaTab.entries) for (to in MediaTab.entries) {
            val expected = when {
                from == to -> 0f
                from < to -> 16f
                else -> -16f
            }
            assertEquals("$from → $to", expected, HudLyricsPagePolicy.tabOffsetDp(from, to), 0f)
        }
    }

    @Test fun focusedOrPendingInputSurvivesEveryPollIncludingEmptyDraft() {
        assertTrue(HudLyricsPagePolicy.canFillInput(null, false))
        assertFalse(HudLyricsPagePolicy.canFillInput(null, true))
        for (draft in listOf("", "输入中")) for (focus in listOf(true, false)) {
            assertFalse(HudLyricsPagePolicy.canFillInput(draft, focus))
        }
    }

    @Test fun cardConfirmationCannotChangeTargetOrSwitchFromInstallToUninstall() {
        assertTrue(matchesCardConfirmation("one", false, "one", ""))
        assertTrue(matchesCardConfirmation("one", true, "two", "one"))
        assertFalse(matchesCardConfirmation("one", true, "one", ""))
        assertFalse(matchesCardConfirmation("one", true, "one", "two"))
        assertFalse(matchesCardConfirmation("one", false, "one", "one"))
        assertFalse(matchesCardConfirmation("one", false, "two", ""))
        for (remove in listOf(true, false)) assertFalse(matchesCardConfirmation("", remove, "", ""))
    }

    @Test fun actionSummaryNamesTheInstalledSourceEvenWhenAnotherSlotIsSelected() {
        assertEquals("请先选择卡片来源", cardActionSummary("", " "))
        val slots = MediaCardSlots.ALL
        assertEquals(26, slots.size)
        for (slot in slots) {
            val other = slots.first { it != slot }.packageName
            assertEquals("安装已选来源", cardActionSummary("", slot.packageName))
            assertEquals("卸载已安装的 ${slot.label}", cardActionSummary(slot.packageName, other))
            val choices = MediaCardSlotPicker.choices(slots, setOf(other), slot.packageName)
            assertEquals(slot, choices.single { it.selected }.slot)
            assertFalse(choices.single { it.slot.packageName == other }.selectable)
        }
    }

    @Test fun systemAndRuntimeNotificationStatesAreIndependentOfMediaAccess() {
        assertEquals("已允许", islandNotificationLabel(true, true))
        assertEquals("系统通知已关闭", islandNotificationLabel(true, false))
        assertEquals("未授权", islandNotificationLabel(false, true))
        assertEquals("未授权 · 通知已关闭", islandNotificationLabel(false, false))
    }

    @Test fun advancedRowsStayWholeAcrossScrollOriginsAndCollapseRestoresHeader() {
        for (height in listOf(111, 124, 242, 340, 552)) {
            for (current in listOf(0, 115, 312, 400, 720)) {
                val result = advancedScrollTop(current, height, 280, 345, 456)
                assertTrue("两行都应可见", result <= 345 && result + height >= 456)
                if (height >= 176) assertTrue(result <= 280)
                val folded = advancedScrollTop(result, height, 280, 280, 334)
                assertTrue(folded <= 280 && folded + height >= 334)
            }
        }
        assertEquals(345, advancedScrollTop(270, 92, 280, 345, 456))
    }

    @Test fun effectGridIncludesCheckAndSpacingInMeasuredCapacity() {
        assertEquals(4, presetColumns(4, true, 458, 110, 6))
        assertEquals(2, presetColumns(4, true, 457, 110, 6))
        assertEquals(2, presetColumns(4, false, 650, 110, 6))
        assertEquals(1, presetColumns(4, true, 225, 110, 6))
        assertEquals(3, presetColumns(3, false, 246, 80, 3))
        assertEquals(1, presetColumns(3, true, 245, 80, 3))
    }

    private fun source(name: String) = File("src/main/java/dev/deepal/toolbox/$name.kt").readText()

    @Test fun mediaViewsKeepControllersAndDeferPermissionActions() {
        val hud = source("tools/HudLyricsPage")
        val rebuild = hud.substringAfter("private fun rebuild(").substringBefore("private fun mount(")
        assertTrue(rebuild.contains("SectionTabBar("))
        assertTrue(rebuild.contains("withTabs(tabs, pages)"))
        val frame = hud.substringAfter("private fun mount(").substringBefore("private fun body(")
        assertFalse(frame.contains("SectionTabBar("))
        assertTrue(frame.contains("pages.addView(next, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)"))
        assertTrue(frame.contains("tabs.select(tab.ordinal)"))
        assertTrue(frame.contains("ToolboxMotion.isMotionEnabled("))
        assertTrue(frame.contains("translationX(0f).alpha(1f).setDuration(240L)"))
        assertFalse(frame.contains("crossfadeIn("))
        assertTrue(hud.contains("operationPending == true && selected == MediaTab.CARD"))
        assertTrue(hud.contains("if (disposed || isTestingSpeed) return"))
        assertTrue(hud.contains("if (disposed || isRefreshing) return"))
        for (field in listOf("pure", "unmatched")) {
            assertTrue(hud.contains("canFillInput(${field}Draft, ${field}CustomInput?.isFocused == true)"))
        }
        for (panel in listOf("mediacard/MediaCardPanel", "island/SceneIslandPanel", "ambient/AmbientRhythmPanel")) {
            val code = source(panel)
            assertTrue(code.contains("twoPanePageRoot("))
            val render = code.substringAfter("private fun render()").substringBefore("\n    private fun")
            assertFalse(render.contains("Service.start("))
            assertFalse(render.contains("host.request"))
            assertFalse(render.contains("host.open"))
        }
        val card = source("mediacard/MediaCardPanel")
        assertTrue(card.contains("MediaCardSlotChooserDialog.create("))
        assertTrue(card.contains("if (installed) uninstall(target) else install(target)"))
        assertEquals(2, Regex("!matchesCardConfirmation").findAll(card).count())
        val island = source("island/SceneIslandPanel")
        assertTrue(island.contains("readPermission.render(hasAccess)"))
        assertTrue(island.contains("requestPostNotificationsAndStartIfNeeded(autoEnableOnGrant = false)"))
    }

    @Test fun cardProgressAndSelectionStaySeparateFromPickerAvailability() {
        val card = source("mediacard/MediaCardPanel")
        assertTrue(card.contains("operationProgress.setVisibilityAnimated(busy)"))
        assertTrue(card.contains("cardActionSummary(state.installedPackage, state.slotPackage)"))
        val row = source("mediacard/MediaCardSlotChooserDialog").substringAfter("private fun buildRow(")
        assertTrue(row.contains("isClickable = choice.selectable"))
        assertTrue(row.contains("if (choice.selected) context.roundedRipple(context.colorOf(R.color.tool_container), 14f)"))
        val title = row.substringAfter("context.text(choice.slot.label,").substringBefore("if (choice.slot.label")
        val pkg = row.substringAfter("context.text(choice.slot.packageName,").substringBefore("row.addView(")
        assertTrue(title.contains("maxLines = 1") && title.contains("TruncateAt.END"))
        assertTrue(pkg.contains("maxLines = 1") && pkg.contains("TruncateAt.MIDDLE"))
    }

    @Test fun ambientUsesLocalDisclosureAndResetsTheCheckWhenPermissionIsMissing() {
        val ambient = source("ambient/AmbientRhythmPanel")
        assertTrue(ambient.contains("advancedBody.bind(advancedHeader, advancedExpanded)"))
        assertTrue(ambient.contains("advancedBody.setExpanded(expanded)"))
        assertTrue(ambient.contains("advancedExpanded && permissionDeniedOnce && !notifyHost -> openSettingsButton"))
        assertTrue(ambient.contains("scroll.smoothScrollTo(0, y) else scroll.scrollTo(0, y)"))
        val revert = ambient.substringAfter("private fun revertToggle()").substringBefore("}")
        assertTrue(revert.contains("toggle.isChecked = false") && revert.contains("toggle.thumbIconDrawable = null"))
        val grid = ambient.substringAfter("private class PresetGrid(")
        assertTrue(grid.contains("ToolboxMotion.isMotionEnabled(") && grid.contains("check.crossfadeIn("))
        assertTrue(grid.contains("iconSize + iconGap + 2 * inset"))
        val preview = source("ambient/AmbientRhythmPreviewView")
        assertTrue(preview.contains("TypedValue.COMPLEX_UNIT_SP, 12f"))
        assertTrue(preview.contains("signal.attachPressFeedback(0.988f)"))
    }

    @Test fun hudRefreshFeedbackReportsActualFailureAndNoTrackState() {
        fun state(error: String = "", lyricState: String = "waiting", access: Boolean = true,
                  enabled: Boolean = true, title: String = "") = HudState(
            enabled = enabled, notificationAccess = access, running = true, dsiConnected = false,
            focusGranted = false, packageName = "", appLabel = "", songTitle = title, artist = "", album = "",
            lyricState = lyricState, currentLyric = "", nextLyric = "", next2Lyric = "", lyricsMessage = "",
            cached = false, lastError = error
        )
        assertTrue(HudLyricsPagePolicy.refreshResultMessage(state(error = "通道失败")).failure)
        assertTrue(HudLyricsPagePolicy.refreshResultMessage(state(access = false)).text.contains("媒体读取权限"))
        assertTrue(HudLyricsPagePolicy.refreshResultMessage(state()).text.contains("没有正在播放"))
        val track = state(title = "歌曲")
        assertTrue(HudLyricsPagePolicy.refreshResultMessage(track).failure)
        assertTrue(HudLyricsPagePolicy.refreshResultMessage(track.copy(dsiConnected = true, running = false)).failure)
        assertTrue(HudLyricsPagePolicy.refreshResultMessage(track.copy(dsiConnected = true, lastError = "连接失败")).failure)
        assertTrue(HudLyricsPagePolicy.refreshResultMessage(track.copy(lyricState = "blocked")).failure)
        assertTrue(HudLyricsPagePolicy.refreshResultMessage(track.copy(lyricState = "native")).text.contains("避让"))
        val searching = track.copy(dsiConnected = true, lyricState = "searching")
        assertTrue(HudLyricsPagePolicy.refreshResultMessage(searching).text.contains("正在匹配"))
        assertFalse(HudLyricsPagePolicy.refreshResultMessage(searching.copy(lyricState = "playing")).failure)
        assertFalse(HudLyricsPagePolicy.refreshResultMessage(state()).text.contains("已重连"))
    }

    @Test fun backAreaStopsAtButtonAndNeverInterceptsTitle() {
        val main = source("MainActivity")
        assertTrue(main.contains("uiContext.toolPx(48f)"))
        assertFalse(main.contains("toolbar.touchDelegate"))
        assertTrue(main.contains("setNavigationOnClickListener { showHome() }"))
    }

    @Test fun wholeRadioRowExposesTheSameStateAsItsCheckmarkOnRebuildAndRefresh() {
        val rows = source("ui/ExpandableOptionView")
        assertTrue(rows.contains("contentDescription = label"))
        assertTrue(rows.contains("info.className = \"android.widget.RadioButton\""))
        assertTrue(rows.contains("info.isCheckable = true"))
        assertTrue(rows.contains("info.isChecked = host.isSelected"))
        assertTrue(rows.contains("row.isSelected = selected"))
        assertEquals(2, rows.split("applyRowBackground(row, isSelected)").size - 1)
        val island = source("island/SceneIslandPanel")
        assertTrue(island.substringAfter("onExpandListener = {").substringBefore("host.onOptionExpanded()").contains("hideNotifyOptions()"))
        assertTrue(island.contains("notifyOptions.bind(notifyRow)"))
        assertTrue(island.substringAfter("private fun hideNotifyOptions()").substringBefore("private fun showNotifyOptions()")
            .contains("notifyOptions.setExpanded(false)"))
        assertTrue(island.contains("notifyOptions.setExpanded(true, scroll = true)"))
        assertTrue(island.contains("openNotifySettingsButton.doOnPreDraw"))
        assertTrue(source("ui/SettingsDisclosure").contains("setStateDescription(header, if (open) \"已展开\" else \"已收起\")"))
    }

    @Test fun pairingSelectionClearsOnlyItsOldManualFieldErrors() {
        val adb = source("tools/AdbInstallPage")
        assertTrue(adb.contains("clearManualFieldErrors()"))
        assertTrue(adb.contains("(hostInput?.parent?.parent as? TextInputLayout)?.error = null"))
        assertTrue(adb.contains("connectionPortLayout?.error = null"))
        assertTrue(adb.contains("if (host.isNotEmpty()) clearManualError(ManualField.HOST)"))
        assertTrue(adb.contains("if (connectionPort.isNotEmpty()) clearManualError(ManualField.PORT)"))
        assertTrue(adb.contains("if (statusText == field.prompt)"))
        assertNotEquals(ManualField.HOST.prompt, ManualField.PORT.prompt)
    }
}
