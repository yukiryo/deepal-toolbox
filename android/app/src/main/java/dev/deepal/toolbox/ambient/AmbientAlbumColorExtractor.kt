package dev.deepal.toolbox.ambient

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 专辑封面主题色提取与深蓝 L06 256 色官方色表全色域映射器。
 *
 * 设计要点：
 * 1. 核心取色与 256 色感知匹配逻辑纯 Kotlin、无 Android 运行时依赖，可直接宿主单测；
 * 2. 36 桶 HSV 加权聚类平衡面积与饱和度（避免角落小块高饱和杂色抢走柔色封面主体），
 *    同时放宽暗部采样下限（v >= 0.08）以准确还原深蓝、酒红、墨绿、暗紫等带底色深色封面；
 * 3. 提取主色簇真实 (色相 H, 饱和度 S) 后，直接匹配深蓝 L06 官方 256 色精确 RGB 表，
 *    完整还原樱花粉、奶油桃、琥珀金、薄荷青、冰川蓝、薰衣草紫等全部中间色与莫兰迪柔色；
 * 4. 极简无彩色封面按整体明度智能区分：
 *    - 白色/亮白封面 → 直接输出官方纯白（1 号）或冷暖白（冰川白 74 / 暖米白 139 / 奶桃白 70）；
 *    - 纯黑/深灰暗黑封面 → 输出视觉最深邃的官方幽邃靛蓝（13 号），与白封面形成鲜明呼应。
 */
object AmbientAlbumColorExtractor {

    data class AlbumColorPalette(
        val primaryCarColor: Int,
        val accentCarColor: Int,
        val primaryHueDeg: Int,
        val accentHueDeg: Int,
        val isAchromatic: Boolean,
        val primarySatPct: Int = 100,
        val toneKind: String = "chromatic"
    ) {
        fun diagnosticSummary(): String =
            "primary_car=$primaryCarColor hue=$primaryHueDeg sat=$primarySatPct kind=$toneKind achromatic=$isAchromatic"
    }

    private const val SAMPLE_EDGE = 48
    private const val BUCKET_COUNT = 36
    private const val BUCKET_SPAN_DEG = 360f / BUCKET_COUNT
    private const val MIN_CHROMATIC_RATIO = 0.08f
    private const val CHROMATIC_MIN_CAR_SAT = 0.22f

    /** 从 Android Bitmap 快速缩样提取专辑主色（不修改、不回收调用方原图）。 */
    fun extractFromBitmap(bitmap: Bitmap?): AlbumColorPalette? {
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0 || bitmap.isRecycled) return null
        val longest = max(bitmap.width, bitmap.height)
        val scaled = if (longest <= SAMPLE_EDGE) {
            bitmap
        } else {
            val scale = SAMPLE_EDGE.toFloat() / longest.toFloat()
            val w = max(1, (bitmap.width * scale).roundToInt())
            val h = max(1, (bitmap.height * scale).roundToInt())
            runCatching { Bitmap.createScaledBitmap(bitmap, w, h, true) }.getOrNull() ?: bitmap
        }
        return try {
            val w = scaled.width
            val h = scaled.height
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            extractFromArgbPixels(pixels, w, h)
        } catch (_: Throwable) {
            null
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) {
                scaled.recycle()
            }
        }
    }

    /** 从 ARGB 像素数组提取主色并映射至深蓝 L06 官方 256 色表（纯 Kotlin，可单测）。 */
    fun extractFromArgbPixels(pixels: IntArray, width: Int, height: Int): AlbumColorPalette {
        if (pixels.isEmpty() || width <= 0 || height <= 0) {
            return emptyFallback()
        }

        val bucketWeight = FloatArray(BUCKET_COUNT)
        val bucketSin = FloatArray(BUCKET_COUNT)
        val bucketCos = FloatArray(BUCKET_COUNT)
        val bucketSatSum = FloatArray(BUCKET_COUNT)

        var totalPixels = 0
        var chromaticPixels = 0
        var totalChromaticWeight = 0f
        var lumaSum = 0.0
        var brightWhitePixels = 0
        var brightR = 0.0
        var brightG = 0.0
        var brightB = 0.0

        val limit = min(pixels.size, width * height)
        for (idx in 0 until limit) {
            val argb = pixels[idx]
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 64) continue
            totalPixels++

            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
            lumaSum += luma

            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val delta = maxC - minC
            val v = maxC
            val s = if (maxC > 1e-5f) delta / maxC else 0f

            if (v >= 0.78f && s <= 0.22f) {
                brightWhitePixels++
                brightR += r
                brightG += g
                brightB += b
            }

            // 放宽暗部门槛（v >= 0.08）以准确提取酒红、深蓝、墨绿、暗紫等带底色深色封面；
            // 仅过滤极暗黑噪点、低饱和灰底及纯白底色（保留淡粉/淡青等柔和色）
            if (v < 0.08f || s < 0.14f || (v > 0.92f && s < 0.18f)) {
                continue
            }

            var hue = when {
                delta < 1e-5f -> 0f
                maxC == r -> 60f * (((g - b) / delta) % 6f)
                maxC == g -> 60f * (((b - r) / delta) + 2f)
                else -> 60f * (((r - g) / delta) + 4f)
            }
            if (hue < 0f) hue += 360f

            // 中心区域略高权重，降低封面边缘白边/黑框干扰
            val x = idx % width
            val y = idx / width
            val nx = if (width > 1) (x.toFloat() / (width - 1) - 0.5f) * 2f else 0f
            val ny = if (height > 1) (y.toFloat() / (height - 1) - 0.5f) * 2f else 0f
            val centerFactor = if (abs(nx) <= 0.75f && abs(ny) <= 0.75f) 1.22f else 0.80f

            // 面积与饱和度均衡加权：避免角落极小块鲜红/橙噪点反超大面积柔粉/薄荷/雾蓝主体
            val satWeight = 0.28f + 0.72f * s.pow(1.05f)
            val valWeight = 0.42f + 0.58f * v.pow(0.75f)
            val weight = satWeight * valWeight * centerFactor

            val bucket = ((hue / BUCKET_SPAN_DEG).toInt()).coerceIn(0, BUCKET_COUNT - 1)
            val rad = hue * (PI.toFloat() / 180f)
            bucketWeight[bucket] += weight
            bucketSin[bucket] += sin(rad) * weight
            bucketCos[bucket] += cos(rad) * weight
            bucketSatSum[bucket] += s * weight
            chromaticPixels++
            totalChromaticWeight += weight
        }

        if (totalPixels == 0) {
            return emptyFallback()
        }

        val chromaticRatio = chromaticPixels.toFloat() / totalPixels.toFloat()
        val hasChromaticSubject = chromaticPixels >= max(4, (totalPixels * MIN_CHROMATIC_RATIO).roundToInt()) &&
            totalChromaticWeight >= 0.40f

        if (!hasChromaticSubject) {
            val avgLuma = (lumaSum / totalPixels).toFloat()
            val whiteRatio = brightWhitePixels.toFloat() / totalPixels.toFloat()
            return if (avgLuma >= 0.60f || whiteRatio >= 0.55f) {
                buildWhiteCoverPalette(brightWhitePixels, brightR, brightG, brightB)
            } else {
                buildDarkCoverPalette()
            }
        }

        // 3 点环形平滑，避免主色恰好落在 10° 桶边界被拆分
        val smoothed = FloatArray(BUCKET_COUNT)
        for (i in 0 until BUCKET_COUNT) {
            val prev = (i - 1 + BUCKET_COUNT) % BUCKET_COUNT
            val next = (i + 1) % BUCKET_COUNT
            smoothed[i] = bucketWeight[i] + (bucketWeight[prev] + bucketWeight[next]) * 0.35f
        }

        var primaryIdx = 0
        for (i in 1 until BUCKET_COUNT) {
            if (smoothed[i] > smoothed[primaryIdx]) primaryIdx = i
        }
        val primaryHue = clusterHueDeg(primaryIdx, bucketSin, bucketCos)
        val primarySat = clusterSat(primaryIdx, bucketWeight, bucketSatSum)

        // 结合主色真实饱和度在官方 256 色彩色区精准匹配（樱花粉/奶油桃/琥珀金/薄荷青/冰川蓝/薰衣草紫全支持）
        val primaryCar = L06AmbientPalette.findClosestColor(
            hueDeg = primaryHue,
            saturation = primarySat,
            minSaturation = CHROMATIC_MIN_CAR_SAT
        )

        // 保留辅助色字段兼容诊断与单测（引擎运行时稳锁主色、不跳杂色）
        var accentIdx = -1
        var accentScore = 0f
        val minAccentScore = smoothed[primaryIdx] * 0.16f
        for (i in 0 until BUCKET_COUNT) {
            if (smoothed[i] < minAccentScore) continue
            val candidateHue = clusterHueDeg(i, bucketSin, bucketCos)
            if (L06AmbientPalette.shortestHueDistance(primaryHue, candidateHue) >= 35f && smoothed[i] > accentScore) {
                accentScore = smoothed[i]
                accentIdx = i
            }
        }
        val accentHue: Float
        val accentCar: Int
        if (accentIdx >= 0) {
            accentHue = clusterHueDeg(accentIdx, bucketSin, bucketCos)
            val accentSat = clusterSat(accentIdx, bucketWeight, bucketSatSum)
            val mapped = L06AmbientPalette.findClosestColor(accentHue, accentSat, minSaturation = CHROMATIC_MIN_CAR_SAT)
            accentCar = if (mapped != primaryCar) mapped else L06AmbientPalette.stepSmoothHue(primaryCar, 26f, primarySat)
        } else {
            accentHue = L06AmbientPalette.normalizeHue(primaryHue + 26f)
            accentCar = L06AmbientPalette.stepSmoothHue(primaryCar, 26f, primarySat)
        }

        val kind = if (primarySat < 0.55f) "pastel" else "vivid"
        return AlbumColorPalette(
            primaryCarColor = primaryCar,
            accentCarColor = accentCar,
            primaryHueDeg = primaryHue.roundToInt() % 360,
            accentHueDeg = accentHue.roundToInt() % 360,
            isAchromatic = false,
            primarySatPct = (primarySat * 100f).roundToInt().coerceIn(0, 100),
            toneKind = kind
        )
    }

    private fun buildWhiteCoverPalette(
        brightCount: Int,
        sumR: Double,
        sumG: Double,
        sumB: Double
    ): AlbumColorPalette {
        if (brightCount <= 0) {
            return AlbumColorPalette(
                primaryCarColor = L06AmbientPalette.PURE_WHITE_COLOR,
                accentCarColor = L06AmbientPalette.PURE_WHITE_COLOR,
                primaryHueDeg = 0,
                accentHueDeg = 0,
                isAchromatic = false,
                primarySatPct = 0,
                toneKind = "white_pure"
            )
        }
        val r = (sumR / brightCount).toFloat()
        val g = (sumG / brightCount).toFloat()
        val b = (sumB / brightCount).toFloat()
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val tintSat = if (maxC > 1e-5f) delta / maxC else 0f
        if (tintSat < 0.06f) {
            return AlbumColorPalette(
                primaryCarColor = L06AmbientPalette.PURE_WHITE_COLOR,
                accentCarColor = L06AmbientPalette.PURE_WHITE_COLOR,
                primaryHueDeg = 0,
                accentHueDeg = 0,
                isAchromatic = false,
                primarySatPct = 0,
                toneKind = "white_pure"
            )
        }
        var tintHue = when {
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        if (tintHue < 0f) tintHue += 360f
        val carColor = L06AmbientPalette.findClosestColor(
            hueDeg = tintHue,
            saturation = tintSat.coerceIn(0.08f, 0.22f),
            minSaturation = 0f
        )
        return AlbumColorPalette(
            primaryCarColor = carColor,
            accentCarColor = carColor,
            primaryHueDeg = tintHue.roundToInt() % 360,
            accentHueDeg = tintHue.roundToInt() % 360,
            isAchromatic = false,
            primarySatPct = (L06AmbientPalette.saturationOf(carColor) * 100f).roundToInt(),
            toneKind = "white_tinted"
        )
    }

    private fun buildDarkCoverPalette(): AlbumColorPalette {
        val indigo = L06AmbientPalette.DEEP_INDIGO_COLOR
        val hue = L06AmbientPalette.hueOf(indigo).roundToInt() % 360
        return AlbumColorPalette(
            primaryCarColor = indigo,
            accentCarColor = indigo,
            primaryHueDeg = hue,
            accentHueDeg = hue,
            isAchromatic = false,
            primarySatPct = (L06AmbientPalette.saturationOf(indigo) * 100f).roundToInt(),
            toneKind = "dark_indigo"
        )
    }

    /** 将 (hueDeg, saturation) 映射到最接近的深蓝 L06 官方 256 色号（1..256）。 */
    fun mapHueToCarColor(hueDeg: Float, saturation: Float = 0.96f): Int =
        L06AmbientPalette.findClosestColor(hueDeg, saturation, minSaturation = if (saturation < 0.22f) 0f else CHROMATIC_MIN_CAR_SAT)

    /** 根据 L06 官方 256 色表反查色号对应的真实屏幕色相（0..360°）。 */
    fun approximateHueForCarColor(carColor: Int): Float =
        L06AmbientPalette.hueOf(carColor)

    /** 根据 L06 官方 256 色表反查色号对应的真实饱和度（0..1）。 */
    fun approximateSaturationForCarColor(carColor: Int): Float =
        L06AmbientPalette.saturationOf(carColor)

    /** 根据官方 256 色号反查细分中文色名（如「纯白」「樱花粉」「琥珀金」「幽邃靛蓝」）。 */
    fun approximateColorNameForCarColor(carColor: Int): String =
        L06AmbientPalette.colorNameForCarColor(carColor)

    /** 根据 (色相, 饱和度) 反查细分中文色名，供模拟预览实时展示。 */
    fun approximateColorNameForHue(hueDeg: Float, saturation: Float = 0.90f): String =
        L06AmbientPalette.colorNameForHsv(hueDeg, saturation)

    private fun clusterHueDeg(centerIdx: Int, bucketSin: FloatArray, bucketCos: FloatArray): Float {
        val prev = (centerIdx - 1 + BUCKET_COUNT) % BUCKET_COUNT
        val next = (centerIdx + 1) % BUCKET_COUNT
        val s = bucketSin[centerIdx] + (bucketSin[prev] + bucketSin[next]) * 0.45f
        val c = bucketCos[centerIdx] + (bucketCos[prev] + bucketCos[next]) * 0.45f
        if (abs(s) < 1e-6f && abs(c) < 1e-6f) {
            return centerIdx * BUCKET_SPAN_DEG + BUCKET_SPAN_DEG * 0.5f
        }
        val deg = (atan2(s.toDouble(), c.toDouble()) * (180.0 / PI)).toFloat()
        return L06AmbientPalette.normalizeHue(deg)
    }

    private fun clusterSat(centerIdx: Int, bucketWeight: FloatArray, bucketSatSum: FloatArray): Float {
        val prev = (centerIdx - 1 + BUCKET_COUNT) % BUCKET_COUNT
        val next = (centerIdx + 1) % BUCKET_COUNT
        val w = bucketWeight[centerIdx] + (bucketWeight[prev] + bucketWeight[next]) * 0.45f
        val satSum = bucketSatSum[centerIdx] + (bucketSatSum[prev] + bucketSatSum[next]) * 0.45f
        if (w <= 1e-5f) return 0.85f
        return (satSum / w).coerceIn(0.24f, 1.0f)
    }

    private fun emptyFallback(): AlbumColorPalette = AlbumColorPalette(
        primaryCarColor = 0,
        accentCarColor = 0,
        primaryHueDeg = 0,
        accentHueDeg = 0,
        isAchromatic = true,
        primarySatPct = 0,
        toneKind = "empty"
    )
}
