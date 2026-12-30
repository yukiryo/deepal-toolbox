package dev.deepal.toolbox.ui.home

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils.TruncateAt
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.Glyph
import dev.deepal.toolbox.ui.MediaTab
import dev.deepal.toolbox.ui.OverviewState
import dev.deepal.toolbox.ui.caption
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.face
import dev.deepal.toolbox.ui.tap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal object HomeExpressiveGeometry {
    const val COOKIE_9_LOBES = 9
    const val COOKIE_9_AMPLITUDE = 0.068f
    const val COOKIE_9_PHASE = 0f

    const val CLOVER_4_LOBES = 4
    const val CLOVER_4_AMPLITUDE = 0.165f
    const val CLOVER_4_PHASE = (PI / 4.0).toFloat()

    /**
     * 严格复现 M3 Expressive Cookie9Sided / Clover4Leaf 平滑极坐标曲线，
     * 避免硬编码近似多边形或外部阴影。
     */
    fun buildScallopPoints(
        lobes: Int,
        amplitude: Float,
        phaseRad: Float,
        cx: Float = 50f,
        cy: Float = 50f,
        maxRadius: Float = 48f
    ): List<Pair<Float, Float>> {
        val steps = lobes * 16
        val baseRadius = maxRadius / (1f + amplitude)
        return List(steps) { i ->
            val angle = (i.toDouble() / steps) * (PI * 2.0)
            val radius = baseRadius * (1.0 + amplitude * cos(lobes * (angle + phaseRad)))
            (cx + radius * cos(angle)).toFloat() to (cy + radius * sin(angle)).toFloat()
        }
    }

    fun buildScallopPath(
        out: Path,
        lobes: Int,
        amplitude: Float,
        phaseRad: Float,
        bounds: RectF
    ) {
        out.reset()
        val size = min(bounds.width(), bounds.height())
        if (size <= 0f) return
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        val maxRadius = size * 0.48f
        val points = buildScallopPoints(lobes, amplitude, phaseRad, cx, cy, maxRadius)
        if (points.isEmpty()) return
        out.moveTo(points[0].first, points[0].second)
        for (i in 1 until points.size) {
            out.lineTo(points[i].first, points[i].second)
        }
        out.close()
    }
}

internal class ExpressiveScallopDrawable(
    fillColor: Int,
    private val lobes: Int,
    private val amplitude: Float,
    private val phaseRad: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fillColor
    }
    private val path = Path()
    private val rectF = RectF()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rectF.set(bounds)
        HomeExpressiveGeometry.buildScallopPath(path, lobes, amplitude, phaseRad, rectF)
    }

    override fun draw(canvas: Canvas) {
        if (!path.isEmpty) canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        fun cookie9Sided(fillColor: Int) = ExpressiveScallopDrawable(
            fillColor = fillColor,
            lobes = HomeExpressiveGeometry.COOKIE_9_LOBES,
            amplitude = HomeExpressiveGeometry.COOKIE_9_AMPLITUDE,
            phaseRad = HomeExpressiveGeometry.COOKIE_9_PHASE
        )

        fun clover4Leaf(fillColor: Int) = ExpressiveScallopDrawable(
            fillColor = fillColor,
            lobes = HomeExpressiveGeometry.CLOVER_4_LOBES,
            amplitude = HomeExpressiveGeometry.CLOVER_4_AMPLITUDE,
            phaseRad = HomeExpressiveGeometry.CLOVER_4_PHASE
        )
    }
}

/** 方案 B 雕塑展台卡内纯平拱形几何剪影（零渐变、零阴影）。 */
internal class ExpressiveArchDrawable(fillColor: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fillColor
    }
    private val path = Path()
    private val rectF = RectF()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        path.reset()
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val archW = (w * 0.805f).coerceAtMost(w * 0.92f)
        val archH = h * 0.635f
        val left = bounds.left + (w - archW) * 0.5f
        val bottom = bounds.bottom + h * 0.05f
        val top = bottom - archH
        val topRadius = archW * 0.5f
        rectF.set(left, top, left + archW, bottom)
        path.addRoundRect(
            rectF,
            floatArrayOf(topRadius, topRadius, topRadius, topRadius, 0f, 0f, 0f, 0f),
            Path.Direction.CW
        )
    }

    override fun draw(canvas: Canvas) {
        if (!path.isEmpty) canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** 方案 A 主卡右上角纯平实色圆装饰（零渐变、零阴影）。 */
internal class ExpressiveCornerCircleDrawable(
    fillColor: Int,
    private val diameterPx: Float,
    private val offsetPx: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fillColor
    }

    override fun draw(canvas: Canvas) {
        val r = diameterPx * 0.5f
        val cx = bounds.right + offsetPx - r
        val cy = bounds.top - offsetPx + r
        canvas.drawCircle(cx, cy, r, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

internal data class HomeActions(
    val openAbout: () -> Unit,
    val openTool: (String, MediaTab?) -> Unit
)

internal class HomePalette(context: Context) {
    val surface = context.colorOf(R.color.home_m3e_surface)
    val rail = context.colorOf(R.color.home_m3e_rail)
    val surfaceLowest = context.colorOf(R.color.home_m3e_surface_lowest)
    val surfaceLow = context.colorOf(R.color.home_m3e_surface_low)
    val surfaceContainer = context.colorOf(R.color.home_m3e_surface_container)
    val surfaceHigh = context.colorOf(R.color.home_m3e_surface_high)
    val onSurface = context.colorOf(R.color.home_m3e_on_surface)
    val onSurfaceVariant = context.colorOf(R.color.home_m3e_on_surface_variant)
    val outlineVariant = context.colorOf(R.color.home_m3e_outline_variant)

    val primary = context.colorOf(R.color.home_m3e_primary)
    val primaryTone = context.colorOf(R.color.home_m3e_primary_tone)
    val onPrimary = context.colorOf(R.color.home_m3e_on_primary)
    val primaryContainer = context.colorOf(R.color.home_m3e_primary_container)
    val onPrimaryContainer = context.colorOf(R.color.home_m3e_on_primary_container)
    val primaryFixedDim = context.colorOf(R.color.home_m3e_primary_fixed_dim)

    val secondary = context.colorOf(R.color.home_m3e_secondary)
    val onSecondary = context.colorOf(R.color.home_m3e_on_secondary)
    val secondaryContainer = context.colorOf(R.color.home_m3e_secondary_container)
    val onSecondaryContainer = context.colorOf(R.color.home_m3e_on_secondary_container)

    val tertiary = context.colorOf(R.color.home_m3e_tertiary)
    val onTertiary = context.colorOf(R.color.home_m3e_on_tertiary)
    val tertiaryActive = context.colorOf(R.color.home_m3e_tertiary_active)
    val onTertiaryActive = context.colorOf(R.color.home_m3e_on_tertiary_active)
    val tertiaryContainer = context.colorOf(R.color.home_m3e_tertiary_container)
    val onTertiaryContainer = context.colorOf(R.color.home_m3e_on_tertiary_container)

    val cookieBg = context.colorOf(R.color.home_m3e_cookie_bg)
    val cookieFg = context.colorOf(R.color.home_m3e_cookie_fg)
    val cloverBg = context.colorOf(R.color.home_m3e_clover_bg)
    val tileDotOn = context.colorOf(R.color.home_m3e_tile_dot_on)

    val liveContainer = context.colorOf(R.color.home_m3e_live_container)
    val onLiveContainer = context.colorOf(R.color.home_m3e_on_live_container)
}

internal class HomeUiKit(
    val context: Context,
    val columns: Boolean,
    val narrow: Boolean,
    val unit: Float
) {
    val palette = HomePalette(context)
    val density = context.resources.displayMetrics.density
    val mediaIcons = listOf(Glyph.HUD, Glyph.CARD, Glyph.ISLAND, Glyph.AMBIENT)

    fun dp(value: Float): Int = (value * unit * density).roundToInt()

    fun r(value: Float): Float = value * unit

    fun row(gravity: Int = Gravity.CENTER_VERTICAL) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        this.gravity = gravity
        isBaselineAligned = false
    }

    fun col(gravity: Int = Gravity.START) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        this.gravity = gravity
        isBaselineAligned = false
    }

    fun LinearLayout.put(
        child: View,
        weight: Float = 0f,
        space: Int = 0,
        fillCross: Boolean = false,
        height: Int? = null
    ) {
        val vertical = orientation == LinearLayout.VERTICAL
        val w = if (vertical) MATCH_PARENT else if (weight > 0f) 0 else WRAP_CONTENT
        val h = height ?: when {
            vertical && weight > 0f -> 0
            !vertical && fillCross -> MATCH_PARENT
            else -> WRAP_CONTENT
        }
        addView(child, LinearLayout.LayoutParams(w, h, weight).apply {
            if (vertical) topMargin = space else marginStart = space
        })
    }

    fun text(
        value: CharSequence,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
        minSp: Float = 11f
    ): MaterialTextView = context.caption(value, (sizeSp * unit).coerceAtLeast(minSp), color, bold)

    fun singleText(
        value: CharSequence,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
        minSp: Float = 11f
    ): MaterialTextView = text(value, sizeSp, color, bold, minSp).apply {
        maxLines = 1
        ellipsize = TruncateAt.END
    }

    fun iconBox(
        glyph: Glyph,
        bgColor: Int,
        fgColor: Int,
        boxDp: Float,
        iconDp: Float,
        cornerDp: Float,
        circle: Boolean = false
    ): FrameLayout {
        val sizePx = dp(boxDp)
        return FrameLayout(context).apply {
            background = context.face(bgColor, if (circle) 999f else r(cornerDp))
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER
                setImageDrawable(glyph.drawable(context, fgColor, (iconDp * unit).roundToInt().coerceAtLeast(14)))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        }
    }

    fun chevron(color: Int, sizeDp: Float = 16f, alphaValue: Float = 0.68f): ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER
        setImageDrawable(Glyph.NEXT.drawable(context, color, (sizeDp * unit).roundToInt().coerceAtLeast(14)))
        alpha = alphaValue
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun glyphView(glyph: Glyph, color: Int, sizeDp: Float): ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER
        setImageDrawable(glyph.drawable(context, color, (sizeDp * unit).roundToInt().coerceAtLeast(14)))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun officialLogo(widthDp: Float, heightDp: Float = widthDp, tint: Int = palette.onPrimary): ImageView =
        ImageView(context).apply {
            setImageResource(R.drawable.ic_toolbox)
            imageTintList = ColorStateList.valueOf(tint)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(widthDp), dp(heightDp))
        }

    fun l06CarView(): ImageView = ImageView(context).apply {
        setImageResource(R.drawable.l06_car_front)
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = true
        contentDescription = "深蓝 L06 正面矢量图"
    }

    fun layeredSurface(baseColor: Int, radiusDp: Float, overlay: Drawable): LayerDrawable =
        LayerDrawable(arrayOf(context.face(baseColor, r(radiusDp)), overlay))

    /** 纯文字 M3E 画布分组标题（零竖杠）。 */
    fun groupHeader(title: String, summary: String, onClick: () -> Unit): LinearLayout = row().apply {
        minimumHeight = dp(24f).coerceAtLeast((24f * density).roundToInt())
        setPadding(dp(6f), 0, dp(6f), 0)
        put(singleText(title, 13f, palette.onSurfaceVariant, bold = true, minSp = 12f), weight = 1f)
        val link = row().apply {
            put(singleText(summary, 12f, palette.onSurfaceVariant, bold = true, minSp = 11.5f))
            put(chevron(palette.onSurfaceVariant, 15f, 0.72f), space = dp(2f))
        }
        put(link)
        contentDescription = "$title，$summary，进入页面"
        tap(12f) { onClick() }
        // 分组标题行保持视觉紧凑，仅点击代理可扩展；但在 48dp 硬约束下保持自然紧凑高以还原画布留白
        minimumHeight = dp(26f).coerceAtLeast((26f * density).roundToInt())
    }

    fun statusPill(
        label: String,
        bgColor: Int,
        fgColor: Int,
        heightDp: Float = 28f,
        padHDp: Float = 11f,
        textSp: Float = 12f
    ): MaterialTextView = singleText(label, textSp, fgColor, bold = true, minSp = 11f).apply {
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        letterSpacing = 0f
        minHeight = dp(heightDp)
        setPadding(dp(padHDp), 0, dp(padHDp), 0)
        background = context.face(bgColor, 999f)
    }

    fun markReveal(view: View) {
        view.setTag(R.id.deepal_motion_reveal_item, true)
    }
}

internal fun buildCarHomeView(
    context: Context,
    layout: CarHomeLayout,
    state: OverviewState,
    columns: Boolean,
    narrow: Boolean,
    unit: Float,
    actions: HomeActions
): View {
    val kit = HomeUiKit(context, columns, narrow, unit)
    return when (layout) {
        CarHomeLayout.TILE_DECK -> buildTileDeckHome(kit, state, actions)
        CarHomeLayout.VEHICLE_STAGE -> buildVehicleStageHome(kit, state, actions)
        CarHomeLayout.EDITORIAL_BENTO -> buildEditorialBentoHome(kit, state, actions)
        CarHomeLayout.CLASSIC_EXPRESSIVE -> buildClassicExpressiveHome(kit, state, actions)
    }
}
