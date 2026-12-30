package dev.deepal.toolbox.ui.layout

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.ui.ConditionalScrollView
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.toolPx
import kotlin.math.roundToInt

/**
 * 纯逻辑两窗格分栏状态机：
 * - 首次挂载（currentMode == null）在 onMeasure 收到确定/有界尺寸时完成初绑定；
 * - 挂载后忽略所有中间/试探性 onMeasure 回溯（例如嵌套权重 LinearLayout 产生的 216×2487dp 过渡测量），
 *   彻底杜绝点击卡片或局部刷新时误切 STACKED -> SIDE_BY_SIDE 导致销毁已滚动 ScrollView；
 * - 仅在 onLayout 落定真实视口尺寸且确实跨越分栏断点时切换模式。
 */
internal class TwoPaneLayoutPolicy {
    var currentMode: PanePolicy.PaneMode? = null
        private set

    fun onMeasure(
        candidateMode: PanePolicy.PaneMode,
        widthPx: Int,
        heightPx: Int,
        hasUnspecifiedSpec: Boolean
    ): Boolean {
        if (currentMode != null) return false
        if (widthPx <= 0 || heightPx <= 0 || hasUnspecifiedSpec) return false
        currentMode = candidateMode
        return true
    }

    fun onLayout(candidateMode: PanePolicy.PaneMode, widthPx: Int, heightPx: Int): Boolean {
        if (widthPx <= 0 || heightPx <= 0) return false
        if (currentMode == candidateMode) return false
        currentMode = candidateMode
        return true
    }
}

/** 实测正文已扣除顶栏、可选分段和系统栏。仅在真实视口跨越分栏条件时移动现有控件，并复用滚动容器保留滚距。 */
internal class TwoPaneScaffold(
    context: Context,
    private val size: PanePolicy.Size,
    private val focusArea: View,
    private val supporting: View
) : LinearLayout(context) {
    private val layoutPolicy = TwoPaneLayoutPolicy()
    private val edge = context.toolPx(size.edge)
    private val focusScroller by lazy { createScroller() }
    private val supportingScroller by lazy { createScroller() }
    private val stackedScroller by lazy { createScroller() }
    private val stackedContainer by lazy {
        LinearLayout(context).apply { orientation = VERTICAL }
    }

    init {
        orientation = HORIZONTAL
        isBaselineAligned = false
        setPadding(edge, 0, edge, edge)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthPx = MeasureSpec.getSize(widthMeasureSpec)
        val heightPx = MeasureSpec.getSize(heightMeasureSpec)
        val hasUnspecified = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED ||
            MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED
        if (widthPx > 0 && heightPx > 0 && !hasUnspecified) {
            val next = resolveMode(widthPx, heightPx)
            if (layoutPolicy.onMeasure(next, widthPx, heightPx, hasUnspecifiedSpec = false)) {
                applyMode(next, widthPx, heightPx)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val widthPx = r - l
        val heightPx = b - t
        if (widthPx > 0 && heightPx > 0) {
            val next = resolveMode(widthPx, heightPx)
            if (layoutPolicy.onLayout(next, widthPx, heightPx)) {
                applyMode(next, widthPx, heightPx)
                super.onMeasure(
                    MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY)
                )
            }
        }
        super.onLayout(changed, l, t, r, b)
    }

    private fun resolveMode(widthPx: Int, heightPx: Int): PanePolicy.PaneMode {
        val density = resources.displayMetrics.density
        val width = widthPx / density
        val height = heightPx / density
        val font = resources.configuration.fontScale
        return PanePolicy.toolMode(size, width, height, font)
    }

    private fun applyMode(next: PanePolicy.PaneMode, widthPx: Int, heightPx: Int) {
        val density = resources.displayMetrics.density
        val width = widthPx / density
        val height = heightPx / density
        val font = resources.configuration.fontScale
        bind(next)
        val reason = when {
            next == PanePolicy.PaneMode.SIDE_BY_SIDE -> "fit"
            size == PanePolicy.Size.SHORT -> "window"
            height < 330f -> "height"
            else -> "width_or_font"
        }
        logAction("ui", "pane", "mode=$next size=$size width=${width.roundToInt()} height=${height.roundToInt()} " +
            "font=$font gap=${size.edge.toInt()} reason=$reason", DiagnosticResult.SUCCESS)
    }

    private fun bind(next: PanePolicy.PaneMode) {
        val focused = findFocus()
        removeAllViews()
        focusScroller.removeAllViews()
        supportingScroller.removeAllViews()
        stackedScroller.removeAllViews()
        stackedContainer.removeAllViews()
        (focusArea.parent as? ViewGroup)?.removeView(focusArea)
        (supporting.parent as? ViewGroup)?.removeView(supporting)
        if (next == PanePolicy.PaneMode.SIDE_BY_SIDE) {
            focusScroller.addView(
                focusArea,
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
            supportingScroller.addView(
                supporting,
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
            addView(focusScroller, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = edge })
            addView(supportingScroller, LayoutParams(0, LayoutParams.MATCH_PARENT, PanePolicy.SUPPORT_WEIGHT))
        } else {
            stackedContainer.addView(focusArea, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            stackedContainer.addView(
                supporting,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = edge
                }
            )
            stackedScroller.addView(
                stackedContainer,
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
            addView(stackedScroller, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        focused?.requestFocus()
    }

    private fun createScroller() = ConditionalScrollView(context).apply {
        isFillViewport = false
    }
}

/** 主窗格内的单列容器：自然高度，卡片之间固定 16dp（M3 spacing：间距统一，不随内容变化）。 */
class PaneColumnView(context: Context) : LinearLayout(context) {
    init {
        orientation = VERTICAL
    }

    override fun addView(child: View?, index: Int, params: ViewGroup.LayoutParams?) {
        if (child == null) return
        var layoutParams = params ?: generateDefaultLayoutParams()
        if (layoutParams !is MarginLayoutParams) {
            layoutParams = generateLayoutParams(layoutParams)
        }
        val marginParams = layoutParams as MarginLayoutParams
        val position = if (index < 0) childCount else index
        marginParams.topMargin = if (position == 0) 0 else context.dp(PanePolicy.GAP_DP)
        marginParams.bottomMargin = 0
        super.addView(child, index, marginParams)
    }
}

/** 支持窗格内的分区列容器：保持所有分区自然顺排，内部间距由分区与分隔线辅助函数统一控制。 */
class SupportingSectionColumnView(context: Context) : LinearLayout(context) {
    init {
        orientation = VERTICAL
    }
}
