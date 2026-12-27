package dev.deepal.toolbox.ui.layout

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.google.android.material.card.MaterialCardView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.ConditionalScrollView
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.dp

/**
 * 修正版 M3 两窗格并排容器（Supporting Pane）：
 * - 左侧为主窗格（弹性宽），独立纵向滚动；
 * - 中间保留 24dp 标准呼吸间距（不再 0dp 贴死分隔线）；
 * - 右侧为支持窗格独立圆角容器（固定 360dp），Height = MATCH_PARENT 铺满可视区高度，
 *   内部独立滚动、分区以 1dp 分隔线隔开（不再嵌套卡中卡，也不再在半空截断）。
 *
 * 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 */
class TwoPaneScaffold @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    var paneMode: PanePolicy.PaneMode = PanePolicy.PaneMode.SIDE_BY_SIDE
        private set

    init {
        orientation = HORIZONTAL
        clipToPadding = false
        val hMargin = context.dp(PanePolicy.PAGE_HORIZONTAL_MARGIN_DP)
        val vMargin = context.dp(PanePolicy.PAGE_VERTICAL_MARGIN_DP)
        setPadding(hMargin, vMargin, hMargin, vMargin)
    }

    fun bindSideBySide(focusArea: View, supportingContent: View, balanced: Boolean = false) {
        if (balanced) {
            val edge = context.dp(16f)
            setPadding(edge, context.dp(10f), edge, context.dp(10f))
        }
        paneMode = PanePolicy.PaneMode.SIDE_BY_SIDE
        removeAllViews()

        val focusScroll = ConditionalScrollView(context).apply {
            isFillViewport = false
            clipToPadding = false
            addView(
                focusArea,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        addView(
            focusScroll,
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = context.dp(if (balanced) 16f else PanePolicy.paneSpacerDp(PanePolicy.PaneMode.SIDE_BY_SIDE))
            }
        )

        val supportingScroll = ConditionalScrollView(context).apply {
            isFillViewport = false
            clipToPadding = false
            addView(
                supportingContent,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val supportingContainer = createSupportingContainer(context).apply {
            val insetV = context.dp(8f)
            addView(
                supportingScroll,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ).apply {
                    topMargin = insetV
                    bottomMargin = insetV
                }
            )
        }
        addView(
            supportingContainer,
            if (balanced) LayoutParams(0, LayoutParams.MATCH_PARENT, 1.16f)
            else LayoutParams(
                context.dp(PanePolicy.supportingPaneWidthDp(PanePolicy.PaneMode.SIDE_BY_SIDE)),
                LayoutParams.MATCH_PARENT
            )
        )
    }

    companion object {
        fun createSupportingContainer(context: Context): MaterialCardView = MaterialCardView(context).apply {
            cardElevation = 0f
            maxCardElevation = 0f
            radius = context.dp(PanePolicy.SUPPORTING_PANE_CORNER_DP).toFloat()
            strokeWidth = context.dp(PanePolicy.SEPARATOR_DP)
            // 与总览/应用/媒体共用同一层级的画布色，支持窗格不再呈旧版灰卡片。
            setCardBackgroundColor(context.colorOf(R.color.overview_sheet))
            strokeColor = context.colorOf(R.color.overview_line)
        }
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
