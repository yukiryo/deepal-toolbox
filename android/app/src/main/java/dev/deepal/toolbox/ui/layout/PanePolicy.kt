package dev.deepal.toolbox.ui.layout

/**
 * 修正版 Material 3 两窗格布局纯策略：不引用 Android 类型，可在宿主 JVM 直接单测（`PanePolicyTest`）。
 *
 * 所有关键数值均有 Material 3 官方规范出处：
 * - 断点：Compact <600dp / Medium 600–839dp / Expanded 840–1199dp / Large 1200–1599dp / XL ≥1600dp
 *   https://m3.material.io/foundations/layout/breakpoints
 * - 支持窗格（Supporting Pane）：Expanded 及以上启用并排两窗格（主窗格弹性宽 + 支持窗格固定 360dp），
 *   两窗格之间固定留白 24dp spacer，窄于 840dp 时支持内容落到主窗格下方且宽度弹性
 *   https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 * - 列表行高：单行 56dp / 双行 72dp / 三行 88dp
 *   https://m3.material.io/components/lists/specs
 * - 间距统一：容器与卡片间距统一使用 16dp（8dp 倍数节奏，不随内容伸缩）
 *   https://m3.material.io/foundations/layout/grids-spacing/spacing
 */
object PanePolicy {

    /** 统一内部间距（dp）：分组卡片间距、主窗格与卡片内边距。 */
    const val GAP_DP = 16f

    /** 两窗格之间的标准呼吸间距（dp）：Expanded 多窗格规范 24dp spacer。 */
    const val PANE_SPACER_DP = 24f

    /** 页面外边缘水平留白（dp）：M3 Expanded 标准 24dp margin。 */
    const val PAGE_HORIZONTAL_MARGIN_DP = 24f

    /** 页面外边缘垂直留白（dp）。 */
    const val PAGE_VERTICAL_MARGIN_DP = 16f

    /** Expanded 断点下限（dp）：可用宽度 ≥ 该值时并排显示两窗格。 */
    const val EXPANDED_MIN_WIDTH_DP = 840f

    /** 支持窗格固定宽度（dp）。 */
    const val SUPPORTING_PANE_WIDTH_DP = 360f

    /** 支持窗格独立容器圆角（dp），与全站 M3 卡片风格统一。 */
    const val SUPPORTING_PANE_CORNER_DP = 20f

    /** 超宽屏居中上限（dp）：防止极端宽屏下过度拉伸行长。 */
    const val MAX_PAGE_WIDTH_DP = 1200f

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

    // 总览只需容纳入口。工具页另留足正文、固定支持窗格、外边距和间隙。
    internal fun overviewColumns(width: Float, height: Float, fontScale: Float): Boolean =
        width >= 700f * fontScale.coerceAtLeast(1f) && height >= 350f

    // 媒体预览和参数两区均可独立滚动。扣掉两侧各 16dp、栏间 16dp 后，
    // 左边至少留 320dp，右边按 1.16 倍分配，放得下三项互斥选择和四种效果。
    internal fun mediaColumns(width: Float, height: Float, fontScale: Float): Boolean {
        val previewWidth = (minOf(width, MAX_PAGE_WIDTH_DP) - 48f) / 2.16f
        return previewWidth >= 320f * fontScale.coerceAtLeast(1f) && height >= 330f
    }

    internal fun toolMode(width: Float, height: Float, fontScale: Float): PaneMode {
        val body = minOf(width, MAX_PAGE_WIDTH_DP) - 2 * PAGE_HORIZONTAL_MARGIN_DP - PANE_SPACER_DP - SUPPORTING_PANE_WIDTH_DP
        return if (height >= 400f && body >= 408f * fontScale.coerceAtLeast(1f)) paneMode(width)
            else PaneMode.STACKED
    }

    enum class PaneMode { SIDE_BY_SIDE, STACKED }

    /** ≥840dp（Expanded）并排；不足则上下堆叠（支持窗格落到主窗格下方）。 */
    fun paneMode(widthDp: Float): PaneMode =
        if (widthDp >= EXPANDED_MIN_WIDTH_DP) PaneMode.SIDE_BY_SIDE else PaneMode.STACKED

    /** 支持窗格宽度：并排时固定 360dp；堆叠时宽度弹性（返回 0 表示占满父容器）。 */
    fun supportingPaneWidthDp(mode: PaneMode): Float =
        if (mode == PaneMode.SIDE_BY_SIDE) SUPPORTING_PANE_WIDTH_DP else 0f

    /** 两窗格之间的呼吸间距（dp）：并排水平间距与堆叠垂直间距均固定 24dp。 */
    fun paneSpacerDp(mode: PaneMode): Float = when (mode) {
        PaneMode.SIDE_BY_SIDE, PaneMode.STACKED -> PANE_SPACER_DP
    }

    /** M3 列表行高：单行 56dp、双行 72dp、三行及以上 88dp。 */
    fun listRowHeightDp(lines: Int): Float = when {
        lines <= 1 -> LIST_ROW_SINGLE_DP
        lines == 2 -> LIST_ROW_TWO_LINE_DP
        else -> LIST_ROW_THREE_LINE_DP
    }
}
