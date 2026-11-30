package dev.deepal.toolbox.ui.layout

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import com.google.android.material.card.MaterialCardView

/**
 * 双列面板的「剩余高度分配」模具。
 *
 * 策略完全照官方那套，不自创布局：
 * 1. 两列先按自然高度量一遍，取**可见列**（跳过 `GONE`）的最大高度作为行高，再按行高复测两列；
 * 2. 矮列多出来的高度交给 `android.widget.Space` + `LinearLayout.layout_weight` 分配
 *    （Space："a lightweight View subclass that may be used to create gaps between components"
 *    https://developer.android.com/reference/android/widget/Space ；
 *    weight："A larger weight value lets it expand to fill the remaining space in the parent view."
 *    https://developer.android.com/develop/ui/views/layout/linear ）。
 * 3. 卡片本身保持 `wrap_content`，不拉伸变形；Material 3 从未要求两列卡片等高
 *    （https://m3.material.io/components/cards/guidelines ）。
 *
 * 列内怎么分（0 个或 1 个可见列、以及竖排/单列时完全交回 [LinearLayout]，行为与改前一致）：
 * - 多卡列（≥2 张卡）：相邻卡片之间插 [Space]（height = 0, weight = 1），剩余高度落进间距；
 *   单个间距最多撑到 [GAP_CAP_DP]（与卡片内 padding 同量级），超出上限的余量补给**最后一张卡**，
 *   避免极端高度差下两段内容被一个巨大空隙拉开。
 * - 单卡列：没有间距可分配 → 卡片拉伸到行高，且卡内唯一内容垂直居中（不贴顶留空）；
 *   多卡列里吸收余量的最后一张卡也是同样处理，否则就变成了被否决的「内容贴顶 + 下方大片空白」。
 *
 * 测量决策都在 [EqualHeightPanelMeasure] 里；它不引用任何 Android 类型，宿主 JVM 单测直接覆盖。
 */
class EqualHeightPanelRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    /** 单个间距上限（dp）：与卡片内 padding（16–20dp）同量级，再大就和卡片脱节了。 */
    private val gapCapPx: Int
        get() = (GAP_CAP_DP * resources.displayMetrics.density + 0.5f).toInt().coerceAtLeast(0)

    /** 模具自己插入的 [Space] 间距；结构没变就复用，避免每轮测量增删子 View。 */
    private val gapViews = ArrayList<View>()

    /** 上一轮插间距的锚点卡片，用来判断卡片结构是否变化。 */
    private var gapAnchors: List<View> = emptyList()

    /** 被本模具改写过 `layoutParams.height` 的子 View → 原始高度，每轮测量前先还原。 */
    private val originalHeights = LinkedHashMap<View, Int>()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 每轮都从「卡片自然高度」重新开始，避免上一轮的拉伸值被当成自然高度。
        restoreNaturalHeights()
        // 第一遍：各列按自然高度测量（宽度仍由 LinearLayout 按 weight 平分）。
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)

        val columns = List(childCount) { getChildAt(it) }
        val plan = EqualHeightPanelMeasure.plan(
            horizontal = orientation == HORIZONTAL,
            columns = columns.map {
                EqualHeightPanelMeasure.Column(
                    visible = it.visibility != GONE,
                    naturalHeight = it.heightWithMargins()
                )
            },
            verticalPadding = paddingTop + paddingBottom
        )
        if (!plan.equalize) return

        val rowHeight = resolveSize(plan.rowHeight, heightMeasureSpec)
        val columnTarget = (rowHeight - paddingTop - paddingBottom).coerceAtLeast(0)
        val visibleColumns = columns.filter { it.visibility != GONE }
        syncGapViews(visibleColumns)
        visibleColumns.forEach { distributeAndRemeasure(it, columnTarget) }
        // 第二遍测量后行高固定，两列外框等高。
        setMeasuredDimension(measuredWidth, rowHeight)
    }

    private fun distributeAndRemeasure(column: View, target: Int) {
        val height = (target - column.verticalMargins()).coerceAtLeast(0)
        if (column is MaterialCardView) {
            // 行子项本身就是一张卡（如「关于」页的更新卡）：直接按行高复测，内容居中。
            centerCardContent(column)
        } else {
            distributeInside(column, height)
        }
        column.measure(
            MeasureSpec.makeMeasureSpec(column.measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
    }

    private fun distributeInside(column: View, height: Int) {
        val cards = column.visibleCards()
        // 列里没有卡片：不做猜测性拉伸，保持自然高度（列本身透明，视觉上没有差别）。
        if (cards.isEmpty()) return
        val surplus = (height - column.measuredHeight).coerceAtLeast(0)
        if (cards.size == 1) {
            stretchCard(cards.single(), surplus)
            centerCardContent(cards.single())
            return
        }
        // 多卡列：剩余高度进间距（Space + weight 由 LinearLayout 均分），
        // 超过每档上限的部分由 distribute 算好补给最后一张卡。
        val distribution = EqualHeightPanelMeasure.distribute(surplus, cards.size - 1, gapCapPx)
        val lastCard = cards.last()
        stretchCard(lastCard, distribution.lastCardExtra)
        if (distribution.lastCardExtra > 0) {
            // 极端高度差时最后一张卡会吸收超过 24dp 上限的余量；
            // 同一张卡卡内只有一个内容时也垂直居中，否则就成了「内容贴顶 + 下方大片空白」那个被否决的形态。
            centerCardContent(lastCard)
        }
    }

    /** 把卡片高度改成「自然高度 + extra」；[extra] 为 0 时不碰它，卡片保持 `wrap_content`。 */
    private fun stretchCard(card: View, extra: Int) {
        if (extra <= 0) return
        val params = card.layoutParams as? LinearLayout.LayoutParams ?: return
        originalHeights.getOrPut(card) { params.height }
        params.height = card.measuredHeight + extra
    }

    private fun restoreNaturalHeights() {
        originalHeights.forEach { (view, height) ->
            (view.layoutParams as? LinearLayout.LayoutParams)?.height = height
        }
        originalHeights.clear()
    }

    /**
     * 在相邻卡片之间插入 [Space]（height = 0, weight = 1），这是官方分配剩余高度的做法。
     * 只在横向等高时才插入；卡片数量/位置变化时重建，否则复用上一轮的间距。
     */
    private fun syncGapViews(visibleColumns: List<View>) {
        val anchors = ArrayList<View>()
        visibleColumns.forEach { column ->
            if (column is MaterialCardView) return@forEach
            val cards = column.visibleCards()
            if (cards.size < 2) return@forEach
            cards.dropLast(1).forEach { anchors.add(it) }
        }
        if (anchors == gapAnchors) return
        gapViews.forEach { gap -> (gap.parent as? ViewGroup)?.removeView(gap) }
        gapViews.clear()
        anchors.forEach { card ->
            val parent = card.parent as? LinearLayout ?: return@forEach
            val gap = Space(context)
            parent.addView(
                gap,
                parent.indexOfChild(card) + 1,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            gapViews.add(gap)
        }
        gapAnchors = anchors
    }

    /**
     * 单卡列被拉到行高后，卡里只有一个直接子 View（`context.card()` 建出来的卡片都是这个形状）时，
     * 把内容在卡片内垂直居中，避免内容贴顶、下半张卡空着。
     * 多子 View 的卡片不做猜测性重排：只拉伸外框，内部保持原布局。
     */
    private fun centerCardContent(card: View) {
        val group = card as? ViewGroup ?: return
        if (group.childCount != 1) return
        val content = group.getChildAt(0)
        val params = content.layoutParams as? FrameLayout.LayoutParams ?: return
        // FrameLayout.LayoutParams 默认 gravity 是 -1（所有位都是 1，表示「未指定」），
        // 不能拿它做位运算判断，必须整段重设；否则内容仍然贴顶。
        val horizontal = params.gravity and Gravity.HORIZONTAL_GRAVITY_MASK
        val target = Gravity.CENTER_VERTICAL or (if (horizontal == 0) Gravity.START else horizontal)
        if (params.gravity == target) return
        // 直接改已有参数对象，不触发 requestLayout：紧接着就会重新测量。
        params.gravity = target
    }

    private fun View.visibleCards(): List<MaterialCardView> {
        val group = this as? ViewGroup ?: return emptyList()
        return (0 until group.childCount)
            .map { group.getChildAt(it) }
            .filterIsInstance<MaterialCardView>()
            .filter { it.visibility != GONE }
    }

    private fun View.heightWithMargins(): Int = measuredHeight + verticalMargins()

    private fun View.verticalMargins(): Int {
        val params = layoutParams as? MarginLayoutParams ?: return 0
        return params.topMargin + params.bottomMargin
    }

    companion object {
        /** 卡片之间的单个间距上限（dp）。 */
        const val GAP_CAP_DP = 24f
    }
}

/**
 * 双列剩余高度分配的纯测量策略：不引用任何 Android 类型，宿主 JVM 直接单测。
 */
object EqualHeightPanelMeasure {

    /** 一列的测量输入：[visible] 对应 `View.visibility != GONE`。 */
    data class Column(val visible: Boolean, val naturalHeight: Int)

    /** [equalize] 为 false 时按普通 [android.widget.LinearLayout] 处理；[rowHeight] 含容器上下内边距。 */
    data class Plan(val equalize: Boolean, val rowHeight: Int)

    /**
     * 一列里剩余高度怎么分：
     * [perGap] 每个间距分到的高度（由 `Space` 的 weight 均分落地），
     * [lastCardExtra] 超过间距上限、补给最后一张卡的高度。
     */
    data class Distribution(val perGap: Int, val lastCardExtra: Int)

    fun plan(horizontal: Boolean, columns: List<Column>, verticalPadding: Int = 0): Plan {
        val heights = columns.asSequence()
            .filter { it.visible }
            .map { it.naturalHeight.coerceAtLeast(0) }
            .toList()
        if (heights.isEmpty()) return Plan(equalize = false, rowHeight = 0)
        return Plan(
            equalize = horizontal && heights.size >= 2,
            rowHeight = heights.max() + verticalPadding.coerceAtLeast(0)
        )
    }

    /**
     * 剩余高度分配：单列间距不超过 [gapCap]，超出部分补给最后一张卡。
     * [gapCount] <= 0 表示单卡列（没有间距可分配），剩余高度全部落到卡片上。
     */
    fun distribute(surplus: Int, gapCount: Int, gapCap: Int): Distribution {
        val available = surplus.coerceAtLeast(0)
        val cap = gapCap.coerceAtLeast(0)
        if (gapCount <= 0) return Distribution(perGap = 0, lastCardExtra = available)
        val perGap = minOf(cap, available / gapCount)
        val lastCardExtra = (available - gapCount * cap).coerceAtLeast(0)
        return Distribution(perGap = perGap, lastCardExtra = lastCardExtra)
    }
}
