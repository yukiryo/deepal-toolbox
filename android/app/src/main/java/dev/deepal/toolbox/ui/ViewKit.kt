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
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StyleRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.layout.PaneColumnView
import dev.deepal.toolbox.ui.layout.PanePolicy
import dev.deepal.toolbox.ui.layout.SupportingSectionColumnView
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
        setColor(ColorUtils.setAlphaComponent(rippleColor, 255))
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
    // M3 LabelMedium 自带 0.04167 拉丁字距与 explicit lineHeight，在 Android 14 中文字体下叠加 fontPadding 易偏左或右切
    letterSpacing = 0f
    includeFontPadding = false
    isSingleLine = true
    maxLines = 1
    gravity = Gravity.CENTER
    textAlignment = View.TEXT_ALIGNMENT_CENTER
    minHeight = dp(28f)
    setPaddingRelative(dp(14f), dp(5f), dp(14f), dp(5f))
    updateBadge(label, tone)
}

fun MaterialTextView.updateBadge(label: String, tone: BadgeTone) {
    val previous = getTag(R.id.deepal_motion_badge_state) as? Pair<*, *>
    if (previous != null && previous.first == label && previous.second == tone) return
    val textChanged = previous?.first != label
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
        if (textChanged) {
            forceLayout()
            requestLayout()
            invalidate()
            if (previous != null) {
                post {
                    if (isAttachedToWindow) {
                        forceLayout()
                        requestLayout()
                        invalidate()
                    }
                }
            }
        }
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
    if (textChanged) {
        forceLayout()
        requestLayout()
        invalidate()
        post {
            if (isAttachedToWindow) {
                forceLayout()
                requestLayout()
                invalidate()
            }
        }
    }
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
    if (textChanged) {
        // 文字长度改变时不抢在 measure/layout 前用旧 pivotX 缩放，避免视觉偏移与左右裁切
        scaleX = 1f
        scaleY = 1f
    } else {
        pivotX = width * 0.5f
        pivotY = height * 0.5f
        scaleX = 0.93f
        scaleY = 0.93f
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(MotionPolicy.DURATION_PRESS_UP_MS)
            .setInterpolator(ToolboxMotion.SPRING_RELEASE)
            .start()
    }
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

/** 局部使用精确取整，避免相邻短行和 3dp 行缝连续多出像素。 */
internal fun Context.toolPx(dp: Float) = (dp * resources.displayMetrics.density).roundToInt()

internal fun Context.toolSize(widthDp: Float) =
    PanePolicy.size((this as? ToolDisplayContext)?.windowWidthDp ?: widthDp)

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
    setTag(R.id.deepal_motion_reveal_item, true)
    cardElevation = 0f
    maxCardElevation = 0f
    rippleColor = ColorStateList.valueOf(colorOf(R.color.deepal_primary)).withAlpha(24)
    when (style) {
        CardStyle.FILLED -> {
            radius = dp(22f).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(colorOf(R.color.deepal_surface_container_low))
        }
        CardStyle.OUTLINED -> {
            radius = dp(16f).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(colorOf(R.color.deepal_surface_container_low))
        }
        CardStyle.TONAL -> {
            radius = dp(22f).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(colorOf(R.color.deepal_primary_container))
        }
        CardStyle.SUBTLE -> {
            radius = dp(22f).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(colorOf(R.color.deepal_surface_container))
        }
        CardStyle.ERROR -> {
            radius = dp(22f).toFloat()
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

/** 分段自身占用所需高度，正文无需预扣分段。 */
fun Context.twoPanePageRoot(
    widthDp: Float,
    title: String? = null,
    subtitle: String? = null,
    mediaPreview: Boolean = false,
    groupedActions: Boolean = false,
    focusContent: (LinearLayout) -> Unit,
    supportingContent: (LinearLayout) -> Unit
): View {
    val focus = paneColumn()
    // 顶栏已有页名，保留其它页仍需展示的操作说明。
    if (title != null && !subtitle.isNullOrBlank()) {
        focus.addView(caption(subtitle, 14f, colorOf(R.color.tool_muted)))
    }
    focusContent(focus)
    val supporting = SupportingSectionColumnView(this).apply {
        if (!groupedActions) {
            val inset = toolPx(if (mediaPreview) 14f else 18f)
            setPadding(inset, toolPx(12f), inset, toolPx(12f))
            background = face(colorOf(R.color.tool_panel), 32f)
        }
    }
    supportingContent(supporting)
    val scaffold = TwoPaneScaffold(this, toolSize(widthDp), focus, supporting)
    val bounded = MaxWidthFrameLayout(this, toolPx(PanePolicy.MAX_PAGE_WIDTH_DP)).apply {
        markMotionRoot()
        addView(scaffold, MATCH_PARENT, MATCH_PARENT)
    }
    return FrameLayout(this).apply {
        addView(bounded, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
    }
}

/** 窗格内单列容器：自然高度，卡片之间固定 16dp（M3 spacing：间距统一，不随内容变化）。 */
fun Context.paneColumn(horizontalPaddingDp: Int = 0, verticalPaddingDp: Int = 0): LinearLayout =
    PaneColumnView(this).apply {
        val horizontal = dp(horizontalPaddingDp.toFloat())
        val vertical = dp(verticalPaddingDp.toFloat())
        setPadding(horizontal, vertical, horizontal, vertical)
    }

/** 主窗格里的分组卡片（M3 Card）：一张卡承载一个分组，卡内距 16dp，卡间 16dp。 */
fun Context.addPaneCard(pane: LinearLayout, title: String? = null): LinearLayout {
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val padding = dp(PanePolicy.GAP_DP)
        setPadding(padding, padding, padding, padding)
    }
    if (title != null) {
        content.addView(
            text(title, TextStyles.TitleMedium, TextTone.PRIMARY).apply {
                setTag(R.id.deepal_pane_card_title, true)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }
    pane.addView(
        card(content, CardStyle.FILLED),
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    return content
}

/** 卡内子分组容器：卡里需要整块显隐的内容，由 [addCardInset] 控制项间间距。 */
fun Context.cardColumn(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
}

/** 需要在页面里整体显隐分组卡片时使用（例如切换安装目标时隐藏「连接设备」整张卡）。 */
fun View.paneCardHost(): MaterialCardView = parent as MaterialCardView

/** 卡内整宽控件（下拉框、输入框、整宽按钮、说明文字）：占满卡内宽度，与上一项固定 12dp。 */
fun Context.addCardInset(card: LinearLayout, child: View) {
    card.addView(
        child,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = cardItemGap(card)
        }
    )
}

private fun Context.cardItemGap(card: LinearLayout): Int =
    if (card.childCount == 0) 0 else dp(12f)

/** 卡片或分区标题栏：标题弹性 + 尾部徽章/按钮（行内排布，不是双列面板）。 */
fun Context.addCardHeader(
    column: LinearLayout,
    title: String,
    trailing: View? = null,
    @StyleRes titleAppearance: Int = TextStyles.TitleLarge
): LinearLayout {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    row.addView(
        text(title, titleAppearance, TextTone.PRIMARY),
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    )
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
    return row
}

/**
 * M3 列表行：单行最小高 56dp、双行最小高 72dp，相邻行之间自动插一条 1dp 分隔线。
 * 出处：https://m3.material.io/components/lists/specs
 */
fun Context.addListRow(
    column: LinearLayout,
    title: String,
    subtitle: String? = null,
    trailing: View? = null,
    onClick: (() -> Unit)? = null,
    @DrawableRes iconRes: Int? = null
) {
    val lines = if (subtitle == null) 1 else 2
    val rowMinHeightPx = dp(PanePolicy.listRowHeightDp(lines))
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = rowMinHeightPx
        setPadding(0, dp(8f), 0, dp(8f))
        setTag(R.id.deepal_list_row, true)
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
    subtitle?.let { value ->
        val subtitleView = text(value, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        texts.addView(
            subtitleView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }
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
    val previous = column.getChildAt(column.childCount - 1)
    val previousIsRow = previous != null && previous.getTag(R.id.deepal_list_row) == true
    val previousIsTitle = previous != null && previous.getTag(R.id.deepal_pane_card_title) == true
    if (previousIsRow) {
        column.addView(
            dividerView(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f))
        )
    }
    column.addView(
        row,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = if (previousIsRow || previousIsTitle) 0 else cardItemGap(column)
        }
    )
}

/** 方案 2 雕塑展台风统一 40dp 同心图标底板：常态 12dp 清晰圆角方底板，开启/活跃态形变为正圆 999dp primaryContainer。 */
internal class ToolIconPlate(
    context: Context,
    private val glyph: Glyph,
    active: Boolean = false,
    private val tertiary: Boolean = false,
    private val live: Boolean = false,
    private val circle: Boolean = false
) : FrameLayout(context) {
    private val plateBg = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }
    private val icon = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private var currentActive: Boolean? = null

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        background = plateBg
        val iconPx = context.toolPx(20f)
        addView(icon, LayoutParams(iconPx, iconPx, Gravity.CENTER))
        setActive(active)
    }

    fun setActive(active: Boolean) {
        if (currentActive == active) return
        currentActive = active
        val bgRes = when {
            active -> R.color.tool_container
            tertiary -> R.color.home_m3e_tertiary_container
            live -> R.color.home_m3e_live_container
            else -> R.color.tool_container_surface
        }
        val fgRes = when {
            active -> R.color.tool_on_container
            tertiary -> R.color.home_m3e_on_tertiary_container
            live -> R.color.home_m3e_on_live_container
            else -> R.color.tool_primary
        }
        val radiusDp = if (active || circle) 999f else 12f
        plateBg.setColor(context.colorOf(bgRes))
        plateBg.cornerRadius = context.toolPx(radiusDp).toFloat()
        icon.setImageDrawable(glyph.drawable(context, context.colorOf(fgRes), 20))
        invalidate()
    }
}

/** 更新分段行的上下圆角并同步波纹裁切遮罩，彻底消除折叠展开“葫芦掐腰”。 */
internal fun View.updateSegmentedCorners(topDp: Float, bottomDp: Float) {
    val bg = background as? GradientDrawable ?: return
    val d = resources.displayMetrics.density
    val top = topDp * d
    val bottom = bottomDp * d
    bg.cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
    updateTapShape(bg)
}

/** 一组相连的工具行。整行只提供一个点击目标和一个读屏焦点。 */
internal fun Context.toolGroup(pane: LinearLayout) = cardColumn().also {
    it.setTag(R.id.deepal_motion_reveal_item, true)
    pane.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
}

internal fun Context.buildToolRow(
    label: MaterialTextView,
    detail: MaterialTextView? = null,
    glyph: Glyph? = null,
    toggle: MaterialSwitch? = null,
    first: Boolean = false,
    last: Boolean = false,
    iconPlate: ToolIconPlate? = null,
    tertiaryIcon: Boolean = false,
    liveIcon: Boolean = false,
    action: () -> Unit
): View {
    val top = if (first) 30f else 8f
    val bottom = if (last) 30f else 8f
    val row = ToolRowLayout(this).apply {
        segmentFirst = first
        segmentLast = last
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        background = face(colorOf(R.color.tool_panel), top, top, bottom, bottom)
        setPadding(toolPx(16f), toolPx(10f), toolPx(16f), toolPx(10f))
        tap {
            val help = blockedBy
            if (help != null) help.revealRemedy() else action()
        }
        minimumHeight = toolPx(when {
            toggle == null -> 56f
            detail == null -> 60f
            else -> 68f
        })
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.text = listOfNotNull(label.text, detail?.text?.takeIf { it.isNotBlank() }).joinToString("，")
                val switch = toggle != null && blockedBy == null
                info.className = if (switch) "android.widget.Switch" else "android.widget.Button"
                info.isCheckable = switch
                info.isChecked = switch && toggle?.isChecked == true
            }
        }
    }
    val leadingPlate = iconPlate ?: glyph?.let {
        ToolIconPlate(this, it, active = toggle?.isChecked == true, tertiary = tertiaryIcon, live = liveIcon)
    }
    if (leadingPlate != null) {
        row.addView(
            leadingPlate,
            LinearLayout.LayoutParams(toolPx(40f), toolPx(40f)).apply { marginEnd = toolPx(12f) }
        )
    }
    val copy = cardColumn().apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(label)
        if (detail != null) addView(detail, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = toolPx(3f)
        })
    }
    row.addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    val end = toggle ?: ImageView(this).apply {
        setImageDrawable(Glyph.NEXT.drawable(context, colorOf(R.color.tool_muted), 20))
    }
    end.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    end.isClickable = false
    end.isFocusable = false
    row.addView(end, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = toolPx(12f) })
    return row
}

internal fun Context.addToolRow(
    group: LinearLayout,
    label: MaterialTextView,
    detail: MaterialTextView? = null,
    glyph: Glyph? = null,
    toggle: MaterialSwitch? = null,
    last: Boolean = false,
    iconPlate: ToolIconPlate? = null,
    tertiaryIcon: Boolean = false,
    liveIcon: Boolean = false,
    action: () -> Unit
): View {
    val first = group.childCount == 0
    val row = buildToolRow(label, detail, glyph, toggle, first, last, iconPlate, tertiaryIcon, liveIcon, action)
    group.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        if (!first) topMargin = toolPx(4f)
    })
    return row
}

private fun stateColors(state: Int, active: Int, normal: Int) =
    ColorStateList(arrayOf(intArrayOf(state), intArrayOf()), intArrayOf(active, normal))

internal fun Context.addToolSwitch(
    group: LinearLayout, title: String, checked: Boolean, detail: String? = null,
    last: Boolean = false, glyph: Glyph = Glyph.TUNE, onChange: (Boolean) -> Unit
): View {
    val primary = colorOf(R.color.tool_primary)
    val plate = ToolIconPlate(this, glyph, active = checked)
    val toggle = MaterialSwitch(this).apply {
        isChecked = checked
        minimumHeight = 0
        minHeight = 0
        setPadding(0, 0, 0, 0)
        trackTintList = stateColors(android.R.attr.state_checked, primary, colorOf(R.color.tool_high))
        trackDecorationTintList = stateColors(android.R.attr.state_checked, primary, colorOf(R.color.tool_control_outline))
        thumbTintList = stateColors(android.R.attr.state_checked, colorOf(R.color.tool_on_primary), colorOf(R.color.tool_muted))
        // 透明图标依然触发 Material 的带图标大圆点。关闭时移除图标，使用原生 16dp 圆点。
        val check = Glyph.OK.drawable(context, primary, 16)
        thumbIconTintList = ColorStateList.valueOf(primary)
        thumbIconDrawable = if (checked) check else null
        setOnCheckedChangeListener { _, enabled ->
            thumbIconDrawable = if (enabled) check else null
            plate.setActive(enabled)
            onChange(enabled)
        }
    }
    return addToolRow(group, caption(title, 16f, colorOf(R.color.tool_ink), true),
        detail?.let { caption(it, 14f, colorOf(R.color.tool_muted)) }, glyph = glyph, toggle = toggle, last = last, iconPlate = plate) {
        toggle.toggle()
    }
}

internal fun errorBanner(context: Context): MaterialTextView {
    val ink = context.colorOf(R.color.deepal_on_error_container)
    return context.caption("", 14f, ink).apply {
        background = context.face(context.colorOf(R.color.deepal_error_container), 22f)
        val pad = context.toolPx(14f)
        setPadding(pad, pad, pad, pad)
        setCompoundDrawablesRelativeWithIntrinsicBounds(Glyph.ALERT.drawable(context, ink), null, null, null)
        compoundDrawablePadding = context.toolPx(9f)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
}

internal fun showStyledSnackbar(
    host: View, message: CharSequence, anchor: View? = null, duration: Int = Snackbar.LENGTH_SHORT
): Snackbar {
    val context = host.context
    val bar = Snackbar.make(context, host, message, duration)
        .setAnimationMode(Snackbar.ANIMATION_MODE_SLIDE)
        .setTextColor(context.colorOf(R.color.tool_surface))
    anchor?.let(bar::setAnchorView)
    bar.view.apply {
        background = context.face(context.colorOf(R.color.tool_ink), 16f)
        val margin = context.toolPx(16f)
        // 重新交给 Material 记录原始边距，后续系统栏与锚点避让在此基础上叠加。
        layoutParams = (layoutParams as ViewGroup.MarginLayoutParams).apply {
            setMargins(margin, margin, margin, margin)
        }
    }
    bar.show()
    return bar
}

internal fun Context.toolNotice(message: String, tertiary: Boolean = false): View = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    minimumHeight = toolPx(48f)
    setPadding(toolPx(14f), toolPx(12f), toolPx(14f), toolPx(12f))
    val bgRes = if (tertiary) R.color.home_m3e_tertiary_container else R.color.tool_container
    val fgRes = if (tertiary) R.color.home_m3e_on_tertiary_container else R.color.tool_on_container
    background = face(colorOf(bgRes), 22f)
    val ink = colorOf(fgRes)
    addView(ImageView(context).apply { setImageDrawable(Glyph.INFO.drawable(context, ink, 20)) },
        LinearLayout.LayoutParams(toolPx(20f), toolPx(20f)).apply { marginEnd = toolPx(10f) })
    // 中文字体回退已按实际字形扩展行高，额外按拉丁字体补行距会重复加高。
    addView(caption(message, 14f, ink))
}

internal fun Context.toolButton(
    label: String, glyph: Glyph, style: ButtonStyle, action: () -> Unit
): MaterialButton = button(label, style, action).apply {
    icon = glyph.drawable(context, currentTextColor, 21)
    iconSize = toolPx(21f)
    iconPadding = toolPx(8f)
    iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
    insetTop = 0
    insetBottom = 0
    minimumHeight = toolPx(48f)
    setPadding(toolPx(20f), toolPx(10f), toolPx(20f), toolPx(10f))
    textSize = 15f
    letterSpacing = 0f
    includeFontPadding = false
    setTypeface(typeface, android.graphics.Typeface.BOLD)
}

/**
 * 支持窗格内的无嵌套分区：外层支持窗格本身已是独立圆角 M3 容器，内部分区直接以 1dp 分隔线隔开，
 * 避免“大容器套大卡片”的卡中卡视觉负担。
 */
fun Context.addSupportingSection(
    supporting: LinearLayout,
    title: String? = null,
    trailing: View? = null
): LinearLayout {
    val hasPrevious = supporting.childCount > 0
    val section = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setTag(R.id.deepal_supporting_section, true)
    }
    if (title != null) {
        addCardHeader(section, title, trailing)
        (section.getChildAt(0) as? LinearLayout)?.getChildAt(0)?.let { heading ->
            (heading as? MaterialTextView)?.setTypeface(heading.typeface, android.graphics.Typeface.BOLD)
        }
    }
    supporting.addView(
        section,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            if (hasPrevious) topMargin = dp(16f)
        }
    )
    return section
}

/** 支持窗格内的无嵌套说明区：带标题、1dp 上分隔线与条目正文，不额外包卡片边框。 */
fun Context.addSupportingNotice(
    supporting: LinearLayout,
    title: String,
    lines: List<String>
) {
    val section = addSupportingSection(supporting)
    section.addView(text(title, TextStyles.TitleMedium, TextTone.PRIMARY).apply {
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    })
    addSpace(section, 8)
    lines.forEachIndexed { index, line ->
        section.addView(text("• $line", TextStyles.BodyMedium, TextTone.SECONDARY))
        if (index < lines.lastIndex) addSpace(section, 6)
    }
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

/**
 * 内容按 `WRAP_CONTENT` 自然撑开、超过 [maxHeightDp] 才滚动的竖排滚动容器。
 * 高度上限只用 dp 计算，不做 px/dp 混算，弹窗在竖屏、横屏和车机高 DPI 下都不会超出屏幕。
 */
fun Context.cappedScroll(maxHeightDp: Float, child: View): ScrollView = CappedScrollView(this, maxHeightDp).apply {
    overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    isVerticalScrollBarEnabled = true
    clipToPadding = false
    addView(
        child,
        FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
    )
}

private class CappedScrollView(context: Context, private val maxHeightDp: Float) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val capPx = context.dp(maxHeightDp.coerceAtLeast(48f))
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val size = MeasureSpec.getSize(heightMeasureSpec)
        val effectiveCap = if (mode == MeasureSpec.AT_MOST || mode == MeasureSpec.EXACTLY) {
            minOf(capPx, size)
        } else {
            capPx
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(effectiveCap, MeasureSpec.AT_MOST))
    }
}

/** 通用按钮与工具按钮共用胶囊轮廓和状态色。 */
private fun MaterialButton.applyButtonStyle(style: ButtonStyle) {
    val primary = context.colorOf(R.color.tool_primary)
    val fill = when (style) {
        ButtonStyle.FILLED -> primary
        ButtonStyle.TONAL -> context.colorOf(R.color.tool_container)
        ButtonStyle.OUTLINED, ButtonStyle.TEXT -> Color.TRANSPARENT
    }
    val ink = when (style) {
        ButtonStyle.FILLED -> context.colorOf(R.color.tool_on_primary)
        ButtonStyle.TONAL -> context.colorOf(R.color.tool_on_container)
        ButtonStyle.OUTLINED, ButtonStyle.TEXT -> primary
    }
    val onSurface = context.colorOf(R.color.tool_ink)
    val disabledContainer = ColorUtils.setAlphaComponent(onSurface, 31)
    val disabledFill = when (style) {
        ButtonStyle.FILLED, ButtonStyle.TONAL -> disabledContainer
        ButtonStyle.OUTLINED, ButtonStyle.TEXT -> Color.TRANSPARENT
    }
    val enabled = android.R.attr.state_enabled
    backgroundTintList = stateColors(enabled, fill, disabledFill)
    if (style == ButtonStyle.OUTLINED) {
        strokeColor = stateColors(enabled, context.colorOf(R.color.tool_control_outline), disabledContainer)
    }
    val content = stateColors(enabled, ink, ColorUtils.setAlphaComponent(onSurface, 97))
    setTextColor(content)
    iconTint = content
    cornerRadius = context.toolPx(28f)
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
        applyButtonStyle(style)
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

fun Context.materialSwitch(label: String, checked: Boolean = false, onChange: (Boolean) -> Unit): MaterialSwitch =
    MaterialSwitch(this).apply {
        text = label
        isChecked = checked
        minimumHeight = dp(56f)
        setTextColor(colorOf(R.color.tool_ink))
        val primary = colorOf(R.color.tool_primary)
        trackTintList = stateColors(android.R.attr.state_checked, primary, colorOf(R.color.tool_high))
        trackDecorationTintList = stateColors(android.R.attr.state_checked, primary, colorOf(R.color.tool_control_outline))
        thumbTintList = stateColors(android.R.attr.state_checked, colorOf(R.color.tool_on_primary), colorOf(R.color.tool_muted))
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

/** Material 3 圆形加载动效指示器。出处：https://m3.material.io/components/progress-indicators/overview */
fun Context.circularProgress(
    sizeDp: Float = 20f,
    trackThicknessDp: Float = 2.5f
): CircularProgressIndicator = CircularProgressIndicator(this).apply {
    indicatorSize = dp(sizeDp)
    trackThickness = dp(trackThicknessDp)
    isIndeterminate = true
    setIndicatorColor(colorOf(R.color.deepal_primary))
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
    horizontalInsetDp: Int = 0,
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
            val inset = dp(horizontalInsetDp.toFloat())
            marginStart = inset
            marginEnd = inset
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
 * 纯逻辑滚动位锁策略：用于在局部就地刷新与异步 Snackbar 弹入期间稳定保持当前 scrollY，
 * 拦截非用户触发的归零/焦点跳顶，并在用户触控或滚轮介入时立刻解锁。
 */
internal class ScrollPositionLockPolicy {
    var lockedX: Int = 0
        private set
    var lockedY: Int = 0
        private set
    private var lockUntilMs: Long = 0L
    private var active: Boolean = false

    fun lock(x: Int, y: Int, nowMs: Long, durationMs: Long = 900L) {
        lockedX = x.coerceAtLeast(0)
        lockedY = y.coerceAtLeast(0)
        lockUntilMs = nowMs + durationMs.coerceAtLeast(0L)
        active = true
    }

    fun unlock() {
        active = false
        lockUntilMs = 0L
    }

    fun isActive(nowMs: Long): Boolean {
        if (!active) return false
        if (nowMs >= lockUntilMs) {
            active = false
            return false
        }
        return true
    }

    fun resolveTargetY(requestedY: Int, maxScrollY: Int, nowMs: Long, userInitiated: Boolean): Int {
        if (userInitiated) {
            unlock()
            return requestedY.coerceIn(0, maxScrollY.coerceAtLeast(0))
        }
        if (!isActive(nowMs)) return requestedY.coerceIn(0, maxScrollY.coerceAtLeast(0))
        return lockedY.coerceIn(0, maxScrollY.coerceAtLeast(0))
    }
}

/**
 * 仅在内容实际超出可视高度时允许纵向滑动，避免侧栏完整可见时出现无效拖拽或橡皮筋拉伸；
 * 支持短时滚动位锁定，防止局部就地刷新或异步 Snackbar 触发 ScrollView 跳回顶部。
 */
class ConditionalScrollView(context: Context) : ScrollView(context) {
    private val scrollLock = ScrollPositionLockPolicy()
    private var userInteracting = false
    private var restoringLockedPosition = false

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

    private fun maxVerticalScrollRange(): Int {
        val child = getChildAt(0) ?: return 0
        val viewportHeight = height - paddingTop - paddingBottom
        return (child.height - viewportHeight).coerceAtLeast(0)
    }

    fun lockScrollPosition(durationMs: Long = 900L) {
        if (!isScrollNeeded() && scrollY == 0) return
        scrollLock.lock(scrollX, scrollY, android.os.SystemClock.uptimeMillis(), durationMs)
    }

    fun unlockScrollPosition() {
        scrollLock.unlock()
    }

    private fun enforceLockedScrollIfNeeded() {
        if (restoringLockedPosition || userInteracting) return
        val now = android.os.SystemClock.uptimeMillis()
        if (!scrollLock.isActive(now)) return
        val targetY = scrollLock.resolveTargetY(scrollY, maxVerticalScrollRange(), now, userInitiated = false)
        if (scrollY != targetY || scrollX != scrollLock.lockedX) {
            restoringLockedPosition = true
            try {
                super.scrollTo(scrollLock.lockedX, targetY)
            } finally {
                restoringLockedPosition = false
            }
        }
    }

    private fun syncScrollCapability() {
        val child = getChildAt(0)
        val viewportHeight = height - paddingTop - paddingBottom
        val needed = isScrollNeeded()
        val targetOverScroll = if (needed) View.OVER_SCROLL_IF_CONTENT_SCROLLS else View.OVER_SCROLL_NEVER
        if (overScrollMode != targetOverScroll) {
            overScrollMode = targetOverScroll
        }
        if (isVerticalScrollBarEnabled != needed) {
            isVerticalScrollBarEnabled = needed
        }
        if (child != null && child.height > 0 && viewportHeight > 0 && !needed && scrollY != 0) {
            scrollLock.unlock()
            super.scrollTo(0, 0)
        } else {
            enforceLockedScrollIfNeeded()
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        syncScrollCapability()
    }

    override fun requestChildFocus(child: View?, focused: View?) {
        val now = android.os.SystemClock.uptimeMillis()
        if (scrollLock.isActive(now) && !userInteracting) {
            // 锁定期间阻止焦点变更把已滚动视口强行拉回顶部。
            return
        }
        super.requestChildFocus(child, focused)
    }

    override fun requestChildRectangleOnScreen(child: View, rectangle: android.graphics.Rect, immediate: Boolean): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        if (scrollLock.isActive(now) && !userInteracting) {
            return false
        }
        return super.requestChildRectangleOnScreen(child, rectangle, immediate)
    }

    override fun scrollTo(x: Int, y: Int) {
        if (!restoringLockedPosition && !userInteracting) {
            val now = android.os.SystemClock.uptimeMillis()
            if (scrollLock.isActive(now)) {
                val targetY = scrollLock.resolveTargetY(y, maxVerticalScrollRange(), now, userInitiated = false)
                restoringLockedPosition = true
                try {
                    super.scrollTo(scrollLock.lockedX, targetY)
                } finally {
                    restoringLockedPosition = false
                }
                return
            }
        }
        super.scrollTo(x, y)
    }

    override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
        if (!restoringLockedPosition && !userInteracting) {
            val now = android.os.SystemClock.uptimeMillis()
            if (scrollLock.isActive(now)) {
                enforceLockedScrollIfNeeded()
                return
            }
        }
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        enforceLockedScrollIfNeeded()
    }

    override fun canScrollVertically(direction: Int): Boolean =
        isScrollNeeded() && super.canScrollVertically(direction)

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
            scrollLock.unlock()
            userInteracting = true
        } else if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            userInteracting = false
        }
        return if (isScrollNeeded()) super.onInterceptTouchEvent(ev) else false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                scrollLock.unlock()
                userInteracting = true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> userInteracting = false
        }
        return if (isScrollNeeded()) super.onTouchEvent(ev) else false
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            scrollLock.unlock()
        }
        return if (isScrollNeeded()) super.onGenericMotionEvent(event) else false
    }
}
