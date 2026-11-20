package dev.deepal.toolbox

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.hud.HudDisplayOptions
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.hud.HudStatusPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HudDisplayOptionsTest {
    @Test
    fun unknownModeFallsBackToDefault() {
        assertEquals(HudDisplayOptions.MODE_DEFAULT, HudDisplayOptions.mode("unexpected"))
        assertEquals(
            HudDisplayOptions.UNMATCHED_DEFAULT,
            HudDisplayOptions.summary("unexpected", "自定义", HudDisplayOptions.UNMATCHED_DEFAULT)
        )
    }

    @Test
    fun customTextIsCleanedAndLimited() {
        assertEquals("一起 听听音乐", HudDisplayOptions.cleanCustom(" 一起\n听听音乐 "))
        assertEquals(80, HudDisplayOptions.cleanCustom("长".repeat(100)).length)
        assertEquals(
            HudDisplayOptions.PURE_MUSIC_DEFAULT,
            HudDisplayOptions.summary(
                HudDisplayOptions.MODE_CUSTOM,
                " \n ",
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            )
        )
    }

    @Test
    fun summariesMatchTheSelectedOption() {
        assertEquals(
            HudDisplayOptions.PURE_MUSIC_DEFAULT,
            HudDisplayOptions.summary(
                HudDisplayOptions.MODE_DEFAULT,
                "",
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            )
        )
        assertEquals(
            "歌名",
            HudDisplayOptions.summary(
                HudDisplayOptions.MODE_TITLE,
                "",
                HudDisplayOptions.UNMATCHED_DEFAULT
            )
        )
        assertEquals(
            "不显示",
            HudDisplayOptions.summary(
                HudDisplayOptions.MODE_OFF,
                "",
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            )
        )
    }

    @Test
    fun modeNormalizesOff() {
        assertEquals(HudDisplayOptions.MODE_OFF, HudDisplayOptions.mode("off"))
    }

    @Test
    fun parseStateReadsHudVisibilityAndMatchMetrics() {
        val state = HudGateway.parseState(
            """
            {
              "enabled": true,
              "notificationAccess": true,
              "running": true,
              "dsiConnected": false,
              "focusGranted": false,
              "lyricState": "searching",
              "hudVisible": false,
              "matchElapsedMs": 128,
              "matchSource": "kugou",
              "matchSummary": "酷狗音乐:命中(128ms)"
            }
            """.trimIndent()
        )
        assertEquals("searching", state.lyricState)
        assertFalse(state.hudVisible)
        assertEquals(128L, state.matchElapsedMs)
        assertEquals("kugou", state.matchSource)
        assertEquals("酷狗音乐:命中(128ms)", state.matchSummary)

        val negativeClamped = HudGateway.parseState("""{"matchElapsedMs":-50,"hudVisible":true}""")
        assertTrue(negativeClamped.hudVisible)
        assertEquals(0L, negativeClamped.matchElapsedMs)
    }

    @Test
    fun searchingAndHiddenStatesDescribeHudAvoidanceClearly() {
        assertEquals(
            "仪表通道：待命中（匹配期间 HUD 不显示）",
            HudStatusPolicy.connectionText(
                enabled = true,
                running = true,
                lyricState = "searching",
                hudVisible = false,
                dsiConnected = false,
                focusGranted = false
            )
        )
        assertEquals(
            "仪表通道：已隐藏（当前设置为不显示）",
            HudStatusPolicy.connectionText(
                enabled = true,
                running = true,
                lyricState = "instrumental",
                hudVisible = false,
                dsiConnected = false,
                focusGranted = false
            )
        )
        assertEquals(
            "仪表通道：已连接并取得 HUD 焦点",
            HudStatusPolicy.connectionText(
                enabled = true,
                running = true,
                lyricState = "ready",
                hudVisible = true,
                dsiConnected = true,
                focusGranted = true
            )
        )
        assertTrue(HudStatusPolicy.searchingDetail().contains("暂不显示"))
        assertTrue(HudStatusPolicy.searchingStatusText().contains("暂不显示"))
    }

    @Test
    fun sourceChipAndMetricsSuffixDistinguishCacheAndLiveMatches() {
        assertEquals("内存缓存", HudStatusPolicy.sourceChipLabel(true, "memory-cache", ""))
        assertEquals("本机缓存", HudStatusPolicy.sourceChipLabel(true, "disk-cache", ""))
        assertEquals("酷狗音乐", HudStatusPolicy.sourceChipLabel(false, "kugou", "酷狗音乐"))
        assertEquals("（内存缓存）", HudStatusPolicy.matchMetricsSuffix(true, "memory-cache", "", 0L))
        assertEquals("（本机缓存，3ms）", HudStatusPolicy.matchMetricsSuffix(true, "disk-cache", "", 3L))
        assertEquals("（酷狗音乐，42ms）", HudStatusPolicy.matchMetricsSuffix(false, "kugou", "酷狗音乐", 42L))
    }

    @Test
    fun diagnosticMappingAndRedactionStaySafeForHudEvents() {
        assertEquals(DiagnosticResult.START, HudStatusPolicy.mapDiagnosticResult("START"))
        assertEquals(DiagnosticResult.FAILURE, HudStatusPolicy.mapDiagnosticResult("FAILURE"))
        assertEquals(DiagnosticResult.SUCCESS, HudStatusPolicy.mapDiagnosticResult("SUCCESS"))
        assertEquals(DiagnosticResult.SUCCESS, HudStatusPolicy.mapDiagnosticResult(null))

        val sample = "匹配结束 状态=ready 来源=kugou 缓存=false 耗时=42ms 过程=酷狗音乐:命中(42ms)"
        assertEquals(sample, DiagnosticRedactor.redact(sample))
    }
}
