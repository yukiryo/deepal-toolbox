package dev.deepal.toolbox

import org.junit.Assert.assertEquals
import org.junit.Test

class ScalePolicyTest {
    private fun snap(value: Float, previous: Int): Int {
        val markers = intArrayOf(25, 50, 100, 150, 200)
        val nearest = markers.minByOrNull { kotlin.math.abs(value - it) } ?: value.toInt()
        val damped = if (nearest != previous && kotlin.math.abs(value - nearest) <= 2f) nearest else value.toInt()
        return damped.coerceIn(25, 200)
    }

    @Test
    fun scaleStaysWithinRange() {
        assertEquals(25, snap(10f, 25))
        assertEquals(200, snap(240f, 200))
    }

    @Test
    fun commonRatiosAreDamped() {
        assertEquals(100, snap(101f, 75))
        assertEquals(123, snap(123f, 100))
    }
}
