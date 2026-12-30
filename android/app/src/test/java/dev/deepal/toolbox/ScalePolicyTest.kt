package dev.deepal.toolbox

import dev.deepal.toolbox.tools.AutoScaleDetent
import dev.deepal.toolbox.tools.AutoScaleDetentState
import dev.deepal.toolbox.ui.DisplayScalePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun normalizesDeepalL06HighDpiDisplay() {
        assertTrue(DisplayScalePolicy.isHighDpiCar(1280))
        assertFalse(DisplayScalePolicy.isHighDpiCar(280))

        val refDpi = DisplayScalePolicy.referenceDpi(1280, 2560f, 1440f)
        assertEquals(320, refDpi)

        val shortSideDp = 1440f * 160f / refDpi
        assertEquals(150, DisplayScalePolicy.effectiveScalePercent(0, shortSideDp))
        assertEquals(200, DisplayScalePolicy.effectiveScalePercent(200, shortSideDp))
    }

    @Test
    fun keepsStandardDisplayDpiUnchanged() {
        assertEquals(280, DisplayScalePolicy.referenceDpi(280, 1920f, 1080f))
        assertEquals(150, DisplayScalePolicy.effectiveScalePercent(0, 617f))
        assertEquals(125, DisplayScalePolicy.effectiveScalePercent(0, 500f))
        assertEquals(100, DisplayScalePolicy.effectiveScalePercent(0, 360f))
    }

    @Test
    fun picksTwoColumnsForWideAndCarScaleDialogs() {
        assertEquals(2, DisplayScalePolicy.scaleDialogColumns(853f))
        assertEquals(2, DisplayScalePolicy.scaleDialogColumns(640f))
        assertEquals(1, DisplayScalePolicy.scaleDialogColumns(360f))
    }

    @Test
    fun scaleDialogReservesSpaceForLargeFontsAndKeepsTheMinimumWidth() {
        assertEquals(1, DisplayScalePolicy.scaleDialogColumns(420f))
        assertEquals(1, DisplayScalePolicy.scaleDialogColumns(519.9f, .85f))
        assertEquals(2, DisplayScalePolicy.scaleDialogColumns(520f))
        assertEquals(1, DisplayScalePolicy.scaleDialogColumns(640f, 1.25f))
        assertEquals(2, DisplayScalePolicy.scaleDialogColumns(650f, 1.25f))
        assertEquals(1, DisplayScalePolicy.scaleDialogColumns(853f, 2f))
        assertEquals(2, DisplayScalePolicy.scaleDialogColumns(1040f, 2f))
    }

    @Test
    fun computesDialogTargetWidthWithCustomCap() {
        assertEquals(520f, DisplayScalePolicy.dialogTargetWidthDp(853f)!!, 0.01f)
        assertEquals(560f, DisplayScalePolicy.dialogTargetWidthDp(853f, 560f)!!, 0.01f)
        assertEquals(360f, DisplayScalePolicy.dialogTargetWidthDp(400f, 560f)!!, 0.01f)
        assertNull(DisplayScalePolicy.dialogTargetWidthDp(300f))
    }
}
