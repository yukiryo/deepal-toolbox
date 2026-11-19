package dev.deepal.toolbox.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.AttributeSet
import android.util.TypedValue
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
        radius = context.dp(14f).toFloat()
        strokeWidth = context.dp(1f)
        val strokeColorVal = ContextCompat.getColor(context, R.color.deepal_on_surface_variant)
        setStrokeColor(ColorStateList.valueOf(Color.argb(0x38, Color.red(strokeColorVal), Color.green(strokeColorVal), Color.blue(strokeColorVal))))
        setCardBackgroundColor(ContextCompat.getColor(context, R.color.deepal_surface))

        rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        addView(rootLayout, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        headerView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(52f)
            setPadding(context.dp(16f), context.dp(12f), context.dp(16f), context.dp(12f))
            val typedValue = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, typedValue, true)) {
                setBackgroundResource(typedValue.resourceId)
            }
            isClickable = true
            isFocusable = true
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
            val divColor = ContextCompat.getColor(context, R.color.deepal_on_surface_variant)
            setBackgroundColor(Color.argb(0x1F, Color.red(divColor), Color.green(divColor), Color.blue(divColor)))
            visibility = View.GONE
        }
        rootLayout.addView(
            divider,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(1f))
        )

        optionsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dp(4f), 0, context.dp(6f))
            visibility = View.GONE
        }
        rootLayout.addView(
            optionsContainer,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    fun setHeaderText(text: String) {
        titleView.text = text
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
        val primaryColor = ContextCompat.getColor(context, R.color.deepal_primary)
        val onSurfaceColor = ContextCompat.getColor(context, R.color.deepal_on_surface)

        items.forEachIndexed { index, label ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.dp(48f)
                setPadding(context.dp(16f), context.dp(10f), context.dp(16f), context.dp(10f))
                val typedValue = TypedValue()
                if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, typedValue, true)) {
                    setBackgroundResource(typedValue.resourceId)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectIndex(index)
                }
            }

            val isSelected = (index == selectedIndex)
            val labelView = MaterialTextView(context).apply {
                text = label
                setTextAppearance(TextStyles.BodyLarge)
                setTextColor(if (isSelected) primaryColor else onSurfaceColor)
                typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            row.addView(labelView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val checkIcon = ImageView(context).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = ContextCompat.getColorStateList(context, R.color.deepal_primary)
                visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            }
            row.addView(checkIcon, LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)))

            optionsContainer.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    private fun updateItemSelectionVisuals() {
        val primaryColor = ContextCompat.getColor(context, R.color.deepal_primary)
        val onSurfaceColor = ContextCompat.getColor(context, R.color.deepal_on_surface)

        for (i in 0 until optionsContainer.childCount) {
            val row = optionsContainer.getChildAt(i) as? LinearLayout ?: continue
            val labelView = row.getChildAt(0) as? MaterialTextView ?: continue
            val checkIcon = row.getChildAt(1) as? ImageView ?: continue
            val isSelected = (i == selectedIndex)
            labelView.setTextColor(if (isSelected) primaryColor else onSurfaceColor)
            labelView.typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            checkIcon.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
        }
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
        beginLayoutTransition()
        chevron.animate().rotation(180f).setDuration(200).start()
        divider.visibility = View.VISIBLE
        optionsContainer.visibility = View.VISIBLE
    }

    fun collapse() {
        if (!isExpanded) return
        isExpanded = false
        beginLayoutTransition()
        chevron.animate().rotation(0f).setDuration(200).start()
        divider.visibility = View.GONE
        optionsContainer.visibility = View.GONE
    }

    fun toggleExpand() {
        if (isExpanded) collapse() else expand()
    }

    private fun beginLayoutTransition() {
        val parentGroup = parent as? ViewGroup ?: this
        val transition = AutoTransition().apply {
            duration = 200
        }
        TransitionManager.beginDelayedTransition(parentGroup, transition)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        headerView.isEnabled = enabled
        alpha = if (enabled) 1.0f else 0.45f
        if (!enabled && isExpanded) {
            collapse()
        }
    }
}
