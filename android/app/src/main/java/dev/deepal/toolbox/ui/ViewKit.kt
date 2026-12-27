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
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.CircularProgressIndicator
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
 * 修正版 M3 两窗格页面根容器（Supporting Pane）：
 * - 并排（可用宽度 ≥ 840dp）：左主窗格弹性宽（独立滚动），中间固定 24dp 标准间隙，
 *   右支持窗格固定 360dp 并以独立圆角容器铺满可视区高度（内部独立滚动、分区用 1dp 分隔线隔开）。
 * - 堆叠（可用宽度 < 840dp）：单层滚动容器内自上而下排布主窗格、24dp 间距、支持窗格。
 *
 * 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 */
fun Context.twoPanePageRoot(
    widthDp: Float,
    title: String? = null,
    subtitle: String? = null,
    mediaPreview: Boolean = false,
    focusContent: (LinearLayout) -> Unit,
    supportingContent: (LinearLayout) -> Unit
): View {
    val heightDp = (this as? ToolDisplayContext)?.paneHeightDp
        ?: (resources.displayMetrics.heightPixels / resources.displayMetrics.density)
    val font = resources.configuration.fontScale
    val mode = when {
        !mediaPreview -> PanePolicy.toolMode(widthDp, heightDp, font)
        PanePolicy.mediaColumns(widthDp, heightDp, font) -> PanePolicy.PaneMode.SIDE_BY_SIDE
        else -> PanePolicy.PaneMode.STACKED
    }
    val focus = paneColumn()
    focusContent(focus)

    val resultView: View = if (mode == PanePolicy.PaneMode.SIDE_BY_SIDE) {
        val supporting = SupportingSectionColumnView(this).apply {
            val inset = dp(if (mediaPreview) 14f else 20f)
            setPadding(inset, dp(12f), inset, dp(12f))
        }
        supportingContent(supporting)

        val focusArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (title != null) {
            addPageHeader(focusArea, title, subtitle.orEmpty())
        }
        focusArea.addView(
            focus,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val scaffold = TwoPaneScaffold(this).apply {
            bindSideBySide(focusArea, supporting, mediaPreview)
        }
        val bounded = MaxWidthFrameLayout(this, dp(PanePolicy.MAX_PAGE_WIDTH_DP)).apply {
            markMotionRoot()
            addView(
                scaffold,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        FrameLayout(this).apply {
            addView(
                bounded,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER_HORIZONTAL
                )
            )
        }
    } else {
        val supporting = SupportingSectionColumnView(this).apply {
            val pad = dp(20f)
            setPadding(pad, pad, pad, pad)
        }
        supportingContent(supporting)

        val rootColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(PanePolicy.PAGE_HORIZONTAL_MARGIN_DP),
                dp(PanePolicy.PAGE_VERTICAL_MARGIN_DP),
                dp(PanePolicy.PAGE_HORIZONTAL_MARGIN_DP),
                dp(20f)
            )
        }
        if (title != null) {
            addPageHeader(rootColumn, title, subtitle.orEmpty())
        }
        rootColumn.addView(
            focus,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        addSpace(rootColumn, PanePolicy.paneSpacerDp(mode).toInt())
        val supportingCard = TwoPaneScaffold.createSupportingContainer(this).apply {
            addView(
                supporting,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        rootColumn.addView(
            supportingCard,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        scroll(rootColumn, maxWidthDp = PanePolicy.MAX_PAGE_WIDTH_DP.toInt())
    }

    logAction(
        "ui",
        "pane",
        "两窗格：模式=${mode.name}；可用宽=${widthDp.roundToInt()}dp；窗格间距=${PanePolicy.paneSpacerDp(mode).toInt()}dp；支持窗格=" +
            if (mode == PanePolicy.PaneMode.SIDE_BY_SIDE) "${PanePolicy.SUPPORTING_PANE_WIDTH_DP.toInt()}dp满高" else "堆叠弹性",
        DiagnosticResult.SUCCESS
    )
    return resultView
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

/** 后台与关于复用总览配色。保留原卡片容器，继续由两窗格控制间距和滚动。 */
internal fun Context.addM3ePaneCard(
    pane: LinearLayout,
    title: String,
    glyph: Glyph,
    @ColorRes backgroundRes: Int = R.color.overview_sheet
): LinearLayout = addPaneCard(pane, title).also { styleM3ePaneCard(it, glyph, backgroundRes) }

internal fun Context.styleM3ePaneCard(
    content: LinearLayout,
    glyph: Glyph?,
    @ColorRes backgroundRes: Int = R.color.overview_sheet
) {
    val warm = backgroundRes == R.color.overview_peach
    content.paneCardHost().apply {
        setCardBackgroundColor(colorOf(backgroundRes))
        shapeAppearanceModel = shapeAppearanceModel.toBuilder()
            .setAllCornerSizes(dp(24f).toFloat())
            .setTopRightCornerSize(dp(if (warm || backgroundRes == R.color.overview_blue) 40f else 24f).toFloat())
            .build()
    }
    val inset = dp(16f)
    content.setPadding(inset, inset, inset, inset)
    if (glyph != null) {
        (content.getChildAt(0) as MaterialTextView).styleSectionTitle(glyph, warm)
    }
}

private fun MaterialTextView.styleSectionTitle(glyph: Glyph, warm: Boolean = false) {
    val ink = context.colorOf(if (warm) R.color.overview_warm else R.color.overview_ink)
    val accent = context.colorOf(if (warm) R.color.overview_warm else R.color.overview_primary)
    setTextColor(ink)
    setTypeface(typeface, android.graphics.Typeface.BOLD)
    textSize = 19f
    includeFontPadding = false
    gravity = Gravity.CENTER_VERTICAL
    compoundDrawablePadding = context.dp(10f)
    setCompoundDrawablesRelativeWithIntrinsicBounds(glyph.drawable(context, accent), null, null, null)
}

internal fun Context.addM3eSupportingSection(
    supporting: LinearLayout, title: String, glyph: Glyph
): LinearLayout = addSupportingSection(supporting).apply {
    addView(text(title, TextStyles.TitleMedium).apply { styleSectionTitle(glyph) })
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

/** 同组行只在首尾使用大圆角。状态文字可由页面原有的轮询逻辑独立刷新。 */
internal fun Context.addM3eRow(
    column: LinearLayout,
    title: String,
    trailing: View,
    detail: MaterialTextView? = null,
    glyph: Glyph? = null,
    last: Boolean = false
) {
    val first = column.getChildAt(column.childCount - 1)?.getTag(R.id.deepal_list_row) != true
    val top = if (first) 18f else 5f
    val bottom = if (last) 18f else 5f
    val switch = trailing as? MaterialSwitch
    val surface = colorOf(if (switch != null) R.color.overview_sheet else R.color.overview_track)
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(if (detail == null) 52f else 68f)
        setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        setTag(R.id.deepal_list_row, true)
        background = face(surface, top, top, bottom, bottom)
        if (switch != null) {
            // 读屏焦点和选中状态只交给真实开关，整行触摸转发同一个点击事件。
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { if (switch.isEnabled) switch.performClick() }
            attachPressFeedback(.988f)
        }
    }
    if (glyph != null) {
        row.addView(ImageView(this).apply {
            setImageDrawable(glyph.drawable(context, colorOf(R.color.overview_primary), 21))
        }, LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginEnd = dp(10f) })
    }
    val copy = cardColumn().apply {
        addView(caption(title, if (switch != null) 17f else 16f, colorOf(R.color.overview_ink), switch != null))
        if (detail != null) {
            addSpace(this, 2)
            detail.setTextColor(colorOf(R.color.overview_muted))
            addView(detail)
        }
    }
    row.addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    row.addView(trailing, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10f) })
    column.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = dp(if (first) 12f else 3f)
    })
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

/** 支持窗格中的 M3E 说明分区，标题与其他分区共用图标、字号和间距。 */
internal fun Context.addM3eSupportingNotice(
    supporting: LinearLayout,
    title: String,
    glyph: Glyph,
    lines: List<String>
) {
    val section = addM3eSupportingSection(supporting, title, glyph)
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
