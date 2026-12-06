package dev.deepal.toolbox

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.hud.HudDisplayOptions
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.hud.HudLyricSources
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
        assertEquals(HudLyricSources.SOURCE_AUTO, state.preferredSource)
        assertTrue(state.sourceLatencies.isEmpty())

        val negativeClamped = HudGateway.parseState("""{"matchElapsedMs":-50,"hudVisible":true}""")
        assertTrue(negativeClamped.hudVisible)
        assertEquals(0L, negativeClamped.matchElapsedMs)
    }

    @Test
    fun parseStateReadsPreferredSourceAndSourceLatencies() {
        val state = HudGateway.parseState(
            """
            {
              "enabled": true,
              "preferredSource": "qq",
              "sourceLatencies": {
                "netease": 86,
                "qq": 135,
                "kugou": -1,
                "lrclib": 0,
                "ignored": 12
              }
            }
            """.trimIndent()
        )
        assertEquals(HudLyricSources.SOURCE_QQ, state.preferredSource)
        assertEquals(
            mapOf(
                HudLyricSources.SOURCE_NETEASE to 86L,
                HudLyricSources.SOURCE_QQ to 135L,
                HudLyricSources.SOURCE_KUGOU to -1L,
                HudLyricSources.SOURCE_LRCLIB to -1L
            ),
            state.sourceLatencies
        )

        val fallback = HudGateway.parseState("""{"preferredSource":"invalid"}""")
        assertEquals(HudLyricSources.SOURCE_AUTO, fallback.preferredSource)
        assertTrue(fallback.sourceLatencies.isEmpty())
    }

    @Test
    fun parseStateReadsShowIconWithDefaultTrue() {
        assertTrue(HudGateway.parseState("{}").showIcon)
        assertFalse(HudGateway.parseState("""{"showIcon":false}""").showIcon)
        assertTrue(HudGateway.parseState("""{"showIcon":true}""").showIcon)
    }

    @Test
    fun lyricSourcesNormalizeLabelAndOptionIndexCoverAllOptions() {
        assertEquals(
            listOf("auto", "netease", "qq", "kugou", "lrclib"),
            HudLyricSources.ALL_OPTIONS
        )
        assertEquals(
            listOf("netease", "qq", "kugou", "lrclib"),
            HudLyricSources.PROVIDERS
        )
        assertEquals("auto", HudLyricSources.normalize(null))
        assertEquals("auto", HudLyricSources.normalize("unknown"))
        assertEquals("netease", HudLyricSources.normalize("netease"))
        assertEquals("qq", HudLyricSources.normalize("qq"))
        assertEquals("kugou", HudLyricSources.normalize("kugou"))
        assertEquals("lrclib", HudLyricSources.normalize("lrclib"))

        assertEquals("自动选择", HudLyricSources.label("auto"))
        assertEquals("网易云音乐", HudLyricSources.label("netease"))
        assertEquals("QQ 音乐", HudLyricSources.label("qq"))
        assertEquals("酷狗音乐", HudLyricSources.label("kugou"))
        assertEquals("LRCLIB", HudLyricSources.label("lrclib"))
        assertEquals("自动选择", HudLyricSources.label("unknown"))

        assertEquals(0, HudLyricSources.optionIndex("auto"))
        assertEquals(1, HudLyricSources.optionIndex("netease"))
        assertEquals(2, HudLyricSources.optionIndex("qq"))
        assertEquals(3, HudLyricSources.optionIndex("kugou"))
        assertEquals(4, HudLyricSources.optionIndex("lrclib"))
        assertEquals(0, HudLyricSources.optionIndex("invalid"))
    }

    @Test
    fun lyricSourcesFormatOptionItemsCoversEmptyMixedAndTimeout() {
        assertEquals(
            listOf(
                "自动选择（推荐）",
                "网易云音乐",
                "QQ 音乐",
                "酷狗音乐",
                "LRCLIB"
            ),
            HudLyricSources.formatOptionItems(emptyMap())
        )

        val mixed = mapOf(
            "netease" to 120L,
            "qq" to 78L,
            "kugou" to -1L
        )
        assertEquals(
            listOf(
                "自动选择（推荐） · 最快 78ms",
                "网易云音乐 · 120ms",
                "QQ 音乐 · 78ms",
                "酷狗音乐 · 超时",
                "LRCLIB"
            ),
            HudLyricSources.formatOptionItems(mixed)
        )

        val allTimeout = mapOf(
            "netease" to -1L,
            "qq" to 0L,
            "kugou" to -1L,
            "lrclib" to -1L
        )
        assertEquals(
            listOf(
                "自动选择（推荐） · 超时",
                "网易云音乐 · 超时",
                "QQ 音乐 · 超时",
                "酷狗音乐 · 超时",
                "LRCLIB · 超时"
            ),
            HudLyricSources.formatOptionItems(allTimeout)
        )
    }

    @Test
    fun lyricSourcesFormatHeaderSummaryAndSpeedStatusCoverAllStates() {
        assertEquals(
            "当前来源：自动选择（推荐）",
            HudLyricSources.formatHeaderSummary("auto", emptyMap())
        )
        assertEquals(
            "当前来源：自动选择（网易云音乐 · 64ms）",
            HudLyricSources.formatHeaderSummary("auto", mapOf("netease" to 64L, "qq" to 110L))
        )
        assertEquals(
            "当前来源：自动选择 · 超时",
            HudLyricSources.formatHeaderSummary("auto", mapOf("netease" to -1L, "qq" to -1L))
        )
        assertEquals(
            "当前来源：QQ 音乐",
            HudLyricSources.formatHeaderSummary("qq", emptyMap())
        )
        assertEquals(
            "当前来源：QQ 音乐 · 95ms",
            HudLyricSources.formatHeaderSummary("qq", mapOf("qq" to 95L))
        )
        assertEquals(
            "当前来源：酷狗音乐 · 超时",
            HudLyricSources.formatHeaderSummary("kugou", mapOf("kugou" to -1L))
        )

        assertEquals(
            "正在并发测试各歌词源延迟…",
            HudLyricSources.formatSpeedStatus(emptyMap(), testing = true)
        )
        assertEquals(
            "点击右侧测速查看各歌词源响应延迟",
            HudLyricSources.formatSpeedStatus(emptyMap(), testing = false)
        )
        assertEquals(
            "最快来源：LRCLIB（210ms）",
            HudLyricSources.formatSpeedStatus(mapOf("netease" to -1L, "lrclib" to 210L))
        )
        assertEquals(
            "最近测速超时，匹配时将自动重试",
            HudLyricSources.formatSpeedStatus(mapOf("netease" to -1L, "qq" to -1L))
        )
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

        val sample = "匹配结束 状态=ready 偏好来源=netease 来源=kugou 缓存=false 耗时=42ms 过程=网易云音乐:未命中(30ms)，酷狗音乐:命中(42ms)"
        assertEquals(sample, DiagnosticRedactor.redact(sample))
        val speedSample = "测速完成 可用=3/4 明细=netease:82ms,qq:115ms,kugou:超时,lrclib:380ms"
        assertEquals(speedSample, DiagnosticRedactor.redact(speedSample))
        val iconSample = "显示图标=false 通道=36 保存=true 启用=true 运行=true"
        assertEquals(iconSample, DiagnosticRedactor.redact(iconSample))
    }
}
