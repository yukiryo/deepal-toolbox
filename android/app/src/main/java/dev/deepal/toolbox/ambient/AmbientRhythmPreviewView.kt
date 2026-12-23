package dev.deepal.toolbox.ambient

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.text
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 氛围灯预览纯数学曲线计算（无 Android 依赖，可独立宿主单测）。
 */
internal object AmbientPreviewPhysics {
    private val DEMO_ALBUM_HUES = floatArrayOf(102f, 342f, 46f, 202f, 0f, 222f)
    private val DEMO_ALBUM_SATS = floatArrayOf(0.70f, 0.46f, 0.76f, 0.45f, 0.0f, 1.0f)

    fun simulatedBrightnessTarget(effect: AmbientEffectPreset, elapsedSec: Double): Float {
        val beatPos = (elapsedSec * 2.0) % 1.0 // 120 BPM
        val barIndex = floor(elapsedSec * 2.0).toInt().mod(4)
        val accent = when (barIndex) {
            0 -> 1.0
            2 -> 0.88
            else -> 0.62
        }
        val kick = exp(-beatPos * 8.2) * accent
        val mid = 0.35 + 0.25 * sin(elapsedSec * 2.1) + 0.20 * exp(-(((beatPos + 0.5) % 1.0)) * 6.5)

        val target = when (effect) {
            AmbientEffectPreset.DYNAMIC_BEAT -> {
                val raw = min(1.0, 0.24 + mid * 0.26 + kick * 0.62)
                0.18 + raw.pow(1.45) * 0.80
            }
            AmbientEffectPreset.BASS_STROBE -> {
                val raw = min(1.0, kick * 1.05)
                0.08 + raw.pow(2.30) * 0.90
            }
            AmbientEffectPreset.SOFT_FLOW -> {
                val wave = 0.5 + 0.5 * sin(elapsedSec * 1.9)
                0.32 + wave * 0.36 + kick * 0.24
            }
            AmbientEffectPreset.GENTLE_BREATH -> {
                val breath = 0.5 + 0.5 * sin(elapsedSec * 1.45)
                0.45 + breath * 0.40
            }
        }
        return target.toFloat().coerceIn(0.05f, 1.0f)
    }

    fun simulatedHueTarget(
        color: AmbientColorPreset,
        elapsedSec: Double,
        baseHueDeg: Float = DEFAULT_BASE_HUE_DEG
    ): Float = when (color) {
        AmbientColorPreset.SMOOTH_FLOW -> ((baseHueDeg + elapsedSec * 18.0) % 360.0).toFloat()
        AmbientColorPreset.LOCK_CAR_COLOR -> baseHueDeg
        AmbientColorPreset.ALBUM_COVER -> {
            // 每 3.5 秒平滑切换一张演示专辑封面（含青柠、樱花粉、琥珀金、冰川蓝、纯白、幽邃靛蓝）
            val idx = floor(elapsedSec / 3.5).toInt().mod(DEMO_ALBUM_HUES.size)
            DEMO_ALBUM_HUES[idx]
        }
    }

    fun simulatedSatTarget(color: AmbientColorPreset, elapsedSec: Double): Float = when (color) {
        AmbientColorPreset.SMOOTH_FLOW -> 0.88f
        AmbientColorPreset.LOCK_CAR_COLOR -> 0.88f
        AmbientColorPreset.ALBUM_COVER -> {
            val idx = floor(elapsedSec / 3.5).toInt().mod(DEMO_ALBUM_SATS.size)
            DEMO_ALBUM_SATS[idx]
        }
    }

    fun lerpHueDeg(current: Float, target: Float, factor: Float): Float {
        var diff = ((target - current + 540f) % 360f) - 180f
        if (diff < -180f) diff += 360f
        var out = (current + diff * factor.coerceIn(0f, 1f)) % 360f
        if (out < 0f) out += 360f
        return out
    }

    const val DEFAULT_BASE_HUE_DEG = 206f
}

/**
 * 「样式 A · 实车暗槽光刃」实时氛围灯效果预览卡片：
 * - 承载在标准 Material 3 16dp 圆角描边卡片内；
 * - 顶部 Canvas 还原 L06 中控饰板暗槽内嵌导光条 + 向下漫反射柔光（纯矢量绘制，全 DPI 清晰）；
 * - 智能模式：未开启/无实况时按 120 BPM 演示当前所选效果；开启跟拍时实时镜像真实车灯亮度与色号，
 *   轻点可随时切换「实时同步 / 模拟演示」。
 */
internal class AmbientRhythmPreviewView(context: Context) : MaterialCardView(context) {

    private var effectPreset: AmbientEffectPreset = AmbientEffectPreset.DYNAMIC_BEAT
    private var colorPreset: AmbientColorPreset = AmbientColorPreset.SMOOTH_FLOW
    private var liveActive: Boolean = false
    private var liveBright: Int = 0
    private var liveColor: Int = AmbientRhythmEngine.DEFAULT_BASE_COLOR
    private var forceSimulated: Boolean = false
    private var simPaused: Boolean = false
    private var disposed: Boolean = false

    private val bladeCanvas: LightBladeCanvasView
    private val captionView: MaterialTextView

    init {
        radius = context.dp(16f).toFloat()
        cardElevation = 0f
        strokeWidth = context.dp(1f)
        strokeColor = context.colorOf(R.color.deepal_outline_variant)
        setCardBackgroundColor(context.colorOf(R.color.deepal_surface_container_low))
        isClickable = true
        isFocusable = true
        contentDescription = "氛围灯效果实时预览，轻点可切换实时镜像或模拟演示"

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        bladeCanvas = LightBladeCanvasView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dp(116f)
            )
        }
        container.addView(bladeCanvas)

        captionView = context.text("", TextStyles.BodySmall, TextTone.SECONDARY).apply {
            setPadding(context.dp(14f), context.dp(9f), context.dp(14f), context.dp(10f))
            maxLines = 2
        }
        container.addView(captionView)
        addView(container)

        setOnClickListener {
            if (disposed) return@setOnClickListener
            if (liveActive) {
                forceSimulated = !forceSimulated
            } else {
                simPaused = !simPaused
            }
            syncCaptionAndCanvas()
        }

        syncCaptionAndCanvas()
    }

    fun bind(
        effect: AmbientEffectPreset,
        color: AmbientColorPreset,
        liveActive: Boolean,
        liveBright: Int,
        liveColor: Int
    ) {
        if (disposed) return
        val presetChanged = effect != effectPreset || color != colorPreset
        this.effectPreset = effect
        this.colorPreset = color
        this.liveActive = liveActive
        this.liveBright = liveBright.coerceIn(0, 100)
        this.liveColor = if (liveColor > 0) AmbientRhythmEngine.normalizeColor(liveColor) else AmbientRhythmEngine.DEFAULT_BASE_COLOR
        if (presetChanged) {
            simPaused = false
        }
        if (!liveActive) {
            forceSimulated = false
        }
        syncCaptionAndCanvas()
    }

    fun dispose() {
        disposed = true
        bladeCanvas.stopLoop()
    }

    private fun syncCaptionAndCanvas() {
        val mirrorLive = liveActive && liveBright > 0 && !forceSimulated
        captionView.text = "${effectPreset.label} · ${colorPreset.label}：${effectPreset.shortSummary}，${colorPreset.shortSummary}"
        bladeCanvas.updateState(
            effect = effectPreset,
            color = colorPreset,
            mirrorLive = mirrorLive,
            liveBright = liveBright,
            liveColor = liveColor,
            paused = !mirrorLive && simPaused
        )
    }

    /** 还原 L06 中控饰板暗槽导光条 + 向下漫反射墙洗光的轻量矢量 Canvas。 */
    private class LightBladeCanvasView(context: Context) : View(context) {
        private var effect: AmbientEffectPreset = AmbientEffectPreset.DYNAMIC_BEAT
        private var color: AmbientColorPreset = AmbientColorPreset.SMOOTH_FLOW
        private var mirrorLive: Boolean = false
        private var liveBright: Int = 0
        private var liveColor: Int = AmbientRhythmEngine.DEFAULT_BASE_COLOR
        private var paused: Boolean = false

        private var smoothBright: Float = 0.56f
        private var displayHue: Float = AmbientPreviewPhysics.DEFAULT_BASE_HUE_DEG
        private var displaySat: Float = 0.88f
        private var elapsedSec: Double = 0.0
        private var lastFrameMs: Long = 0L

        private var animator: ValueAnimator? = null
        private var attachedToWin: Boolean = false
        private var winVisible: Boolean = true

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val washPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(218, 4, 6, 10)
        }
        private val bladePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(148, 10, 14, 22)
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 255, 255, 255)
            textSize = context.dp(11.5f).toFloat()
            typeface = Typeface.DEFAULT_BOLD
        }
        private val metricPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(228, 255, 255, 255)
            textSize = context.dp(11.5f).toFloat()
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(132, 255, 255, 255)
            textSize = context.dp(10.5f).toFloat()
        }
        private val pillRect = RectF()
        private val hsvBuf = FloatArray(3)
        private val density = context.resources.displayMetrics.density

        fun updateState(
            effect: AmbientEffectPreset,
            color: AmbientColorPreset,
            mirrorLive: Boolean,
            liveBright: Int,
            liveColor: Int,
            paused: Boolean
        ) {
            this.effect = effect
            this.color = color
            this.mirrorLive = mirrorLive
            this.liveBright = liveBright
            this.liveColor = liveColor
            this.paused = paused
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            attachedToWin = true
            refreshAnimator()
        }

        override fun onDetachedFromWindow() {
            attachedToWin = false
            stopLoop()
            super.onDetachedFromWindow()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            winVisible = visibility == VISIBLE
            refreshAnimator()
        }

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            refreshAnimator()
        }

        fun stopLoop() {
            animator?.cancel()
            animator = null
            lastFrameMs = 0L
        }

        private fun refreshAnimator() {
            val shouldRun = attachedToWin && winVisible && isShown
            if (shouldRun && animator == null) {
                lastFrameMs = SystemClock.uptimeMillis()
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1_000L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { stepFrame() }
                    start()
                }
            } else if (!shouldRun && animator != null) {
                stopLoop()
            }
        }

        private fun stepFrame() {
            val now = SystemClock.uptimeMillis()
            val dtSec = if (lastFrameMs > 0L) ((now - lastFrameMs) / 1000.0).coerceIn(0.008, 0.06) else 0.033
            lastFrameMs = now

            if (!paused) {
                elapsedSec += dtSec
            }

            val targetBright: Float
            val targetHue: Float
            val targetSat: Float
            if (mirrorLive && liveBright > 0) {
                targetBright = (liveBright / 100f).coerceIn(0.05f, 1.0f)
                targetHue = AmbientAlbumColorExtractor.approximateHueForCarColor(liveColor)
                targetSat = AmbientAlbumColorExtractor.approximateSaturationForCarColor(liveColor)
            } else {
                targetBright = AmbientPreviewPhysics.simulatedBrightnessTarget(effect, elapsedSec)
                targetHue = AmbientPreviewPhysics.simulatedHueTarget(color, elapsedSec)
                targetSat = AmbientPreviewPhysics.simulatedSatTarget(color, elapsedSec)
            }

            val rise = when {
                mirrorLive -> 0.45f
                effect == AmbientEffectPreset.BASS_STROBE -> 0.85f
                effect == AmbientEffectPreset.DYNAMIC_BEAT -> 0.65f
                else -> 0.22f
            }
            val fall = when {
                mirrorLive -> 0.35f
                effect == AmbientEffectPreset.BASS_STROBE -> 0.28f
                effect == AmbientEffectPreset.DYNAMIC_BEAT -> 0.18f
                else -> 0.08f
            }
            val alpha = (if (targetBright > smoothBright) rise else fall) * (dtSec.toFloat() * 28f)
            smoothBright += (targetBright - smoothBright) * alpha.coerceIn(0.05f, 1f)

            val hueRate = when {
                mirrorLive -> 0.28f
                color == AmbientColorPreset.ALBUM_COVER -> 0.22f
                else -> 0.12f
            }
            val colorStep = (hueRate * dtSec.toFloat() * 25f).coerceIn(0.04f, 1f)
            if (targetSat > 0.04f) {
                displayHue = AmbientPreviewPhysics.lerpHueDeg(displayHue, targetHue, colorStep)
            }
            displaySat += (targetSat - displaySat) * colorStep
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return

            val b = smoothBright.coerceIn(0.05f, 1f)
            val hue = displayHue
            val sat = displaySat.coerceIn(0f, 1f)
            val yLine = h * 0.54f

            // 1. 哑光仪表台上下双层饰板底色
            bgPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(
                    Color.rgb(18, 22, 32),
                    Color.rgb(23, 28, 40),
                    Color.rgb(11, 14, 20),
                    Color.rgb(16, 20, 29)
                ),
                floatArrayOf(0f, 0.52f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, bgPaint)

            // 2. 向下漫反射墙洗光（按官方真实饱和度还原：纯白出白光、樱花粉出柔粉光、深蓝出纯蓝光）
            canvas.save()
            canvas.clipRect(0f, yLine, w, h)
            val downRadius = max(w * 0.54f, h * 0.85f)
            washPaint.shader = RadialGradient(
                w * 0.5f,
                yLine + 4f * density,
                downRadius,
                intArrayOf(
                    hsvColor(hue, sat * 0.94f, 0.98f, ((0.14f + b * 0.46f) * 255f).roundToInt()),
                    hsvColor(hue, sat * 0.88f, 0.88f, ((0.06f + b * 0.20f) * 255f).roundToInt()),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.46f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, yLine, w, h, washPaint)
            canvas.restore()

            // 3. 向上极淡饰条边缘反光
            canvas.save()
            canvas.clipRect(0f, 0f, w, yLine)
            washPaint.shader = RadialGradient(
                w * 0.5f,
                yLine,
                max(w * 0.46f, h * 0.6f),
                intArrayOf(
                    hsvColor(hue, sat * 0.82f, 0.98f, ((0.05f + b * 0.16f) * 255f).roundToInt()),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, yLine, washPaint)
            canvas.restore()

            // 4. 物理暗槽缝隙（让光条真实嵌入饰板接缝）
            val groovePad = w * 0.055f
            canvas.drawRect(
                groovePad,
                yLine - 2.2f * density,
                w - groovePad,
                yLine + 0.8f * density,
                groovePaint
            )

            // 5. 端头自然渐隐的 3 层导光条（无生硬圆头）
            val pad = w * 0.065f
            val shift = if (color == AmbientColorPreset.SMOOTH_FLOW && sat >= 0.2f) 18f else 0f

            // 外柔光带
            bladePaint.shader = taperedBladeShader(
                pad = pad,
                width = w,
                hue = hue,
                hueShift = shift,
                sat = sat * 0.96f,
                value = 0.98f,
                centerAlpha = ((0.15f + b * 0.36f) * 255f).roundToInt()
            )
            canvas.drawRect(pad, yLine - 3.5f * density, w - pad, yLine + 5.5f * density, bladePaint)

            // 导光条本体（3dp 精准灯刃）
            bladePaint.shader = taperedBladeShader(
                pad = pad,
                width = w,
                hue = hue,
                hueShift = shift,
                sat = sat * 0.92f,
                value = (0.76f + b * 0.24f).coerceAtMost(1f),
                centerAlpha = ((0.46f + b * 0.54f) * 255f).roundToInt()
            )
            canvas.drawRect(pad, yLine - 1.0f * density, w - pad, yLine + 2.0f * density, bladePaint)

            // 白炽高光细芯（1.1dp）
            val corePad = pad + w * 0.05f
            bladePaint.shader = taperedBladeShader(
                pad = corePad,
                width = w,
                hue = hue,
                hueShift = shift * 0.5f,
                sat = (sat * (0.48f - b * 0.24f)).coerceIn(0f, 0.5f),
                value = 1.0f,
                centerAlpha = ((0.40f + b * 0.60f) * 255f).roundToInt()
            )
            canvas.drawRect(corePad, yLine - 0.2f * density, w - corePad, yLine + 1.0f * density, bladePaint)

            // 6. 顶部轻巧状态角标 + 右侧百分比/色名
            val modeText = when {
                mirrorLive -> "实时同步"
                paused -> "已暂停"
                else -> "模拟演示"
            }
            val topPad = 10f * density
            val sidePad = 12f * density
            val pillH = 22f * density
            val textW = labelPaint.measureText(modeText)
            val pillW = textW + 24f * density
            pillRect.set(sidePad, topPad, sidePad + pillW, topPad + pillH)
            canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, pillBgPaint)

            dotPaint.color = hsvColor(hue, sat * 0.90f, 1f, 245)
            val dotR = 3.2f * density
            canvas.drawCircle(sidePad + 10f * density, topPad + pillH * 0.5f, dotR, dotPaint)

            val labelBaseline = topPad + pillH * 0.5f - (labelPaint.descent() + labelPaint.ascent()) * 0.5f
            canvas.drawText(modeText, sidePad + 17f * density, labelBaseline, labelPaint)

            val pct = (b * 100f).roundToInt().coerceIn(5, 100)
            val colorName = if (mirrorLive && liveColor > 0) {
                AmbientAlbumColorExtractor.approximateColorNameForCarColor(liveColor)
            } else {
                AmbientAlbumColorExtractor.approximateColorNameForHue(hue, sat)
            }
            val metricText = "$pct% · $colorName"
            val metricW = metricPaint.measureText(metricText)
            val metricPillW = metricW + 16f * density
            pillRect.set(w - sidePad - metricPillW, topPad, w - sidePad, topPad + pillH)
            canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, pillBgPaint)
            val metricBaseline = topPad + pillH * 0.5f - (metricPaint.descent() + metricPaint.ascent()) * 0.5f
            canvas.drawText(metricText, w - sidePad - 8f * density, metricBaseline, metricPaint)

            // 底部柔和提示
            val hintText = if (mirrorLive) "屏幕示意 · 轻点切回模拟试看" else "屏幕示意 · 轻点暂停/继续"
            canvas.drawText(hintText, sidePad, h - 9f * density, hintPaint)
        }

        private fun taperedBladeShader(
            pad: Float,
            width: Float,
            hue: Float,
            hueShift: Float,
            sat: Float,
            value: Float,
            centerAlpha: Int
        ): Shader {
            val aCenter = centerAlpha.coerceIn(0, 255)
            val aEdge = (aCenter * 0.85f).roundToInt().coerceIn(0, 255)
            val leftHue = ((hue - hueShift) % 360f + 360f) % 360f
            val leftMidHue = ((hue - hueShift * 0.6f) % 360f + 360f) % 360f
            val rightMidHue = ((hue + hueShift * 0.6f) % 360f + 360f) % 360f
            val rightHue = ((hue + hueShift) % 360f + 360f) % 360f
            return LinearGradient(
                pad,
                0f,
                max(pad + 1f, width - pad),
                0f,
                intArrayOf(
                    hsvColor(leftHue, sat, value, 0),
                    hsvColor(leftMidHue, sat, value, aEdge),
                    hsvColor(hue, min(1f, sat), min(1f, value + 0.08f), aCenter),
                    hsvColor(rightMidHue, sat, value, aEdge),
                    hsvColor(rightHue, sat, value, 0)
                ),
                floatArrayOf(0f, 0.14f, 0.5f, 0.86f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        private fun hsvColor(hue: Float, sat: Float, value: Float, alpha: Int): Int {
            hsvBuf[0] = ((hue % 360f) + 360f) % 360f
            hsvBuf[1] = sat.coerceIn(0f, 1f)
            hsvBuf[2] = value.coerceIn(0f, 1f)
            return Color.HSVToColor(alpha.coerceIn(0, 255), hsvBuf)
        }
    }
}
