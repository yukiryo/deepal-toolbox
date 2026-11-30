package dev.deepal.toolbox

import dev.deepal.toolbox.ui.layout.PanePolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 两窗格策略单测（宿主 JVM，不依赖 Android 框架）。
 * 每个数字都对应 Material 3 官方规范，出处写在 [PanePolicy] 里：
 * 断点 https://m3.material.io/foundations/layout/breakpoints
 * 支持窗格 https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 * 列表行高 https://m3.material.io/components/lists/specs
 * 间距 https://m3.material.io/foundations/layout/grids-spacing/spacing
 */
class PanePolicyTest {

    @Test
    fun compactAndMediumUseStackedPanes() {
        // Compact <600dp、Medium 600–839dp：支持内容落到主窗格下方。
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.paneMode(320f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.paneMode(599f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.paneMode(600f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.paneMode(839f))
    }

    @Test
    fun expandedAndWiderUseSideBySidePanes() {
        // Expanded 840–1199dp、Large 1200–1599dp、XL ≥1600dp：1 或 2 个窗格，这里取 2 个。
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(840f))
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(853f))
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(1199f))
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(1200f))
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(1600f))
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(2560f))
    }

    @Test
    fun expandedBreakpointIsExactBoundary() {
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.paneMode(839.5f))
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(840f))
        assertEquals(840f, PanePolicy.EXPANDED_MIN_WIDTH_DP, 0f)
    }

    @Test
    fun supportingPaneIsFixedWidthOnlyWhenSideBySide() {
        assertEquals(
            360f,
            PanePolicy.supportingPaneWidthDp(PanePolicy.PaneMode.SIDE_BY_SIDE),
            0f
        )
        // 堆叠时宽度弹性（不设固定宽度）。
        assertEquals(0f, PanePolicy.supportingPaneWidthDp(PanePolicy.PaneMode.STACKED), 0f)
        assertEquals(360f, PanePolicy.SUPPORTING_PANE_WIDTH_DP, 0f)
    }

    @Test
    fun listRowHeightFollowsLineCount() {
        assertEquals(56f, PanePolicy.listRowHeightDp(1), 0f)
        assertEquals(72f, PanePolicy.listRowHeightDp(2), 0f)
        assertEquals(88f, PanePolicy.listRowHeightDp(3), 0f)
        // 边界：0 行按单行处理，四行及以上按三行封顶。
        assertEquals(56f, PanePolicy.listRowHeightDp(0), 0f)
        assertEquals(56f, PanePolicy.listRowHeightDp(-1), 0f)
        assertEquals(88f, PanePolicy.listRowHeightDp(4), 0f)
    }

    @Test
    fun gapIsSixteenDpAndSeparatorOneDp() {
        assertEquals(16f, PanePolicy.GAP_DP, 0f)
        assertEquals(1f, PanePolicy.SEPARATOR_DP, 0f)
    }
}
