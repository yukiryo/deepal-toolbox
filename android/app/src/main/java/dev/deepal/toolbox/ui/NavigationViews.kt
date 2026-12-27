package dev.deepal.toolbox.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.StateListDrawable
import android.graphics.drawable.shapes.PathShape
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.core.graphics.PathParser
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult

/** 工具页使用内容区高度，扣除顶栏、系统栏和组内标签。 */
internal class ToolDisplayContext(base: Context) : android.view.ContextThemeWrapper(base, R.style.Theme_Deepal) {
    var paneHeightDp = 0f
}

internal enum class Glyph(val data: String) {
    HOME("M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z"),
    APP("M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M17 14v6m-3-3h6"),
    MUSIC("M3 10v4m4-8v12M12 3v18m5-14v10m4-7v4"),
    BOOT("M12 2v10M6 5a9 9 0 1 0 12 0"),
    INFO("M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0 M12 11v5M12 7v.4"),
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
        cornerRadii = floatArrayOf(radius, radius, tr, tr, br, br, bl, bl).map { it * d }.toFloatArray()
    }

internal fun View.tap(action: () -> Unit) {
    minimumHeight = maxOf(minimumHeight, context.dp(48f))
    minimumWidth = context.dp(48f)
    isFocusable = true
    setOnClickListener { action() }
    attachPressFeedback(.98f)
    foreground = StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled), context.face(0x40000000, 15f))
        addState(intArrayOf(android.R.attr.state_pressed), context.face(0x20203470, 15f))
        addState(intArrayOf(android.R.attr.state_focused), context.face(0x16000000, 16f).apply {
            setStroke(context.dp(2f), context.getColor(R.color.overview_primary))
        })
        addState(intArrayOf(), android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        state = this@tap.drawableState
    }
}

internal fun Context.caption(value: CharSequence, size: Float, ink: Int, bold: Boolean = false) =
    MaterialTextView(this).apply {
        text = value
        textSize = size
        includeFontPadding = false
        setTextColor(ink)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

internal fun Context.sectionTabs(labels: List<String>, current: Int, width: Float, select: (Int) -> Unit): View {
    // 四项中最长的是六个汉字，另留每项的内边距、间隙与整行两端留白。
    val cramped = width < 100 + 360 * resources.configuration.fontScale
    val row = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12f), 0, dp(12f), dp(4f))
    }
    labels.forEachIndexed { index, title ->
        val chosen = index == current
        val ink = getColor(if (chosen) R.color.overview_on_primary else R.color.overview_muted)
        val item = caption(title, 15f, ink, true).apply {
            isSelected = chosen
            gravity = Gravity.CENTER
            background = face(getColor(if (chosen) R.color.overview_primary else R.color.overview_rail),
                if (chosen || index == 0) 26f else 7f, if (chosen || index == labels.lastIndex) 26f else 7f,
                if (chosen || index == labels.lastIndex) 26f else 7f, if (chosen || index == 0) 26f else 7f)
            setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
            tap { if (!chosen) select(index) }
        }
        row.addView(item, LinearLayout.LayoutParams(if (cramped) WRAP_CONTENT else 0, WRAP_CONTENT,
            if (cramped) 0f else 1f).apply { marginEnd = dp(3f) })
    }
    if (!cramped) return row
    return HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
        post { scrollTo(row.getChildAt(current).left - dp(12f), 0) }
    }
}

internal fun Context.withTabs(tabs: View, body: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    addView(tabs, MATCH_PARENT, WRAP_CONTENT)
    (body.parent as? android.view.ViewGroup)?.removeView(body)
    addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
}

internal enum class NavigationMode {
    LOGO, DRAWER, RAIL, COLLAPSED;

    val usesDrawer get() = this == LOGO || this == DRAWER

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
    setColorFilter(Color.WHITE)
    background = context.face(context.getColor(R.color.overview_blue), 24f)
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
        val indicator: View
    )

    private val buttons = mutableMapOf<RailDestination, Parts>()
    private val logo = context.navigationLogo(if (expanded) "关闭导航" else "展开导航", menu)

    init {
        setBackgroundColor(context.getColor(R.color.overview_rail))
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val vertical = context.dp(if (compact) 5f else 10f)
        setPadding(0, vertical, 0, vertical)
        addView(logo, context.dp(48f), context.dp(48f))
        // 只滚动五个入口。内容不足一屏时填满 Logo 下方的空间，整组垂直居中。
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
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
                tap { go(entry) }
            }
            val glyph = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val size = when { expanded -> 17f; compact -> 12f; else -> 13f }
            val label = context.caption(entry.label, size, context.getColor(R.color.overview_muted), true).apply {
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
            buttons[entry] = Parts(box, glyph, label, if (expanded) box else iconIndicator)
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
        buttons.values.forEach { it.label.visibility = if (mode == NavigationMode.COLLAPSED) GONE else VISIBLE }
    }

    fun highlight(selected: RailDestination) {
        if (!expanded && buttons[selected]?.row?.isSelected == false) {
            logAction("navigation", "selection", "group=$selected compact=$compact", DiagnosticResult.SUCCESS)
        }
        buttons.forEach { (dest, parts) ->
            val box = parts.row
            val icon = parts.icon
            val label = parts.label
            val active = dest == selected
            val ink = context.getColor(if (active) R.color.overview_on_active else R.color.overview_muted)
            if (active && !box.isSelected && box.isLaidOut) icon.pulseSubtle(1.09f)
            box.isSelected = active
            label.setTextColor(ink)
            icon.setImageDrawable(Glyph.entries[dest.ordinal].drawable(context, ink))
            val target = if (expanded) box else parts.indicator
            target.background = if (active) context.face(context.getColor(R.color.overview_active), 32f) else null
        }
    }
}
