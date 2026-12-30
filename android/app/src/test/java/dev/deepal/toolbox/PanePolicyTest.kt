package dev.deepal.toolbox

import dev.deepal.toolbox.ui.Glyph
import dev.deepal.toolbox.ui.NavigationMode
import dev.deepal.toolbox.ui.RailDestination
import dev.deepal.toolbox.ui.layout.PanePolicy
import org.junit.Assert.assertEquals
import org.junit.Test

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

    @Test fun logoYieldsToBackOnToolsAndDrawerRemainsReachable() {
        for (mode in NavigationMode.entries) {
            assertEquals(mode == NavigationMode.LOGO, mode.showsToolbarLogo(home = true))
            assertEquals(false, mode.showsToolbarLogo(home = false))
            assertEquals(mode == NavigationMode.LOGO || mode == NavigationMode.DRAWER, mode.usesDrawer)
        }
    }

    @Test fun navigationIconsAreBoundToDestinations() {
        assertEquals(Glyph.HOME, RailDestination.HOME.glyph)
        assertEquals(Glyph.APP, RailDestination.APPS.glyph)
        assertEquals(Glyph.MUSIC, RailDestination.MEDIA.glyph)
        assertEquals(Glyph.BOOT, RailDestination.BACKGROUND.glyph)
        assertEquals(Glyph.INFO, RailDestination.ABOUT.glyph)
    }

    @Test fun railAndDashboardUseRemainingSpace() {
        for ((w, h, rail) in listOf(Triple(1280,720,100), Triple(853,480,88), Triple(640,360,72))) {
            assertEquals(rail, PanePolicy.railWidth(w.toFloat(), h.toFloat()))
        }
        assertEquals(true, PanePolicy.overviewColumns(765f, 410f, 1f))
        assertEquals(false, PanePolicy.overviewColumns(568f, 290f, 1f))
        assertEquals(false, PanePolicy.overviewColumns(765f, 410f, 1.5f))
        assertEquals(false, PanePolicy.overviewColumns(1180f, 200f, 1f))
    }

    @Test fun wholeWindowDecidesInsetsAndToolbarEvenWithRailVisible() {
        for ((width, expected) in listOf(
            839.99f to PanePolicy.Size.SHORT, 840f to PanePolicy.Size.MEDIUM,
            999.99f to PanePolicy.Size.MEDIUM, 1000f to PanePolicy.Size.WIDE
        )) assertEquals(expected, PanePolicy.size(width))
        assertEquals(listOf(10f, 16f, 24f), PanePolicy.Size.entries.map { it.edge })
        assertEquals(listOf(8f, 12f, 18f), PanePolicy.Size.entries.map { it.tabGap })
        assertEquals(listOf(52f, 64f, 78f), PanePolicy.Size.entries.map { it.bar })
        assertEquals(listOf(21f, 24f, 28f), PanePolicy.Size.entries.map { it.title })
    }

    @Test fun fiveScalesUseTheRealWidthLeftByNavigation() {
        for ((w, h) in listOf(1280 to 720, 1024 to 576, 853 to 480, 731 to 411, 640 to 360)) {
            val size = PanePolicy.size(w.toFloat())
            val width = w - PanePolicy.railWidth(w.toFloat(), h.toFloat())
            val height = h - size.bar - 48 - size.tabGap
            val expected = if (w >= 840) PanePolicy.PaneMode.SIDE_BY_SIDE else PanePolicy.PaneMode.STACKED
            assertEquals(expected, PanePolicy.toolMode(size, width.toFloat(), height, 1f))
        }
        assertEquals(513f, PanePolicy.focusWidth(PanePolicy.Size.WIDE, 1180f), .1f)
        assertEquals(394.44f, PanePolicy.focusWidth(PanePolicy.Size.WIDE, 924f), .1f)
        assertEquals(331.94f, PanePolicy.focusWidth(PanePolicy.Size.MEDIUM, 765f), .1f)
    }

    @Test fun compactAndExpandedWindowBoundariesAccountForRailAndFont() {
        val stack = PanePolicy.PaneMode.STACKED
        val columns = PanePolicy.PaneMode.SIDE_BY_SIDE
        for (w in listOf(320f, 599f, 600f, 839f, 839.5f)) {
            assertEquals(stack, PanePolicy.toolMode(PanePolicy.size(w), w, 720f, 1f))
        }
        for (w in listOf(840f, 853f, 1000f, 1200f, 1600f, 2560f)) {
            val width = w - PanePolicy.railWidth(w, 720f)
            assertEquals(columns, PanePolicy.toolMode(PanePolicy.size(w), width, 720f, 1f))
        }
        assertEquals(columns, PanePolicy.toolMode(PanePolicy.Size.MEDIUM, 765f, 480f, 1f))
        assertEquals(stack, PanePolicy.toolMode(PanePolicy.Size.MEDIUM, 900f, 320f, 1f))
        assertEquals(stack, PanePolicy.toolMode(PanePolicy.Size.MEDIUM, 900f, 720f, 2f))
        assertEquals(stack, PanePolicy.toolMode(PanePolicy.Size.WIDE, 1400f, 720f, 2f))
    }

    @Test fun columnsShareCappedContentAfterBothInsetsAndOneGap() {
        val wide = PanePolicy.Size.WIDE
        assertEquals(16f, PanePolicy.GAP_DP, 0f)
        assertEquals(1f, PanePolicy.SEPARATOR_DP, 0f)
        assertEquals(24f, wide.edge, 0f)
        assertEquals(1.16f, PanePolicy.SUPPORT_WEIGHT, 0f)
        val left = PanePolicy.focusWidth(wide, 1180f)
        assertEquals(595.04f, left * PanePolicy.SUPPORT_WEIGHT, .1f)
        assertEquals(1180f, left * (1f + PanePolicy.SUPPORT_WEIGHT) + 3 * wide.edge, .01f)
        assertEquals(1200f, PanePolicy.MAX_PAGE_WIDTH_DP, 0f)
        assertEquals(PanePolicy.focusWidth(wide, 1200f), PanePolicy.focusWidth(wide, 2560f), 0f)
    }

    @Test fun noPhantomTabsOnPagesWithoutSegments() {
        val size = PanePolicy.Size.MEDIUM
        val columns = PanePolicy.PaneMode.SIDE_BY_SIDE
        val stack = PanePolicy.PaneMode.STACKED
        assertEquals(columns, PanePolicy.toolMode(size, 765f, 366f, 1f))
        assertEquals(columns, PanePolicy.toolMode(size, 752f, 356f, 1f))
        assertEquals(columns, PanePolicy.toolMode(size, 765f, 350f, 1f))
        assertEquals(stack, PanePolicy.toolMode(size, 765f, 350f - size.tabGap - 48f, 1f))
        assertEquals(stack, PanePolicy.toolMode(size, 685f, 600f, 1f))
        assertEquals(stack, PanePolicy.toolMode(size, 765f, 356f, 1.3f))
        assertEquals(stack, PanePolicy.toolMode(PanePolicy.Size.WIDE, 1180f, 720f, 2f))
        assertEquals(stack, PanePolicy.toolMode(PanePolicy.Size.SHORT, 780f, 1200f, 1f))
        assertEquals(stack, PanePolicy.toolMode(PanePolicy.Size.WIDE, 930f, 326f, 1f))
        assertEquals(columns, PanePolicy.toolMode(PanePolicy.Size.WIDE, 1180f, 576f, 1.5f))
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
