package dev.deepal.toolbox

import dev.deepal.toolbox.ui.OnboardingPolicy
import dev.deepal.toolbox.ui.OnboardingPolicy.LaunchDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPolicyTest {
    @Test
    fun phoneQuickInstallAppearsOnlyOnTheWelcomeStepForEligibleDevices() {
        assertTrue(OnboardingPolicy.showPhoneQuickInstallBanner(1, true))
        assertFalse(OnboardingPolicy.showPhoneQuickInstallBanner(2, true))
        assertFalse(OnboardingPolicy.showPhoneQuickInstallBanner(3, true))
        assertTrue(OnboardingPolicy.showPhoneQuickInstallBanner(0, true))
        assertFalse(OnboardingPolicy.showPhoneQuickInstallBanner(9, true))
        for (step in -1..4) assertFalse(OnboardingPolicy.showPhoneQuickInstallBanner(step, false))
        assertEquals("phone_quick_install", OnboardingPolicy.REASON_PHONE_QUICK_INSTALL)
    }

    @Test
    fun decideOnLaunchDistinguishesFreshUpgradeAndCompleted() {
        assertEquals(
            LaunchDecision.SHOW_ONBOARDING,
            OnboardingPolicy.decideOnLaunch(
                completed = false,
                firstInstallTimeMs = 1_700_000_000_000L,
                lastUpdateTimeMs = 1_700_000_000_000L,
                hasExistingUserPrefs = false
            )
        )
        assertEquals(
            LaunchDecision.SKIP_ALREADY_COMPLETED,
            OnboardingPolicy.decideOnLaunch(
                completed = true,
                firstInstallTimeMs = 1_700_000_000_000L,
                lastUpdateTimeMs = 1_700_000_000_000L,
                hasExistingUserPrefs = false
            )
        )
        assertEquals(
            LaunchDecision.SKIP_EXISTING_USER_UPGRADE,
            OnboardingPolicy.decideOnLaunch(
                completed = false,
                firstInstallTimeMs = 1_700_000_000_000L,
                lastUpdateTimeMs = 1_700_000_005_000L,
                hasExistingUserPrefs = false
            )
        )
        assertEquals(
            LaunchDecision.SKIP_EXISTING_USER_UPGRADE,
            OnboardingPolicy.decideOnLaunch(
                completed = false,
                firstInstallTimeMs = 1_700_000_000_000L,
                lastUpdateTimeMs = 1_700_000_000_000L,
                hasExistingUserPrefs = true
            )
        )
    }

    @Test
    fun hasLegacyPreferenceKeysIgnoresBootStageMetadataOnly() {
        val freshInstallMap = mapOf(
            "display" to emptySet(),
            OnboardingPolicy.BOOT_DEVICE_STORE to setOf("lastStage", "lastStageAt")
        )
        assertFalse(OnboardingPolicy.hasLegacyPreferenceKeys(freshInstallMap))

        val bootEnabledMap = mapOf(
            OnboardingPolicy.BOOT_DEVICE_STORE to setOf("lastStage", "lastStageAt", "enabled")
        )
        assertTrue(OnboardingPolicy.hasLegacyPreferenceKeys(bootEnabledMap))

        val otherStoreMap = mapOf(
            OnboardingPolicy.BOOT_DEVICE_STORE to setOf("lastStage"),
            "hud-lyrics-v1" to setOf("enabled")
        )
        assertTrue(OnboardingPolicy.hasLegacyPreferenceKeys(otherStoreMap))
    }

    @Test
    fun deferStartupUpdateOnlyWhenShowingOnboarding() {
        assertTrue(OnboardingPolicy.shouldDeferStartupUpdate(LaunchDecision.SHOW_ONBOARDING))
        assertFalse(OnboardingPolicy.shouldDeferStartupUpdate(LaunchDecision.SKIP_ALREADY_COMPLETED))
        assertFalse(OnboardingPolicy.shouldDeferStartupUpdate(LaunchDecision.SKIP_EXISTING_USER_UPGRADE))
    }

    @Test
    fun stepNavigationLabelsAndBounds() {
        assertEquals(1, OnboardingPolicy.normalizeStep(0))
        assertEquals(3, OnboardingPolicy.normalizeStep(9))
        assertEquals("欢迎使用深蓝L06工具箱", OnboardingPolicy.stepTitle(1))
        assertEquals("6 大核心工具速览", OnboardingPolicy.stepTitle(2))
        assertEquals("常用前提检查（按需准备）", OnboardingPolicy.stepTitle(3))
        assertEquals("1 / 3", OnboardingPolicy.stepBadge(1))
        assertEquals("3 / 3", OnboardingPolicy.stepBadge(3))
        assertEquals("下一步", OnboardingPolicy.primaryButtonLabel(1))
        assertEquals("下一步", OnboardingPolicy.primaryButtonLabel(2))
        assertEquals("开始使用", OnboardingPolicy.primaryButtonLabel(3))
        assertFalse(OnboardingPolicy.showBackButton(1))
        assertTrue(OnboardingPolicy.showBackButton(2))
        assertTrue(OnboardingPolicy.showBackButton(3))
    }

    @Test
    fun toolGridColumnsSwitchesToSingleColumnAtHighScaleOrNarrowDialog() {
        assertEquals(2, OnboardingPolicy.toolGridColumns(dialogWidthDp = 560f, scalePercent = 100))
        assertEquals(2, OnboardingPolicy.toolGridColumns(dialogWidthDp = 560f, scalePercent = 150))
        assertEquals(1, OnboardingPolicy.toolGridColumns(dialogWidthDp = 560f, scalePercent = 175))
        assertEquals(1, OnboardingPolicy.toolGridColumns(dialogWidthDp = 560f, scalePercent = 200))
        assertEquals(1, OnboardingPolicy.toolGridColumns(dialogWidthDp = 420f, scalePercent = 100))
    }

    @Test
    fun resolveLocalAdbDisplayCoversAllFourStates() {
        val checking = OnboardingPolicy.resolveLocalAdbDisplay(
            checked = false,
            ready = false,
            transportName = "NONE",
            directPort = 5555,
            statusMessage = ""
        )
        assertEquals(OnboardingPolicy.LocalAdbCheckKind.CHECKING, checking.kind)
        assertEquals("检查中", checking.badgeLabel)
        assertTrue(checking.detailText.contains("5555"))

        val direct = OnboardingPolicy.resolveLocalAdbDisplay(
            checked = true,
            ready = true,
            transportName = "DIRECT_5555",
            directPort = 5555,
            statusMessage = "本机 ADB 已就绪（直连端口 5555）"
        )
        assertEquals(OnboardingPolicy.LocalAdbCheckKind.READY_DIRECT, direct.kind)
        assertEquals("已就绪", direct.badgeLabel)
        assertTrue(direct.showRetryButton)
        assertTrue(direct.showConfigButton)

        val wireless = OnboardingPolicy.resolveLocalAdbDisplay(
            checked = true,
            ready = true,
            transportName = "WIRELESS_DEBUG",
            directPort = 5555,
            statusMessage = ""
        )
        assertEquals(OnboardingPolicy.LocalAdbCheckKind.READY_WIRELESS, wireless.kind)
        assertEquals("无线就绪", wireless.badgeLabel)
        assertTrue(wireless.detailText.contains("本机无线调试已就绪"))

        val notReady = OnboardingPolicy.resolveLocalAdbDisplay(
            checked = true,
            ready = false,
            transportName = "NONE",
            directPort = 5556,
            statusMessage = ""
        )
        assertEquals(OnboardingPolicy.LocalAdbCheckKind.NOT_READY, notReady.kind)
        assertEquals("未就绪", notReady.badgeLabel)
        assertTrue(notReady.detailText.contains("5556"))
    }

    @Test
    fun resolveBackgroundDisplayCoversAllFourCombinations() {
        val bothMissing = OnboardingPolicy.resolveBackgroundDisplay(batteryExempt = false, notificationsGranted = false)
        assertFalse(bothMissing.ready)
        assertEquals("待完善", bothMissing.badgeLabel)
        assertTrue(bothMissing.showBatteryButton)
        assertTrue(bothMissing.showNotificationButton)

        val onlyNotif = OnboardingPolicy.resolveBackgroundDisplay(batteryExempt = false, notificationsGranted = true)
        assertFalse(onlyNotif.ready)
        assertTrue(onlyNotif.showBatteryButton)
        assertFalse(onlyNotif.showNotificationButton)

        val onlyBattery = OnboardingPolicy.resolveBackgroundDisplay(batteryExempt = true, notificationsGranted = false)
        assertFalse(onlyBattery.ready)
        assertFalse(onlyBattery.showBatteryButton)
        assertTrue(onlyBattery.showNotificationButton)

        val ready = OnboardingPolicy.resolveBackgroundDisplay(batteryExempt = true, notificationsGranted = true)
        assertTrue(ready.ready)
        assertEquals("已就绪", ready.badgeLabel)
        assertFalse(ready.showBatteryButton)
        assertFalse(ready.showNotificationButton)
    }
}
