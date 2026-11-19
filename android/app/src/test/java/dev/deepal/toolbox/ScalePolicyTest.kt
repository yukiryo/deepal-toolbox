package dev.deepal.toolbox

import dev.deepal.toolbox.tools.AutoScaleDetent
import dev.deepal.toolbox.tools.AutoScaleDetentState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScalePolicyTest {
    @Test
    fun scaleStaysWithinRange() {
        assertEquals(25, AutoScaleDetent.normalize(10f))
        assertEquals(200, AutoScaleDetent.normalize(240f))
        assertEquals(125, AutoScaleDetent.normalize(124.6f))
    }

    @Test
    fun commonRatiosAreDamped() {
        val state = AutoScaleDetentState(75f)
        val captured = state.advance(99f)
        assertEquals(100, captured.percent)
        assertTrue(captured.click)

        val held = state.advance(102f)
        assertEquals(100, held.percent)
        assertFalse(held.click)

        val released = state.advance(103f)
        assertEquals(103, released.percent)
        assertFalse(released.click)
    }

    @Test
    fun detectsCrossingCommonMarkers() {
        assertTrue(AutoScaleDetent.crossesCommon(95, 105))
        assertTrue(AutoScaleDetent.crossesCommon(155, 145))
        assertFalse(AutoScaleDetent.crossesCommon(105, 120))
    }
}
