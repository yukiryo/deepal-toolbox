package dev.deepal.toolbox.companion

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.*

internal val Context.phoneCompact get() = resources.configuration.let { it.screenWidthDp <= 360 || it.screenHeightDp < 730 }
internal val Context.phoneGap get() = toolPx(if (phoneCompact) 9f else 12f)
internal val Context.phoneInset get() = toolPx(if (phoneCompact) 12f else 16f)

internal fun Context.phoneColumn() = column(0).apply {
    setPadding(phoneInset, 0, phoneInset, toolPx(18f))
}

internal fun LinearLayout.phoneItem(item: View, gap: Int = context.phoneGap) {
    addView(item, LinearLayout.LayoutParams(-1, -2).apply { if (childCount > 0) topMargin = gap })
}

/** 应用列表行把点击和长按交给 ListView，避免子控件抢走长按。 */
internal class CompanionRow(
    context: Context, glyph: Glyph, title: String, detail: String,
    onSelect: (() -> Unit)?, first: Boolean = true, last: Boolean = true,
    shortcut: Boolean = false,
    @DrawableRes iconRes: Int? = null,
    highlightPrimary: Boolean = false,
    liveIcon: Boolean = false
) : ToolRowLayout(context) {
    private val accent = context.colorOf(
        when {
            shortcut -> R.color.companion_shortcut_on_surface
            highlightPrimary -> R.color.tool_on_container
            else -> R.color.tool_ink
        }
    )
    private val surface = context.colorOf(
        when {
            shortcut -> R.color.companion_shortcut_surface
            highlightPrimary -> R.color.tool_container
            else -> R.color.tool_panel
        }
    )
    private val muted = if (shortcut || highlightPrimary) accent else context.colorOf(R.color.tool_muted)
    private val heading = context.caption(title, 16f, accent, true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val description = context.caption(detail, 14f, muted).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.MIDDLE
        if (shortcut || highlightPrimary) alpha = 0.84f
    }
    private val arrow = ImageView(context)
    private var arrowExpanded = false
    private val compact = context.phoneCompact
    private val doubleHeight = context.toolPx(when {
        shortcut -> if (compact) 70f else 76f
        compact -> 65f
        else -> 69f
    })

    init {
        segmentFirst = first
        segmentLast = last
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        val x = context.toolPx(16f)
        val y = context.toolPx(if (compact) 9f else 10f)
        setPadding(x, y, x, y)
        corners(first, last)
        val plateSize = context.toolPx(40f)
        val leading: View = if (shortcut || iconRes != null) {
            android.widget.FrameLayout(context).apply {
                val bgColor = when {
                    shortcut -> context.colorOf(R.color.home_m3e_tertiary_active)
                    highlightPrimary -> context.colorOf(R.color.home_m3e_primary)
                    else -> context.colorOf(R.color.tool_container_surface)
                }
                val fgColor = when {
                    shortcut -> context.colorOf(R.color.home_m3e_on_tertiary_active)
                    highlightPrimary -> context.colorOf(R.color.home_m3e_on_primary)
                    else -> context.colorOf(R.color.tool_primary)
                }
                background = context.face(bgColor, if (highlightPrimary) 999f else 12f)
                val icon = iconRes?.let { resource ->
                    context.getDrawable(resource)?.mutate()?.apply { setTint(fgColor) }
                } ?: glyph.drawable(context, fgColor, 20)
                val iconPx = context.toolPx(if (iconRes != null) 22f else 20f)
                addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(icon)
                }, android.widget.FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER))
            }
        } else if (highlightPrimary) {
            android.widget.FrameLayout(context).apply {
                background = context.face(context.colorOf(R.color.home_m3e_primary), 999f)
                val iconPx = context.toolPx(20f)
                addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER
                    setImageDrawable(glyph.drawable(context, context.colorOf(R.color.home_m3e_on_primary), 20))
                }, android.widget.FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER))
            }
        } else {
            ToolIconPlate(context, glyph, active = false, live = liveIcon)
        }
        addView(leading, LayoutParams(plateSize, plateSize))
        val gap = context.toolPx(12f)
        addView(context.column(0).apply {
            addView(heading)
            addView(description, LayoutParams(-1, -2).apply { topMargin = context.toolPx(3f) })
        }, LayoutParams(0, -2, 1f).apply { marginStart = gap; marginEnd = gap })
        arrow.setImageDrawable(Glyph.NEXT.drawable(context, muted, 20))
        addView(arrow, LayoutParams(context.toolPx(20f), context.toolPx(20f)))
        for (i in 0 until childCount) getChildAt(i).importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        if (onSelect != null) tap(onSelect)
        bind(title, detail)
    }

    fun corners(first: Boolean, last: Boolean) {
        segmentFirst = first
        segmentLast = last
        val top = if (first) 30f else 8f
        val bottom = if (last) 30f else 8f
        background = context.face(surface, top, top, bottom, bottom)
        if (isClickable) updateTapShape()
    }

    override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name

    fun bind(title: String, detail: String, expanded: Boolean? = null) {
        if (heading.text != title) heading.text = title
        if (description.text != detail) description.text = detail
        description.visibility = if (detail.isBlank()) GONE else VISIBLE
        minimumHeight = if (detail.isBlank()) context.toolPx(48f) else doubleHeight
        val label = listOf(title, detail).filter(String::isNotBlank).joinToString("，")
        if (contentDescription != label) contentDescription = label
        if (arrowExpanded != (expanded == true)) {
            arrowExpanded = expanded == true
            val target = if (arrowExpanded) -90f else 0f
            arrow.animate().cancel()
            if (isLaidOut && isShown && ToolboxMotion.isMotionEnabled(context)) {
                arrow.animate().rotation(target).setDuration(200L).setInterpolator(ToolboxMotion.STANDARD).start()
            } else arrow.rotation = target
        }
        if (expanded != null) androidx.core.view.ViewCompat.setStateDescription(this, if (expanded) "已展开" else "已收起")
    }
}
