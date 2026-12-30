package dev.deepal.toolbox.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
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
    private val optionsContainer: DisclosureDetails
    private var mediaHeader: View? = null

    private var mediaSummary: MaterialTextView? = null
    internal var onDisclosure: ((Boolean) -> Unit)? = null

    // 媒体页用分组行作为唯一标题，沿用原来的选项、选中反馈和收起逻辑。
    internal fun attachTo(group: LinearLayout, title: String, glyph: Glyph, event: String, last: Boolean = false) {
        val summary = context.caption("", 14f, context.colorOf(R.color.tool_muted))
        mediaSummary = summary
        val row = group.mediaRow(title, glyph, summary, last = last) { toggleExpand() } as LinearLayout
        mediaHeader = row
        headerView.visibility = View.GONE
        radius = context.toolPx(8f).toFloat()
        strokeWidth = 0
        setCardBackgroundColor(context.colorOf(R.color.tool_panel))
        group.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.toolPx(4f)
        })
        optionsContainer.bind(row, isExpanded, this)
        onDisclosure = { expanded ->
            logAction("media_ui", event, "expanded=$expanded", dev.deepal.toolbox.diagnostics.DiagnosticResult.SUCCESS)
        }
    }

    private var items: List<String> = emptyList()
    private var selectedIndex: Int = -1
    private var onSelectListener: ((Int) -> Unit)? = null
    private var alwaysExpanded: Boolean = false

    var onExpandListener: (() -> Unit)? = null

    val isExpanded: Boolean get() = alwaysExpanded || optionsContainer.expanded

    /** 直接以单选列表形式呈现，去除嵌套二次折叠壳。 */
    fun setAlwaysExpanded(always: Boolean) {
        alwaysExpanded = always
        if (always) {
            headerView.visibility = View.GONE
            optionsContainer.setExpanded(true, animate = false)
        }
    }

    init {
        cardElevation = 0f
        maxCardElevation = 0f
        radius = context.dp(16f).toFloat()
        strokeWidth = 0
        setCardBackgroundColor(ContextCompat.getColor(context, R.color.tool_low))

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

        val chevron = ImageView(context).apply {
            setImageDrawable(Glyph.NEXT.drawable(context, context.colorOf(R.color.tool_muted)))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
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

        optionsContainer = DisclosureDetails(context).apply {
            setPadding(context.dp(8f), context.dp(6f), context.dp(8f), context.dp(8f))
            bind(headerView)
        }
        rootLayout.addView(
            optionsContainer,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    fun setHeaderText(text: String) {
        val summary = mediaSummary
        if (summary == null) titleView.setTextAnimated(text, slideDp = 3f)
        else if (summary.text.toString() != text) summary.text = text
    }

    fun setItems(newItems: List<String>, selected: Int, onSelect: (Int) -> Unit) {
        items = newItems
        selectedIndex = selected
        onSelectListener = onSelect
        rebuildOptionViews()
    }

    fun setSelectedIndex(newIndex: Int) {
        if (selectedIndex == newIndex) return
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
                contentDescription = label
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    @Suppress("DEPRECATION")
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.RadioButton"
                        info.isCheckable = true
                        info.isChecked = host.isSelected
                    }
                }
                attachPressFeedback(0.985f)
                setOnClickListener {
                    selectIndex(index)
                }
            }

            val isSelected = (index == selectedIndex)
            applyRowBackground(row, isSelected)
            val labelView = MaterialTextView(context).apply {
                text = label
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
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
        row.isSelected = selected
        val bgColor = if (selected) {
            ContextCompat.getColor(context, R.color.deepal_secondary_container)
        } else {
            Color.TRANSPARENT
        }
        row.background = context.roundedRipple(bgColor, cornerDp = 12f)
    }

    private fun selectIndex(index: Int) {
        if (!isExpanded || !isEnabled) return
        selectedIndex = index
        updateItemSelectionVisuals()
        if (!alwaysExpanded) collapse()
        onSelectListener?.invoke(index)
    }

    fun expand() {
        if (alwaysExpanded || isExpanded) return
        optionsContainer.setExpanded(true)
        onDisclosure?.invoke(true)
        onExpandListener?.invoke()
    }

    fun collapse() {
        if (alwaysExpanded || !isExpanded) return
        optionsContainer.setExpanded(false)
        onDisclosure?.invoke(false)
    }

    fun toggleExpand() {
        if (isExpanded) collapse() else expand()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        headerView.isEnabled = enabled
        mediaHeader?.setToolAvailable(enabled)
        fadeAlphaTo(if (enabled) 1.0f else 0.45f)
        if (!enabled && isExpanded) {
            collapse()
        }
    }
}

internal fun LinearLayout.mediaRow(
    title: String, icon: Glyph, summary: MaterialTextView? = null, last: Boolean = false, action: () -> Unit
): View = context.addToolRow(this, context.caption(title, 16f, context.colorOf(R.color.tool_ink), true),
    summary, icon, last = last, action = action).apply {
    if (summary != null) minimumHeight = context.toolPx(68f)
}

/** 三个媒体视图共享同一读取权限的展示。请求仍走各自宿主。 */
internal class MediaReadRow(group: LinearLayout, open: () -> Unit) {
    private val summary = group.context.caption("", 14f, group.context.colorOf(R.color.tool_muted))
    private val row = group.mediaRow("媒体读取权限", Glyph.INFO, summary, last = true, action = open)

    fun render(granted: Boolean, available: Boolean = true) {
        val label = if (granted) "已允许" else "未允许 · 通知使用权"
        if (summary.text.toString() != label) summary.text = label
        row.setToolAvailable(available)
    }
}

/** 让状态摘要和提示共用一行。详情内保留播放、诊断、避让原因等完整信息。 */
internal class MediaNotice(pane: LinearLayout, private val hint: String, module: String) {
    private val context = pane.context
    private val line = context.caption("", 14f, context.colorOf(R.color.tool_on_container))
    val details = DisclosureDetails(context, last = true)
    private val row = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.toolPx(48f)
        setPadding(context.toolPx(14f), context.toolPx(10f), context.toolPx(14f), context.toolPx(10f))
        background = context.face(context.colorOf(R.color.tool_container), 22f)
        val ink = context.colorOf(R.color.tool_on_container)
        fun icon(glyph: Glyph, size: Int) = ImageView(context).apply {
            setImageDrawable(glyph.drawable(context, ink, size))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(icon(Glyph.INFO, 20))
        line.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(line, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.toolPx(10f)
            marginEnd = context.toolPx(4f)
        })
        addView(icon(Glyph.NEXT, 18))
        tap {
            val show = !details.expanded
            details.setExpanded(show)
            logAction(module, "media_details", "expanded=$show", dev.deepal.toolbox.diagnostics.DiagnosticResult.SUCCESS)
        }
    }

    init {
        pane.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(8f) })
        pane.addView(details, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(4f) })
        details.bind(row, topRadiusDp = 22f, collapsedBottomRadiusDp = 22f)
    }

    fun render(status: String) {
        val text = "$status · $hint"
        if (line.text.toString() == text) return
        line.text = text
        row.contentDescription = "${text.trimEnd('。')}，查看详情"
    }
}
