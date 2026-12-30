package dev.deepal.toolbox.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.doOnNextLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import kotlin.math.roundToInt

/** 仅裁切本组明细的实测高度，不对包含输入框的整页做过渡或请求焦点。 */
internal class DisclosureDetails(context: Context, last: Boolean = false) : LinearLayout(context) {
    private lateinit var header: LinearLayout
    private var panel: View = this
    private var animator: ValueAnimator? = null
    private var progress = 0f
    private var syncHeaderCorners = false
    private var headerTopDp = 8f
    private var headerCollapsedBottomDp = 8f
    var expanded = false
        private set

    init {
        orientation = VERTICAL
        val bottom = if (last) 30f else 8f
        background = context.face(context.colorOf(R.color.tool_panel), 8f, 8f, bottom, bottom)
        val pad = context.toolPx(14f)
        setPadding(pad, pad, pad, pad)
    }

    fun bind(
        row: LinearLayout,
        open: Boolean = false,
        container: View = this,
        topRadiusDp: Float? = null,
        collapsedBottomRadiusDp: Float? = null
    ) {
        header = row
        panel = container
        val toolRow = row as? ToolRowLayout
        if (toolRow != null) {
            syncHeaderCorners = true
            headerTopDp = topRadiusDp ?: if (toolRow.segmentFirst) 30f else 8f
            headerCollapsedBottomDp = collapsedBottomRadiusDp ?: if (toolRow.segmentLast) 30f else 8f
        } else if (topRadiusDp != null && collapsedBottomRadiusDp != null) {
            syncHeaderCorners = true
            headerTopDp = topRadiusDp
            headerCollapsedBottomDp = collapsedBottomRadiusDp
        } else {
            syncHeaderCorners = false
        }
        visibility = VISIBLE
        setExpanded(open, animate = false)
    }

    private fun updateHeaderCorners(open: Boolean) {
        if (!syncHeaderCorners) return
        val bottomDp = if (open) 8f else headerCollapsedBottomDp
        header.updateSegmentedCorners(headerTopDp, bottomDp)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
        !expanded || super.onInterceptTouchEvent(event)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (progress < 1f) setMeasuredDimension(measuredWidth, (measuredHeight * progress).roundToInt())
    }

    private fun drawProgress(value: Float) {
        progress = value
        alpha = value
        // 共用向右的 NEXT 图标，跳转行保持向右，折叠行向下或向上。
        header.getChildAt(header.childCount - 1).rotation = 90f + 180f * value
        requestLayout()
    }

    fun setExpanded(open: Boolean, animate: Boolean = true, scroll: Boolean = false, onExpanded: (() -> Unit)? = null) {
        if (animate && expanded == open) return
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        expanded = open
        if (open) updateHeaderCorners(true)
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = if (open) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        ViewCompat.setStateDescription(header, if (open) "已展开" else "已收起")
        val target = if (open) 1f else 0f
        fun finish() {
            animator = null
            drawProgress(target)
            panel.visibility = if (open) VISIBLE else GONE
            if (!open) updateHeaderCorners(false)
            if (open) descendantFocusability = FOCUS_BEFORE_DESCENDANTS
            if ((scroll || onExpanded != null) && header.isAttachedToWindow) {
                (header.parent as? View)?.doOnNextLayout {
                    if (header.isAttachedToWindow && expanded == open) {
                        if (open) onExpanded?.invoke()
                        if (scroll) {
                            val extra = if (open) minOf(height, context.toolPx(74f)) else 0
                            header.requestRectangleOnScreen(
                                android.graphics.Rect(0, 0, header.width, header.height + extra), true
                            )
                        }
                    }
                }
            }
        }
        if (!animate || !header.isLaidOut || !header.isShown || !ToolboxMotion.isMotionEnabled(context)) {
            finish()
            return
        }
        panel.visibility = VISIBLE
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = MotionPolicy.DURATION_SHORT_MS
            interpolator = ToolboxMotion.EMPHASIZED_DECELERATE
            addUpdateListener { drawProgress(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = finish()
            })
        }
        animator?.start()
    }

    override fun onDetachedFromWindow() {
        animator?.end()
        super.onDetachedFromWindow()
    }
}

/** 后台与关于的说明行。只改变可见性，操作由明细内的独立控件发起。 */
internal class SettingsDisclosure(
    group: LinearLayout,
    title: String,
    icon: Glyph,
    summary: MaterialTextView?,
    private val expanded: MutableSet<String>,
    private val key: String,
    last: Boolean = false,
    tertiaryIcon: Boolean = false,
    liveIcon: Boolean = false
) {
    private val context = group.context
    val details = DisclosureDetails(context, last)
    val row = context.addToolRow(group, context.caption(title, 16f, context.colorOf(R.color.tool_ink), true),
        summary, icon, last = last, tertiaryIcon = tertiaryIcon, liveIcon = liveIcon) { toggle() } as LinearLayout

    init {
        if (summary != null) row.minimumHeight = context.toolPx(68f)
        group.addView(details, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(4f) })
        details.bind(row, key in expanded)
    }

    private fun toggle() {
        val open = expanded.add(key)
        if (!open) expanded.remove(key)
        details.setExpanded(open, scroll = true)
        logAction(key.substringBefore('.'), key.substringAfter('.'), "expanded=$open", DiagnosticResult.SUCCESS)
    }
}
