package dev.deepal.toolbox

import dev.deepal.toolbox.ui.MotionPolicy
import dev.deepal.toolbox.ui.PageDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPolicyTest {
    @Test
    fun resolvePageDirectionMatchesNavigationHierarchy() {
        assertEquals(PageDirection.NONE, MotionPolicy.resolvePageDirection(null, 100, 100))
        assertEquals(PageDirection.NONE, MotionPolicy.resolvePageDirection(1000, 1000, 100))
        assertEquals(PageDirection.FORWARD, MotionPolicy.resolvePageDirection(100, 1000, 100))
        assertEquals(PageDirection.BACKWARD, MotionPolicy.resolvePageDirection(1000, 100, 100))
        assertEquals(PageDirection.LATERAL, MotionPolicy.resolvePageDirection(1000, 1001, 100))
        assertEquals(PageDirection.LATERAL, MotionPolicy.resolvePageDirection(1000, 101, 100))
    }

    @Test
    fun effectiveDurationScalesAndDisablesCleanly() {
        assertEquals(260L, MotionPolicy.effectiveDuration(260L, 1f))
        assertEquals(130L, MotionPolicy.effectiveDuration(260L, 0.5f))
        assertEquals(520L, MotionPolicy.effectiveDuration(260L, 2f))
        assertEquals(0L, MotionPolicy.effectiveDuration(260L, 0f))
        assertEquals(0L, MotionPolicy.effectiveDuration(260L, -1f))
        assertEquals(0L, MotionPolicy.effectiveDuration(260L, Float.NaN))
        assertEquals(0L, MotionPolicy.effectiveDuration(0L, 1f))
    }

    @Test
    fun staggerDelayRespectsDisabledMotionAndCapsUpperBound() {
        assertEquals(0L, MotionPolicy.staggerDelayMs(0, motionEnabled = true))
        assertEquals(0L, MotionPolicy.staggerDelayMs(3, motionEnabled = false))
        assertEquals(MotionPolicy.STAGGER_STEP_MS, MotionPolicy.staggerDelayMs(1, motionEnabled = true))
        assertEquals(MotionPolicy.STAGGER_STEP_MS * 3, MotionPolicy.staggerDelayMs(3, motionEnabled = true))
        assertEquals(MotionPolicy.MAX_STAGGER_DELAY_MS, MotionPolicy.staggerDelayMs(20, motionEnabled = true))
    }

    @Test
    fun shouldAnimateTransitionRequiresAllGuards() {
        assertTrue(MotionPolicy.shouldAnimateTransition(containerReady = true, stateChanged = true, motionEnabled = true))
        assertFalse(MotionPolicy.shouldAnimateTransition(containerReady = false, stateChanged = true, motionEnabled = true))
        assertFalse(MotionPolicy.shouldAnimateTransition(containerReady = true, stateChanged = false, motionEnabled = true))
        assertFalse(MotionPolicy.shouldAnimateTransition(containerReady = true, stateChanged = true, motionEnabled = false))
    }

    @Test
    fun formatScaleLabelAndDrawerParallaxHandleEdgeValues() {
        assertEquals("1.00x", MotionPolicy.formatScaleLabel(1f))
        assertEquals("0.50x", MotionPolicy.formatScaleLabel(0.5f))
        assertEquals("0.00x", MotionPolicy.formatScaleLabel(0f))
        assertEquals("unknown", MotionPolicy.formatScaleLabel(-0.5f))
        assertEquals("unknown", MotionPolicy.formatScaleLabel(Float.NaN))

        assertEquals(0f, MotionPolicy.drawerParallaxOffsetPx(300f, 0.5f, motionEnabled = false), 0.001f)
        assertEquals(0f, MotionPolicy.drawerParallaxOffsetPx(300f, Float.NaN, motionEnabled = true), 0.001f)
        assertEquals(12f, MotionPolicy.drawerParallaxOffsetPx(300f, 0.5f, motionEnabled = true), 0.001f)
        assertEquals(24f, MotionPolicy.drawerParallaxOffsetPx(300f, 1.5f, motionEnabled = true), 0.001f)
        assertEquals(0f, MotionPolicy.drawerParallaxOffsetPx(300f, -0.2f, motionEnabled = true), 0.001f)
    }

    @Test
    fun pendingTextCoalescingRespectsActiveWindow() {
        assertTrue(MotionPolicy.shouldCoalescePendingText(hasPending = true, nowMs = 1000L, deadlineMs = 1095L))
        assertFalse(MotionPolicy.shouldCoalescePendingText(hasPending = false, nowMs = 1000L, deadlineMs = 1095L))
        assertFalse(MotionPolicy.shouldCoalescePendingText(hasPending = true, nowMs = 1095L, deadlineMs = 1095L))
        assertFalse(MotionPolicy.shouldCoalescePendingText(hasPending = true, nowMs = 1200L, deadlineMs = 1095L))
        assertFalse(MotionPolicy.shouldCoalescePendingText(hasPending = true, nowMs = 1000L, deadlineMs = 0L))
    }
}
