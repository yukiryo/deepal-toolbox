package dev.deepal.toolbox

import dev.deepal.toolbox.ui.OnboardingPolicy
import dev.deepal.toolbox.ui.OnboardingPolicy.LaunchDecision
import dev.deepal.toolbox.ui.OnboardingPolicy.ShizukuAction
import dev.deepal.toolbox.ui.OnboardingPolicy.ShizukuStatusKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPolicyTest {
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
    fun resolveShizukuDisplayCoversAllFiveStatesAndOfficialUrls() {
        assertEquals("https://github.com/RikkaApps/Shizuku/releases", OnboardingPolicy.SHIZUKU_RELEASES_URL)
        assertEquals("https://shizuku.rikka.app/zh-hans/", OnboardingPolicy.SHIZUKU_GUIDE_URL)

        val ready = OnboardingPolicy.resolveShizukuDisplay(installed = true, running = true, granted = true, preV11 = false)
        assertEquals(ShizukuStatusKind.READY, ready.kind)
        assertEquals("已就绪", ready.badgeLabel)
        assertEquals(ShizukuAction.NONE, ready.primaryAction)
        assertNull(ready.primaryActionLabel)
        assertFalse(ready.showGuideLink)

        val preV11 = OnboardingPolicy.resolveShizukuDisplay(installed = true, running = true, granted = false, preV11 = true)
        assertEquals(ShizukuStatusKind.UNAUTHORIZED, preV11.kind)
        assertEquals("版本过低", preV11.badgeLabel)
        assertEquals(ShizukuAction.DOWNLOAD, preV11.primaryAction)
        assertEquals("下载 Shizuku", preV11.primaryActionLabel)
        assertTrue(preV11.showGuideLink)

        val unauthorized = OnboardingPolicy.resolveShizukuDisplay(installed = true, running = true, granted = false, preV11 = false)
        assertEquals(ShizukuStatusKind.UNAUTHORIZED, unauthorized.kind)
        assertEquals("待授权", unauthorized.badgeLabel)
        assertEquals(ShizukuAction.AUTHORIZE, unauthorized.primaryAction)
        assertEquals("授权 Shizuku", unauthorized.primaryActionLabel)
        assertTrue(unauthorized.showGuideLink)

        val stopped = OnboardingPolicy.resolveShizukuDisplay(installed = true, running = false, granted = false, preV11 = false)
        assertEquals(ShizukuStatusKind.STOPPED, stopped.kind)
        assertEquals("未启动", stopped.badgeLabel)
        assertEquals(ShizukuAction.OPEN_APP, stopped.primaryAction)
        assertEquals("打开 Shizuku", stopped.primaryActionLabel)
        assertTrue(stopped.showGuideLink)

        val uninstalled = OnboardingPolicy.resolveShizukuDisplay(installed = false, running = false, granted = false, preV11 = false)
        assertEquals(ShizukuStatusKind.UNINSTALLED, uninstalled.kind)
        assertEquals("未安装", uninstalled.badgeLabel)
        assertEquals(ShizukuAction.DOWNLOAD, uninstalled.primaryAction)
        assertEquals("下载 Shizuku", uninstalled.primaryActionLabel)
        assertTrue(uninstalled.showGuideLink)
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
