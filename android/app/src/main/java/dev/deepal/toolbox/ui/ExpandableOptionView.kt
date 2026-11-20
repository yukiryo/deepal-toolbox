package dev.deepal.toolbox.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R

class ExpandableOptionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : MaterialCardView(context, attrs, defStyleAttr) {

    private val rootLayout: LinearLayout
    private val headerView: LinearLayout
    private val titleView: MaterialTextView
    private val chevron: ImageView
    private val divider: View
    private val optionsContainer: LinearLayout

    private var items: List<String> = emptyList()
    private var selectedIndex: Int = -1
    private var onSelectListener: ((Int) -> Unit)? = null

    var onExpandListener: (() -> Unit)? = null

    var isExpanded: Boolean = false
        private set

    init {
        cardElevation = 0f
        maxCardElevation = 0f
        radius = context.dp(16f).toFloat()
        strokeWidth = context.dp(1f)
        setStrokeColor(ColorStateList.valueOf(ContextCompat.getColor(context, R.color.deepal_outline_variant)))
        setCardBackgroundColor(ContextCompat.getColor(context, R.color.deepal_surface_container_lowest))

        rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        addView(rootLayout, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        headerView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(52f)
            setPadding(context.dp(16f), context.dp(12f), context.dp(16f), context.dp(12f))
            background = context.roundedRipple(Color.TRANSPARENT, cornerDp = 16f)
            isClickable = true
            isFocusable = true
            attachPressFeedback(0.985f)
            setOnClickListener { toggleExpand() }
        }

        titleView = MaterialTextView(context).apply {
            setTextAppearance(TextStyles.TitleMedium)
            setTextColor(ContextCompat.getColor(context, R.color.deepal_on_surface))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        headerView.addView(
            titleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_expand_more)
            imageTintList = ContextCompat.getColorStateList(context, R.color.deepal_on_surface_variant)
        }
        headerView.addView(
            chevron,
            LinearLayout.LayoutParams(context.dp(24f), context.dp(24f)).apply {
                marginStart = context.dp(8f)
            }
        )
        rootLayout.addView(
            headerView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        divider = View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.deepal_outline_variant))
            alpha = 0.55f
            visibility = View.GONE
        }
        rootLayout.addView(
            divider,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(1f))
        )

        optionsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(8f), context.dp(6f), context.dp(8f), context.dp(8f))
            visibility = View.GONE
        }
        rootLayout.addView(
            optionsContainer,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    fun setHeaderText(text: String) {
        titleView.setTextAnimated(text, slideDp = 3f)
    }

    fun setItems(newItems: List<String>, selected: Int, onSelect: (Int) -> Unit) {
        items = newItems
        selectedIndex = selected
        onSelectListener = onSelect
        rebuildOptionViews()
    }

    fun setSelectedIndex(newIndex: Int) {
        selectedIndex = newIndex
        updateItemSelectionVisuals()
    }

    private fun rebuildOptionViews() {
        optionsContainer.removeAllViews()
        val selectedFgColor = ContextCompat.getColor(context, R.color.deepal_on_secondary_container)
        val onSurfaceColor = ContextCompat.getColor(context, R.color.deepal_on_surface)

        items.forEachIndexed { index, label ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.dp(48f)
                setPadding(context.dp(12f), context.dp(10f), context.dp(12f), context.dp(10f))
                isClickable = true
                isFocusable = true
                attachPressFeedback(0.985f)
                setOnClickListener {
                    selectIndex(index)
                }
            }

            val isSelected = (index == selectedIndex)
            applyRowBackground(row, isSelected)
            val labelView = MaterialTextView(context).apply {
                text = label
                setTextAppearance(TextStyles.BodyLarge)
                setTextColor(if (isSelected) selectedFgColor else onSurfaceColor)
                typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            row.addView(labelView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val checkIcon = ImageView(context).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = ContextCompat.getColorStateList(context, R.color.deepal_on_secondary_container)
                visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            }
            row.addView(checkIcon, LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)))

            optionsContainer.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(2f)
                }
            )
        }
    }

    private fun updateItemSelectionVisuals() {
        val selectedFgColor = ContextCompat.getColor(context, R.color.deepal_on_secondary_container)
        val onSurfaceColor = ContextCompat.getColor(context, R.color.deepal_on_surface)

        for (i in 0 until optionsContainer.childCount) {
            val row = optionsContainer.getChildAt(i) as? LinearLayout ?: continue
            val labelView = row.getChildAt(0) as? MaterialTextView ?: continue
            val checkIcon = row.getChildAt(1) as? ImageView ?: continue
            val isSelected = (i == selectedIndex)
            applyRowBackground(row, isSelected)
            labelView.setTextColor(if (isSelected) selectedFgColor else onSurfaceColor)
            labelView.typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            if (isSelected) {
                if (checkIcon.visibility != View.VISIBLE) {
                    checkIcon.crossfadeIn(MotionPolicy.DURATION_MICRO_MS, 0.65f)
                }
            } else {
                checkIcon.animate().cancel()
                checkIcon.visibility = View.INVISIBLE
            }
        }
    }

    private fun applyRowBackground(row: View, selected: Boolean) {
        val bgColor = if (selected) {
            ContextCompat.getColor(context, R.color.deepal_secondary_container)
        } else {
            Color.TRANSPARENT
        }
        row.background = context.roundedRipple(bgColor, cornerDp = 12f)
    }

    private fun selectIndex(index: Int) {
        selectedIndex = index
        updateItemSelectionVisuals()
        collapse()
        onSelectListener?.invoke(index)
    }

    fun expand() {
        if (isExpanded) return
        isExpanded = true
        onExpandListener?.invoke()
        beginLayoutTransition(expanding = true)
        val motionEnabled = ToolboxMotion.isMotionEnabled(context)
        chevron.animate().cancel()
        if (motionEnabled) {
            chevron.animate()
                .rotation(180f)
                .setDuration(260L)
                .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                .start()
        } else {
            chevron.rotation = 180f
        }
        divider.visibility = View.VISIBLE
        optionsContainer.visibility = View.VISIBLE
        if (motionEnabled) {
            val dropPx = -context.dp(6f).toFloat()
            for (index in 0 until optionsContainer.childCount) {
                val child = optionsContainer.getChildAt(index)
                child.animate().cancel()
                child.alpha = 0f
                child.translationY = dropPx
                child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay((index.coerceAtMost(8) * 18L) + 16L)
                    .setDuration(200L)
                    .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                    .start()
            }
        }
    }

    fun collapse() {
        if (!isExpanded) return
        isExpanded = false
        beginLayoutTransition(expanding = false)
        for (index in 0 until optionsContainer.childCount) {
            val child = optionsContainer.getChildAt(index)
            child.animate().cancel()
            child.alpha = 1f
            child.translationY = 0f
        }
        chevron.animate().cancel()
        if (ToolboxMotion.isMotionEnabled(context)) {
            chevron.animate()
                .rotation(0f)
                .setDuration(220L)
                .setInterpolator(ToolboxMotion.EMPHASIZED_ACCELERATE)
                .start()
        } else {
            chevron.rotation = 0f
        }
        divider.visibility = View.GONE
        optionsContainer.visibility = View.GONE
    }

    fun toggleExpand() {
        if (isExpanded) collapse() else expand()
    }

    private fun beginLayoutTransition(expanding: Boolean) {
        val targetRoot = findMotionRoot() ?: (parent as? ViewGroup) ?: this
        targetRoot.beginSmoothLayoutChange(
            durationMs = if (expanding) 260L else 210L,
            emphasizeExit = !expanding
        )
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        headerView.isEnabled = enabled
        fadeAlphaTo(if (enabled) 1.0f else 0.45f)
        if (!enabled && isExpanded) {
            collapse()
        }
    }
}
