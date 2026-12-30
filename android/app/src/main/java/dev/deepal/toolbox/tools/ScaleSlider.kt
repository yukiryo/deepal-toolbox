package dev.deepal.toolbox.tools

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.slider.Slider
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.ToolboxMotion
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object AutoScaleDetent {
    const val CAPTURE_DISTANCE = 1
    const val RELEASE_DISTANCE = 2
    val COMMON_PERCENTAGES = intArrayOf(25, 50, 100, 150, 200)

    fun normalize(value: Float): Int =
        value.roundToInt().coerceIn(25, 200)

    fun nearestCommon(percent: Int): Int {
        var nearest = COMMON_PERCENTAGES[0]
        var distance = abs(nearest - percent)
        for (index in 1 until COMMON_PERCENTAGES.size) {
            val candidate = COMMON_PERCENTAGES[index]
            val candidateDistance = abs(candidate - percent)
            if (candidateDistance < distance) {
                nearest = candidate
                distance = candidateDistance
            }
        }
        return nearest
    }

    fun crossesCommon(previousPercent: Int, currentPercent: Int): Boolean {
        if (previousPercent == currentPercent) return false
        return COMMON_PERCENTAGES.any { percent ->
            (previousPercent < percent && percent <= currentPercent) ||
                (currentPercent <= percent && percent < previousPercent)
        }
    }

    fun markerX(percent: Int, trackStart: Float, trackWidth: Float): Float =
        trackStart + trackWidth * (percent - 25) / 175f
}

data class AutoScaleDetentStep(val percent: Int, val click: Boolean)

class AutoScaleDetentState(initialPercent: Float) {
    private var lastPercent = AutoScaleDetent.normalize(initialPercent)
    private var latchedPercent: Int? = null

    fun reset(value: Float) {
        lastPercent = AutoScaleDetent.normalize(value)
        latchedPercent = null
    }

    fun advance(rawValue: Float): AutoScaleDetentStep {
        val current = AutoScaleDetent.normalize(rawValue)
        val previous = lastPercent
        lastPercent = current
        val latched = latchedPercent
        if (latched != null) {
            if (abs(current - latched) <= AutoScaleDetent.RELEASE_DISTANCE) {
                return AutoScaleDetentStep(latched, false)
            }
            latchedPercent = null
            return AutoScaleDetentStep(current, false)
        }
        val nearest = AutoScaleDetent.nearestCommon(current)
        return if (abs(current - nearest) <= AutoScaleDetent.CAPTURE_DISTANCE) {
            latchedPercent = nearest
            AutoScaleDetentStep(nearest, true)
        } else {
            AutoScaleDetentStep(current, AutoScaleDetent.crossesCommon(previous, current))
        }
    }
}

class ScaleSlider(context: Context) : Slider(context) {
    var onMarkerTapped: ((Int) -> Unit)? = null

    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markerRadius = 4f * resources.displayMetrics.density
    private val markerCoreRadius = 2.4f * resources.displayMetrics.density
    private val touchRadius = 20f * resources.displayMetrics.density
    private var markerGesture = false
    private var valueSpring: SpringAnimation? = null
    val isSnapping: Boolean get() = valueSpring != null

    init {
        markerPaint.color = ContextCompat.getColor(context, R.color.tool_primary)
        outlinePaint.color = ContextCompat.getColor(context, R.color.tool_panel)
        val primary = ColorStateList.valueOf(markerPaint.color)
        trackActiveTintList = primary
        thumbTintList = primary
        haloTintList = primary.withAlpha(32)
        trackInactiveTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.tool_high))
        markerPaint.style = Paint.Style.FILL
        outlinePaint.style = Paint.Style.FILL
    }

    fun detentFeedback(): Int =
        if (android.os.Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK
        else HapticFeedbackConstants.CLOCK_TICK

    fun animateValueTo(
        targetPercent: Int,
        onStep: ((Int) -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        val normalizedTarget = AutoScaleDetent.normalize(targetPercent.toFloat())
        val startValue = value
        val endValue = normalizedTarget.toFloat().coerceIn(valueFrom, valueTo)
        cancelSnap()
        if (!isAttachedToWindow || !isLaidOut || !ToolboxMotion.isMotionEnabled(context) || abs(startValue - endValue) < 0.5f) {
            value = endValue
            onStep?.invoke(normalizedTarget)
            onComplete?.invoke()
            return
        }
        val animation = SpringAnimation(FloatValueHolder(startValue))
        animation.spring = SpringForce(endValue).apply {
            dampingRatio = 0.72f
            stiffness = 600f
        }
        animation.setMinimumVisibleChange(0.5f)
        animation.addUpdateListener { _, position, _ ->
            // 弹簧可以越过目标，离散滑块只能接受范围内的整数。
            val snapped = AutoScaleDetent.normalize(position)
            if (value != snapped.toFloat()) {
                value = snapped.toFloat()
                onStep?.invoke(snapped)
            }
        }
        animation.addEndListener { _, canceled, _, _ ->
            if (valueSpring !== animation) return@addEndListener
            valueSpring = null
            if (!canceled && isAttachedToWindow && isEnabled) {
                value = endValue
                onStep?.invoke(normalizedTarget)
                onComplete?.invoke()
            }
        }
        valueSpring = animation
        animation.start()
    }

    fun cancelSnap() {
        valueSpring?.cancel()
        valueSpring = null
    }

    override fun onDetachedFromWindow() {
        cancelSnap()
        markerGesture = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val trackStart = trackSidePadding.toFloat()
        val trackWidth = max(0f, width - trackStart * 2f)
        if (trackWidth <= 0f) return
        val centerY = height / 2f
        markerPaint.alpha = if (isEnabled) 215 else 97
        outlinePaint.alpha = if (isEnabled) 235 else 140
        for (percent in AutoScaleDetent.COMMON_PERCENTAGES) {
            val centerX = AutoScaleDetent.markerX(percent, trackStart, trackWidth)
            canvas.drawCircle(centerX, centerY, markerRadius, outlinePaint)
            canvas.drawCircle(centerX, centerY, markerCoreRadius, markerPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) {
            markerGesture = false
            return false
        }
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) cancelSnap()
        if (markerGesture) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                markerGesture = false
            }
            return true
        }
        if (action == MotionEvent.ACTION_DOWN) {
            val marker = markerAt(event.x, event.y)
            if (marker != null) {
                markerGesture = true
                onMarkerTapped?.invoke(marker)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun markerAt(x: Float, y: Float): Int? {
        val trackStart = trackSidePadding.toFloat()
        val trackWidth = max(0f, width - trackStart * 2f)
        if (trackWidth <= 0f || abs(y - height / 2f) > touchRadius) return null
        val thumbX = AutoScaleDetent.markerX(
            AutoScaleDetent.normalize(value), trackStart, trackWidth
        )
        if (abs(x - thumbX) <= touchRadius) return null
        var nearest: Int? = null
        var best = touchRadius
        for (percent in AutoScaleDetent.COMMON_PERCENTAGES) {
            val distance = abs(x - AutoScaleDetent.markerX(percent, trackStart, trackWidth))
            if (distance <= best) {
                nearest = percent
                best = distance
            }
        }
        return nearest
    }
}
