package dev.deepal.toolbox.ui.layout

/**
 * 两窗格布局的纯策略：不引用任何 Android 类型，宿主 JVM 直接单测（`PanePolicyTest`）。
 *
 * 这里每个数字都来自 Material 3 官方文档，是页面重排的唯一依据：
 * - 断点：Compact <600dp / Medium 600–839dp / Expanded 840–1199dp / Large 1200–1599dp / XL ≥1600dp
 *   https://m3.material.io/foundations/layout/breakpoints
 * - Expanded 允许 1 或 2 个窗格；两窗格＝主窗格（focus，弹性宽）+ 支持窗格（supporting，固定 360dp），
 *   窗口窄于 840dp 时支持内容落到主窗格下方、宽度弹性
 *   https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 * - 列表行高：单行 56dp / 双行 72dp / 三行 88dp
 *   https://m3.material.io/components/lists/specs
 * - 间距统一固定 16dp，不随内容变化（卡片之间、列表行之间都是这一档）
 *   https://m3.material.io/foundations/layout/grids-spacing/spacing
 *
 * 注意：两窗格是「两个各自单列、自然高度」的区域，**没有任何把剩余高度分给卡片或间距的算法**。
 */
object PanePolicy {

    /** 统一间距（dp）：卡片之间、列表行之间、窗格内边距都取这一档。 */
    const val GAP_DP = 16f

    /** Expanded 断点下限（dp）：窗口宽度 ≥ 该值时用两窗格并排。 */
    const val EXPANDED_MIN_WIDTH_DP = 840f

    /** 支持窗格固定宽度（dp）。 */
    const val SUPPORTING_PANE_WIDTH_DP = 360f

    /** 窗格之间的分隔线宽度（dp）。 */
    const val SEPARATOR_DP = 1f

    /** M3 列表行高（dp）：单行。 */
    const val LIST_ROW_SINGLE_DP = 56f

    /** M3 列表行高（dp）：双行。 */
    const val LIST_ROW_TWO_LINE_DP = 72f

    /** M3 列表行高（dp）：三行。 */
    const val LIST_ROW_THREE_LINE_DP = 88f

    enum class PaneMode { SIDE_BY_SIDE, STACKED }

    /** ≥840dp（Expanded）并排；不足则上下堆叠（支持内容落到主窗格下方）。 */
    fun paneMode(widthDp: Float): PaneMode =
        if (widthDp >= EXPANDED_MIN_WIDTH_DP) PaneMode.SIDE_BY_SIDE else PaneMode.STACKED

    /** 支持窗格宽度：并排时固定 360dp；堆叠时宽度弹性（返回 0 表示不设固定宽度）。 */
    fun supportingPaneWidthDp(mode: PaneMode): Float =
        if (mode == PaneMode.SIDE_BY_SIDE) SUPPORTING_PANE_WIDTH_DP else 0f

    /** 列表行高：单行 56dp、双行 72dp、三行及以上 88dp。 */
    fun listRowHeightDp(lines: Int): Float = when {
        lines <= 1 -> LIST_ROW_SINGLE_DP
        lines == 2 -> LIST_ROW_TWO_LINE_DP
        else -> LIST_ROW_THREE_LINE_DP
    }
}
