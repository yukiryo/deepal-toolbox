package dev.deepal.toolbox.companion

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.*

/** 一整行只有一个可操作、可读屏的焦点。标题与摘要允许随字号换行。 */
internal class CompanionRow(
    context: Context, glyph: Glyph, title: String, detail: String,
    onSelect: () -> Unit,
    private val backgroundRes: Int = R.color.overview_sheet,
    private val iconBackgroundRes: Int = R.color.overview_track,
    private val accentRes: Int = R.color.overview_primary,
    iconTintRes: Int = accentRes,
    private val textRes: Int = R.color.overview_ink,
    private val detailRes: Int = R.color.overview_muted
) : LinearLayout(context) {
    private val primary = context.colorOf(accentRes)
    private val heading = context.caption(title, 16f, context.colorOf(textRes), true)
    private val description = context.caption(detail, 13f, context.colorOf(detailRes))
    private val arrow = ImageView(context)

    init {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        setPadding(context.dp(12f), context.dp(10f), context.dp(12f), context.dp(10f))
        background = context.face(context.colorOf(backgroundRes), 20f)
        addView(ImageView(context).apply {
            background = context.face(context.colorOf(iconBackgroundRes), 14f)
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(glyph.drawable(context, context.colorOf(iconTintRes), 22))
        }, LayoutParams(context.dp(40f), context.dp(40f)))
        addView(context.column(0).apply {
            addView(heading)
            context.addSpace(this, 2)
            addView(description)
        }, LayoutParams(0, -2, 1f).apply { marginStart = context.dp(10f); marginEnd = context.dp(6f) })
        addView(arrow, LayoutParams(context.dp(22f), context.dp(22f)))
        for (i in 0 until childCount) getChildAt(i).importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        tap(onSelect)
        minimumHeight = context.dp(70f)
        bind(title, detail)
    }

    override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name

    fun bind(title: String, detail: String, expanded: Boolean? = null) {
        if (heading.text != title) heading.text = title
        if (description.text != detail) description.text = detail
        val label = listOf(title, detail).filter(String::isNotBlank).joinToString("，")
        if (contentDescription != label) contentDescription = label
        if (arrow.drawable == null) arrow.setImageDrawable(Glyph.NEXT.drawable(context, primary, 22))
        arrow.rotation = when (expanded) { true -> -90f; false -> 90f; null -> 0f }
    }
}
