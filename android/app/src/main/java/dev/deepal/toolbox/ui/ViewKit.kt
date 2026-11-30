package dev.deepal.toolbox.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StyleRes
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.layout.PaneColumnView
import dev.deepal.toolbox.ui.layout.PanePolicy
import dev.deepal.toolbox.ui.layout.TwoPaneScaffold
import kotlin.math.roundToInt

interface ToolPage {
    val view: View
    val isBusy: Boolean
    fun refreshLayout()
    fun cancel()
    fun dispose()
}

object TextStyles {
    val HeadlineLarge = com.google.android.material.R.style.TextAppearance_Material3_HeadlineLarge
    val HeadlineMedium = com.google.android.material.R.style.TextAppearance_Material3_HeadlineMedium
    val HeadlineSmall = com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall
    val TitleLarge = com.google.android.material.R.style.TextAppearance_Material3_TitleLarge
    val TitleMedium = com.google.android.material.R.style.TextAppearance_Material3_TitleMedium
    val TitleSmall = com.google.android.material.R.style.TextAppearance_Material3_TitleSmall
    val BodyLarge = com.google.android.material.R.style.TextAppearance_Material3_BodyLarge
    val BodyMedium = com.google.android.material.R.style.TextAppearance_Material3_BodyMedium
    val BodySmall = com.google.android.material.R.style.TextAppearance_Material3_BodySmall
    val LabelLarge = com.google.android.material.R.style.TextAppearance_Material3_LabelLarge
    val LabelMedium = com.google.android.material.R.style.TextAppearance_Material3_LabelMedium
}

enum class CardStyle { FILLED, OUTLINED, TONAL, SUBTLE, ERROR }

enum class ButtonStyle { FILLED, TONAL, OUTLINED, TEXT }

enum class TextTone(@ColorRes val colorRes: Int) {
    PRIMARY(R.color.deepal_on_surface),
    SECONDARY(R.color.deepal_on_surface_variant),
    ACCENT(R.color.deepal_primary),
    ERROR(R.color.deepal_error),
    ON_PRIMARY_CONTAINER(R.color.deepal_on_primary_container),
    ON_ERROR_CONTAINER(R.color.deepal_on_error_container)
}

enum class BadgeTone(@ColorRes val bgRes: Int, @ColorRes val fgRes: Int) {
    NEUTRAL(R.color.deepal_surface_container_highest, R.color.deepal_on_surface_variant),
    ACTIVE(R.color.deepal_primary_container, R.color.deepal_on_primary_container),
    SUCCESS(R.color.deepal_success_container, R.color.deepal_on_success_container),
    WARNING(R.color.deepal_warning_container, R.color.deepal_on_warning_container),
    ERROR(R.color.deepal_error_container, R.color.deepal_on_error_container)
}

fun Context.dp(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).roundToInt()

fun Context.colorOf(@ColorRes id: Int): Int = ContextCompat.getColor(this, id)

fun Context.roundedRipple(
    backgroundColor: Int,
    cornerDp: Float = 14f,
    rippleColor: Int = colorOf(R.color.deepal_primary)
): Drawable {
    val radiusPx = dp(cornerDp).toFloat()
    val content = if (backgroundColor == Color.TRANSPARENT) null else GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(backgroundColor)
    }
    val mask = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(Color.WHITE)
    }
    val rippleTint = ColorStateList.valueOf(rippleColor).withAlpha(32)
    return RippleDrawable(rippleTint, content, mask)
}

fun Context.text(
    value: String,
    @StyleRes appearance: Int,
    tone: TextTone? = null
): MaterialTextView = MaterialTextView(this).apply {
    text = value
    setTextAppearance(appearance)
    val resolvedTone = tone ?: when (appearance) {
        TextStyles.BodyMedium, TextStyles.BodySmall -> TextTone.SECONDARY
        else -> TextTone.PRIMARY
    }
    setTextColor(colorOf(resolvedTone.colorRes))
}

fun Context.statusBadge(
    label: String,
    tone: BadgeTone = BadgeTone.NEUTRAL
): MaterialTextView = MaterialTextView(this).apply {
    setTextAppearance(TextStyles.LabelMedium)
    gravity = Gravity.CENTER
    setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
    updateBadge(label, tone)
}

fun MaterialTextView.updateBadge(label: String, tone: BadgeTone) {
    val previous = getTag(R.id.deepal_motion_badge_state) as? Pair<*, *>
    if (previous != null && previous.first == label && previous.second == tone) return
    setTag(R.id.deepal_motion_badge_state, label to tone)

    val targetBg = context.colorOf(tone.bgRes)
    val targetFg = context.colorOf(tone.fgRes)
    val pill = (background as? GradientDrawable) ?: GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = context.dp(999f).toFloat()
        background = this
    }

    val animateChange = MotionPolicy.shouldAnimateTransition(
        containerReady = isAttachedToWindow && isLaidOut,
        stateChanged = previous != null,
        motionEnabled = ToolboxMotion.isMotionEnabled(context)
    )
    if (!animateChange) {
        (getTag(R.id.deepal_motion_badge_animator) as? ValueAnimator)?.cancel()
        setTag(R.id.deepal_motion_badge_animator, null)
        text = label
        setTextColor(targetFg)
        pill.setColor(targetBg)
        setTag(R.id.deepal_motion_badge_bg_color, targetBg)
        setTag(R.id.deepal_motion_badge_fg_color, targetFg)
        return
    }

    val startBg = (getTag(R.id.deepal_motion_badge_bg_color) as? Int) ?: targetBg
    val startFg = (getTag(R.id.deepal_motion_badge_fg_color) as? Int) ?: targetFg
    (getTag(R.id.deepal_motion_badge_animator) as? ValueAnimator)?.cancel()
    text = label
    if (startBg != targetBg || startFg != targetFg) {
        val evaluator = ArgbEvaluator()
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MotionPolicy.DURATION_SHORT_MS
            interpolator = ToolboxMotion.STANDARD
            addUpdateListener { anim ->
                if (!isAttachedToWindow) {
                    anim.cancel()
                    return@addUpdateListener
                }
                val fraction = anim.animatedValue as Float
                val currentBg = evaluator.evaluate(fraction, startBg, targetBg) as Int
                val currentFg = evaluator.evaluate(fraction, startFg, targetFg) as Int
                pill.setColor(currentBg)
                setTextColor(currentFg)
                setTag(R.id.deepal_motion_badge_bg_color, currentBg)
                setTag(R.id.deepal_motion_badge_fg_color, currentFg)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (getTag(R.id.deepal_motion_badge_animator) === animation) {
                        setTag(R.id.deepal_motion_badge_animator, null)
                    }
                }
            })
        }
        setTag(R.id.deepal_motion_badge_animator, animator)
        animator.start()
    } else {
        pill.setColor(targetBg)
        setTextColor(targetFg)
        setTag(R.id.deepal_motion_badge_bg_color, targetBg)
        setTag(R.id.deepal_motion_badge_fg_color, targetFg)
    }
    animate().cancel()
    scaleX = 0.93f
    scaleY = 0.93f
    animate()
        .scaleX(1f)
        .scaleY(1f)
        .setDuration(MotionPolicy.DURATION_PRESS_UP_MS)
        .setInterpolator(ToolboxMotion.SPRING_RELEASE)
        .start()
}

fun Context.iconPlate(
    @DrawableRes iconRes: Int,
    boxSizeDp: Float = 48f,
    iconSizeDp: Float = 24f,
    cornerDp: Float = 16f,
    @ColorRes backgroundColor: Int = R.color.deepal_primary_container,
    @ColorRes iconTint: Int = R.color.deepal_on_primary_container
): FrameLayout = FrameLayout(this).apply {
    val size = dp(boxSizeDp)
    layoutParams = LinearLayout.LayoutParams(size, size)
    background = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(cornerDp).toFloat()
        setColor(colorOf(backgroundColor))
    }
    val image = ImageView(this@iconPlate).apply {
        setImageResource(iconRes)
        imageTintList = ColorStateList.valueOf(colorOf(iconTint))
    }
    val iconPx = dp(iconSizeDp)
    addView(image, FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER))
}

fun Context.addPageHeader(column: LinearLayout, title: String, subtitle: String) {
    column.addView(text(title, TextStyles.HeadlineMedium, TextTone.PRIMARY))
    addSpace(column, 6)
    column.addView(text(subtitle, TextStyles.BodyLarge, TextTone.SECONDARY))
    addSpace(column, 20)
}

fun Context.column(padding: Int = 24): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    val space = dp(padding.toFloat())
    setPadding(space, space, space, space)
}

fun Context.addSpace(column: LinearLayout, height: Int) {
    column.addView(View(this), LinearLayout.LayoutParams(1, dp(height.toFloat())))
}

fun Context.dividerView(): View = View(this).apply {
    setBackgroundColor(colorOf(R.color.deepal_outline_variant))
    alpha = 0.55f
}

fun Context.addDivider(column: LinearLayout, verticalMarginDp: Int = 12) {
    column.addView(
        dividerView(),
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f)).apply {
            topMargin = dp(verticalMarginDp.toFloat())
            bottomMargin = dp(verticalMarginDp.toFloat())
        }
    )
}

fun Context.card(child: View, style: CardStyle = CardStyle.FILLED): MaterialCardView = MaterialCardView(this).apply {
    cardElevation = 0f
    maxCardElevation = 0f
    rippleColor = ColorStateList.valueOf(colorOf(R.color.deepal_primary)).withAlpha(24)
    when (style) {
        CardStyle.FILLED -> {
            radius = dp(20f).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(colorOf(R.color.deepal_surface_container_low))
        }
        CardStyle.OUTLINED -> {
            radius = dp(16f).toFloat()
            strokeWidth = dp(1f)
            strokeColor = colorOf(R.color.deepal_outline_variant)
            setCardBackgroundColor(colorOf(R.color.deepal_surface_container_lowest))
        }
        CardStyle.TONAL -> {
            radius = dp(20f).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(colorOf(R.color.deepal_primary_container))
        }
        CardStyle.SUBTLE -> {
            radius = dp(20f).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(colorOf(R.color.deepal_surface_container))
        }
        CardStyle.ERROR -> {
            radius = dp(16f).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(colorOf(R.color.deepal_error_container))
        }
    }
    child.layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.WRAP_CONTENT
    )
    addView(child)
}

fun Context.addCard(
    column: LinearLayout,
    child: View,
    style: CardStyle = CardStyle.FILLED
): MaterialCardView {
    val materialCard = card(child, style)
    column.addView(
        materialCard,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    return materialCard
}

/**
 * 两窗格页面骨架（M3 canonical example: supporting pane）：页头下面直接是「主窗格 + 支持窗格」。
 *
 * - 主窗格（focus）：弹性宽，放**设置项** —— [addSectionHeader] + [addListRow] 组成分组列表；
 * - 支持窗格（supporting）：并排时固定 360dp，放**状态、说明、操作按钮、进度、错误卡**；
 *   窗口 <840dp 时落到主窗格下方，宽度弹性。
 *
 * 窗格内永远是单列自然高度，没有「把剩余高度分给卡片或间距」的逻辑。
 * 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 */
fun Context.twoPanePage(
    page: LinearLayout,
    widthDp: Float,
    focusContent: (LinearLayout) -> Unit,
    supportingContent: (LinearLayout) -> Unit
): TwoPaneScaffold {
    val mode = PanePolicy.paneMode(widthDp)
    val focus = paneColumn()
    val supporting = paneColumn(horizontalPaddingDp = 16, verticalPaddingDp = 16)
    focusContent(focus)
    supportingContent(supporting)
    val scaffold = TwoPaneScaffold(this).apply { bind(mode, focus, supporting) }
    page.addView(
        scaffold,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    logAction(
        "ui",
        "pane",
        "两窗格：模式=${mode.name}；页面宽度=${widthDp.roundToInt()}dp；支持窗格=" +
            (if (mode == PanePolicy.PaneMode.SIDE_BY_SIDE) "360dp" else "弹性") +
            "；间距=16dp",
        DiagnosticResult.SUCCESS
    )
    return scaffold
}

/** 窗格内单列容器：自然高度，子项之间固定 16dp（M3 spacing：间距统一，不随内容变化）。 */
fun Context.paneColumn(horizontalPaddingDp: Int = 0, verticalPaddingDp: Int = 0): LinearLayout =
    PaneColumnView(this).apply {
        val horizontal = dp(horizontalPaddingDp.toFloat())
        val vertical = dp(verticalPaddingDp.toFloat())
        setPadding(horizontal, vertical, horizontal, vertical)
    }

/** 窗格里的整宽控件（分段按钮、下拉选择、说明文字）：跟列表行一样留 16dp 横向内边距。 */
fun Context.addPaneInset(column: LinearLayout, child: View) {
    column.addView(
        child,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(16f)
            marginEnd = dp(16f)
        }
    )
}

/** 分组标题：沿用现有 `TitleSmall` 字级与 `TextTone`，不自造字号。 */
fun Context.addSectionHeader(column: LinearLayout, label: String): MaterialTextView {
    val header = text(label, TextStyles.TitleSmall, TextTone.ACCENT).apply {
        setPadding(dp(16f), 0, dp(16f), 0)
    }
    column.addView(
        header,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    return header
}

/** 卡片标题栏：标题弹性 + 尾部徽章/按钮（卡片内排布，不是双列面板）。 */
fun Context.addCardHeader(column: LinearLayout, title: String, trailing: View? = null): LinearLayout {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    row.addView(
        text(title, TextStyles.TitleLarge, TextTone.PRIMARY),
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    )
    trailing?.let { view ->
        row.addView(
            view,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8f) }
        )
    }
    column.addView(
        row,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    return row
}

/** 一条 M3 列表行：标题、可选副标题、可选尾部控件（开关/徽章/按钮）。 */
class ListRow(
    val view: LinearLayout,
    val titleView: MaterialTextView,
    val subtitleView: MaterialTextView?,
    val trailingView: View?
)

/**
 * M3 列表行：单行 56dp、双行 72dp（三行 88dp），行内 16dp 水平内边距，前置图标槽 24dp。
 * 出处：https://m3.material.io/components/lists/specs
 */
fun Context.addListRow(
    column: LinearLayout,
    title: String,
    subtitle: String? = null,
    trailing: View? = null,
    onClick: (() -> Unit)? = null,
    @DrawableRes iconRes: Int? = null
): ListRow {
    val lines = if (subtitle.isNullOrEmpty()) 1 else 2
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(PanePolicy.listRowHeightDp(lines))
        setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
    }
    if (onClick != null) {
        row.background = roundedRipple(Color.TRANSPARENT, cornerDp = 12f)
        row.isClickable = true
        row.isFocusable = true
        row.attachPressFeedback(0.985f)
        row.setOnClickListener { onClick() }
    }
    if (iconRes != null) {
        row.addView(
            ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(colorOf(R.color.deepal_on_surface_variant))
            },
            LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginEnd = dp(12f) }
        )
    }
    val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val titleView = text(title, TextStyles.BodyLarge, TextTone.PRIMARY).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    texts.addView(
        titleView,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    val subtitleView = subtitle?.let { value ->
        text(value, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }.also { view ->
            texts.addView(
                view,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }
    // 列表行内部：文字区弹性、尾部控件固定，这是行内排布，不是双列面板
    row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    trailing?.let { view ->
        row.addView(
            view,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(12f) }
        )
    }
    column.addView(
        row,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    return ListRow(row, titleView, subtitleView, trailing)
}

/** 旧的 50/50 双列容器（批量 1 期间其他页面还在用，批量 2 全部拆除后删除）。 */
fun Context.panelRow(wide: Boolean): LinearLayout = LinearLayout(this).apply {
    orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
}.also {
    logAction("ui", "panel_row", "面板容器：${if (wide) "宽屏双列" else "窄屏竖排"}")
}

/** 把整列（自己已经装了多张卡）挂到双列容器里，列内剩余高度由模具分配。 */
fun Context.addPanelColumn(panels: LinearLayout, column: View, wide: Boolean, first: Boolean) {
    panels.addView(column, panelColumnParams(wide, first))
}

fun Context.addPanel(
    panels: LinearLayout,
    child: View,
    wide: Boolean,
    first: Boolean,
    style: CardStyle = CardStyle.FILLED
): MaterialCardView {
    val card = card(child, style)
    addPanelColumn(panels, card, wide, first)
    return card
}

fun Context.twoColumnPanels(wide: Boolean, first: View, second: View): LinearLayout = panelRow(wide).apply {
    addPanelColumn(this, first, wide, true)
    addPanelColumn(this, second, wide, false)
}

private fun Context.panelColumnParams(wide: Boolean, first: Boolean): LinearLayout.LayoutParams = if (wide) {
    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        if (first) marginEnd = dp(16f)
    }
} else {
    LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { if (first) bottomMargin = dp(16f) }
}

private class MaxWidthFrameLayout(
    context: Context,
    private val maxWidthPx: Int
) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val constrained = if (maxWidthPx > 0 && (mode == MeasureSpec.EXACTLY || mode == MeasureSpec.AT_MOST) && size > maxWidthPx) {
            MeasureSpec.makeMeasureSpec(maxWidthPx, mode)
        } else {
            widthMeasureSpec
        }
        super.onMeasure(constrained, heightMeasureSpec)
    }
}

fun Context.scroll(child: View, maxWidthDp: Int = 1040): ScrollView = ScrollView(this).apply {
    isFillViewport = true
    clipToPadding = false
    val centerHost = FrameLayout(this@scroll)
    val bounded = MaxWidthFrameLayout(this@scroll, dp(maxWidthDp.toFloat())).apply {
        markMotionRoot()
        addView(
            child,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }
    centerHost.addView(
        bounded,
        FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL
        )
    )
    centerHost.layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.WRAP_CONTENT
    )
    addView(centerHost)
}

fun Context.button(
    label: String,
    style: ButtonStyle = ButtonStyle.FILLED,
    onClick: () -> Unit
): MaterialButton {
    val button = when (style) {
        ButtonStyle.FILLED -> MaterialButton(this)
        ButtonStyle.TONAL -> MaterialButton(this, null, R.attr.deepalTonalButtonStyle)
        ButtonStyle.OUTLINED -> MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        ButtonStyle.TEXT -> MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle)
    }
    return button.apply {
        text = label
        minimumHeight = dp(52f)
        cornerRadius = dp(16f)
        setSingleLine(false)
        maxLines = 3
        setOnClickListener { onClick() }
        attachPressFeedback(0.972f)
    }
}

fun Context.segmentedGroup(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
): MaterialButtonToggleGroup {
    val group = MaterialButtonToggleGroup(this).apply {
        isSingleSelection = true
        isSelectionRequired = true
    }
    val buttonIds = IntArray(options.size)
    options.forEachIndexed { index, label ->
        val id = View.generateViewId()
        buttonIds[index] = id
        val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.id = id
            text = label
            minimumHeight = dp(48f)
            setSingleLine(false)
            maxLines = 2
            attachPressFeedback(0.978f)
        }
        group.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }
    if (selectedIndex in buttonIds.indices) {
        group.check(buttonIds[selectedIndex])
    }
    group.addOnButtonCheckedListener { _, checkedId, isChecked ->
        if (!isChecked) return@addOnButtonCheckedListener
        val idx = buttonIds.indexOf(checkedId)
        if (idx >= 0) onSelect(idx)
    }
    return group
}

fun Context.keyValueRow(
    label: String,
    initialValue: String,
    initialTone: BadgeTone = BadgeTone.NEUTRAL
): Pair<LinearLayout, MaterialTextView> {
    val badge = statusBadge(initialValue, initialTone)
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(44f)
        setPadding(0, dp(4f), 0, dp(4f))
        addView(
            text(label, TextStyles.BodyLarge, TextTone.PRIMARY),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12f)
            }
        )
        addView(badge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    return row to badge
}

fun Context.noticeCard(title: String, lines: List<String>): MaterialCardView {
    val content = column(20)
    content.addView(text(title, TextStyles.TitleMedium, TextTone.PRIMARY))
    addSpace(content, 10)
    lines.forEachIndexed { index, line ->
        content.addView(text("• $line", TextStyles.BodyMedium, TextTone.SECONDARY))
        if (index < lines.lastIndex) addSpace(content, 6)
    }
    return card(content, CardStyle.SUBTLE)
}

fun Context.checkBox(label: String, checked: Boolean = false, onChange: (Boolean) -> Unit): MaterialCheckBox =
    MaterialCheckBox(this).apply {
        text = label
        isChecked = checked
        minimumHeight = dp(56f)
        setTextColor(colorOf(R.color.deepal_on_surface))
        setOnCheckedChangeListener { _, value -> onChange(value) }
    }

fun Context.materialSwitch(label: String, checked: Boolean = false, onChange: (Boolean) -> Unit): MaterialSwitch =
    MaterialSwitch(this).apply {
        text = label
        isChecked = checked
        minimumHeight = dp(56f)
        setTextColor(colorOf(R.color.deepal_on_surface))
        setOnCheckedChangeListener { _, value -> onChange(value) }
    }

fun Context.progress(indeterminate: Boolean = true): LinearProgressIndicator =
    LinearProgressIndicator(this).apply {
        max = 100
        trackCornerRadius = dp(4f)
        showAnimationBehavior = LinearProgressIndicator.SHOW_OUTWARD
        hideAnimationBehavior = LinearProgressIndicator.HIDE_INWARD
        setIndeterminate(indeterminate)
        visibility = View.GONE
    }

fun Context.input(
    column: LinearLayout,
    hint: String,
    value: String,
    inputType: Int = InputType.TYPE_CLASS_TEXT,
    onChange: (String) -> Unit
): TextInputEditText {
    val box = TextInputLayout(this).apply {
        this.hint = hint
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        val corner = dp(14f).toFloat()
        setBoxCornerRadii(corner, corner, corner, corner)
    }
    val edit = TextInputEditText(box.context).apply {
        this.inputType = inputType
        setText(value)
        setSingleLine()
        minimumHeight = dp(52f)
    }
    box.addView(
        edit,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    column.addView(
        box,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10f) }
    )
    edit.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
            onChange(s?.toString().orEmpty())
        override fun afterTextChanged(s: Editable) = Unit
    })
    return edit
}

class InlineInputField(
    val layout: TextInputLayout,
    val editText: TextInputEditText
) {
    var text: String
        get() = editText.text?.toString().orEmpty()
        set(value) {
            if (text != value) {
                editText.setText(value)
                editText.setSelection(editText.text?.length ?: 0)
            }
        }

    var visibility: Int
        get() = layout.visibility
        set(value) {
            layout.visibility = value
        }

    fun setVisibleAnimated(visible: Boolean) {
        layout.setVisibilityAnimated(visible)
    }

    val isFocused: Boolean
        get() = editText.isFocused

    fun requestFocusAndKeyboard() {
        layout.setVisibilityAnimated(true)
        editText.post {
            if (!editText.isAttachedToWindow) return@post
            editText.requestFocus()
            val imm = editText.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(editText, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }
}

fun Context.inlineInput(
    parent: LinearLayout,
    hint: String,
    value: String,
    maxLength: Int = 80,
    helperText: String? = null,
    onChange: (String) -> Unit
): InlineInputField {
    val box = TextInputLayout(this).apply {
        this.hint = hint
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        val corner = dp(14f).toFloat()
        setBoxCornerRadii(corner, corner, corner, corner)
        if (maxLength > 0) {
            isCounterEnabled = true
            counterMaxLength = maxLength
        }
        helperText?.let { this.helperText = it }
    }
    val edit = TextInputEditText(box.context).apply {
        inputType = InputType.TYPE_CLASS_TEXT
        setText(value)
        setSingleLine(true)
        if (maxLength > 0) {
            filters = arrayOf(android.text.InputFilter.LengthFilter(maxLength))
        }
        minimumHeight = dp(52f)
    }
    box.addView(
        edit,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    parent.addView(
        box,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(4f)
            bottomMargin = dp(8f)
        }
    )
    edit.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
            onChange(s?.toString().orEmpty())
        override fun afterTextChanged(s: Editable) = Unit
    })
    return InlineInputField(box, edit)
}

fun Uri.queryDisplayName(context: Context, fallback: String = "安装包.apk"): String = runCatching {
    context.contentResolver.query(this, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
}.getOrNull()?.takeIf { it.isNotBlank() } ?: fallback

fun View.fadeInShort() {
    if (!ToolboxMotion.isMotionEnabled(context)) {
        alpha = 1f
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
        return
    }
    animate().cancel()
    alpha = 0f
    translationY = context.dp(8f).toFloat()
    animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(MotionPolicy.DURATION_SHORT_MS)
        .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
        .start()
}

fun safeError(error: Throwable): String =
    DiagnosticRedactor.redact(error.message ?: error.javaClass.simpleName)

fun logAction(
    module: String,
    stage: String,
    detail: String,
    result: DiagnosticResult = DiagnosticResult.START
) = ToolboxDiagnostics.event(module, stage, result, detail)

fun logResult(module: String, stage: String, action: String, result: Result<*>) {
    result.fold(
        onSuccess = { value ->
            ToolboxDiagnostics.event(
                module, stage, DiagnosticResult.SUCCESS,
                "$action 成功${value?.let { "：$it" }.orEmpty()}".take(512)
            )
        },
        onFailure = { error -> ToolboxDiagnostics.eventChain(module, stage, "$action 失败", error) }
    )
}

fun diagnosticMessage(result: Result<*>, successPrefix: String): String = result.fold(
    onSuccess = { value -> "$successPrefix${value?.let { "：$it" }.orEmpty()}" },
    onFailure = { error -> safeError(error) }
)

/**
 * 仅在内容实际超出可视高度时允许纵向滑动，避免侧栏完整可见时出现无效拖拽或橡皮筋拉伸。
 */
class ConditionalScrollView(context: Context) : ScrollView(context) {
    init {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
    }

    fun isScrollNeeded(): Boolean {
        val child = getChildAt(0) ?: return false
        val viewportHeight = height - paddingTop - paddingBottom
        return MotionPolicy.shouldAllowSidebarScroll(child.height, viewportHeight)
    }

    private fun syncScrollCapability() {
        val needed = isScrollNeeded()
        val targetOverScroll = if (needed) View.OVER_SCROLL_IF_CONTENT_SCROLLS else View.OVER_SCROLL_NEVER
        if (overScrollMode != targetOverScroll) {
            overScrollMode = targetOverScroll
        }
        if (isVerticalScrollBarEnabled != needed) {
            isVerticalScrollBarEnabled = needed
        }
        if (!needed && scrollY != 0) {
            scrollTo(0, 0)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        syncScrollCapability()
    }

    override fun canScrollVertically(direction: Int): Boolean =
        isScrollNeeded() && super.canScrollVertically(direction)

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        if (isScrollNeeded()) super.onInterceptTouchEvent(ev) else false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean =
        if (isScrollNeeded()) super.onTouchEvent(ev) else false

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        if (isScrollNeeded()) super.onGenericMotionEvent(event) else false
}
