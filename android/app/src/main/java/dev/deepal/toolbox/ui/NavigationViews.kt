package dev.deepal.toolbox.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.StateListDrawable
import android.graphics.drawable.shapes.PathShape
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import com.google.android.material.color.MaterialColors
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.ui.layout.PanePolicy
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 整窗宽度用于工具页分档，实际正文尺寸由两窗格容器测量。 */
internal class ToolDisplayContext(base: Context) : android.view.ContextThemeWrapper(base, R.style.Theme_Deepal) {
    var windowWidthDp = 0f
}

internal enum class Glyph(val data: String) {
    HOME("M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z"),
    APP("M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M17 14v6m-3-3h6"),
    MUSIC("M3 10v4m4-8v12M12 3v18m5-14v10m4-7v4"),
    BOOT("M12 2v10M6 5a9 9 0 1 0 12 0"),
    INFO("M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0 M12 11v5M12 7v.4"),
    LOG("M5 3h14v18H5zM8 8h8m-8 4h8m-8 4h5"),
    THEME_AUTO("M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0M8 16l4-9 4 9M10 13h4"),
    THEME_LIGHT("M17 12a5 5 0 1 1-10 0 5 5 0 1 1 10 0M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5"),
    THEME_DARK("M20.7 14.3A9 9 0 1 1 9.7 3.3a8 8 0 0 0 11 11Z"),
    FILE("M3 5h7l2 3h9v12H3z"),
    TYPE("M3 5h12M9 5v14M13 10h9m-4.5 0v9"),
    EDIT("M4 7l8-4 8 4-8 4zM4 7v10l7 4v-10M19 12l-5 5-1 4 4-1 5-5z"),
    INSTALL("M12 3v12m-5-5 5 5 5-5M4 15v5h16v-5"),
    TUNE("M3 6h4m4 0h10M3 12h10m4 0h4M3 18h4m4 0h10M7 4h4v4H7zm6 6h4v4h-4zm-6 6h4v4H7z"),
    SCALE("M9 4H4v5m11-5h5v5M4 15v5h5m11-5v5h-5M9 9h6v6H9z"),
    WIDE("M2 5h20v14H2zM6 9v6m3-3h9m-3-3 3 3-3 3"),
    HUD("M2 6q0-3 3-3h14q3 0 3 3v10q0 3-3 3H9l-5 3v-3q-2-.5-2-3z M6 9h12M6 13h8"),
    CARD("M3 4h18v16H3z M7 8h4v8H7z M15 9h3m-3 4h3"),
    ISLAND("M7 6h10a5 5 0 0 1 0 10H7A5 5 0 0 1 7 6Z M7 10v2m4-4v6m4-4v2M8 20h8"),
    AMBIENT("M3 17q9-6 18 0M3 21q9-6 18 0M12 3v6M4 7l3 4m13-4-3 4"),
    WIFI("M2 8a16 16 0 0 1 20 0M5 12a11 11 0 0 1 14 0M8 16a6 6 0 0 1 8 0M12 20v-.5"),
    SEARCH("M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0m-2 5 6 6"),
    LINK("M9 15l6-6M10 7l2-2a5 5 0 0 1 7 7l-2 2M14 17l-2 2a5 5 0 0 1-7-7l2-2"),
    OK("M4 12l5 5L20 6"),
    ALERT("M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0M12 7v6M12 16v.1"),
    CLOCK("M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0M12 7v5l3.5 2"),
    RETRY("M4 10a8 8 0 1 1 1 7M4 4v6h6"),
    DISMISS("M6 6l12 12M18 6L6 18"),
    SCREEN("M3 4h18v14H3zM9 21h6M12 18v3"),
    CAR("M3 11l2-6h14l2 6v8h-3v-2H6v2H3z M3 11h18 M6 14h2m8 0h2"),
    BOX("M3 7h18v13H3z M8 7V4h8v3 M3 12h18 M9 11v3h6v-3"),
    PHONE("M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2M11 18h2"),
    ARROW_RIGHT("M5 12h14m-6-6 6 6-6 6"),
    NEXT("M9 6l6 6-6 6"), BACK("M20 12H4m7-7-7 7 7 7");

    fun drawable(context: Context, ink: Int, size: Int = 24) =
        ShapeDrawable(PathShape(PathParser.createPathFromPathData(data), 24f, 24f)).apply {
            intrinsicWidth = context.dp(size.toFloat())
            intrinsicHeight = intrinsicWidth
            paint.apply {
                color = ink
                style = Paint.Style.STROKE
                strokeWidth = 2f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
                isAntiAlias = true
            }
        }
}

internal fun Context.face(color: Int, radius: Float, tr: Float = radius, br: Float = radius, bl: Float = radius) =
    GradientDrawable().apply {
        setColor(color)
        val d = resources.displayMetrics.density
        if (radius == tr && radius == br && radius == bl) {
            cornerRadius = radius * d
        } else {
            cornerRadii = floatArrayOf(radius, radius, tr, tr, br, br, bl, bl).apply {
                for (i in indices) this[i] *= d
            }
        }
    }

internal fun View.tap(action: () -> Unit) = bindTap(action, background as? GradientDrawable)

internal fun View.tap(tl: Float, tr: Float = tl, br: Float = tl, bl: Float = tl, action: () -> Unit) =
    bindTap(action, context.face(Color.TRANSPARENT, tl, tr, br, bl))

private fun View.bindTap(
    action: () -> Unit, shape: GradientDrawable?, animatedLayers: MutableList<GradientDrawable>? = null
) {
    minimumHeight = maxOf(minimumHeight, context.dp(48f))
    minimumWidth = context.dp(48f)
    isFocusable = true
    setOnClickListener { action() }
    attachPressFeedback(.98f)
    updateTapShape(shape, animatedLayers)
}

/** 复制轮廓，不改原底色。旧系统无法裁切非等角 Outline 时，波纹仍由同形遮罩裁切。 */
internal fun View.updateTapShape(
    source: GradientDrawable? = background as? GradientDrawable,
    animatedLayers: MutableList<GradientDrawable>? = null
) {
    val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    val primary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary)
    fun layer(color: Int): GradientDrawable {
        val copy = source?.constantState?.newDrawable()?.mutate() as? GradientDrawable
        return (copy ?: GradientDrawable()).apply {
            setColor(color)
            setStroke(0, Color.TRANSPARENT)
        }
    }
    val mask = layer(ColorUtils.setAlphaComponent(onSurface, 255))
    val ring = layer(ColorUtils.setAlphaComponent(primary, 20)).apply { setStroke(context.toolPx(2f), primary) }
    animatedLayers?.add(mask)
    animatedLayers?.add(ring)
    val focus = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_focused), ring)
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
    }
    val ripple = ColorStateList(
        arrayOf(
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_focused, -android.R.attr.state_pressed),
            intArrayOf(android.R.attr.state_enabled),
            intArrayOf()
        ),
        intArrayOf(Color.TRANSPARENT, ColorUtils.setAlphaComponent(onSurface, 26), Color.TRANSPARENT)
    )
    foreground = RippleDrawable(ripple, focus, mask)
    outlineProvider = object : ViewOutlineProvider() {
        private val path = Path()

        override fun getOutline(view: View, outline: Outline) {
            if (view.width <= 0 || view.height <= 0) return
            // 动画会更新圆角。只读当前半径，改动已绑定的遮罩会让轮廓计算递归重入。
            val radii = mask.cornerRadii
            val tl = radii?.get(0) ?: mask.cornerRadius
            if (radii == null || (tl == radii[2] && tl == radii[4] && tl == radii[6])) {
                outline.setRoundRect(0, 0, view.width, view.height, tl)
                return
            }
            path.reset()
            path.addRoundRect(0f, 0f, view.width.toFloat(), view.height.toFloat(), radii, Path.Direction.CW)
            if (Build.VERSION.SDK_INT >= 30) {
                outline.setPath(path)
            } else {
                @Suppress("DEPRECATION")
                outline.setConvexPath(path)
            }
        }
    }
    clipToOutline = true
}

internal fun Context.caption(value: CharSequence, size: Float, ink: Int, bold: Boolean = false) =
    MaterialTextView(this).apply {
        text = value
        textSize = size
        includeFontPadding = false
        setTextColor(ink)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

// DEFAULT_EFFECTS 为临界阻尼弹簧。按指定时长归一化，最后一帧精确到达目标颜色和圆角。
private fun effectsAnimator(durationMs: Long, update: (Float) -> Unit): ValueAnimator {
    val rate = sqrt(MotionSpring.DEFAULT_EFFECTS.stiffness) * durationMs / 1000f
    fun response(x: Float) = 1f - (1f + x) * exp(-x)
    val end = response(rate)
    return ValueAnimator.ofFloat(0f, 1f).apply {
        duration = durationMs
        interpolator = android.animation.TimeInterpolator { response(it * rate) / end }
        addUpdateListener { update(it.animatedFraction.coerceIn(0f, 1f)) }
    }
}

/** 请求切换与确认选中分开。宿主通过忙碌检查、成功切页后才调用 [select]。 */
internal class SectionTabBar(
    context: Context, labels: List<String>, current: Int, width: Float,
    descriptions: List<String> = labels,
    private val embedded: Boolean = false,
    onSelect: (Int) -> Unit
) : HorizontalScrollView(context) {
    private val row = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
    }
    private val gap = context.toolPx(3f)
    private val fill = context.colorOf(R.color.tool_container_surface)
    private val activeFill = context.colorOf(R.color.home_m3e_primary)
    private val ink = context.colorOf(R.color.tool_muted)
    private val activeInk = context.colorOf(R.color.home_m3e_on_primary)
    private val progress = FloatArray(labels.size)
    private val layers = List(labels.size) { mutableListOf<GradientDrawable>() }
    private var selectedIndex = current
    private var animator: ValueAnimator? = null
    private var fittedWidth = 0
    private var revealSelection = true

    init {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        addView(row)
        labels.forEachIndexed { index, title ->
            val item = context.caption(title, 15f, ink, true).apply {
                contentDescription = descriptions[index]
                isSelected = index == current
                gravity = Gravity.CENTER
                letterSpacing = 0f
                maxLines = 1
                val shape = context.face(fill, 999f)
                background = shape
                layers[index].add(shape)
                val padH = context.toolPx(10f)
                val padV = context.toolPx(6f)
                setPadding(padH, padV, padH, padV)
                bindTap({ if (index != selectedIndex) onSelect(index) }, shape, layers[index])
                minimumHeight = context.toolPx(48f)
            }
            row.addView(item, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (index > 0) marginStart = gap
            })
            paintTab(index, if (index == current) 1f else 0f)
        }
        fit(context.toolPx(width))
    }

    private fun fit(widthPx: Int) {
        if (fittedWidth == widthPx || widthPx <= 0) return
        fittedWidth = widthPx
        val widthDp = widthPx / resources.displayMetrics.density
        val size = context.toolSize(widthDp)
        val inset = if (embedded) 0 else context.toolPx(size.edge + (widthDp - PanePolicy.MAX_PAGE_WIDTH_DP).coerceAtLeast(0f) / 2)
        val bottomPad = if (embedded) 0 else context.toolPx(size.tabGap)
        row.setPadding(inset, 0, inset, bottomPad)
        val cell = (widthPx - 2 * inset - gap * (row.childCount - 1)) / row.childCount
        val cramped = progress.indices.any { index ->
            val item = row.getChildAt(index) as TextView
            maxOf(item.minimumWidth, item.paint.measureText(item.text.toString()).roundToInt() +
                item.paddingLeft + item.paddingRight) > cell
        }
        for (index in progress.indices) {
            val item = row.getChildAt(index)
            item.layoutParams = (item.layoutParams as LinearLayout.LayoutParams).apply {
                width = if (cramped) WRAP_CONTENT else 0
                weight = if (cramped) 0f else 1f
            }
        }
        revealSelection = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fit(MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (revealSelection) reveal(false)
    }

    private fun reveal(animate: Boolean) {
        revealSelection = false
        val item = row.getChildAt(selectedIndex)
        val x = when {
            item.left < scrollX -> item.left - row.paddingLeft
            item.right > scrollX + width -> item.right + row.paddingRight - width
            else -> return
        }
        if (animate) smoothScrollTo(x, 0) else scrollTo(x, 0)
    }

    fun select(index: Int) {
        if (index == selectedIndex || index !in progress.indices) return
        animator?.cancel()
        row.getChildAt(selectedIndex).isSelected = false
        selectedIndex = index
        row.getChildAt(index).isSelected = true
        val animate = isAttachedToWindow && isLaidOut && ToolboxMotion.isMotionEnabled(context)
        if (isLaidOut) reveal(animate) else revealSelection = true
        val from = progress.copyOf()
        fun drawSelection(fraction: Float) {
            for (i in progress.indices) {
                val to = if (i == index) 1f else 0f
                if (from[i] != to) paintTab(i, from[i] + (to - from[i]) * fraction)
            }
        }
        if (animate) animator = effectsAnimator(MotionPolicy.DURATION_SHORT_MS, ::drawSelection).also { it.start() }
        else drawSelection(1f)
    }

    private fun paintTab(index: Int, amount: Float) {
        progress[index] = amount
        val item = row.getChildAt(index) as TextView
        item.setTextColor(ColorUtils.blendARGB(ink, activeInk, amount))
        val shapes = layers[index]
        shapes.first().setColor(ColorUtils.blendARGB(fill, activeFill, amount))
        val density = resources.displayMetrics.density
        val inner = (10f + 18f * amount) * density
        val start = if (index == 0) 28f * density else inner
        val end = if (index == progress.lastIndex) 28f * density else inner
        val radii = floatArrayOf(start, start, end, end, end, end, start, start)
        shapes.forEach { it.cornerRadii = radii }
        item.invalidateOutline()
    }
}

internal fun Context.sectionTabs(
    labels: List<String>, current: Int, width: Float, descriptions: List<String> = labels,
    embedded: Boolean = false, select: (Int) -> Unit
): View = SectionTabBar(this, labels, current, width, descriptions, embedded, select)

internal fun Context.withTabs(tabs: View, body: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    addView(tabs, MATCH_PARENT, WRAP_CONTENT)
    (body.parent as? android.view.ViewGroup)?.removeView(body)
    addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
}

internal enum class NavigationMode {
    LOGO, DRAWER, RAIL, COLLAPSED;

    val usesDrawer get() = this == LOGO || this == DRAWER

    fun showsToolbarLogo(home: Boolean) = this == LOGO && home

    fun railWidth(normal: Int) = when (this) {
        LOGO -> 0
        COLLAPSED -> 64
        else -> normal
    }

    companion object {
        fun resolve(widthDp: Float, expanded: Boolean) = when {
            widthDp < 420f -> LOGO
            widthDp < 900f -> DRAWER
            expanded -> RAIL
            else -> COLLAPSED
        }
    }
}

internal fun Context.navigationLogo(description: String, action: () -> Unit) = ImageView(this).apply {
    setImageResource(R.drawable.ic_toolbox)
    setColorFilter(context.colorOf(R.color.home_m3e_on_primary))
    background = context.face(context.colorOf(R.color.home_m3e_primary), 24f).apply { shape = GradientDrawable.OVAL }
    val p = context.dp(8f)
    setPadding(p, p, p, p)
    contentDescription = description
    tap(action)
}

internal class NavigationPanel(
    context: Context, private val expanded: Boolean, private val compact: Boolean,
    entries: List<RailDestination>, menu: () -> Unit, go: (RailDestination) -> Unit
) : LinearLayout(context) {
    private data class Parts(
        val row: LinearLayout,
        val icon: ImageView,
        val label: TextView,
        val indicator: GradientDrawable
    )

    private val buttons = mutableMapOf<RailDestination, Parts>()
    private val logo = context.navigationLogo(if (expanded) "关闭导航" else "展开导航", menu)
    private var selection: RailDestination? = null
    private var highlightAnimator: ValueAnimator? = null
    private var railColor = context.colorOf(R.color.home_m3e_rail)
    var labelProgress = 1f
        private set

    init {
        setBackgroundColor(railColor)
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val vertical = context.dp(if (compact) 5f else 10f)
        setPadding(0, vertical, 0, vertical)
        addView(logo, context.dp(48f), context.dp(48f))
        // 只滚动五个入口。内容不足一屏时填满 Logo 下方的空间，整组垂直居中。
        val scroll = ConditionalScrollView(context).apply { isFillViewport = true }
        addView(scroll, LayoutParams(MATCH_PARENT, 0, 1f))
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val horizontal = context.dp(if (expanded) 12f else 4f)
            setPadding(horizontal, context.dp(4f), horizontal, context.dp(4f))
        }
        // 侧栏图标、标签和整行点击区域共用中轴。抽屉使用固定图标槽位，文字从同一基线开始。
        val rowHeight = context.dp(when { expanded -> 54f; compact -> 51f; else -> 60f })
        val gap = context.dp(when { expanded -> 4f; compact -> 2f; else -> 6f })
        for (entry in entries) {
            val box = LinearLayout(context).apply {
                orientation = if (expanded) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                isBaselineAligned = false
                gravity = if (expanded) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
                if (expanded) setPaddingRelative(context.dp(16f), 0, context.dp(16f), 0)
                minimumHeight = rowHeight
                contentDescription = entry.label
                tap(if (expanded) 32f else 16f) { go(entry) }
            }
            val glyph = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val size = when { expanded -> 17f; compact -> 12f; else -> 13f }
            val label = context.caption(entry.label, size, context.getColor(R.color.home_m3e_on_surface_variant), true).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                gravity = if (expanded) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
                textAlignment = if (expanded) View.TEXT_ALIGNMENT_VIEW_START else View.TEXT_ALIGNMENT_CENTER
                letterSpacing = 0f
                maxLines = 1
            }
            val iconSlot = FrameLayout(context)
            val iconIndicator = FrameLayout(context).apply {
                addView(glyph, FrameLayout.LayoutParams(context.dp(24f), context.dp(24f), Gravity.CENTER))
            }
            if (expanded) {
                // 固定 40dp 图标槽位保证图标与文字在每个缩放倍率下都从同一列开始。
                box.addView(iconIndicator, LinearLayout.LayoutParams(context.dp(40f), context.dp(32f)))
                box.addView(label, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                    marginStart = context.dp(8f)
                })
            } else {
                // 导航栏图标胶囊固定 56dp，图标与下方标签均占满同一列，避免 WRAP_CONTENT
                // 导致文字和图标的视觉中轴漂移。点击区域仍是整行 48dp 以上。
                iconSlot.addView(iconIndicator, FrameLayout.LayoutParams(context.dp(56f), context.dp(32f), Gravity.CENTER))
                box.addView(iconSlot, LinearLayout.LayoutParams(MATCH_PARENT, context.dp(32f)).apply {
                    topMargin = context.dp(2f)
                })
                box.addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = context.dp(3f)
                })
            }
            list.addView(box, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                if (list.childCount > 0) topMargin = gap
            })
            val indicator = context.face(Color.TRANSPARENT, 32f)
            (if (expanded) box else iconIndicator).background = indicator
            buttons[entry] = Parts(box, glyph, label, indicator)
        }
        scroll.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun updateMode(mode: NavigationMode, railWidth: Int) {
        if (expanded) {
            // 抽屉打开后，关闭按钮仍在原来 Logo 的位置。
            logo.layoutParams = (logo.layoutParams as LayoutParams).apply {
                gravity = Gravity.START
                marginStart = context.dp((railWidth.coerceAtLeast(64) - 48) / 2f)
            }
            return
        }
        logo.contentDescription = if (mode == NavigationMode.RAIL) "收起导航" else "展开导航"
        applyLabelProgress(if (mode == NavigationMode.COLLAPSED) 0f else 1f)
    }

    fun applyLabelProgress(value: Float) {
        labelProgress = value
        buttons.values.forEach { (_, _, label) ->
            label.visibility = if (value == 0f) GONE else VISIBLE
            label.alpha = value
            label.scaleX = .84f + .16f * value
            label.scaleY = label.scaleX
            val params = label.layoutParams as LayoutParams
            val height = if (value == 1f) WRAP_CONTENT else (label.lineHeight * value).roundToInt()
            val margin = (context.dp(3f) * value).roundToInt()
            if (params.height != height || params.topMargin != margin) {
                params.height = height
                params.topMargin = margin
                label.layoutParams = params
            }
        }
    }

    fun highlight(selected: RailDestination) {
        if (selection == selected) return
        val animate = selection != null && isLaidOut && isShown && ToolboxMotion.isMotionEnabled(context)
        selection = selected
        highlightAnimator?.cancel()
        if (!expanded) {
            logAction("navigation", "selection", "group=$selected compact=$compact", DiagnosticResult.SUCCESS)
        }
        val fromRail = railColor
        val toRail = context.colorOf(R.color.home_m3e_rail)
        val pill = context.colorOf(R.color.home_m3e_rail_active)
        val colors = buttons.map { (dest, parts) ->
            val active = dest == selected
            val ink = context.colorOf(
                if (active) R.color.home_m3e_rail_on_active else R.color.home_m3e_on_surface_variant
            )
            if (animate && active) parts.icon.pulseSubtle(1.09f)
            parts.row.isSelected = active
            parts.label.setTextColor(ink)
            parts.icon.setImageDrawable(dest.glyph.drawable(context, ink))
            val current = parts.indicator.color?.defaultColor ?: Color.TRANSPARENT
            val start = if (Color.alpha(current) == 0) ColorUtils.setAlphaComponent(pill, 0) else current
            val end = if (active) pill else ColorUtils.setAlphaComponent(start, 0)
            Triple(parts.indicator, start, end)
        }
        fun paint(fraction: Float) {
            railColor = ColorUtils.blendARGB(fromRail, toRail, fraction)
            setBackgroundColor(railColor)
            colors.forEach { (shape, start, end) ->
                if (start != end) shape.setColor(ColorUtils.blendARGB(start, end, fraction))
            }
        }
        if (animate) highlightAnimator = effectsAnimator(180L, ::paint).also { it.start() }
        else paint(1f)
    }
}
