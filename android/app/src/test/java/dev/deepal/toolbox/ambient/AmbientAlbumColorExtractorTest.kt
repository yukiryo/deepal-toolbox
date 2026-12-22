package dev.deepal.toolbox.ambient

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientAlbumColorExtractorTest {

    private fun solidPixels(argb: Int, edge: Int = 24): IntArray = IntArray(edge * edge) { argb }

    @Test
    fun mapsPrimaryHuesToCalibratedL06CarColors() {
        assertEquals(52, AmbientAlbumColorExtractor.mapHueToCarColor(0f))    // 红
        assertEquals(52, AmbientAlbumColorExtractor.mapHueToCarColor(355f))  // 跨 0° 红
        assertEquals(48, AmbientAlbumColorExtractor.mapHueToCarColor(30f))   // 橙
        assertEquals(42, AmbientAlbumColorExtractor.mapHueToCarColor(60f))   // 黄
        assertEquals(104, AmbientAlbumColorExtractor.mapHueToCarColor(120f)) // 青绿
        assertEquals(88, AmbientAlbumColorExtractor.mapHueToCarColor(180f))  // 天蓝
        assertEquals(14, AmbientAlbumColorExtractor.mapHueToCarColor(210f))  // 蓝
        assertEquals(13, AmbientAlbumColorExtractor.mapHueToCarColor(240f))  // 靛蓝
        assertEquals(10, AmbientAlbumColorExtractor.mapHueToCarColor(272f))  // 紫
        assertEquals(63, AmbientAlbumColorExtractor.mapHueToCarColor(308f))  // 洋红
    }

    @Test
    fun extractsVibrantPrimaryAndDistinctAccentIgnoringWhiteBorder() {
        val edge = 24
        val pixels = IntArray(edge * edge) { 0xFFF8F8F8.toInt() } // 亮白边框背景
        // 中心大块鲜红主体 + 局部亮青蓝点缀
        for (y in 4 until 20) {
            for (x in 4 until 20) {
                pixels[y * edge + x] = if (x >= 15 && y >= 13) {
                    0xFF00C8FF.toInt() // 亮青蓝
                } else {
                    0xFFE61A2E.toInt() // 鲜红
                }
            }
        }
        val palette = AmbientAlbumColorExtractor.extractFromArgbPixels(pixels, edge, edge)
        assertFalse("彩色封面不应被判为无彩色", palette.isAchromatic)
        assertEquals("主色应命中 L06 红色色号 52", 52, palette.primaryCarColor)
        assertNotEquals("双色封面辅助色应与主色区分", palette.primaryCarColor, palette.accentCarColor)
        assertTrue(
            "辅助色应命中青/蓝系色号：${palette.accentCarColor}",
            palette.accentCarColor == 88 || palette.accentCarColor == 14
        )
        val diag = palette.diagnosticSummary()
        assertEquals("脱敏器不应误删纯数值色号诊断", diag, DiagnosticRedactor.redact(diag))
    }

    @Test
    fun monochromeCoverMarksAchromaticForBaselineFallback() {
        val edge = 20
        val pixels = IntArray(edge * edge) { idx ->
            when (idx % 3) {
                0 -> 0xFF101010.toInt()
                1 -> 0xFF888888.toInt()
                else -> 0xFFF2F2F2.toInt()
            }
        }
        val palette = AmbientAlbumColorExtractor.extractFromArgbPixels(pixels, edge, edge)
        assertTrue("纯黑白灰封面应返回 isAchromatic=true 以便回退原车基线色", palette.isAchromatic)
        assertEquals(0, palette.primaryCarColor)
    }

    @Test
    fun singleColorCoverProducesAdjacentAccentForRhythmContrast() {
        val palette = AmbientAlbumColorExtractor.extractFromArgbPixels(solidPixels(0xFF7B2FF7.toInt()), 24, 24)
        assertFalse(palette.isAchromatic)
        assertEquals(10, palette.primaryCarColor) // 紫
        assertNotEquals("纯单色封面应自动提供邻近辅助色", palette.primaryCarColor, palette.accentCarColor)
    }
}
