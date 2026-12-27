package dev.deepal.toolbox.companion

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.graphics.PathParser
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.Glyph
import dev.deepal.toolbox.ui.ToolboxMotion
import dev.deepal.toolbox.ui.dp
import kotlin.math.min
import kotlin.math.roundToInt

internal val Context.linkNight: Boolean
    get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

internal enum class LinkTone(val pill: Int, val ink: Int, val beam: Int) {
    DAY(0xffdbe4ff.toInt(), 0xff173589.toInt(), 0xffd9e5ff.toInt()),
    NIGHT(0xffc7d6ff.toInt(), 0xff0d286a.toInt(), 0xffb6cbff.toInt()),
    CONNECTED(0xffb7f5dc.toInt(), 0xff0c4a3d.toInt(), 0xffacffd4.toInt()),
    WARNING(0xffffdacb.toInt(), 0xff682f19.toInt(), 0xffffc4a7.toInt()),
    BUSY(0xffe6e2ff.toInt(), 0xff45388f.toInt(), 0xffd9ff73.toInt())
}

/** 与车身矢量共用 340 × 146 坐标系。仅在页面可见且正在连接时移动虚线。 */
internal class ConnectionArtwork(context: Context) : View(context) {
    private val devices = requireNotNull(context.getDrawable(R.drawable.companion_link_art))
    private val under = if (context.linkNight) 0xff10276a.toInt() else 0xff1537a9.toInt()
    private val light = if (context.linkNight) 0xff294cb0.toInt() else 0xff4163dc.toInt()
    private val base = PathParser.createPathFromPathData("M2 109C15 81 81 105 135 78S240 9 313 35C343 45 351 88 316 112C266 144 194 113 137 122S-8 145 2 109Z")
    private val sky = PathParser.createPathFromPathData("M94 31C134 48 154 58 210 36S319 24 331 58C287 39 251 53 199 70C134 91 109 41 41 57C28 61 16 71 8 85C0 42 42 10 94 31Z")
    private val link = PathParser.createPathFromPathData("M72 78C101 78 99 64 124 64H144C168 64 158 87 195 87")
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var tone = LinkTone.DAY
    private var icon = Glyph.WIFI
    private var symbol = PathParser.createPathFromPathData(icon.data)
    private val flow = ValueAnimator.ofFloat(0f, 30f).apply {
        duration = 850
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            dash = DashPathEffect(floatArrayOf(7f, 8f), -(it.animatedValue as Float))
            invalidate()
        }
    }
    private var dash: DashPathEffect? = DashPathEffect(floatArrayOf(2f, 8f), 0f)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun bind(next: LinkTone, glyph: Glyph) {
        if (tone == next && glyph == icon) return
        tone = next
        icon = glyph
        symbol = PathParser.createPathFromPathData(icon.data)
        dash = when (tone) {
            LinkTone.CONNECTED -> null
            LinkTone.WARNING -> DashPathEffect(floatArrayOf(5f, 8f), 0f)
            LinkTone.BUSY -> DashPathEffect(floatArrayOf(7f, 8f), 0f)
            else -> DashPathEffect(floatArrayOf(2f, 8f), 0f)
        }
        syncMotion()
        invalidate()
    }

    private fun syncMotion() {
        if (tone == LinkTone.BUSY && isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
            ToolboxMotion.isMotionEnabled(context)) {
            if (!flow.isStarted) flow.start()
        } else flow.cancel()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) syncMotion() else flow.cancel()
    }

    override fun onDetachedFromWindow() {
        flow.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cfg = resources.configuration
        val cap = when {
            cfg.screenHeightDp < 580 && cfg.fontScale > 1.3f -> 148f
            cfg.screenWidthDp <= 360 && cfg.fontScale >= 1.8f -> 176f
            cfg.screenHeightDp < 620 -> 208f
            cfg.fontScale > 1.3f -> 244f
            else -> 342f
        }
        val w = min(MeasureSpec.getSize(widthMeasureSpec), context.dp(cap))
        setMeasuredDimension(w, (w * 146f / 340f).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(width / 340f, height / 146f)
        fill.color = under
        canvas.drawPath(base, fill)
        fill.color = light
        canvas.drawPath(sky, fill)
        fill.color = 0x99091e63.toInt()
        canvas.drawOval(165f, 113f, 333f, 131f, fill)
        fill.color = 0x8a091e63.toInt()
        canvas.drawOval(8f, 124f, 104f, 136f, fill)
        line.color = tone.beam
        line.strokeWidth = 3f
        line.pathEffect = dash
        canvas.drawPath(link, line)
        fill.color = under
        canvas.drawCircle(132f, 64f, 23f, fill)
        fill.color = tone.pill
        canvas.drawCircle(132f, 64f, 19f, fill)
        line.color = tone.ink
        line.strokeWidth = 2.25f
        line.pathEffect = null
        canvas.translate(120f, 52f)
        canvas.drawPath(symbol, line)
        canvas.restore()
        devices.setBounds(0, 0, width, height)
        devices.draw(canvas)
    }
}
