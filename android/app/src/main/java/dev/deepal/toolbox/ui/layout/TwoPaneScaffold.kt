package dev.deepal.toolbox.ui.layout

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.ConditionalScrollView
import dev.deepal.toolbox.ui.dp

/**
 * M3 两窗格骨架：[PanePolicy.PaneMode.SIDE_BY_SIDE] 时主窗格弹性宽 + 支持窗格固定 360dp；
 * [PanePolicy.PaneMode.STACKED] 时主窗格在上、支持窗格在下（宽度弹性）。
 *
 * 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 *
 * 两个窗格各自包一个 [ConditionalScrollView]（沿用现有滚动机制），窗格内容始终「单列 + 自然高度」，
 * 所以这里**没有**任何按剩余高度拉伸卡片或分配间距的逻辑；支持窗格与主窗格高度不同是正常形态，
 * 支持窗格用独立的 surface container 角色色 + 1dp 分隔线标出边界。
 */
class TwoPaneScaffold @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    /** 支持窗格底色 + 1dp 分隔线（并排在左边缘，堆叠在上边缘）。 */
    private val supportingSurface = PaneSurfaceDrawable(
        surfaceColor = ContextCompat.getColor(context, R.color.deepal_surface_container),
        lineColor = ContextCompat.getColor(context, R.color.deepal_outline_variant)
    )

    var paneMode: PanePolicy.PaneMode = PanePolicy.PaneMode.STACKED
        private set

    /** 装上两个窗格的内容；页面每次重建都会重新 [bind] 一次。 */
    fun bind(mode: PanePolicy.PaneMode, focus: View, supporting: View) {
        paneMode = mode
        removeAllViews()
        supportingSurface.lineThicknessPx = context.dp(PanePolicy.SEPARATOR_DP)
        supportingSurface.lineOnTop = mode == PanePolicy.PaneMode.STACKED
        val focusScroll = paneScroll(focus)
        val supportingScroll = paneScroll(supporting).apply {
            background = supportingSurface
        }
        when (mode) {
            PanePolicy.PaneMode.SIDE_BY_SIDE -> {
                orientation = HORIZONTAL
                addView(
                    focusScroll,
                    LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                )
                addView(
                    supportingScroll,
                    LayoutParams(
                        context.dp(PanePolicy.supportingPaneWidthDp(mode)),
                        LayoutParams.WRAP_CONTENT
                    )
                )
            }
            PanePolicy.PaneMode.STACKED -> {
                orientation = VERTICAL
                addView(
                    focusScroll,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                )
                addView(
                    supportingScroll,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = context.dp(PanePolicy.GAP_DP)
                    }
                )
            }
        }
    }

    private fun paneScroll(content: View): ConditionalScrollView = ConditionalScrollView(context).apply {
        addView(
            content,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
    }
}

/**
 * 支持窗格背景：surface container 底色 + 一条 1dp 分隔线。
 * 用 Drawable 而不是再塞一个 `MATCH_PARENT` 高度的分隔线 View：窗格高度是内容自然高度，
 * 在页面滚动容器里 `MATCH_PARENT` 高度量不出值（会变成 0）。
 */
private class PaneSurfaceDrawable(
    private val surfaceColor: Int,
    private val lineColor: Int
) : Drawable() {

    private val surfacePaint = Paint().apply {
        style = Paint.Style.FILL
        color = surfaceColor
    }
    private val linePaint = Paint().apply {
        style = Paint.Style.FILL
        color = lineColor
    }

    var lineThicknessPx: Int = 0
    var lineOnTop: Boolean = true

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        canvas.drawRect(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.right.toFloat(),
            bounds.bottom.toFloat(),
            surfacePaint
        )
        val thickness = lineThicknessPx.coerceAtLeast(0)
        if (thickness == 0) return
        if (lineOnTop) {
            canvas.drawRect(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.right.toFloat(),
                (bounds.top + thickness).coerceAtMost(bounds.bottom).toFloat(),
                linePaint
            )
        } else {
            canvas.drawRect(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                (bounds.left + thickness).coerceAtMost(bounds.right).toFloat(),
                bounds.bottom.toFloat(),
                linePaint
            )
        }
    }

    override fun setAlpha(alpha: Int) {
        surfacePaint.alpha = alpha
        linePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        surfacePaint.colorFilter = colorFilter
        linePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/** 窗格内的单列容器：自然高度，子项之间固定 16dp（M3 spacing：间距统一，不随内容变化）。 */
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
        // 间距统一由窗格发：首项 0，其余固定 16dp；子项自带的纵向外边距全部归零，
        // 避免「内容不同间距就变」的旧写法（M3 spacing：间距统一，不随内容变化）。
        marginParams.topMargin = if (position == 0) 0 else context.dp(PanePolicy.GAP_DP)
        marginParams.bottomMargin = 0
        super.addView(child, index, marginParams)
    }
}
