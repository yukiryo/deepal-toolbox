package dev.deepal.toolbox.ambient

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import kotlin.math.PI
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

/** 预览和开关共享一个背景。窄高窗口让波形和两行说明并排。 */
internal class AmbientRhythmPreviewView(
    context: Context, header: View, private val compact: Boolean
) : LinearLayout(context) {
    private val solidFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = context.colorOf(R.color.ambient_chamber_mid)
    }

    override fun onDraw(canvas: Canvas) {
        val radius = context.toolPx(32f).toFloat()
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, solidFill)
    }

    private var effectPreset: AmbientEffectPreset = AmbientEffectPreset.DYNAMIC_BEAT
    private var colorPreset: AmbientColorPreset = AmbientColorPreset.SMOOTH_FLOW
    private var liveActive: Boolean = false
    private var liveBright: Int = 0
    private var liveColor: Int = AmbientRhythmEngine.DEFAULT_BASE_COLOR
    private var forceSimulated: Boolean = false
    private var simPaused: Boolean = false
    private var disposed: Boolean = false

    private val signal = SignalCanvas(context)
    private val captionView = context.caption("", 14f, context.colorOf(R.color.ambient_chamber_on_surface))

    init {
        setWillNotDraw(false)
        isBaselineAligned = false
        orientation = if (compact) HORIZONTAL else VERTICAL
        minimumHeight = context.toolPx(if (compact) 144f else 252f)
        val copy = if (compact) context.cardColumn() else this
        copy.addView(header)
        val caption = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.toolPx(17f), context.toolPx(8f), context.toolPx(17f), context.toolPx(14f))
            addView(android.widget.ImageView(context).apply {
                setImageDrawable(Glyph.MUSIC.drawable(context, context.colorOf(R.color.ambient_chamber_on_surface), 18))
            }, LayoutParams(-2, -2).apply { marginEnd = context.toolPx(6f) })
            addView(captionView)
        }
        signal.isFocusable = true
        signal.attachPressFeedback(0.988f)
        signal.setOnClickListener {
            if (disposed) return@setOnClickListener
            if (liveActive) forceSimulated = !forceSimulated else simPaused = !simPaused
            logAction("ambient", "preview", "live=$liveActive simulated=$forceSimulated paused=$simPaused",
                DiagnosticResult.SUCCESS)
            syncCaptionAndCanvas()
        }
        if (compact) {
            copy.addView(caption)
            addView(copy, LayoutParams(0, -2, .53f))
            addView(signal, LayoutParams(0, -1, .47f))
        } else {
            addView(signal, LayoutParams(-1, context.toolPx(104f), 1f))
            addView(caption)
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
        signal.stopLoop()
    }

    private fun syncCaptionAndCanvas() {
        val mirrorLive = liveActive && liveBright > 0 && !forceSimulated
        val mode = when {
            mirrorLive -> "实时同步"
            !liveActive && simPaused -> "已暂停"
            else -> "模拟预览"
        }
        val caption = "$mode · ${colorPreset.label}"
        if (captionView.text.toString() != caption) captionView.text = caption
        val action = if (liveActive) "切换实时与模拟预览" else "暂停或继续预览"
        val description = "$caption，${effectPreset.shortSummary}，${colorPreset.shortSummary}，轻点$action"
        if (signal.contentDescription != description) signal.contentDescription = description
        signal.updateState(
            effect = effectPreset,
            color = colorPreset,
            mirrorLive = mirrorLive,
            liveBright = liveBright,
            liveColor = liveColor,
            paused = !mirrorLive && simPaused
        )
    }

    /** 波形沿用实时亮度、色号与模拟节拍，不访问录音或车机。 */
    private class SignalCanvas(context: Context) : View(context) {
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

        private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private val metricPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.colorOf(R.color.ambient_chamber_on_surface)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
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
            refreshAnimator()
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
            val shouldRun = attachedToWin && winVisible && isShown && !paused && ToolboxMotion.isMotionEnabled(context)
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
            // 给随系统字号变化的指标留出一行，避免高波峰覆盖文字。
            val baseline = h - max(4f * density, metricPaint.descent())
            val waveHeight = (baseline + metricPaint.ascent()).coerceAtLeast(0f)
            val extent = min(w * .80f, waveHeight * 2.65f)
            val step = extent / 28f
            val center = waveHeight * .5f
            val phase = elapsedSec * 3.0
            wave.strokeWidth = step * .5f
            for (i in 0 until 28) {
                val x = (w - extent) / 2 + (i + .5f) * step
                val envelope = sin((i + .5) * PI / 28.0)
                val pulse = .5 + .32 * sin(i * .64 + phase) + .18 * sin(i * 1.93 - phase)
                val level = (.07 + envelope * (.24 + b * .68) * pulse).toFloat()
                val half = min(waveHeight * .40f, extent * .16f) * level
                wave.color = hsvColor(hue, sat, 1f, (142 + 113 * level).roundToInt())
                canvas.drawLine(x, center - half, x, center + half, wave)
            }
            val name = if (mirrorLive && liveColor > 0) {
                AmbientAlbumColorExtractor.approximateColorNameForCarColor(liveColor)
            } else {
                AmbientAlbumColorExtractor.approximateColorNameForHue(hue, sat)
            }
            canvas.drawText("${(b * 100f).roundToInt()}% · $name", w / 2f, baseline, metricPaint)
        }

        private fun hsvColor(hue: Float, sat: Float, value: Float, alpha: Int): Int {
            hsvBuf[0] = ((hue % 360f) + 360f) % 360f
            hsvBuf[1] = sat.coerceIn(0f, 1f)
            hsvBuf[2] = value.coerceIn(0f, 1f)
            return Color.HSVToColor(alpha.coerceIn(0, 255), hsvBuf)
        }
    }
}
