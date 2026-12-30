package dev.deepal.toolbox.ui

import kotlin.math.min
import kotlin.math.roundToInt

object DisplayScalePolicy {
    const val HIGH_DPI_THRESHOLD = 960

    fun isHighDpiCar(densityDpi: Int): Boolean = densityDpi >= HIGH_DPI_THRESHOLD

    fun referenceDpi(densityDpi: Int, widthPixels: Float, heightPixels: Float): Int {
        if (!isHighDpiCar(densityDpi)) return densityDpi
        val shortPixels = min(widthPixels, heightPixels)
        val normalized = (shortPixels * 160f / 720f).roundToInt().coerceAtLeast(160)
        return min(densityDpi, normalized)
    }

    fun effectiveScalePercent(requestedScale: Int, shortSideDp: Float): Int {
        if (requestedScale != 0) return requestedScale
        return when {
            shortSideDp >= 600f -> 150
            shortSideDp >= 480f -> 125
            else -> 100
        }
    }

    fun scaleDialogColumns(windowWidthDp: Float, fontScale: Float = 1f): Int =
        if (windowWidthDp >= 520f * fontScale.coerceAtLeast(1f)) 2 else 1

    fun dialogTargetWidthDp(screenWidthDp: Float, maxWidthDp: Float = 520f): Float? {
        if (screenWidthDp < 320f) return null
        return minOf(maxWidthDp, screenWidthDp * 0.9f)
    }
}
