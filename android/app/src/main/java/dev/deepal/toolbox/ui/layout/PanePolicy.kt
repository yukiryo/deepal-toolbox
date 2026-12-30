package dev.deepal.toolbox.ui.layout

/** 按整窗选取车机界面尺寸，按扣除系统栏、导航、标题和实际分段后的正文决定能否并排。 */
object PanePolicy {
    const val GAP_DP = 16f
    const val MAX_PAGE_WIDTH_DP = 1200f
    internal const val SUPPORT_WEIGHT = 1.16f

    internal enum class Size(val edge: Float, val tabGap: Float, val bar: Float, val title: Float) {
        SHORT(10f, 8f, 52f, 21f),
        MEDIUM(16f, 12f, 64f, 24f),
        WIDE(24f, 18f, 78f, 28f)
    }

    internal fun size(windowWidth: Float) = when {
        windowWidth >= 1000f -> Size.WIDE
        windowWidth >= 840f -> Size.MEDIUM
        else -> Size.SHORT
    }

    /** 分隔线与描边宽度（dp）。 */
    const val SEPARATOR_DP = 1f

    /** M3 列表行高（dp）：单行。 */
    const val LIST_ROW_SINGLE_DP = 56f

    /** M3 列表行高（dp）：双行。 */
    const val LIST_ROW_TWO_LINE_DP = 72f

    /** M3 列表行高（dp）：三行。 */
    const val LIST_ROW_THREE_LINE_DP = 88f

    internal fun railWidth(width: Float, height: Float): Int = when {
        width < 720f || height < 440f -> 72
        width >= 1100f && height >= 600f -> 100
        else -> 88
    }

    internal fun overviewColumns(width: Float, height: Float, fontScale: Float): Boolean =
        width >= 700f * fontScale.coerceAtLeast(1f) && height >= 350f

    enum class PaneMode { SIDE_BY_SIDE, STACKED }

    internal fun focusWidth(size: Size, width: Float) =
        (minOf(width, MAX_PAGE_WIDTH_DP) - 3 * size.edge) / (1f + SUPPORT_WEIGHT)

    // 两侧留白和列缝各占一份。左列需容纳开关及说明，短窗保留一个纵向滚动面。
    internal fun toolMode(size: Size, width: Float, height: Float, fontScale: Float): PaneMode =
        if (size != Size.SHORT && height >= 330f && focusWidth(size, width) >= 320f * fontScale.coerceAtLeast(1f))
            PaneMode.SIDE_BY_SIDE else PaneMode.STACKED

    /** M3 列表行高：单行 56dp、双行 72dp、三行及以上 88dp。 */
    fun listRowHeightDp(lines: Int): Float = when {
        lines <= 1 -> LIST_ROW_SINGLE_DP
        lines == 2 -> LIST_ROW_TWO_LINE_DP
        else -> LIST_ROW_THREE_LINE_DP
    }
}
