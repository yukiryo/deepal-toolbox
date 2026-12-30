package dev.deepal.toolbox

import dev.deepal.toolbox.ui.MotionPolicy
import dev.deepal.toolbox.ui.MotionSpring
import dev.deepal.toolbox.ui.PageDirection
import dev.deepal.toolbox.ui.collectRevealCards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPolicyTest {
    @Test
    fun expressiveSpringsKeepSpatialAndEffectsParametersDistinct() {
        assertEquals(.6f to 800f, MotionSpring.FAST_SPATIAL.parameters())
        assertEquals(.8f to 380f, MotionSpring.DEFAULT_SPATIAL.parameters())
        assertEquals(.8f to 200f, MotionSpring.SLOW_SPATIAL.parameters())
        assertEquals(1f to 3800f, MotionSpring.FAST_EFFECTS.parameters())
        assertEquals(1f to 1600f, MotionSpring.DEFAULT_EFFECTS.parameters())
    }

    private fun MotionSpring.parameters() = dampingRatio to stiffness

    private class Node(
        val tagged: Boolean = false, val card: Boolean = false,
        val visible: Boolean = true, val children: List<Node> = emptyList()
    )

    private fun collect(vararg nodes: Node) = collectRevealCards(
        Node(children = nodes.toList()), Node::visible, Node::tagged, Node::card
    ) { it.children.asSequence() }

    @Test
    fun revealUsesVisibleTopLevelGroupsAndFillsRemainingSlotsWithLegacyCards() {
        val oldCard = Node(card = true)
        val section = Node(tagged = true, children = listOf(Node(tagged = true), Node(card = true)))
        val tile = Node(tagged = true, card = true)
        val hidden = Node(visible = false, children = listOf(Node(tagged = true)))
        val shell = Node(children = listOf(section, hidden, tile))
        assertEquals(listOf(section, tile, oldCard), collect(oldCard, shell))
        assertEquals(listOf(oldCard), collect(oldCard))
        assertTrue(collect(hidden, Node(tagged = true, visible = false)).isEmpty())
    }

    @Test
    fun revealGivesEightSlotsToMarkedGroupsEvenWhenOldCardsAppearFirst() {
        val marked = List(10) { Node(tagged = true) }
        val old = List(9) { Node(card = true) }
        assertEquals(marked.take(8), collect(*(old + marked).toTypedArray()))
        assertEquals(old.take(8), collect(*old.toTypedArray()))
        assertEquals(8f, MotionPolicy.REVEAL_LIFT_DP, 0f)
        assertEquals(26L, MotionPolicy.STAGGER_STEP_MS)
        assertEquals(182L, MotionPolicy.staggerDelayMs(7, true))
    }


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

    @Test
    fun sidebarScrollEnabledOnlyWhenContentExceedsViewport() {
        assertFalse(MotionPolicy.shouldAllowSidebarScroll(contentHeightPx = 600, viewportHeightPx = 600))
        assertFalse(MotionPolicy.shouldAllowSidebarScroll(contentHeightPx = 599, viewportHeightPx = 600))
        assertTrue(MotionPolicy.shouldAllowSidebarScroll(contentHeightPx = 601, viewportHeightPx = 600))
        assertFalse(MotionPolicy.shouldAllowSidebarScroll(contentHeightPx = 400, viewportHeightPx = 0))
        assertFalse(MotionPolicy.shouldAllowSidebarScroll(contentHeightPx = 400, viewportHeightPx = -10))
    }

    @Test
    fun circularRevealMaxRadiusCoversFarthestCorner() {
        assertEquals(0f, MotionPolicy.circularRevealMaxRadius(0, 100, 50f, 50f), 0.001f)
        assertEquals(0f, MotionPolicy.circularRevealMaxRadius(100, 0, 50f, 50f), 0.001f)
        assertEquals(5f, MotionPolicy.circularRevealMaxRadius(3, 4, 0f, 0f), 0.001f)
        assertEquals(5f, MotionPolicy.circularRevealMaxRadius(6, 8, 3f, 4f), 0.001f)
        assertEquals(5f, MotionPolicy.circularRevealMaxRadius(3, 4, 3f, 4f), 0.001f)
    }
}
