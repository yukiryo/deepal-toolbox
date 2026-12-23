package dev.deepal.toolbox.ambient

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AmbientAlbumColorExtractorTest {

    private fun solidPixels(argb: Int, edge: Int = 24): IntArray = IntArray(edge * edge) { argb }

    @Test
    fun official256PaletteHasFullHueCoverageAndFullValueChromaticity() {
        assertEquals(256, L06AmbientPalette.OFFICIAL_RGB.size)
        assertEquals(0xFFFFFF, L06AmbientPalette.rgbOf(L06AmbientPalette.PURE_WHITE_COLOR))
        assertEquals(0x004BFF, L06AmbientPalette.rgbOf(L06AmbientPalette.DEEP_INDIGO_COLOR))
        assertEquals(0xFF0000, L06AmbientPalette.rgbOf(52))
        assertEquals(0xFFFF00, L06AmbientPalette.rgbOf(42))
        assertEquals(0x00FF00, L06AmbientPalette.rgbOf(33))

        val hueBuckets = IntArray(36)
        for (car in 1..256) {
            val rgb = L06AmbientPalette.rgbOf(car)
            val r = (rgb ushr 16) and 0xFF
            val g = (rgb ushr 8) and 0xFF
            val b = rgb and 0xFF
            assertEquals("所有官方色号均为满明度色度表(max=255): car=$car", 255, maxOf(r, g, b))
            if (L06AmbientPalette.saturationOf(car) >= 0.30f) {
                val bucket = (L06AmbientPalette.hueOf(car) / 10f).toInt().coerceIn(0, 35)
                hueBuckets[bucket]++
            }
        }
        hueBuckets.forEachIndexed { idx, count ->
            assertTrue("色相桶 ${idx * 10}° 不应有盲区: count=$count", count >= 3)
        }
    }

    @Test
    fun mapsVividAndIntermediatePastelColorsAcrossFull256Palette() {
        // 典型纯色校准
        assertEquals(52, AmbientAlbumColorExtractor.mapHueToCarColor(0f, 1.0f))
        assertEquals(42, AmbientAlbumColorExtractor.mapHueToCarColor(60f, 1.0f))
        assertEquals(33, AmbientAlbumColorExtractor.mapHueToCarColor(120f, 1.0f))
        assertEquals(14, AmbientAlbumColorExtractor.mapHueToCarColor(215f, 1.0f))

        // 中间色与柔和莫兰迪色不再被硬吸进旧 11 锚点，真实还原色相与饱和度
        val legacy11 = setOf(52, 48, 42, 210, 104, 30, 88, 14, 13, 10, 63)
        val sakuraPink = AmbientAlbumColorExtractor.mapHueToCarColor(340f, 0.45f)
        val amberGold = AmbientAlbumColorExtractor.mapHueToCarColor(44f, 0.75f)
        val mintGreen = AmbientAlbumColorExtractor.mapHueToCarColor(145f, 0.48f)
        val iceBlue = AmbientAlbumColorExtractor.mapHueToCarColor(198f, 0.45f)
        val lavender = AmbientAlbumColorExtractor.mapHueToCarColor(268f, 0.42f)

        listOf(
            Triple("樱花粉", sakuraPink, 340f to 0.45f),
            Triple("琥珀金", amberGold, 44f to 0.75f),
            Triple("薄荷绿", mintGreen, 145f to 0.48f),
            Triple("冰川蓝", iceBlue, 198f to 0.45f),
            Triple("薰衣草紫", lavender, 268f to 0.42f)
        ).forEach { (name, car, expected) ->
            assertFalse("$name 应命中官方中间色号而非旧 11 纯色: car=$car", car in legacy11)
            val hueErr = L06AmbientPalette.shortestHueDistance(expected.first, L06AmbientPalette.hueOf(car))
            val satErr = abs(expected.second - L06AmbientPalette.saturationOf(car))
            assertTrue("$name 色相误差过大: car=$car hueErr=$hueErr", hueErr <= 12f)
            assertTrue("$name 饱和度误差过大: car=$car satErr=$satErr", satErr <= 0.14f)
        }
    }

    @Test
    fun pastelCoverIsNotHijackedBySmallBrightCornerAccent() {
        val edge = 24
        // 90% 樱花粉主体 + 角落极小块高饱和鲜红文字噪点
        val pixels = IntArray(edge * edge) { 0xFFFF98BA.toInt() }
        for (y in 0 until 5) {
            for (x in 0 until 5) {
                pixels[y * edge + x] = 0xFFFF1000.toInt()
            }
        }
        val palette = AmbientAlbumColorExtractor.extractFromArgbPixels(pixels, edge, edge)
        assertFalse(palette.isAchromatic)
        val matchedSat = L06AmbientPalette.saturationOf(palette.primaryCarColor)
        val matchedHue = L06AmbientPalette.hueOf(palette.primaryCarColor)
        assertTrue("应保留樱花粉主体色相而非被角落红字劫持: hue=$matchedHue", matchedHue in 320f..355f)
        assertTrue("应保留柔和饱和度而非被吸成纯红: sat=$matchedSat", matchedSat in 0.30f..0.62f)
    }

    @Test
    fun extractsVibrantPrimaryOnWhiteBackgroundAndDarkTintedCover() {
        // 1) 白底彩色插画：彩色面积约 28%，应正常提取鲜红主体而非误判纯白
        val edge = 24
        val whiteBgRedArt = IntArray(edge * edge) { 0xFFF9F9F9.toInt() }
        for (y in 6 until 19) {
            for (x in 6 until 19) {
                whiteBgRedArt[y * edge + x] = 0xFFE61A2E.toInt()
            }
        }
        val redArtPalette = AmbientAlbumColorExtractor.extractFromArgbPixels(whiteBgRedArt, edge, edge)
        assertFalse(redArtPalette.isAchromatic)
        assertTrue(
            "白底红图应提取红色系而非纯白: car=${redArtPalette.primaryCarColor}",
            redArtPalette.primaryCarColor != L06AmbientPalette.PURE_WHITE_COLOR &&
                L06AmbientPalette.shortestHueDistance(0f, L06AmbientPalette.hueOf(redArtPalette.primaryCarColor)) <= 20f
        )

        // 2) 带底色的暗酒红封面（明度约 0.15）：不应误判为暗黑无色封面
        val darkWine = AmbientAlbumColorExtractor.extractFromArgbPixels(solidPixels(0xFF28050A.toInt()), 24, 24)
        assertFalse(darkWine.isAchromatic)
        assertNotEquals("带底色暗酒红封面应还原红系而非退到靛蓝", L06AmbientPalette.DEEP_INDIGO_COLOR, darkWine.primaryCarColor)
        assertTrue(
            "暗酒红应命中红系色相: hue=${L06AmbientPalette.hueOf(darkWine.primaryCarColor)}",
            L06AmbientPalette.shortestHueDistance(352f, L06AmbientPalette.hueOf(darkWine.primaryCarColor)) <= 25f
        )

        val diag = redArtPalette.diagnosticSummary()
        assertEquals("脱敏器不应误删纯数值色号诊断", diag, DiagnosticRedactor.redact(diag))
    }

    @Test
    fun whiteCoversMapToOfficialWhiteAndDarkCoversMapToDeepIndigo() {
        // 1) 纯白极简封面 -> 官方 1 号纯白
        val pureWhite = AmbientAlbumColorExtractor.extractFromArgbPixels(solidPixels(0xFFFDFDFD.toInt()), 24, 24)
        assertFalse("白色封面应直接驱动白光而非回退原车蓝", pureWhite.isAchromatic)
        assertEquals(L06AmbientPalette.PURE_WHITE_COLOR, pureWhite.primaryCarColor)

        // 2) 微暖米白封面 -> 官方低饱和暖白系
        val warmWhite = AmbientAlbumColorExtractor.extractFromArgbPixels(solidPixels(0xFFFFF8DC.toInt()), 24, 24)
        assertFalse(warmWhite.isAchromatic)
        assertTrue(
            "微暖白封面应命中低饱和白光系: sat=${L06AmbientPalette.saturationOf(warmWhite.primaryCarColor)}",
            L06AmbientPalette.saturationOf(warmWhite.primaryCarColor) <= 0.26f
        )

        // 3) 纯黑 / 深灰暗黑封面 -> 官方 13 号幽邃靛蓝
        val darkPixels = IntArray(24 * 24) { idx ->
            when (idx % 3) {
                0 -> 0xFF0A0A0A.toInt()
                1 -> 0xFF1F1F1F.toInt()
                else -> 0xFF343434.toInt()
            }
        }
        val darkCover = AmbientAlbumColorExtractor.extractFromArgbPixels(darkPixels, 24, 24)
        assertFalse("暗黑封面应命中幽邃靛蓝而非标记无效", darkCover.isAchromatic)
        assertEquals(L06AmbientPalette.DEEP_INDIGO_COLOR, darkCover.primaryCarColor)
    }

    @Test
    fun reverseCarColorLookupAndPreviewPhysicsBehaveWithinBounds() {
        assertEquals(0f, AmbientAlbumColorExtractor.approximateHueForCarColor(52), 0.1f)
        assertEquals("正红", AmbientAlbumColorExtractor.approximateColorNameForCarColor(52))
        assertEquals(0f, AmbientAlbumColorExtractor.approximateSaturationForCarColor(1), 0.01f)
        assertEquals("纯白", AmbientAlbumColorExtractor.approximateColorNameForCarColor(1))
        assertEquals("幽邃靛蓝", AmbientAlbumColorExtractor.approximateColorNameForCarColor(13))
        assertEquals("樱花粉", AmbientAlbumColorExtractor.approximateColorNameForCarColor(225))
        assertEquals("冰川蓝", AmbientAlbumColorExtractor.approximateColorNameForHue(200f, 0.45f))

        // 验证 4 套预览效果曲线都在合法范围且体感特征区分明显
        var bassMin = 1f
        var bassMax = 0f
        var breathMin = 1f
        var breathMax = 0f
        for (i in 0 until 200) {
            val t = i * 0.04
            val bBass = AmbientPreviewPhysics.simulatedBrightnessTarget(AmbientEffectPreset.BASS_STROBE, t)
            val bBreath = AmbientPreviewPhysics.simulatedBrightnessTarget(AmbientEffectPreset.GENTLE_BREATH, t)
            if (bBass < bassMin) bassMin = bBass
            if (bBass > bassMax) bassMax = bBass
            if (bBreath < breathMin) breathMin = bBreath
            if (bBreath > breathMax) breathMax = bBreath
        }
        assertTrue("重低音爆闪预览应有强明暗反差: min=$bassMin max=$bassMax", bassMax - bassMin >= 0.75f)
        assertTrue("温和呼吸预览应保持 0.44..0.86 平缓区间: min=$breathMin max=$breathMax", breathMin >= 0.44f && breathMax <= 0.86f)

        assertEquals(
            AmbientPreviewPhysics.DEFAULT_BASE_HUE_DEG,
            AmbientPreviewPhysics.simulatedHueTarget(AmbientColorPreset.LOCK_CAR_COLOR, 12.3),
            0.01f
        )
        val wrapped = AmbientPreviewPhysics.lerpHueDeg(350f, 10f, 0.5f)
        assertTrue("350°→10° 最短弧中点应靠近 0°: $wrapped", wrapped <= 1f || wrapped >= 359f)
    }
}
