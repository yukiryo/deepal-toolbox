package dev.deepal.toolbox

import dev.deepal.toolbox.ui.NavigationMode
import dev.deepal.toolbox.ui.layout.PanePolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 修正版 M3 两窗格策略单测（宿主 JVM，不依赖 Android 框架）。
 * 对应官方文档出处写在 [PanePolicy] 中：
 * - 断点：https://m3.material.io/foundations/layout/breakpoints
 * - 支持窗格（24dp spacer + 360dp 固定宽）：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 * - 列表行高：https://m3.material.io/components/lists/specs
 * - 统一间距：https://m3.material.io/foundations/layout/grids-spacing/spacing
 */
class PanePolicyTest {
    @Test fun navigationKeepsTheLogoAndReservesOnlyTheVisibleRailWidth() {
        for (expanded in listOf(false, true)) {
            assertEquals(NavigationMode.LOGO, NavigationMode.resolve(419.9f, expanded))
            assertEquals(NavigationMode.DRAWER, NavigationMode.resolve(420f, expanded))
            assertEquals(NavigationMode.DRAWER, NavigationMode.resolve(899.9f, expanded))
        }
        assertEquals(0, NavigationMode.LOGO.railWidth(72))
        assertEquals(88, NavigationMode.DRAWER.railWidth(88))
        assertEquals(NavigationMode.RAIL, NavigationMode.resolve(900f, true))
        assertEquals(NavigationMode.COLLAPSED, NavigationMode.resolve(900f, false))
        for (width in listOf(72, 88, 100)) {
            assertEquals(width, NavigationMode.RAIL.railWidth(width))
            assertEquals(64, NavigationMode.COLLAPSED.railWidth(width))
        }
    }

    @Test fun railAndDashboardUseRemainingSpace() {
        for ((w, h, rail) in listOf(Triple(1280,720,100), Triple(853,480,88), Triple(640,360,72))) {
            assertEquals(rail, PanePolicy.railWidth(w.toFloat(), h.toFloat()))
        }
        assertEquals(true, PanePolicy.overviewColumns(765f, 410f, 1f))
        assertEquals(false, PanePolicy.overviewColumns(568f, 290f, 1f))
        assertEquals(false, PanePolicy.overviewColumns(765f, 410f, 1.5f))
        assertEquals(false, PanePolicy.overviewColumns(1180f, 200f, 1f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.toolMode(765f, 480f, 1f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.toolMode(900f, 320f, 1f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.toolMode(900f, 720f, 2f))
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.toolMode(1180f, 720f, 1f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.toolMode(1400f, 720f, 2f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.toolMode(930f, 432f - 54f - 52f, 1f))
    }


    @Test
    fun compactAndMediumUseStackedPanes() {
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.paneMode(320f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.paneMode(599f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.paneMode(600f))
        assertEquals(PanePolicy.PaneMode.STACKED, PanePolicy.paneMode(839f))
    }

    @Test
    fun expandedAndWiderUseSideBySidePanes() {
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(840f))
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(853f))
        assertEquals(PanePolicy.PaneMode.SIDE_BY_SIDE, PanePolicy.paneMode(1000f))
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
        assertEquals(0f, PanePolicy.supportingPaneWidthDp(PanePolicy.PaneMode.STACKED), 0f)
        assertEquals(360f, PanePolicy.SUPPORTING_PANE_WIDTH_DP, 0f)
    }

    @Test
    fun paneSpacerIsTwentyFourDpAcrossModes() {
        assertEquals(24f, PanePolicy.PANE_SPACER_DP, 0f)
        assertEquals(24f, PanePolicy.paneSpacerDp(PanePolicy.PaneMode.SIDE_BY_SIDE), 0f)
        assertEquals(24f, PanePolicy.paneSpacerDp(PanePolicy.PaneMode.STACKED), 0f)
        assertEquals(16f, PanePolicy.GAP_DP, 0f)
        assertEquals(1f, PanePolicy.SEPARATOR_DP, 0f)
    }

    @Test
    fun listRowHeightFollowsLineCount() {
        assertEquals(56f, PanePolicy.listRowHeightDp(1), 0f)
        assertEquals(72f, PanePolicy.listRowHeightDp(2), 0f)
        assertEquals(88f, PanePolicy.listRowHeightDp(3), 0f)
        assertEquals(56f, PanePolicy.listRowHeightDp(0), 0f)
        assertEquals(56f, PanePolicy.listRowHeightDp(-1), 0f)
        assertEquals(88f, PanePolicy.listRowHeightDp(4), 0f)
    }
}
