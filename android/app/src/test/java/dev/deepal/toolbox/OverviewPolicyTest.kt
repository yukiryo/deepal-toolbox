package dev.deepal.toolbox

import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.privilege.*
import org.junit.Assert.*
import org.junit.Test

class OverviewPolicyTest {
    @Test fun allSixToolsAndFourMediaTargetsHaveExactlyOneOwner() {
        assertEquals(listOf("总览", "应用", "媒体", "后台", "关于"), RailDestination.entries.map { it.label })
        assertEquals(listOf("split-apk", "adb-install", "auto-scale", "force-landscape"), RailDestination.APPS.tools)
        assertEquals(listOf("hud-lyrics"), RailDestination.MEDIA.tools)
        assertEquals(listOf("background-boot"), RailDestination.BACKGROUND.tools)
        assertEquals(6, RailDestination.entries.flatMap { it.tools }.distinct().size)
        assertEquals(listOf("HUD 歌词", "主页卡片", "灵动岛", "氛围灯"), MediaTab.entries.map { it.label })
    }

    @Test fun groupCountsAreThreeValuedAndNeverCountRunningServices() {
        for (mask in 0..255) {
            val flags = List(8) { (mask and (1 shl it)) != 0 }
            val state = OverviewState(flags[0], flags[1], flags.slice(2..5), flags[6], flags[7])
            assertEquals(listOf(flags[0], flags[1], flags.slice(2..5).any { it }, flags[6] || flags[7]), state.groups)
            assertEquals(state.groups.count { it == true }, state.count)
        }
        val partial = OverviewState(false, false, listOf(null, true, null, false), null, true)
        assertEquals(2, partial.count)
        assertNull(partial.mediaCount)
        assertNull(partial.copy(media = listOf(null, false, false, false)).count)
        assertNull(partial.copy(boot = false).count)
        assertNull(partial.copy(auto = null).count)
    }

    @Test fun warningsDoNotMaskOrChangeSwitches() {
        val state = OverviewState(false, true, listOf(false, true, false, false), true, false,
            autoDesired = true, landscapeCount = 0, partial = 1, pending = 2, residual = 1,
            cardInstalled = false, running = false)
        assertEquals(3, state.count)
        assertTrue(state.autoText.contains("待恢复"))
        assertTrue(state.mediaText(MediaTab.CARD).contains("未安装"))
        assertTrue(state.backgroundText.contains("未运行"))
        for (warning in listOf("未选择", "部分写入", "待还原", "残留")) assertTrue(warning, warning in state.landscapeText)
        assertTrue("待还原" in state.copy(autoPending = true).autoText)
        assertTrue("未知" in state.copy(landscapeCount = null).landscapeText)
    }

    @Test fun onlyFreshResultsFromTheSelectedProbeAreTrusted() {
        val backend = PrivilegeBackend.LOCAL_ADB
        val state = PrivilegeBackendState(backend, PrivilegeAvailability.READY, 9)
        val sample = BackendSample(state, 500)
        assertTrue(sample.describe(backend, 600).contains("上次"))
        assertEquals("待检测", sample.describe(backend, 499))
        assertEquals("待检测", sample.describe(backend, 1000000))
        assertEquals("待检测", sample.describe(PrivilegeBackend.SHIZUKU, 600))
        assertEquals("待检测", sample.copy(state = state.copy(recoveryPending = true)).describe(backend, 600))
    }

    @Test fun onlyOwningSplitCanHandOffBeforeItFinishes() {
        assertTrue(canHandOff(true, "split-apk", true))
        assertFalse(canHandOff(true, "split-apk", false))
        assertFalse(canHandOff(true, "adb-install", true))
        assertFalse(canHandOff(true, "force-landscape", false))
        assertTrue(canHandOff(false, null, false))
    }

    @Test fun unverifiedOrSupersededResultsCannotDescribeTheCurrentBackend() {
        val selected = PrivilegeBackend.LOCAL_ADB
        val ready = PrivilegeBackendState(selected, PrivilegeAvailability.READY, 9)
        val sample = BackendSample(ready, 50)
        for (invalid in listOf(null, ready.copy(generation = 10), ready.copy(recoveryPending = true),
            ready.copy(availability = PrivilegeAvailability.NOT_CONNECTED), ready.copy(backend = PrivilegeBackend.SHIZUKU))) {
            assertEquals("待检测", sample.describe(selected, 100, invalid))
        }
        assertEquals("上次检测已就绪", sample.describe(selected, 30_050, ready))
        assertEquals("待检测", sample.describe(selected, 30_051, ready))
    }

    @Test fun delayedResultIsConsumedOnceEvenOnReentrantMount() {
        val delivery = PendingUiResult()
        var called = 0
        delivery.receive(false) { called++; delivery.deliver() }
        assertEquals(0, called)
        delivery.deliver()
        delivery.deliver()
        assertEquals(1, called)
        delivery.receive(true) { called++ }
        delivery.deliver()
        assertEquals(2, called)
    }
}
