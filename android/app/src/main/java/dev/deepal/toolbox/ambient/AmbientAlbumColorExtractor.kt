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
 * 专辑封面主题色提取与 L06 车机氛围灯色号映射器。
 *
 * 设计要点：
 * 1. 核心取色与色号映射逻辑不依赖 Android 运行时对象，可直接进行 JVM 宿主单测；
 * 2. 在 HSV 空间按 36 个色相桶加权聚类，过滤纯黑、纯白与低饱和灰底，提取主色与辅助点缀色；
 * 3. L06（C518）256 色号并非线性色环，采用实车校准锚点表将目标色相精准匹配至真实灯珠色号；
 * 4. 纯黑白或无明显彩色的封面返回 isAchromatic=true，由律动引擎平滑回退至原车基线色。
 */
object AmbientAlbumColorExtractor {

    data class AlbumColorPalette(
        val primaryCarColor: Int,
        val accentCarColor: Int,
        val primaryHueDeg: Int,
        val accentHueDeg: Int,
        val isAchromatic: Boolean
    ) {
        fun diagnosticSummary(): String =
            "primary_car=$primaryCarColor accent_car=$accentCarColor hue=$primaryHueDeg accent_hue=$accentHueDeg achromatic=$isAchromatic"
    }

    private data class CarColorAnchor(
        val hueDeg: Float,
        val carColor: Int,
        val label: String
    )

    // L06（C518）实车验证的色相-色号锚点表（按 0°..360° 覆盖全色域）
    private val L06_ANCHORS = listOf(
        CarColorAnchor(0f, 52, "红"),
        CarColorAnchor(30f, 48, "橙"),
        CarColorAnchor(60f, 42, "黄"),
        CarColorAnchor(90f, 210, "黄绿"),
        CarColorAnchor(120f, 104, "青绿"),
        CarColorAnchor(150f, 30, "浅青"),
        CarColorAnchor(180f, 88, "天蓝"),
        CarColorAnchor(210f, 14, "蓝"),
        CarColorAnchor(240f, 13, "靛蓝"),
        CarColorAnchor(272f, 10, "紫"),
        CarColorAnchor(308f, 63, "洋红")
    )

    private const val SAMPLE_EDGE = 48
    private const val BUCKET_COUNT = 36
    private const val BUCKET_SPAN_DEG = 360f / BUCKET_COUNT

    /** 从 Android Bitmap 快速缩样提取专辑主色与辅助色（不修改、不回收调用方原图）。 */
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

    /** 从 ARGB 像素数组提取主色与辅助点缀色（纯 Kotlin，可单测）。 */
    fun extractFromArgbPixels(pixels: IntArray, width: Int, height: Int): AlbumColorPalette {
        if (pixels.isEmpty() || width <= 0 || height <= 0) {
            return achromaticFallback()
        }

        val bucketWeight = FloatArray(BUCKET_COUNT)
        val bucketSin = FloatArray(BUCKET_COUNT)
        val bucketCos = FloatArray(BUCKET_COUNT)
        var totalPixels = 0
        var chromaticPixels = 0
        var totalChromaticWeight = 0f

        val limit = min(pixels.size, width * height)
        for (idx in 0 until limit) {
            val argb = pixels[idx]
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 64) continue
            totalPixels++

            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f

            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val delta = maxC - minC
            val v = maxC
            val s = if (maxC > 1e-5f) delta / maxC else 0f

            // 过滤纯黑、过暗阴影、低饱和灰底及亮白背景
            if (v < 0.14f || s < 0.14f || (v > 0.90f && s < 0.20f)) {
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
            val centerFactor = if (abs(nx) <= 0.72f && abs(ny) <= 0.72f) 1.25f else 0.78f

            val weight = s.pow(1.75f) * (0.35f + 0.65f * v) * centerFactor
            val bucket = ((hue / BUCKET_SPAN_DEG).toInt()).coerceIn(0, BUCKET_COUNT - 1)
            val rad = hue * (PI.toFloat() / 180f)
            bucketWeight[bucket] += weight
            bucketSin[bucket] += sin(rad) * weight
            bucketCos[bucket] += cos(rad) * weight
            chromaticPixels++
            totalChromaticWeight += weight
        }

        // 彩色像素占比过低（纯黑白/素描封面）时回退原车基线色
        if (totalPixels == 0 || chromaticPixels < max(4, totalPixels / 35) || totalChromaticWeight < 0.35f) {
            return achromaticFallback()
        }

        // 对相邻色相桶做轻量 3 点平滑（避免色相刚好卡在桶边界被拆半）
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
        val primaryCar = mapHueToCarColor(primaryHue)

        // 寻找与主色拉开一定色相差（≥35°）且权重足够的第二鲜明色作为辅助点缀色
        var accentIdx = -1
        var accentScore = 0f
        val minAccentScore = smoothed[primaryIdx] * 0.16f
        for (i in 0 until BUCKET_COUNT) {
            if (smoothed[i] < minAccentScore) continue
            val candidateHue = clusterHueDeg(i, bucketSin, bucketCos)
            if (shortestHueDistance(primaryHue, candidateHue) >= 35f && smoothed[i] > accentScore) {
                accentScore = smoothed[i]
                accentIdx = i
            }
        }

        val accentHue: Float
        val accentCar: Int
        if (accentIdx >= 0) {
            accentHue = clusterHueDeg(accentIdx, bucketSin, bucketCos)
            val mapped = mapHueToCarColor(accentHue)
            accentCar = if (mapped != primaryCar) mapped else adjacentAnchorColor(primaryHue)
        } else {
            // 纯单色调封面：取色相环上邻近 +28° 柔和邻色作律动点缀
            accentHue = normalizeHue(primaryHue + 28f)
            accentCar = adjacentAnchorColor(primaryHue)
        }

        return AlbumColorPalette(
            primaryCarColor = primaryCar,
            accentCarColor = accentCar,
            primaryHueDeg = primaryHue.roundToInt() % 360,
            accentHueDeg = accentHue.roundToInt() % 360,
            isAchromatic = false
        )
    }

    /** 将 0..360° HSV 色相映射到最接近的 L06 实车氛围灯色号（1..256）。 */
    fun mapHueToCarColor(hueDeg: Float): Int {
        val h = normalizeHue(hueDeg)
        var best = L06_ANCHORS.first()
        var bestDist = Float.MAX_VALUE
        for (anchor in L06_ANCHORS) {
            val d = shortestHueDistance(h, anchor.hueDeg)
            if (d < bestDist) {
                bestDist = d
                best = anchor
            }
        }
        return best.carColor
    }

    /** 根据 L06 实车 11 锚点表将色号（1..256）反查为近似屏幕色相（0..360°），用于实时预览镜像。 */
    fun approximateHueForCarColor(carColor: Int): Float {
        val normalized = AmbientRhythmEngine.normalizeColor(carColor)
        var best = L06_ANCHORS.first()
        var bestDist = Int.MAX_VALUE
        for (anchor in L06_ANCHORS) {
            val d = abs(AmbientRhythmEngine.shortestColorDelta(normalized, anchor.carColor))
            if (d < bestDist) {
                bestDist = d
                best = anchor
            }
        }
        return best.hueDeg
    }

    /** 根据色号（1..256）反查最接近的通俗中文色名（如「深蓝」「青绿」「红」），供预览角标展示。 */
    fun approximateColorNameForCarColor(carColor: Int): String {
        val normalized = AmbientRhythmEngine.normalizeColor(carColor)
        var best = L06_ANCHORS.first()
        var bestDist = Int.MAX_VALUE
        for (anchor in L06_ANCHORS) {
            val d = abs(AmbientRhythmEngine.shortestColorDelta(normalized, anchor.carColor))
            if (d < bestDist) {
                bestDist = d
                best = anchor
            }
        }
        return best.label
    }

    /** 根据 0..360° 色相反查通俗中文色名，供模拟预览实时展示。 */
    fun approximateColorNameForHue(hueDeg: Float): String {
        val h = normalizeHue(hueDeg)
        var best = L06_ANCHORS.first()
        var bestDist = Float.MAX_VALUE
        for (anchor in L06_ANCHORS) {
            val d = shortestHueDistance(h, anchor.hueDeg)
            if (d < bestDist) {
                bestDist = d
                best = anchor
            }
        }
        return best.label
    }

    private fun adjacentAnchorColor(primaryHue: Float): Int {
        val h = normalizeHue(primaryHue)
        var primaryIdx = 0
        var bestDist = Float.MAX_VALUE
        for (i in L06_ANCHORS.indices) {
            val d = shortestHueDistance(h, L06_ANCHORS[i].hueDeg)
            if (d < bestDist) {
                bestDist = d
                primaryIdx = i
            }
        }
        val nextIdx = (primaryIdx + 1) % L06_ANCHORS.size
        return L06_ANCHORS[nextIdx].carColor
    }

    private fun clusterHueDeg(centerIdx: Int, bucketSin: FloatArray, bucketCos: FloatArray): Float {
        val prev = (centerIdx - 1 + BUCKET_COUNT) % BUCKET_COUNT
        val next = (centerIdx + 1) % BUCKET_COUNT
        val s = bucketSin[centerIdx] + (bucketSin[prev] + bucketSin[next]) * 0.45f
        val c = bucketCos[centerIdx] + (bucketCos[prev] + bucketCos[next]) * 0.45f
        if (abs(s) < 1e-6f && abs(c) < 1e-6f) {
            return centerIdx * BUCKET_SPAN_DEG + BUCKET_SPAN_DEG * 0.5f
        }
        val deg = (atan2(s.toDouble(), c.toDouble()) * (180.0 / PI)).toFloat()
        return normalizeHue(deg)
    }

    private fun shortestHueDistance(a: Float, b: Float): Float {
        val diff = abs(normalizeHue(a) - normalizeHue(b))
        return if (diff > 180f) 360f - diff else diff
    }

    private fun normalizeHue(deg: Float): Float {
        var r = deg % 360f
        if (r < 0f) r += 360f
        return r
    }

    private fun achromaticFallback(): AlbumColorPalette = AlbumColorPalette(
        primaryCarColor = 0,
        accentCarColor = 0,
        primaryHueDeg = 0,
        accentHueDeg = 0,
        isAchromatic = true
    )
}
