package dev.deepal.toolbox

import dev.deepal.toolbox.landscape.LandscapeApp
import dev.deepal.toolbox.landscape.LandscapeCompatRules
import dev.deepal.toolbox.landscape.LandscapeDumpParser
import dev.deepal.toolbox.landscape.LandscapeSyncPolicy
import dev.deepal.toolbox.landscape.LandscapeSyncPolicy.LandscapeLedgerEntry
import dev.deepal.toolbox.landscape.LandscapeSyncPolicy.LedgerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapePolicyTest {
    @Test
    fun packageWhitelistAcceptsValidNamesAndRejectsInjectionOrSelf() {
        assertTrue(LandscapeCompatRules.isValidPackageName("com.ss.android.ugc.aweme"))
        assertTrue(LandscapeCompatRules.isValidPackageName("com.example.app_123.v2"))
        assertFalse(LandscapeCompatRules.isValidPackageName(null))
        assertFalse(LandscapeCompatRules.isValidPackageName(""))
        assertFalse(LandscapeCompatRules.isValidPackageName("   "))
        assertFalse(LandscapeCompatRules.isValidPackageName("singleword"))
        assertFalse(LandscapeCompatRules.isValidPackageName(" com.example.app"))
        assertFalse(LandscapeCompatRules.isValidPackageName("com.example.app;rm -rf"))
        assertFalse(LandscapeCompatRules.isValidPackageName("com.example.app`id`"))
        assertFalse(LandscapeCompatRules.isValidPackageName("com.example.app\nwhoami"))
        assertFalse(LandscapeCompatRules.isValidPackageName("dev.deepal.toolbox"))
        assertFalse(LandscapeCompatRules.isValidPackageName("com." + "a".repeat(126)))
    }

    @Test
    fun normalizeTargetPackagesTrimsFiltersAndDeduplicates() {
        val normalized = LandscapeCompatRules.normalizeTargetPackages(
            listOf(
                " com.example.video ",
                "",
                "   ",
                "dev.deepal.toolbox",
                "bad;pkg",
                "com.example.reader",
                "com.example.video",
                "com.example.map "
            )
        )
        assertEquals(
            listOf("com.example.video", "com.example.reader", "com.example.map"),
            normalized
        )
        assertEquals(emptyList<String>(), LandscapeCompatRules.normalizeTargetPackages(null))
    }

    @Test
    fun enableAndResetCommandsBuildExactArgvWithoutShellOrResetAll() {
        val pkg = "com.ss.android.ugc.aweme"
        val enableCmds = LandscapeCompatRules.enableCommands(pkg)
        assertEquals(5, enableCmds.size)
        assertEquals(listOf("am", "compat", "enable", "FORCE_RESIZE_APP", pkg), enableCmds[0])
        assertEquals(listOf("am", "compat", "enable", "265464455", pkg), enableCmds[1])
        assertEquals(listOf("am", "compat", "enable", "265451093", pkg), enableCmds[2])
        assertEquals(listOf("am", "compat", "enable", "254631730", pkg), enableCmds[3])
        assertEquals(listOf("am", "compat", "disable", "265452344", pkg), enableCmds[4])

        val resetCmds = LandscapeCompatRules.resetCommands(pkg)
        assertEquals(5, resetCmds.size)
        assertEquals(listOf("am", "compat", "reset", "FORCE_RESIZE_APP", pkg), resetCmds[0])
        assertEquals(listOf("am", "compat", "reset", "265464455", pkg), resetCmds[1])
        assertEquals(listOf("am", "compat", "reset", "265451093", pkg), resetCmds[2])
        assertEquals(listOf("am", "compat", "reset", "254631730", pkg), resetCmds[3])
        assertEquals(listOf("am", "compat", "reset", "265452344", pkg), resetCmds[4])
        assertTrue(resetCmds.flatten().none { it == "reset-all" })

        assertThrows(IllegalArgumentException::class.java) {
            LandscapeCompatRules.enableCommands("dev.deepal.toolbox")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LandscapeCompatRules.resetCommands("com.example.app;id")
        }
    }

    @Test
    fun dumpParserHandlesStandardAospLinesAndExpectedMatchingCounts() {
        val pkg = "com.ss.android.ugc.aweme"
        val dump = """
            ChangeId(174042936; name=FORCE_RESIZE_APP; disabled; packageOverrides={com.other=false, $pkg=true}; rawOverrides={}; overridable)
            ChangeId(265464455; name=OVERRIDE_ANY_ORIENTATION; disabled; packageOverrides={$pkg=true}; rawOverrides={$pkg=PackageOverride(minVersion=0, maxVersion=999999999, enabled=true)}; overridable)
            ChangeId(265451093; name=OVERRIDE_UNDEFINED_ORIENTATION_TO_NOSENSOR; disabled; packageOverrides={$pkg=true})
            ChangeId(254631730; name=OVERRIDE_ENABLE_COMPAT_IGNORE_REQUESTED_ORIENTATION; disabled; packageOverrides={$pkg=true})
            ChangeId(265452344; name=OVERRIDE_UNDEFINED_ORIENTATION_TO_PORTRAIT; disabled; packageOverrides={$pkg=false})
        """.trimIndent()

        val full = LandscapeDumpParser.parseSingle(pkg, dump)
        assertEquals(5, full.totalOverrideCount)
        assertEquals(5, full.matchedExpectedCount)
        assertTrue(full.isFullyApplied)
        assertFalse(full.isClean)
        assertEquals(true, full.records["174042936"]?.enabled)
        assertEquals(false, full.records["265452344"]?.enabled)

        // 若最后一项被设为 true（与 expectedEnabled=false 相反），总覆写仍为 5 但命中预期应降为 4
        val mismatchedDump = dump.replace("$pkg=false", "$pkg=true")
        val partial = LandscapeDumpParser.parseSingle(pkg, mismatchedDump)
        assertEquals(5, partial.totalOverrideCount)
        assertEquals(4, partial.matchedExpectedCount)
        assertFalse(partial.isFullyApplied)
    }

    @Test
    fun dumpParserFallsBackToRawOverridesWithNestedParenthesesAndExactBoundaries() {
        val pkg = "com.ss.android.ugc.aweme"
        val dump = """
            ChangeId(174042936; name=FORCE_RESIZE_APP; packageOverrides={com.ss.android.ugc.aweme.lite=true, my.com.ss.android.ugc.aweme=true, com.ss.android.ugc.aweme2=false}; rawOverrides={com.ss.android.ugc.aweme.lite=PackageOverride(enabled=true), $pkg=PackageOverride(minVersionCode=0, maxVersionCode=9223372036854775807, enabled=true)})
            ChangeId(265452344; name=OVERRIDE_UNDEFINED_ORIENTATION_TO_PORTRAIT; packageOverrides={}; rawOverrides={$pkg=PackageOverride(minVersionCode=1, enabled=false)})
        """.trimIndent()

        val readback = LandscapeDumpParser.parseSingle(pkg, dump)
        assertEquals(2, readback.totalOverrideCount)
        assertEquals(2, readback.matchedExpectedCount)
        assertEquals(true, readback.records["174042936"]?.enabled)
        assertEquals(false, readback.records["265452344"]?.enabled)

        // 前缀/包含子串包名绝不能互相污染
        val otherReadback = LandscapeDumpParser.parseSingle("com.ss.android.ugc.aweme.helper", dump)
        assertTrue(otherReadback.isClean)
    }

    @Test
    fun dumpParserHandlesOverlongLinesAndMultiPackageStreamingWithoutRegexFailure() {
        val targetA = "com.example.video"
        val targetB = "com.example.reader"
        val noise = (1..700).joinToString(", ") { "com.unrelated.package$it=false" }
        assertTrue(noise.length > 15_000)

        val line1 = "ChangeId(174042936; name=FORCE_RESIZE_APP; packageOverrides={$noise, $targetA=true, $targetB=false}; overridable)"
        val line2 = "ChangeId(265452344; name=OVERRIDE_UNDEFINED_ORIENTATION_TO_PORTRAIT; packageOverrides={$targetA=false, $noise})"
        // 混合畸形行、未闭合括号、空白与无关 ChangeId
        val malformed = listOf(
            "ChangeId(999999999; packageOverrides={$targetA=true})",
            "ChangeId(265464455; packageOverrides={$targetA=true",
            "packageOverrides={{broken}",
            line1,
            line2
        ).joinToString("\n")

        val filter = LandscapeDumpParser.MultiPackageDumpFilter(setOf(targetA, targetB))
        malformed.lineSequence().forEach { filter.accept(it) }
        val results = filter.results()

        assertEquals(2, results.size)
        assertEquals(true, results[targetA]?.records?.get("174042936")?.enabled)
        assertEquals(false, results[targetA]?.records?.get("265452344")?.enabled)
        assertEquals(2, results[targetA]?.matchedExpectedCount)
        assertEquals(false, results[targetB]?.records?.get("174042936")?.enabled)
        assertEquals(0, results[targetB]?.matchedExpectedCount)
    }

    @Test
    fun ledgerJsonRoundTripsAndToleratesMalformedInput() {
        val entries = listOf(
            LandscapeLedgerEntry(" com.app.one ", "应用一", LedgerStatus.APPLIED, 100L),
            LandscapeLedgerEntry("com.app.one", "重复包名", LedgerStatus.PENDING_RESET, 200L),
            LandscapeLedgerEntry("invalid", "非法", LedgerStatus.APPLIED, 300L),
            LandscapeLedgerEntry("com.app.two", "   ", LedgerStatus.PENDING_RESET, 400L)
        )
        val json = LandscapeSyncPolicy.ledgerToJson(entries)
        val decoded = LandscapeSyncPolicy.parseLedgerJson(json)
        assertEquals(
            listOf(
                LandscapeLedgerEntry("com.app.one", "应用一", LedgerStatus.APPLIED, 100L),
                LandscapeLedgerEntry("com.app.two", "com.app.two", LedgerStatus.PENDING_RESET, 400L)
            ),
            decoded
        )

        assertEquals(emptyList<LandscapeLedgerEntry>(), LandscapeSyncPolicy.parseLedgerJson(""))
        assertEquals(emptyList<LandscapeLedgerEntry>(), LandscapeSyncPolicy.parseLedgerJson("{broken"))
        val unknownStatus = LandscapeSyncPolicy.parseLedgerJson(
            """[{"packageName":"com.app.three","appLabel":"三","status":"FUTURE_STATUS","updatedAtMs":-5}]"""
        )
        assertEquals(1, unknownStatus.size)
        assertEquals(LedgerStatus.PENDING_RESET, unknownStatus[0].status)
        assertEquals(0L, unknownStatus[0].updatedAtMs)
    }

    @Test
    fun planSyncCoversIncrementalApplyRemoveUninstallAndDisable() {
        val video = LandscapeApp("com.example.video", "视频")
        val reader = LandscapeApp("com.example.reader", "阅读")
        val gone = LandscapeApp("com.example.gone", "已卸载")
        val legacy = LandscapeLedgerEntry("com.example.old", "旧应用", LedgerStatus.APPLIED, 10L)
        val videoLedger = LandscapeLedgerEntry("com.example.video", "视频", LedgerStatus.APPLIED, 20L)
        val installed = setOf("com.example.video", "com.example.reader", "com.example.old")

        // 开启状态：video 已 APPLIED 不重复写；reader 新增需写入；gone 已卸载过滤；legacy 移出列表需精准还原
        val incremental = LandscapeSyncPolicy.planSync(
            desiredEnabled = true,
            selectedApps = listOf(video, reader, gone),
            ledger = listOf(videoLedger, legacy),
            isInstalled = { it in installed }
        )
        assertEquals(listOf(video, reader), incremental.keptSelected)
        assertEquals(listOf(gone), incremental.droppedUninstalledSelected)
        assertEquals(listOf(reader), incremental.toApply)
        assertEquals(listOf(legacy), incremental.toReset)

        // 强刷全写
        val forced = LandscapeSyncPolicy.planSync(
            desiredEnabled = true,
            selectedApps = listOf(video, reader),
            ledger = listOf(videoLedger),
            isInstalled = { it in installed },
            forceReapplyAll = true
        )
        assertEquals(listOf(video, reader), forced.toApply)

        // 停用状态：不写入任何项，台账内全部进入精准还原
        val disabled = LandscapeSyncPolicy.planSync(
            desiredEnabled = false,
            selectedApps = listOf(video, reader),
            ledger = listOf(videoLedger, legacy),
            isInstalled = { it in installed }
        )
        assertTrue(disabled.toApply.isEmpty())
        assertEquals(listOf(videoLedger, legacy), disabled.toReset)
    }

    @Test
    fun ledgerStateTransitionsHandlePartialApplyAndUninstalledReset() {
        val app = LandscapeApp("com.example.video", "视频")
        val emptyMap = emptyMap<String, LandscapeLedgerEntry>()

        val zeroOk = LandscapeSyncPolicy.nextLedgerAfterApply(emptyMap, app, succeededCount = 0, nowMs = 1L)
        assertTrue(zeroOk.isEmpty())

        val partialOk = LandscapeSyncPolicy.nextLedgerAfterApply(emptyMap, app, succeededCount = 3, nowMs = 2L)
        assertEquals(LedgerStatus.PARTIAL, partialOk[app.packageName]?.status)

        val fullOk = LandscapeSyncPolicy.nextLedgerAfterApply(partialOk, app, succeededCount = 5, nowMs = 3L)
        assertEquals(LedgerStatus.APPLIED, fullOk[app.packageName]?.status)

        val entry = fullOk.getValue(app.packageName)
        // 还原失败且仍在机：保留台账并转 PENDING_RESET
        val failedResetInstalled = LandscapeSyncPolicy.nextLedgerAfterReset(fullOk, entry, succeededCount = 2, installed = true, nowMs = 4L)
        assertEquals(LedgerStatus.PENDING_RESET, failedResetInstalled[app.packageName]?.status)

        // 应用已卸载时：即使还原命令没成功也清除台账不死等
        val failedResetUninstalled = LandscapeSyncPolicy.nextLedgerAfterReset(fullOk, entry, succeededCount = 0, installed = false, nowMs = 5L)
        assertTrue(failedResetUninstalled.isEmpty())

        // 5/5 全部还原成功：清除台账
        val fullReset = LandscapeSyncPolicy.nextLedgerAfterReset(fullOk, entry, succeededCount = 5, installed = true, nowMs = 6L)
        assertTrue(fullReset.isEmpty())
    }
}
