package dev.deepal.toolbox.ambient

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 深蓝 L06（C518）256 色氛围灯完整官方色度表与感知匹配器（纯 Kotlin，无 Android 依赖，可独立单测）。
 *
 * 数据核验要点：
 * 1. 色号 1..256 与车机原生 256 色信号一一对应，全部为满明度（V=1.0）纯色度值（亮度由独立通道控制）；
 * 2. 完整覆盖 360° 全色相无盲区，并包含纯白、冷暖白、柔和莫兰迪、明亮中间色与高饱和纯色四层饱和度；
 * 3. 提供基于 Redmean 感知 RGB + 色相一致性的全 256 色最近邻匹配、连续色相顺滑游走与 RGB 淡出插值。
 */
object L06AmbientPalette {

    const val PALETTE_SIZE = 256
    const val PURE_WHITE_COLOR = 1      // RGB(255, 255, 255) 纯白
    const val DEEP_INDIGO_COLOR = 13    // RGB(0, 75, 255) 幽邃靛蓝（暗黑封面默认）
    const val PEACH_WHITE_COLOR = 70    // RGB(255, 229, 225) 奶桃白
    const val ICE_WHITE_COLOR = 74      // RGB(219, 247, 255) 冰川白
    const val WARM_WHITE_COLOR = 139    // RGB(254, 255, 213) 暖米白

    /** 深蓝 L06 官方 256 色精确 RGB 表（下标 = carColor - 1，范围 0..255）。 */
    val OFFICIAL_RGB = intArrayOf(
        0xFFFFFF, 0xF2DFFF, 0xE8C1FF, 0xDEA2FF, 0xD682FF, 0xCF5CFF, 0xC800FF, 0xAE00FF,
        0x9400FF, 0x7700FF, 0x5400FF, 0x0000FF, 0x004BFF, 0x0069FF, 0x0081FF, 0x0097FF,
        0x00ACFF, 0x00C0FF, 0x00D4FF, 0x00E9FF, 0x00FFFF, 0x00FFEA, 0x00FFD7, 0x00FFC5,
        0x00FFB4, 0x00FFA4, 0x00FF94, 0x00FF85, 0x00FF74, 0x00FF63, 0x00FF50, 0x00FF39,
        0x00FF00, 0x49FF00, 0x66FF00, 0x7EFF00, 0x94FF00, 0xA9FF00, 0xBEFF00, 0xD3FF00,
        0xE9FF00, 0xFFFF00, 0xFFE900, 0xFFD400, 0xFFC000, 0xFFAD00, 0xFF9A00, 0xFF8700,
        0xFF7300, 0xFF5D00, 0xFF4200, 0xFF0000, 0xFF003C, 0xFF0054, 0xFF0068, 0xFF007A,
        0xFF008C, 0xFF009D, 0xFF00AF, 0xFF00C2, 0xFF00D6, 0xFF00EC, 0xF900FF, 0xE000FF,
        0xE75AFF, 0xF082FF, 0xFAA3FF, 0xFFBEF9, 0xFFD3ED, 0xFFE5E1, 0xF0FFE6, 0xCAFFD5,
        0xD5FFED, 0xDBF7FF, 0xD2DDFF, 0xCBC4FF, 0xC4AAFF, 0xBE90FF, 0xB874FF, 0xB351FF,
        0x984FFF, 0x7B4CFF, 0x594AFF, 0x5B69FF, 0x5D81FF, 0x5F97FF, 0x62ABFF, 0x65C0FF,
        0x68D4FF, 0x6BE8FF, 0x6FFDFF, 0x6AFFEC, 0x66FFD9, 0x62FFC8, 0x5FFFB7, 0x5BFFA8,
        0x59FF99, 0x56FF8A, 0x54FF7C, 0x52FF6D, 0x50FF5D, 0x4EFF4B, 0x4CFF34, 0x64FF36,
        0x79FF37, 0x8CFF39, 0x9EFF3B, 0xB0FF3D, 0xC3FF3F, 0xD6FF42, 0xEBFF44, 0xFFFD47,
        0xFFE844, 0xFFD342, 0xFFC040, 0xFFAD3E, 0xFF9B3C, 0xFF883B, 0xFF7439, 0xFF5E38,
        0xFF4337, 0xFF444F, 0xFF4562, 0xFF4773, 0xFF4983, 0xFF4A93, 0xFF4CA3, 0xFF4FB4,
        0xFF51C5, 0xFF54D7, 0xFF58EC, 0xFC5BFF, 0xFF7DFA, 0xFF96F1, 0xFFABE7, 0xFFBDDE,
        0xFFCED4, 0xFFDCC9, 0xFEFFD5, 0xDAFFC6, 0xBAFFBA, 0x9CFFB0, 0xA2FFC0, 0xA8FFD1,
        0xB0FFE4, 0xB8FFF8, 0xB6F0FF, 0xB0DAFF, 0xABC5FF, 0xA6B1FF, 0xA29CFF, 0x9E86FF,
        0x9A6DFF, 0x7C69FF, 0x7F82FF, 0x8297FF, 0x86ACFF, 0x89C0FF, 0x8DD4FF, 0x92E8FF,
        0x96FEFF, 0x90FFEC, 0x8AFFD9, 0x84FFC8, 0x7FFFB8, 0x7BFFA8, 0x77FF99, 0x74FF8B,
        0x70FF7C, 0x6DFF6D, 0x6BFF5E, 0x68FF4C, 0x7DFF4F, 0x91FF51, 0xA4FF54, 0xB7FF57,
        0xCBFF5A, 0xDFFF5E, 0xF5FF62, 0xFFF162, 0xFFDB5E, 0xFFC75B, 0xFFB358, 0xFF9F55,
        0xFF8C53, 0xFF7751, 0xFF604F, 0xFF6363, 0xFF6575, 0xFF6886, 0xFF6B97, 0xFF6FA8,
        0xFF73BA, 0xFF77CD, 0xFF7CE1, 0xFF92D9, 0xFFA4D0, 0xFFB4C7, 0xFFC3BD, 0xFFD0B2,
        0xFFF0BD, 0xECFFBB, 0xCDFFAF, 0xB0FFA6, 0x94FF9E, 0x8FFF8F, 0x8BFF80, 0x88FF71,
        0x84FF61, 0x99FF64, 0xACFF67, 0xC1FF6B, 0xD6FF70, 0xECFF75, 0xFFFA78, 0xFFE373,
        0xFFCD6F, 0xFFB86B, 0xFFA367, 0xFF8F64, 0xFF7A61, 0xFF7D75, 0xFF8188, 0xFF869A,
        0xFF8BAD, 0xFF91C1, 0xFFA0B9, 0xFFAEB0, 0xFFBAA7, 0xFFC69D, 0xFFE2A5, 0xFDFFAD,
        0xDEFFA3, 0xC2FF9A, 0xA8FF92, 0xA3FF83, 0x9EFF74, 0xB3FF78, 0xC9FF7D, 0xE0FF83,
        0xF9FF8A, 0xFFEC86, 0xFFD481, 0xFFBD7C, 0xFFA877, 0xFF9273, 0xFF9789, 0xFF9E9F,
        0xFFAB95, 0xFFA786, 0xFFBF8B, 0xFFD892, 0xFFF399, 0xEEFF97, 0xD3FF8F, 0xBBFF89
    )

    private val hueTable = FloatArray(PALETTE_SIZE)
    private val satTable = FloatArray(PALETTE_SIZE)

    init {
        for (i in 0 until PALETTE_SIZE) {
            val rgb = OFFICIAL_RGB[i]
            val r = ((rgb ushr 16) and 0xFF) / 255f
            val g = ((rgb ushr 8) and 0xFF) / 255f
            val b = (rgb and 0xFF) / 255f
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val delta = maxC - minC
            satTable[i] = if (maxC > 1e-5f) delta / maxC else 0f
            var h = when {
                delta < 1e-5f -> 0f
                maxC == r -> 60f * (((g - b) / delta) % 6f)
                maxC == g -> 60f * (((b - r) / delta) + 2f)
                else -> 60f * (((r - g) / delta) + 4f)
            }
            if (h < 0f) h += 360f
            hueTable[i] = h
        }
    }

    /** 返回色号（1..256）对应的 0xRRGGBB。 */
    fun rgbOf(carColor: Int): Int {
        val idx = AmbientRhythmEngine.normalizeColor(carColor) - 1
        return OFFICIAL_RGB[idx]
    }

    /** 返回色号（1..256）对应的真实色相（0..360°）。 */
    fun hueOf(carColor: Int): Float {
        val idx = AmbientRhythmEngine.normalizeColor(carColor) - 1
        return hueTable[idx]
    }

    /** 返回色号（1..256）对应的真实饱和度（0..1）。 */
    fun saturationOf(carColor: Int): Float {
        val idx = AmbientRhythmEngine.normalizeColor(carColor) - 1
        return satTable[idx]
    }

    /** 计算两个车灯色号之间的欧氏 RGB 色差（0..441.67），用于单测与平滑度校验。 */
    fun rgbDistance(carColorA: Int, carColorB: Int): Float {
        val a = rgbOf(carColorA)
        val b = rgbOf(carColorB)
        val dr = ((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)
        val dg = ((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)
        val db = (a and 0xFF) - (b and 0xFF)
        return sqrt((dr * dr + dg * dg + db * db).toFloat())
    }

    /**
     * 在全部 256 个官方色号中，按感知色差（Redmean RGB + 色相一致性）查找最接近目标 (hueDeg, saturation) 的色号。
     * - minSaturation 可限定最小饱和度（彩色封面设 0.22f 防误漂纯白；白光封面设 0f 开放纯白与冷暖白）。
     */
    fun findClosestColor(
        hueDeg: Float,
        saturation: Float,
        minSaturation: Float = 0f
    ): Int {
        val hNorm = normalizeHue(hueDeg)
        val sNorm = saturation.coerceIn(0f, 1f)
        val targetRgb = hsvToRgb255(hNorm, sNorm)
        val r1 = (targetRgb ushr 16) and 0xFF
        val g1 = (targetRgb ushr 8) and 0xFF
        val b1 = targetRgb and 0xFF

        var bestColor = 1
        var bestDist = Double.MAX_VALUE
        for (i in 0 until PALETTE_SIZE) {
            val s2 = satTable[i]
            if (s2 < minSaturation) continue
            val rgb2 = OFFICIAL_RGB[i]
            val r2 = (rgb2 ushr 16) and 0xFF
            val g2 = (rgb2 ushr 8) and 0xFF
            val b2 = rgb2 and 0xFF
            val rm = 0.5 * (r1 + r2)
            val dr = (r1 - r2).toDouble()
            val dg = (g1 - g2).toDouble()
            val db = (b1 - b2).toDouble()
            var d2 = (2.0 + rm / 256.0) * dr * dr +
                4.0 * dg * dg +
                (2.0 + (255.0 - rm) / 256.0) * db * db
            if (sNorm >= 0.25f && s2 >= 0.15f) {
                val dh = shortestHueDistance(hNorm, hueTable[i]).toDouble()
                val huePenalty = dh * sNorm * 2.2
                d2 += huePenalty * huePenalty
            }
            if (d2 < bestDist) {
                bestDist = d2
                bestColor = i + 1
            }
        }
        return bestColor
    }

    /**
     * 顺滑变色游走：保持当前色号的饱和度层，沿色相环移动 hueDeltaDeg 查找最平滑的下一个官方色号，
     * 彻底避免原始色号跨圈跳变与中控色带饱和度锯齿闪烁。
     */
    fun stepSmoothHue(currentCarColor: Int, hueDeltaDeg: Float, targetSaturation: Float? = null): Int {
        val cur = AmbientRhythmEngine.normalizeColor(currentCarColor)
        val curHue = hueOf(cur)
        val curSat = (targetSaturation ?: saturationOf(cur)).coerceIn(0.45f, 1.0f)
        val nextHue = normalizeHue(curHue + hueDeltaDeg)
        return findClosestColor(nextHue, curSat, minSaturation = 0.30f)
    }

    /**
     * 在官方 256 色 RGB 空间中从 fromCarColor 向 toCarColor 按比例 ratio（0..1）平滑插值，
     * 并归一化至满明度后匹配最近官方色号，用于停机淡出或大跨度丝滑过渡。
     */
    fun interpolateToward(fromCarColor: Int, toCarColor: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val from = AmbientRhythmEngine.normalizeColor(fromCarColor)
        val to = AmbientRhythmEngine.normalizeColor(toCarColor)
        if (t <= 0f || from == to) return from
        if (t >= 1f) return to
        val rgbA = rgbOf(from)
        val rgbB = rgbOf(to)
        val r = ((rgbA ushr 16) and 0xFF) * (1f - t) + ((rgbB ushr 16) and 0xFF) * t
        val g = ((rgbA ushr 8) and 0xFF) * (1f - t) + ((rgbB ushr 8) and 0xFF) * t
        val b = (rgbA and 0xFF) * (1f - t) + (rgbB and 0xFF) * t
        val maxC = max(1f, max(r, max(g, b)))
        val scale = 255f / maxC
        val rn = (r * scale).roundToInt().coerceIn(0, 255)
        val gn = (g * scale).roundToInt().coerceIn(0, 255)
        val bn = (b * scale).roundToInt().coerceIn(0, 255)
        val minC = min(rn, min(gn, bn))
        val delta = max(rn, max(gn, bn)) - minC
        val sat = delta / 255f
        val hue = when {
            delta == 0 -> 0f
            rn >= gn && rn >= bn -> normalizeHue(60f * (((gn - bn).toFloat() / delta) % 6f))
            gn >= rn && gn >= bn -> normalizeHue(60f * (((bn - rn).toFloat() / delta) + 2f))
            else -> normalizeHue(60f * (((rn - gn).toFloat() / delta) + 4f))
        }
        return findClosestColor(hue, sat, minSaturation = 0f)
    }

    /** 根据官方色号（1..256）返回细腻的通俗中文色名（供预览角标与状态展示）。 */
    fun colorNameForCarColor(carColor: Int): String {
        val norm = AmbientRhythmEngine.normalizeColor(carColor)
        if (norm == PURE_WHITE_COLOR) return "纯白"
        if (norm == DEEP_INDIGO_COLOR) return "幽邃靛蓝"
        return colorNameForHsv(hueOf(norm), saturationOf(norm))
    }

    /** 根据 (hueDeg, sat) 返回细腻的通俗中文色名。 */
    fun colorNameForHsv(hueDeg: Float, sat: Float): String {
        val h = normalizeHue(hueDeg)
        val s = sat.coerceIn(0f, 1f)
        if (s < 0.08f) return "纯白"
        if (s < 0.24f) {
            return when {
                h in 35f..82f -> "暖米白"
                h in 82f..165f -> "淡青白"
                h in 165f..235f -> "冰川白"
                h in 235f..310f -> "淡紫白"
                else -> "奶桃白"
            }
        }
        if (s < 0.58f) {
            return when {
                h < 14f || h >= 352f -> "柔珊瑚"
                h < 34f -> "奶油桃"
                h < 68f -> "鹅蛋黄"
                h < 106f -> "淡青柠"
                h < 152f -> "薄荷绿"
                h < 188f -> "浅冰青"
                h < 226f -> "冰川蓝"
                h < 254f -> "雾霾蓝"
                h < 292f -> "薰衣草紫"
                h < 326f -> "柔粉紫"
                else -> "樱花粉"
            }
        }
        return when {
            h < 14f || h >= 348f -> "正红"
            h < 34f -> "橘橙"
            h < 52f -> "琥珀金"
            h < 72f -> "柠檬黄"
            h < 106f -> "青柠绿"
            h < 138f -> "翠绿"
            h < 168f -> "薄荷青"
            h < 194f -> "湖青"
            h < 218f -> "深蓝"
            h < 248f -> "幽邃靛蓝"
            h < 284f -> "星夜紫"
            h < 316f -> "洋红"
            else -> "玫瑰红"
        }
    }

    fun normalizeHue(deg: Float): Float {
        var r = deg % 360f
        if (r < 0f) r += 360f
        return r
    }

    fun shortestHueDistance(a: Float, b: Float): Float {
        val diff = abs(normalizeHue(a) - normalizeHue(b))
        return if (diff > 180f) 360f - diff else diff
    }

    private fun hsvToRgb255(hueDeg: Float, sat: Float): Int {
        val c = sat.coerceIn(0f, 1f)
        val h6 = normalizeHue(hueDeg) / 60f
        val x = c * (1f - abs(h6 % 2f - 1f))
        val m = 1f - c
        val (rf, gf, bf) = when {
            h6 < 1f -> Triple(c, x, 0f)
            h6 < 2f -> Triple(x, c, 0f)
            h6 < 3f -> Triple(0f, c, x)
            h6 < 4f -> Triple(0f, x, c)
            h6 < 5f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }
}
