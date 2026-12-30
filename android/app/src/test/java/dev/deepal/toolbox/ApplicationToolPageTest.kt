package dev.deepal.toolbox

import dev.deepal.toolbox.autoscale.AutoScaleState
import dev.deepal.toolbox.tools.landscapeDisplay
import dev.deepal.toolbox.tools.scaleDisplay
import dev.deepal.toolbox.tools.missingManualField
import dev.deepal.toolbox.tools.ManualField
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ApplicationToolPageTest {
    @Test fun notReadyActionsOnlyRevealExistingRemediesAndKeepFallbacks() {
        val root = File("src/main/java/dev/deepal/toolbox")
        val panel = root.resolve("ui/PrivilegeBackendStatusPanel.kt").readText()
        val reveal = panel.substringAfter("fun revealRemedy() {").substringBefore("internal open class ToolRowLayout")
        assertTrue(panel.contains("val tone = BadgeTone.WARNING"))
        assertTrue(reveal.contains("details.setExpanded(true, onExpanded = ::scrollToAction)"))
        assertTrue(reveal.contains("target.requestRectangleOnScreen("))
        assertFalse(reveal.contains("requestPermission(") || reveal.contains("performClick("))
        assertTrue(panel.contains("!available && this is ToolRowLayout"))
        assertTrue(panel.contains("toggle.isEnabled = available"))
        val kit = root.resolve("ui/ViewKit.kt").readText()
        assertTrue(kit.contains("if (help != null) help.revealRemedy() else action()"))
        assertTrue(kit.contains("val switch = toggle != null && blockedBy == null"))
        for (name in listOf("AutoScalePage", "ForceLandscapePage", "BackgroundBootPage", "AdbInstallPage")) {
            val source = root.resolve("tools/$name.kt").readText()
            assertTrue(name, source.contains(".bindSummary("))
            if (name == "AdbInstallPage") assertTrue(source.contains("allowSystemFallback = true"))
            if (name == "AutoScalePage" || name == "ForceLandscapePage") {
                assertTrue(name, source.contains("blockedBy = help"))
                assertTrue(name, source.contains("display.canToggle"))
            }
        }
    }

    @Test fun manualEntryPointsShowFirstMissingFieldWithoutRequiringAConnectionPort() {
        for (pairing in listOf(false, true)) {
            assertEquals(ManualField.HOST, missingManualField(" ", "", pairing))
            assertEquals(ManualField.HOST, missingManualField("", "filled", pairing))
            assertNull(missingManualField("filled", "filled", pairing))
        }
        assertEquals(ManualField.PORT, missingManualField("filled", " ", true))
        assertNull(missingManualField("filled", "", false))
    }

    @Test fun manualErrorsStayLocalAndRevealTheWholeFieldOnRepeatedTaps() {
        val install = source("tools/AdbInstallPage.kt")
        val missing = install.substringAfter("private fun showMissingManualField(").substringBefore("private fun connectSelectedDevice(")
        assertTrue(missing.contains("manualInputExpanded = true"))
        assertTrue(missing.contains("box.error = statusText"))
        assertTrue(missing.contains("box.requestRectangleOnScreen("))
        assertFalse(missing.contains("adbInstaller."))
        assertFalse(missing.contains("setText("))
        assertFalse(missing.contains("下方"))
        val guard = install.substringAfter("private fun showPairingDialog(").substringBefore("val manualPairing")
        assertTrue(guard.substringBefore("scope.launch").contains("if (showMissingManualField(pairing = true)) return"))
        assertTrue(install.contains("if (selectedEndpoint == null && showMissingManualField(pairing = false)) return"))
    }

    @Test fun restoreKeepsOneDisabledToneAndToolbarKeepsIndependentBackTarget() {
        val scale = source("tools/AutoScalePage.kt")
        assertTrue(scale.contains("restore.setToolAvailable(display.canRestore)"))
        assertFalse(scale.contains("restoreLabel.setTextColor("))
        val main = source("MainActivity.kt")
        assertTrue(main.contains("setNavigationOnClickListener { showHome() }"))
        assertTrue(main.contains("toolbar.navigationContentDescription = if (home) null else"))
    }

    @Test fun scaleDisplaySeparatesBootIntentFromReadbackAndLocksBusyActions() {
        val base = AutoScaleState(true, false, false, emptyList(), "", false, true, true)
        fun display(state: AutoScaleState = base, platform: Boolean = true,
                    busy: Boolean = false, desired: Boolean = false, rules: Boolean = true, loaded: Boolean = true) =
            scaleDisplay(state, platform, true, loaded, rules, desired, busy)
        assertTrue(display().canToggle)
        assertFalse(display(rules = false).canToggle)
        assertFalse(display(platform = false).canToggle)
        assertFalse(display(loaded = false).canToggle)
        assertFalse(display(base.copy(localAdbReady = false)).canToggle)
        assertFalse(display(base.copy(capabilityAvailable = false)).canToggle)
        assertFalse(display(desired = true).enabled)
        assertTrue(display(desired = true).clearBoot)
        assertTrue(display(base.copy(enabled = true, localAdbReady = false)).canToggle)
        assertFalse(display().canRestore)
        val pending = base.copy(pendingRestore = true)
        assertTrue(display(pending).canRestore)
        assertFalse(display(pending.copy(active = true)).canRestore)
        assertFalse(display(pending, busy = true).canRestore)
        assertFalse(display(pending, busy = true).canToggle)
        assertFalse(display(pending, platform = false).canRestore)
    }

    @Test fun landscapeDisplayOnlyReportsConfirmedAppsAndKeepsPendingResetReachable() {
        fun display(ready: Boolean = true, busy: Boolean = false, desired: Boolean = false,
                    selected: Int = 2, records: Int = 0, pending: Int = 0, confirmed: Int = 0, platform: Boolean = true) =
            landscapeDisplay(platform, ready, busy, desired, selected, records, pending, confirmed)
        assertFalse(display(selected = 0).canToggle)
        assertFalse(display(selected = 0).canRead)
        assertFalse(display(ready = false).canToggle)
        assertTrue(display(desired = true, ready = false).canToggle)
        assertFalse(display().canReset)
        assertTrue(display().canRead)
        assertTrue(display(selected = 0, records = 1, pending = 1, ready = false).canReset)
        assertEquals("待核对系统状态", display(desired = true, records = 2, confirmed = 0).status)
        assertTrue(display(desired = true, records = 2, confirmed = 1).status.contains("待核对"))
        assertTrue(display(desired = true, records = 2, pending = 1, confirmed = 2).status.contains("待处理"))
        assertTrue(display(desired = true, records = 2, confirmed = 2).status.contains("2/2"))
        for (locked in listOf(display(busy = true, desired = true), display(platform = false, records = 1))) {
            assertFalse(locked.canToggle || locked.canRead || locked.canReset)
        }
    }

    @Test fun controlledSwitchUsesReadbackAndDoesNotSendAnotherRequestOnRender() {
        val file = source("ui/PrivilegeBackendStatusPanel.kt").substringAfter("internal class ToolStateSwitch")
            .substringBefore("internal object PrivilegeBackendActions")
        assertTrue(file.contains("toggle.isChecked = checked"))
        assertFalse(file.contains("setOnCheckedChangeListener"))
        assertFalse(file.contains("toggle.toggle()"))
        val landscape = source("tools/ForceLandscapePage.kt")
        assertTrue(landscape.contains("关闭开关会停用并全部还原"))
        assertTrue(landscape.substringAfter("private fun toggleConfirmedEnabled()")
            .substringBefore("private fun readSystemState").contains("LandscapeCompatController.resetAll("))
        val scale = source("tools/AutoScalePage.kt")
        assertTrue(scale.contains("valueFrom = 25f") && scale.contains("valueTo = 200f"))
        assertTrue(scale.contains("savedRules.forEachIndexed") || scale.contains("savedRules.forEach {"))
        assertTrue(scale.contains("intArrayOf(50, 100, 125, 150)"))
        assertTrue(scale.contains("rowsByPackage[rule.packageName]?.slider !== slider"))
    }

    @Test fun wave3UiFixesKeepRowsStableAndUseSharedMotionAndAvailability() {
        val overview = source("ui/OverviewView.kt")
        assertTrue(overview.contains("override fun onSizeChanged"))
        assertFalse(overview.contains("override fun onMeasure"))
        assertTrue(overview.contains("groupDescription()"))
        assertTrue(overview.contains("buildCarHomeView("))
        val overviewState = source("ui/OverviewState.kt")
        assertTrue(overviewState.contains("\"待安装\""))
        val scale = source("tools/AutoScalePage.kt")
        assertTrue(scale.contains("rowsByPackage"))
        assertTrue(scale.contains("beginSmoothLayoutChange(durationMs = 220L)"))
        assertTrue(scale.contains("isHorizontalScrollBarEnabled = false"))
        assertTrue(scale.contains("activeDialog?.refreshTheme()"))
        assertTrue(scale.contains("正在读取应用"))
        val slider = source("tools/ScaleSlider.kt")
        assertTrue(slider.contains("FloatValueHolder") && slider.contains("dampingRatio = 0.72f") &&
            slider.contains("stiffness = 600f") && slider.contains("haloTintList"))
        assertFalse(slider.contains("if (!isEnabled) return"))
        val landscape = source("tools/ForceLandscapePage.kt")
        assertTrue(landscape.contains("setToolAvailable(canInteract && platformSupported)"))
        assertTrue(landscape.contains("addListRow") && landscape.contains("TruncateAt.MIDDLE"))
        assertTrue(landscape.contains("setVisibilityAnimated(nextStateText.isNotEmpty())"))
        val split = source("tools/SplitApkPage.kt")
        assertTrue(split.contains("apkNameForRow") && split.contains("TruncateAt.MIDDLE"))
        assertTrue(split.contains("choose?.setToolAvailable(!isBusy)"))
    }

    private fun source(name: String) = File("src/main/java/dev/deepal/toolbox", name).readText()
}
