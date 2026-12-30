package dev.deepal.toolbox.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlin.math.roundToInt

internal data class DialogHeights(val padding: Int, val headers: List<Int>, val scroll: Int)

internal fun dialogLayoutDetail(width: Int, height: Int, scrollHeight: Int, actions: Int, fits: Boolean) =
    "弹窗尺寸=${width}×$height，正文高度=$scrollHeight，操作行数=$actions，底栏在窗内=$fits"

/** 底栏和行间距已预留。先压缩留白，仍然放不下时才按优先级收起辅助行。 */
internal fun allocateDialogHeight(
    availablePx: Int,
    paddingPx: Int,
    headerHeights: List<Int>,
    optionalCount: Int,
    minScrollPx: Int,
    maxScrollPx: Int
): DialogHeights {
    val available = availablePx.coerceAtLeast(0)
    val minimum = minOf(minScrollPx, available / 3, maxScrollPx)
    val heights = headerHeights.toMutableList()
    var room = available - heights.sum()
    for (index in 0 until optionalCount) {
        if (room >= minimum) break
        room += heights[index]
        heights[index] = 0
    }
    // 即使出现超长状态提示，也不能挤走底部操作或完全盖住滚动内容。
    for (index in optionalCount until heights.size) {
        if (room >= minimum) break
        val reduction = minOf(minimum - room, heights[index])
        heights[index] -= reduction
        room += reduction
    }
    val padding = minOf(paddingPx, (room - minimum) / 2)
    return DialogHeights(padding, heights, minOf(maxScrollPx, room - padding * 2))
}

/** 先为底栏保留实际高度，正文只占剩余空间。父窗口因键盘缩小时，以新的测量上限为准。 */
internal class CappedDialogRoot(
    context: Context,
    private val module: String,
    private val maxHeightRatio: Float = 0.84f,
    private val verticalPaddingDp: Float = 18f
) : LinearLayout(context) {
    lateinit var scrollContent: View
    var fixedActionRows: List<View> = emptyList()
    var secondaryInfo: List<View> = emptyList()
    var scrollMaxHeightPx = Int.MAX_VALUE
    private val normalMargins = mutableMapOf<View, Pair<Int, Int>>()
    private var requiredActionHeight = 0
    private var lastFooterFit: Boolean? = null

    init {
        orientation = VERTICAL
        markMotionRoot()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val displayCap = (resources.displayMetrics.heightPixels * maxHeightRatio).roundToInt()
        val cap = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) displayCap
            else minOf(displayCap, MeasureSpec.getSize(heightMeasureSpec))
        val horizontal = context.toolPx(if (MeasureSpec.getSize(widthMeasureSpec) < context.toolPx(420f)) 16f else 18f)
        val compact = cap < context.toolPx(420f)
        val gapLimit = if (compact) minOf(context.toolPx(6f), cap / 40) else Int.MAX_VALUE
        setPadding(horizontal, paddingTop, horizontal, paddingBottom)

        // 只预量固定行。ListView 在 UNSPECIFIED 下只会测出一行，不能据此推算列表高度。
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val body = scrollContent
        val headers = secondaryInfo.filterTo(mutableListOf<View>()) { it.visibility != GONE }
        val optionalCount = headers.size
        var marginsPx = 0
        requiredActionHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            val params = child.layoutParams as LayoutParams
            val margins = normalMargins.getOrPut(child) { params.topMargin to params.bottomMargin }
            params.topMargin = minOf(margins.first, gapLimit)
            params.bottomMargin = minOf(margins.second, gapLimit)
            marginsPx += params.topMargin + params.bottomMargin
            if (child === body) continue
            measureChildWithMargins(child, widthMeasureSpec, 0, unbounded, 0)
            when {
                child in fixedActionRows -> requiredActionHeight += child.measuredHeight
                child in secondaryInfo -> continue
                // 长状态文字先让位，避免大字模式下把标题和版本徽章一起裁掉。
                child is TextView -> headers.add(optionalCount, child)
                else -> headers.add(child)
            }
        }
        val fixed = marginsPx + requiredActionHeight
        val plan = allocateDialogHeight(
            cap - fixed, context.toolPx(if (compact) 10f else verticalPaddingDp),
            headers.map { it.measuredHeight }, optionalCount, context.toolPx(48f), scrollMaxHeightPx
        )
        setPadding(horizontal, plan.padding, horizontal, plan.padding)
        val adjusted = mutableMapOf<LayoutParams, Int>()
        fun constrain(view: View, height: Int) {
            val params = view.layoutParams as LayoutParams
            adjusted[params] = params.height
            params.height = height
        }
        try {
            headers.forEachIndexed { index, row ->
                if (plan.headers[index] != row.measuredHeight) constrain(row, plan.headers[index])
            }
            if ((body.layoutParams as LayoutParams).weight > 0f) {
                // 保留列表的 0dp + weight，限制整窗自然高度，让列表获得扣除固定行后的余量。
                val height = fixed + plan.padding * 2 + plan.headers.sum() + plan.scroll
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(minOf(cap, height), MeasureSpec.EXACTLY))
            } else {
                measureChildWithMargins(body, widthMeasureSpec, 0, unbounded, 0)
                constrain(body, minOf(plan.scroll, body.measuredHeight))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
            }
        } finally {
            // 下一次量高必须重新读取内容，不能沿用键盘弹出或旧步骤留下的高度。
            adjusted.forEach { (params, height) -> params.height = height }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val fits = fixedActionRows.all { it.height > 0 && it.top >= 0 && it.bottom <= height } &&
            fixedActionRows.sumOf { it.height } >= requiredActionHeight
        if (lastFooterFit == fits) return
        lastFooterFit = fits
        // 仅首次排版和底栏可见性变化时记录尺寸，不采集搜索词、端口或设备信息。
        ToolboxDiagnostics.event(
            module, "dialog_layout", if (fits) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            dialogLayoutDetail(width, height, scrollContent.height, fixedActionRows.size, fits)
        )
    }
}
