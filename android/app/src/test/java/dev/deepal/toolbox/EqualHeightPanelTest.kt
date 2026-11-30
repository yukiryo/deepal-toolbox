package dev.deepal.toolbox

import dev.deepal.toolbox.ui.layout.EqualHeightPanelMeasure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 双列剩余高度分配的测量策略单测（宿主 JVM，不依赖 Android 框架）。
 * `EqualHeightPanelRow.onMeasure` 的每一处决策都走 [EqualHeightPanelMeasure]，所以这里直接覆盖策略。
 */
class EqualHeightPanelTest {

    @Test
    fun twoVisibleColumnsTakeMaxHeight() {
        val plan = EqualHeightPanelMeasure.plan(
            horizontal = true,
            columns = listOf(
                EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 320),
                EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 780)
            )
        )
        assertTrue(plan.equalize)
        assertEquals(780, plan.rowHeight)
    }

    @Test
    fun goneColumnDoesNotCountTowardsHeight() {
        val plan = EqualHeightPanelMeasure.plan(
            horizontal = true,
            columns = listOf(
                EqualHeightPanelMeasure.Column(visible = false, naturalHeight = 2000),
                EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 240)
            )
        )
        // 只剩一列可见：不搞等高，按普通 LinearLayout 铺满（左侧面板 GONE 时就是这个分支）。
        assertFalse(plan.equalize)
        assertEquals(240, plan.rowHeight)

        val twoVisibleOneGone = EqualHeightPanelMeasure.plan(
            horizontal = true,
            columns = listOf(
                EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 300),
                EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 500),
                EqualHeightPanelMeasure.Column(visible = false, naturalHeight = 1900)
            )
        )
        assertTrue(twoVisibleOneGone.equalize)
        assertEquals(500, twoVisibleOneGone.rowHeight)
    }

    @Test
    fun singleColumnFallsBackToPlainLinearLayout() {
        val plan = EqualHeightPanelMeasure.plan(
            horizontal = true,
            columns = listOf(EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 456))
        )
        assertFalse(plan.equalize)
        assertEquals(456, plan.rowHeight)
    }

    @Test
    fun emptyRowDoesNotCrash() {
        val plan = EqualHeightPanelMeasure.plan(horizontal = true, columns = emptyList())
        assertFalse(plan.equalize)
        assertEquals(0, plan.rowHeight)

        val allGone = EqualHeightPanelMeasure.plan(
            horizontal = true,
            columns = listOf(EqualHeightPanelMeasure.Column(visible = false, naturalHeight = 120))
        )
        assertFalse(allGone.equalize)
        assertEquals(0, allGone.rowHeight)
    }

    @Test
    fun verticalOrientationIsNeverEqualized() {
        val plan = EqualHeightPanelMeasure.plan(
            horizontal = false,
            columns = listOf(
                EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 300),
                EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 900)
            )
        )
        assertFalse(plan.equalize)
    }

    @Test
    fun rowHeightIncludesContainerVerticalPadding() {
        val plan = EqualHeightPanelMeasure.plan(
            horizontal = true,
            columns = listOf(
                EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 300),
                EqualHeightPanelMeasure.Column(visible = true, naturalHeight = 500)
            ),
            verticalPadding = 48
        )
        assertTrue(plan.equalize)
        assertEquals(548, plan.rowHeight)
    }

    @Test
    fun surplusIsSpreadOverGapsWhileUnderCap() {
        // 24dp 上限按 3 倍密度算成 72px；剩余 100px 分给 2 个间距，每档 50px，没有余量补给卡片。
        val distribution = EqualHeightPanelMeasure.distribute(surplus = 100, gapCount = 2, gapCap = 72)
        assertEquals(50, distribution.perGap)
        assertEquals(0, distribution.lastCardExtra)
    }

    @Test
    fun gapNeverExceedsCap() {
        val capped = EqualHeightPanelMeasure.distribute(surplus = 200, gapCount = 2, gapCap = 72)
        assertEquals(72, capped.perGap)
        // 200 - 2 × 72 = 56 补给最后一张卡，卡片不被无限拉高。
        assertEquals(56, capped.lastCardExtra)

        val singleGap = EqualHeightPanelMeasure.distribute(surplus = 300, gapCount = 1, gapCap = 72)
        assertEquals(72, singleGap.perGap)
        assertEquals(228, singleGap.lastCardExtra)
    }

    @Test
    fun singleCardColumnTakesAllSurplus() {
        // 没有间距可分配：剩余高度全部落到唯一一张卡上（卡片内容在行内垂直居中）。
        val distribution = EqualHeightPanelMeasure.distribute(surplus = 420, gapCount = 0, gapCap = 72)
        assertEquals(0, distribution.perGap)
        assertEquals(420, distribution.lastCardExtra)
    }

    @Test
    fun zeroAndNegativeSurplusKeepCardsNatural() {
        assertEquals(0, EqualHeightPanelMeasure.distribute(0, 3, 72).lastCardExtra)
        assertEquals(0, EqualHeightPanelMeasure.distribute(-40, 3, 72).lastCardExtra)
        assertEquals(0, EqualHeightPanelMeasure.distribute(-40, 3, 72).perGap)
        assertEquals(0, EqualHeightPanelMeasure.distribute(0, 0, 72).lastCardExtra)
    }

    @Test
    fun zeroCapPutsEverythingOnLastCard() {
        val distribution = EqualHeightPanelMeasure.distribute(surplus = 300, gapCount = 2, gapCap = 0)
        assertEquals(0, distribution.perGap)
        assertEquals(300, distribution.lastCardExtra)
    }

    @Test
    fun distributionAlwaysFillsSurplusExactly() {
        for (surplus in 0..600 step 7) {
            for (gapCount in 0..4) {
                val distribution = EqualHeightPanelMeasure.distribute(surplus, gapCount, gapCap = 72)
                assertTrue(distribution.perGap <= 72)
                val consumed = distribution.perGap * gapCount + distribution.lastCardExtra
                if (gapCount > 0 && surplus <= gapCount * 72) {
                    // 未超上限：间距由 weight 均分掉全部剩余（除不尽的余量由 LinearLayout 吸收），
                    // 不额外拉卡片。
                    assertEquals(0, distribution.lastCardExtra)
                    assertEquals(surplus / gapCount, distribution.perGap)
                } else {
                    assertEquals(surplus, consumed)
                }
            }
        }
    }
}
