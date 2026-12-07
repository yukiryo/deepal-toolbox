package dev.deepal.toolbox

import dev.deepal.toolbox.autoscale.AutoScaleRule
import dev.deepal.toolbox.landscape.LandscapeApp
import dev.deepal.toolbox.landscape.LandscapeSyncPolicy
import dev.deepal.toolbox.prefs.BootPolicy
import dev.deepal.toolbox.prefs.NightModePolicy
import dev.deepal.toolbox.prefs.ToolboxPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class PreferencesRuleTest {
    @Test
    fun ruleModelProperties() {
        val rule = AutoScaleRule("com.example.app", "示例应用", 120)
        assertEquals(120, rule.percent)
        assertEquals("com.example.app", rule.packageName)
        assertEquals("示例应用", rule.label)
    }

    @Test
    fun parseAndSerializeRules() {
        val json = """[{"packageName":"com.app.one","appLabel":"应用一","scalePercent":150},{"packageName":"com.app.two","appLabel":"应用二","scalePercent":300}]"""
        val parsed = ToolboxPreferences.parseRulesJson(json)
        assertEquals(2, parsed.size)
        assertEquals("com.app.one", parsed[0].packageName)
        assertEquals("应用一", parsed[0].label)
        assertEquals(150, parsed[0].percent)
        assertEquals(200, parsed[1].percent) // clamped to 200

        val serialized = ToolboxPreferences.rulesToJson(parsed)
        assertTrue(serialized.contains("com.app.one"))
        assertTrue(serialized.contains("com.app.two"))
    }

    @Test
    fun parseLandscapeAppsJsonFiltersDeduplicatesAndFallsBack() {
        val json = """[
            {"packageName":"  com.app.video  ","appLabel":"视频"},
            {"packageName":"   ","appLabel":"空白包名"},
            {"packageName":"com.app.video","appLabel":"重复视频"},
            {"packageName":"com.app.map"},
            {"packageName":"com.app.music","appLabel":null}
        ]"""
        val parsed = ToolboxPreferences.parseLandscapeAppsJson(json)
        assertEquals(
            listOf(
                LandscapeApp("com.app.video", "视频"),
                LandscapeApp("com.app.map", "com.app.map"),
                LandscapeApp("com.app.music", "com.app.music")
            ),
            parsed
        )
    }

    @Test
    fun parseLandscapeAppsJsonHandlesMalformedInputs() {
        assertEquals(emptyList<LandscapeApp>(), ToolboxPreferences.parseLandscapeAppsJson(""))
        assertEquals(emptyList<LandscapeApp>(), ToolboxPreferences.parseLandscapeAppsJson("{not-json"))
        assertEquals(emptyList<LandscapeApp>(), ToolboxPreferences.parseLandscapeAppsJson("{}"))
        assertEquals(emptyList<LandscapeApp>(), ToolboxPreferences.parseLandscapeAppsJson("[123, null, {}]"))
    }

    @Test
    fun landscapeAppsToJsonDeduplicatesAndRoundTrips() {
        val serialized = ToolboxPreferences.landscapeAppsToJson(
            listOf(
                LandscapeApp(" com.app.one ", "应用一"),
                LandscapeApp("", "无效"),
                LandscapeApp("com.app.one", "应用一重复"),
                LandscapeApp("com.app.two", "   ")
            )
        )
        val roundTrip = ToolboxPreferences.parseLandscapeAppsJson(serialized)
        assertEquals(
            listOf(
                LandscapeApp("com.app.one", "应用一"),
                LandscapeApp("com.app.two", "com.app.two")
            ),
            roundTrip
        )
    }

    @Test
    fun landscapeLedgerSerializationFiltersAndRoundTrips() {
        val json = LandscapeSyncPolicy.ledgerToJson(
            listOf(
                LandscapeSyncPolicy.LandscapeLedgerEntry(
                    packageName = " com.example.media ",
                    label = "媒体",
                    status = LandscapeSyncPolicy.LedgerStatus.APPLIED,
                    updatedAtMs = 1700000000000L
                ),
                LandscapeSyncPolicy.LandscapeLedgerEntry(
                    packageName = "dev.deepal.toolbox",
                    label = "自身",
                    status = LandscapeSyncPolicy.LedgerStatus.APPLIED,
                    updatedAtMs = 1L
                )
            )
        )
        val parsed = LandscapeSyncPolicy.parseLedgerJson(json)
        assertEquals(1, parsed.size)
        assertEquals("com.example.media", parsed[0].packageName)
        assertEquals(LandscapeSyncPolicy.LedgerStatus.APPLIED, parsed[0].status)
    }

    @Test
    fun bootPolicyRespectsSkipAcrossEitherPreferenceStore() {
        assertFalse(
            BootPolicy.shouldStart(
                bootEnabled = true,
                currentBootCount = 12,
                stoppedBootCounts = listOf(-1, 12),
                currentElapsedRealtimeMs = 10_000L,
                stoppedElapsedRealtimesMs = listOf(0L, 0L)
            )
        )
        assertTrue(
            BootPolicy.shouldStart(
                bootEnabled = true,
                currentBootCount = 13,
                stoppedBootCounts = listOf(12, 12),
                currentElapsedRealtimeMs = 10_000L,
                stoppedElapsedRealtimesMs = listOf(0L, 0L)
            )
        )
        assertFalse(
            BootPolicy.shouldStart(
                bootEnabled = false,
                currentBootCount = 13,
                stoppedBootCounts = listOf(-1),
                currentElapsedRealtimeMs = 10_000L,
                stoppedElapsedRealtimesMs = listOf(0L)
            )
        )
    }

    @Test
    fun bootPolicyFormatsSignalHumanReadably() {
        val formatted = BootPolicy.formatSignal(
            action = "android.intent.action.BOOT_COMPLETED",
            timestampMs = 1_700_000_000_000L,
            zoneId = ZoneOffset.UTC
        )
        assertEquals("BOOT_COMPLETED (2023-11-14 22:13:20)", formatted)
        assertNull(BootPolicy.formatSignal("   ", 1_700_000_000_000L))
    }

    @Test
    fun nightModePolicyNormalizesValidAndInvalidValues() {
        assertEquals(NightModePolicy.MODE_SYSTEM, NightModePolicy.normalize(NightModePolicy.MODE_SYSTEM))
        assertEquals(NightModePolicy.MODE_LIGHT, NightModePolicy.normalize(NightModePolicy.MODE_LIGHT))
        assertEquals(NightModePolicy.MODE_DARK, NightModePolicy.normalize(NightModePolicy.MODE_DARK))
        assertEquals(NightModePolicy.MODE_SYSTEM, NightModePolicy.normalize(-1))
        assertEquals(NightModePolicy.MODE_SYSTEM, NightModePolicy.normalize(3))
        assertEquals(NightModePolicy.MODE_SYSTEM, NightModePolicy.normalize(99))
    }

    @Test
    fun nightModePolicyCyclesThreeStatesInDayAndNightSystemModes() {
        assertEquals(
            NightModePolicy.MODE_DARK,
            NightModePolicy.nextMode(NightModePolicy.MODE_SYSTEM, systemCurrentlyNight = false)
        )
        assertEquals(
            NightModePolicy.MODE_LIGHT,
            NightModePolicy.nextMode(NightModePolicy.MODE_DARK, systemCurrentlyNight = false)
        )
        assertEquals(
            NightModePolicy.MODE_SYSTEM,
            NightModePolicy.nextMode(NightModePolicy.MODE_LIGHT, systemCurrentlyNight = false)
        )
        assertEquals(
            NightModePolicy.MODE_SYSTEM,
            NightModePolicy.nextMode(99, systemCurrentlyNight = false)
        )

        assertEquals(
            NightModePolicy.MODE_LIGHT,
            NightModePolicy.nextMode(NightModePolicy.MODE_SYSTEM, systemCurrentlyNight = true)
        )
        assertEquals(
            NightModePolicy.MODE_DARK,
            NightModePolicy.nextMode(NightModePolicy.MODE_LIGHT, systemCurrentlyNight = true)
        )
        assertEquals(
            NightModePolicy.MODE_SYSTEM,
            NightModePolicy.nextMode(NightModePolicy.MODE_DARK, systemCurrentlyNight = true)
        )
        assertEquals(
            NightModePolicy.MODE_SYSTEM,
            NightModePolicy.nextMode(-1, systemCurrentlyNight = true)
        )
    }

    @Test
    fun nightModePolicyMapsAppCompatConstantsAndLabels() {
        assertEquals(-1, NightModePolicy.appCompatNightMode(NightModePolicy.MODE_SYSTEM))
        assertEquals(1, NightModePolicy.appCompatNightMode(NightModePolicy.MODE_LIGHT))
        assertEquals(2, NightModePolicy.appCompatNightMode(NightModePolicy.MODE_DARK))
        assertEquals(-1, NightModePolicy.appCompatNightMode(-99))
        assertEquals(-1, NightModePolicy.appCompatNightMode(42))

        assertEquals("跟随系统", NightModePolicy.label(NightModePolicy.MODE_SYSTEM))
        assertEquals("浅色模式", NightModePolicy.label(NightModePolicy.MODE_LIGHT))
        assertEquals("深色模式", NightModePolicy.label(NightModePolicy.MODE_DARK))
        assertEquals("跟随系统", NightModePolicy.label(-1))
        assertEquals("跟随系统", NightModePolicy.label(99))
    }

    @Test
    fun mediaEnhanceStatusPolicyReturnsActiveWhenAnySubFeatureEnabled() {
        assertFalse(
            MediaEnhanceStatusPolicy.isAnyEnabled(
                hudLyricsEnabled = false,
                mediaCardActive = false,
                ambientRhythmEnabled = false
            )
        )
        assertTrue(MediaEnhanceStatusPolicy.isAnyEnabled(hudLyricsEnabled = true, mediaCardActive = false, ambientRhythmEnabled = false))
        assertTrue(MediaEnhanceStatusPolicy.isAnyEnabled(hudLyricsEnabled = false, mediaCardActive = true, ambientRhythmEnabled = false))
        assertTrue(MediaEnhanceStatusPolicy.isAnyEnabled(hudLyricsEnabled = false, mediaCardActive = false, ambientRhythmEnabled = true))
        assertTrue(MediaEnhanceStatusPolicy.isAnyEnabled(hudLyricsEnabled = false, mediaCardActive = false, ambientRhythmEnabled = false, sceneIslandEnabled = true))
        assertTrue(MediaEnhanceStatusPolicy.isAnyEnabled(hudLyricsEnabled = true, mediaCardActive = true, ambientRhythmEnabled = true, sceneIslandEnabled = true))
    }
}
