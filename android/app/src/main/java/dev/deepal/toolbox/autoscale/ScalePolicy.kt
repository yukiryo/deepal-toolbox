package dev.deepal.toolbox.autoscale

import java.util.Arrays

/** Platform-independent safety and layout policy. */
object ScalePolicy {
    @JvmStatic
    fun layout(
        baseDensity: Int,
        percent: Int,
        baseWidthDp: Int,
        baseHeightDp: Int,
        baseSmallestDp: Int
    ): IntArray {
        if (percent < 25 || percent > 200 || baseDensity < 80 || baseDensity > 2560 ||
            baseWidthDp <= 0 || baseHeightDp <= 0 || baseSmallestDp <= 0
        ) {
            throw IllegalArgumentException("Invalid scale/layout")
        }
        val density = Math.round(baseDensity * percent / 100f)
        if (density < 72 || density > 2560) {
            throw IllegalArgumentException("Result density must be 72..2560")
        }
        // full.screen*Dp already excludes stable system-bar insets; appBounds need not do so.
        val width = Math.max(1, Math.floor(baseWidthDp * baseDensity.toDouble() / density).toInt())
        val height = Math.max(1, Math.floor(baseHeightDp * baseDensity.toDouble() / density).toInt())
        val smallest = Math.max(1, Math.floor(baseSmallestDp * baseDensity.toDouble() / density).toInt())
        return intArrayOf(density, width, height, smallest)
    }

    @JvmStatic
    fun owns(actual: IntArray?, written: IntArray?): Boolean =
        actual != null && actual.size == 4 && Arrays.equals(actual, written)

    @JvmStatic
    fun authorized(code: Int, caller: Int, owner: Int, serviceUid: Int): Boolean =
        caller == owner || (code == 16777115 && (caller == serviceUid || caller == 0))
}
