package dev.deepal.toolbox.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.home.CarHomeLayout
import dev.deepal.toolbox.ui.home.HomeActions
import dev.deepal.toolbox.ui.home.buildCarHomeView
import dev.deepal.toolbox.ui.layout.PanePolicy
import kotlin.math.roundToInt

internal data class OverviewLayout(val columns: Boolean, val narrow: Boolean, val unitBucket: Int)

internal fun overviewLayout(width: Float, height: Float, font: Float): OverviewLayout {
    val columns = PanePolicy.overviewColumns(width, height, font)
    val unit = if (columns) minOf(height / 468f, width / 832f).coerceIn(.84f, 1.48f) else 1f
    return OverviewLayout(columns, width < 460 * font, (unit * 100).roundToInt())
}

internal fun OverviewState.groupDescription() =
    listOf("应用自动缩放", "强制锁定横屏", "媒体增强", "后台与开机")
        .zip(groups).joinToString("，") { (name, enabled) -> "$name${enabled.switchLabel()}" }

/**
 * 车机主页纯只读聚合视图：支持 4 套正统 M3E 布局（默认方案 D：灵动磁贴盘 / `tile_deck`），
 * 品牌标识统一复用官方矢量 [R.drawable.ic_toolbox]；空间不足时按阅读顺序纵向滚动。
 */
internal class OverviewView(
    context: Context,
    private val state: OverviewState,
    private val homeLayout: CarHomeLayout = CarHomeLayout.DEFAULT,
    private val quick: View? = null,
    private val about: () -> Unit,
    private val open: (String, MediaTab?) -> Unit
) : ScrollView(context) {
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        tag = R.drawable.ic_toolbox
    }
    private var layoutKey: OverviewLayout? = null
    private val unit get() = ((layoutKey?.unitBucket ?: 100) / 100f).coerceIn(0.84f, 1.48f)
    private fun px(dp: Float) = (dp * unit * resources.displayMetrics.density).roundToInt()

    init {
        isFillViewport = true
        addView(root, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val density = resources.displayMetrics.density
        val next = overviewLayout(w / density, h / density, resources.configuration.fontScale)
        if (next == layoutKey) return
        layoutKey = next
        rebuild(w, h, next)
    }

    private fun rebuild(w: Int, h: Int, spec: OverviewLayout) {
        root.removeAllViews()
        val padH = px(if (spec.columns) 16f else 12f)
        val padBottom = px(if (spec.columns) 14f else 16f)
        root.setPadding(padH, 0, padH, padBottom)
        quick?.let { quickView ->
            (quickView.parent as? android.view.ViewGroup)?.removeView(quickView)
            root.addView(quickView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val body = buildCarHomeView(
            context = context,
            layout = homeLayout,
            state = state,
            columns = spec.columns,
            narrow = spec.narrow,
            unit = unit,
            actions = HomeActions(openAbout = about, openTool = open)
        )
        val bodyParams = LinearLayout.LayoutParams(
            MATCH_PARENT,
            if (spec.columns) 0 else WRAP_CONTENT,
            if (spec.columns) 1f else 0f
        ).apply {
            if (quick != null) topMargin = px(12f)
        }
        root.addView(body, bodyParams)

        // 首次布局和跨档时，旧树已测量完毕。让新内容赶上本帧布局、滚动恢复和入场采集。
        val widthSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        root.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        if (root.measuredHeight < h) {
            root.measure(widthSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
    }
}
