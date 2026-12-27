package dev.deepal.toolbox.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import androidx.transition.ChangeBounds
import androidx.transition.Fade
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToLong

enum class PageDirection {
    FORWARD,
    BACKWARD,
    LATERAL,
    NONE
}

object MotionPolicy {
    const val DURATION_PRESS_DOWN_MS = 100L
    const val DURATION_PRESS_UP_MS = 220L
    const val DURATION_MICRO_MS = 160L
    const val DURATION_SHORT_MS = 220L
    const val DURATION_MEDIUM_MS = 280L
    const val DURATION_PAGE_EXIT_MS = 160L
    const val DURATION_PAGE_ENTER_MS = 300L
    const val DURATION_SIDEBAR_MS = 280L
    const val DURATION_THEME_REVEAL_MS = 420L
    const val DURATION_THEME_ICON_MS = 280L
    const val STAGGER_STEP_MS = 26L
    const val MAX_STAGGER_ITEMS = 8
    const val MAX_STAGGER_DELAY_MS = 190L

    fun resolvePageDirection(fromDestination: Int?, toDestination: Int, homeDestination: Int): PageDirection {
        if (fromDestination == null || fromDestination == toDestination) return PageDirection.NONE
        return when {
            fromDestination == homeDestination -> PageDirection.FORWARD
            toDestination == homeDestination -> PageDirection.BACKWARD
            else -> PageDirection.LATERAL
        }
    }

    fun effectiveDuration(baseMs: Long, animatorScale: Float): Long {
        if (baseMs <= 0L || animatorScale <= 0f || animatorScale.isNaN()) return 0L
        return (baseMs * animatorScale).roundToLong().coerceAtLeast(1L)
    }

    fun staggerDelayMs(index: Int, motionEnabled: Boolean): Long {
        if (!motionEnabled || index <= 0) return 0L
        return (index.coerceAtMost(MAX_STAGGER_ITEMS) * STAGGER_STEP_MS).coerceAtMost(MAX_STAGGER_DELAY_MS)
    }

    fun shouldAnimateTransition(
        containerReady: Boolean,
        stateChanged: Boolean,
        motionEnabled: Boolean
    ): Boolean = containerReady && stateChanged && motionEnabled

    fun formatScaleLabel(animatorScale: Float): String {
        if (animatorScale.isNaN() || animatorScale < 0f) return "unknown"
        return String.format(Locale.ROOT, "%.2fx", animatorScale)
    }

    fun drawerParallaxOffsetPx(
        drawerWidthPx: Float,
        slideOffset: Float,
        motionEnabled: Boolean
    ): Float {
        if (!motionEnabled || drawerWidthPx <= 0f || slideOffset.isNaN()) return 0f
        val clamped = slideOffset.coerceIn(0f, 1f)
        return drawerWidthPx * clamped * 0.08f
    }

    fun shouldCoalescePendingText(
        hasPending: Boolean,
        nowMs: Long,
        deadlineMs: Long
    ): Boolean = hasPending && deadlineMs > 0L && nowMs < deadlineMs

    fun shouldAllowSidebarScroll(contentHeightPx: Int, viewportHeightPx: Int): Boolean =
        viewportHeightPx > 0 && contentHeightPx > viewportHeightPx

    fun circularRevealMaxRadius(widthPx: Int, heightPx: Int, centerX: Float, centerY: Float): Float {
        if (widthPx <= 0 || heightPx <= 0) return 0f
        val maxDx = max(abs(centerX), abs(widthPx.toFloat() - centerX))
        val maxDy = max(abs(centerY), abs(heightPx.toFloat() - centerY))
        return hypot(maxDx, maxDy)
    }
}

object ToolboxMotion {
    val EMPHASIZED_DECELERATE: Interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
    val EMPHASIZED_ACCELERATE: Interpolator = PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f)
    val STANDARD: Interpolator = PathInterpolator(0.2f, 0.0f, 0.0f, 1.0f)
    val SPRING_RELEASE: Interpolator = PathInterpolator(0.18f, 1.12f, 0.32f, 1.0f)
    val THEME_REVEAL: Interpolator = PathInterpolator(0.32f, 0.0f, 0.18f, 1.0f)

    @Volatile
    private var lastLoggedProfile: String? = null

    fun animatorDurationScale(context: Context): Float = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }.getOrDefault(1f)

    fun isMotionEnabled(context: Context): Boolean = runCatching {
        ValueAnimator.areAnimatorsEnabled() && animatorDurationScale(context) > 0f
    }.getOrDefault(true)

    fun logProfileOnce(context: Context) {
        val enabled = isMotionEnabled(context)
        val scale = animatorDurationScale(context)
        val profile = "enabled=$enabled,scale=${MotionPolicy.formatScaleLabel(scale)}"
        if (lastLoggedProfile == profile) return
        lastLoggedProfile = profile
        ToolboxDiagnostics.event(
            "motion",
            "profile",
            DiagnosticResult.SUCCESS,
            "界面动效配置就绪；启用=$enabled，系统倍率=${MotionPolicy.formatScaleLabel(scale)}"
        )
    }
}

fun View.markMotionRoot() {
    setTag(R.id.deepal_motion_root, true)
}

fun View.findMotionRoot(): ViewGroup? {
    var cursor = parent
    var fallback: ViewGroup? = parent as? ViewGroup
    var depth = 0
    while (cursor is ViewGroup && depth < 10) {
        if (cursor.getTag(R.id.deepal_motion_root) == true) {
            return cursor
        }
        fallback = cursor
        cursor = cursor.parent
        depth++
    }
    return fallback
}

fun ViewGroup.beginSmoothLayoutChange(
    durationMs: Long = MotionPolicy.DURATION_MEDIUM_MS,
    emphasizeExit: Boolean = false
) {
    if (!isAttachedToWindow || !isLaidOut || !ToolboxMotion.isMotionEnabled(context)) return
    runCatching {
        val transition = TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            addTransition(
                ChangeBounds().apply {
                    duration = durationMs
                    interpolator = if (emphasizeExit) {
                        ToolboxMotion.EMPHASIZED_ACCELERATE
                    } else {
                        ToolboxMotion.EMPHASIZED_DECELERATE
                    }
                }
            )
            addTransition(
                Fade(Fade.OUT).apply {
                    duration = (durationMs * 0.55f).roundToLong().coerceAtLeast(100L)
                    interpolator = ToolboxMotion.EMPHASIZED_ACCELERATE
                }
            )
            addTransition(
                Fade(Fade.IN).apply {
                    startDelay = 24L
                    duration = (durationMs * 0.85f).roundToLong().coerceAtLeast(140L)
                    interpolator = ToolboxMotion.EMPHASIZED_DECELERATE
                }
            )
        }
        TransitionManager.beginDelayedTransition(this, transition)
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain("motion", "layout_transition", "布局过渡动画回退为即时更新", error)
    }
}

fun View.setVisibilityAnimated(visible: Boolean, transitionRoot: ViewGroup? = null) {
    val target = if (visible) View.VISIBLE else View.GONE
    if (visibility == target) return
    val root = transitionRoot ?: findMotionRoot()
    root?.beginSmoothLayoutChange(emphasizeExit = !visible)
    visibility = target
}

@SuppressLint("ClickableViewAccessibility")
fun View.attachPressFeedback(pressedScale: Float = 0.972f) {
    if (getTag(R.id.deepal_motion_press_attached) == true) return
    setTag(R.id.deepal_motion_press_attached, true)
    val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    var isPressedVisual = false
    setOnTouchListener { target, event ->
        if (!target.isEnabled || !ToolboxMotion.isMotionEnabled(target.context)) {
            if (isPressedVisual) {
                isPressedVisual = false
                target.animate().cancel()
                target.alpha = 1f
                target.translationY = 0f
                target.scaleX = 1f
                target.scaleY = 1f
            }
            return@setOnTouchListener false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isPressedVisual = true
                target.animate().cancel()
                target.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(pressedScale)
                    .scaleY(pressedScale)
                    .setDuration(MotionPolicy.DURATION_PRESS_DOWN_MS)
                    .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                    .start()
            }
            MotionEvent.ACTION_MOVE -> {
                if (isPressedVisual &&
                    (event.x < -touchSlop || event.y < -touchSlop ||
                        event.x > target.width + touchSlop || event.y > target.height + touchSlop)
                ) {
                    isPressedVisual = false
                    target.animate().cancel()
                    target.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(MotionPolicy.DURATION_MICRO_MS)
                        .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                        .start()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (isPressedVisual) {
                    isPressedVisual = false
                    target.animate().cancel()
                    target.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(MotionPolicy.DURATION_PRESS_UP_MS)
                        .setInterpolator(ToolboxMotion.SPRING_RELEASE)
                        .start()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (isPressedVisual) {
                    isPressedVisual = false
                    target.animate().cancel()
                    target.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(MotionPolicy.DURATION_MICRO_MS)
                        .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                        .start()
                }
            }
        }
        false
    }
}

fun FrameLayout.transitionPage(
    incoming: View,
    direction: PageDirection,
    animate: Boolean = true
) {
    val params = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT
    )
    // 快速切回时同一页面可能还在执行上一次离场动画。
    incoming.animate().cancel()
    incoming.setTag(R.id.deepal_motion_exiting, false)
    incoming.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    (incoming.parent as? ViewGroup)?.removeView(incoming)

    val staleExiting = mutableListOf<View>()
    var outgoing: View? = null
    for (index in 0 until childCount) {
        val child = getChildAt(index)
        if (child === incoming) continue
        if (child.getTag(R.id.deepal_motion_exiting) == true) {
            staleExiting.add(child)
        } else {
            outgoing?.let { staleExiting.add(it) }
            outgoing = child
        }
    }
    staleExiting.forEach { stale ->
        stale.animate().cancel()
        removeView(stale)
    }

    val motionEnabled = ToolboxMotion.isMotionEnabled(context)
    if (!animate || !motionEnabled || outgoing == null || !isLaidOut || direction == PageDirection.NONE) {
        outgoing?.let {
            it.animate().cancel()
            removeView(it)
        }
        incoming.animate().cancel()
        incoming.alpha = 1f
        incoming.translationX = 0f
        incoming.translationY = 0f
        incoming.scaleX = 1f
        incoming.scaleY = 1f
        addView(incoming, params)
        if (animate && motionEnabled) {
            incoming.fadeInShort()
        }
        return
    }

    runCatching {
        val departing = outgoing
        departing.setTag(R.id.deepal_motion_exiting, true)
        departing.isClickable = false
        departing.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        departing.animate().cancel()

        incoming.setTag(R.id.deepal_motion_exiting, false)
        incoming.animate().cancel()
        addView(incoming, params)

        val slideInPx = context.dp(22f).toFloat()
        val slideOutPx = context.dp(18f).toFloat()
        val verticalLiftPx = context.dp(12f).toFloat()

        when (direction) {
            PageDirection.FORWARD -> {
                departing.animate()
                    .alpha(0f)
                    .translationX(-slideOutPx)
                    .scaleX(0.985f)
                    .scaleY(0.985f)
                    .setDuration(MotionPolicy.DURATION_PAGE_EXIT_MS)
                    .setInterpolator(ToolboxMotion.EMPHASIZED_ACCELERATE)
                    .withEndAction { if (departing.getTag(R.id.deepal_motion_exiting) == true) removeView(departing) }
                    .start()

                incoming.alpha = 0f
                incoming.translationX = slideInPx
                incoming.translationY = 0f
                incoming.scaleX = 0.988f
                incoming.scaleY = 0.988f
                incoming.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(MotionPolicy.DURATION_PAGE_ENTER_MS)
                    .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                    .start()
            }
            PageDirection.BACKWARD -> {
                departing.animate()
                    .alpha(0f)
                    .translationX(slideInPx)
                    .scaleX(0.985f)
                    .scaleY(0.985f)
                    .setDuration(MotionPolicy.DURATION_PAGE_EXIT_MS)
                    .setInterpolator(ToolboxMotion.EMPHASIZED_ACCELERATE)
                    .withEndAction { if (departing.getTag(R.id.deepal_motion_exiting) == true) removeView(departing) }
                    .start()

                incoming.alpha = 0f
                incoming.translationX = -slideOutPx
                incoming.translationY = 0f
                incoming.scaleX = 0.988f
                incoming.scaleY = 0.988f
                incoming.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(MotionPolicy.DURATION_MEDIUM_MS)
                    .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                    .start()
            }
            PageDirection.LATERAL -> {
                departing.animate()
                    .alpha(0f)
                    .scaleX(0.985f)
                    .scaleY(0.985f)
                    .setDuration(140L)
                    .setInterpolator(ToolboxMotion.EMPHASIZED_ACCELERATE)
                    .withEndAction { if (departing.getTag(R.id.deepal_motion_exiting) == true) removeView(departing) }
                    .start()

                incoming.alpha = 0f
                incoming.translationX = 0f
                incoming.translationY = verticalLiftPx
                incoming.scaleX = 0.988f
                incoming.scaleY = 0.988f
                incoming.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(32L)
                    .setDuration(260L)
                    .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                    .start()
            }
            PageDirection.NONE -> Unit
        }
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain("motion", "page_transition", "页面切换动画异常，已回退即时切换", error)
        removeAllViews()
        incoming.alpha = 1f
        incoming.translationX = 0f
        incoming.translationY = 0f
        incoming.scaleX = 1f
        incoming.scaleY = 1f
        addView(incoming, params)
    }
}

fun View.staggerRevealPageContent(startDelayMs: Long = 24L, liftDp: Float = 10f) {
    if (!ToolboxMotion.isMotionEnabled(context)) return
    val targets = mutableListOf<View>()
    collectRevealCards(this, targets, maxDepth = 7)
    if (targets.isEmpty()) return
    val liftPx = context.dp(liftDp).toFloat()
    targets.take(MotionPolicy.MAX_STAGGER_ITEMS).forEachIndexed { index, cardView ->
        val delay = startDelayMs + MotionPolicy.staggerDelayMs(index, motionEnabled = true)
        cardView.animate().cancel()
        cardView.alpha = 0f
        cardView.translationY = liftPx
        cardView.scaleX = 0.988f
        cardView.scaleY = 0.988f
        cardView.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(delay)
            .setDuration(260L)
            .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
            .start()
    }
}

private fun collectRevealCards(node: View, out: MutableList<View>, maxDepth: Int) {
    if (node.visibility != View.VISIBLE || maxDepth < 0 || out.size >= MotionPolicy.MAX_STAGGER_ITEMS) return
    if (node is MaterialCardView) {
        out.add(node)
        return
    }
    if (node is ViewGroup) {
        for (index in 0 until node.childCount) {
            collectRevealCards(node.getChildAt(index), out, maxDepth - 1)
            if (out.size >= MotionPolicy.MAX_STAGGER_ITEMS) return
        }
    }
}

fun MaterialTextView.setTextAnimated(newText: CharSequence, slideDp: Float = 0f) {
    val pending = getTag(R.id.deepal_motion_pending_text) as? CharSequence
    val currentLogical = pending ?: text
    if (currentLogical?.toString() == newText.toString()) return

    val canAnimate = MotionPolicy.shouldAnimateTransition(
        containerReady = isAttachedToWindow && isLaidOut,
        stateChanged = true,
        motionEnabled = ToolboxMotion.isMotionEnabled(context)
    )
    if (!canAnimate) {
        setTextImmediate(newText)
        return
    }

    val nowMs = SystemClock.uptimeMillis()
    val deadlineMs = (getTag(R.id.deepal_motion_text_deadline) as? Long) ?: 0L
    if (MotionPolicy.shouldCoalescePendingText(pending != null, nowMs, deadlineMs)) {
        setTag(R.id.deepal_motion_pending_text, newText)
        return
    }

    setTag(R.id.deepal_motion_pending_text, newText)
    setTag(R.id.deepal_motion_text_deadline, nowMs + 95L)
    val slidePx = if (slideDp == 0f) 0f else context.dp(slideDp).toFloat()
    animate().cancel()
    animate()
        .alpha(0f)
        .translationY(-slidePx * 0.35f)
        .setDuration(85L)
        .setInterpolator(ToolboxMotion.EMPHASIZED_ACCELERATE)
        .withEndAction {
            val latest = (getTag(R.id.deepal_motion_pending_text) as? CharSequence) ?: newText
            setTag(R.id.deepal_motion_pending_text, null)
            setTag(R.id.deepal_motion_text_deadline, null)
            text = latest
            if (!isAttachedToWindow) {
                alpha = 1f
                translationY = 0f
                return@withEndAction
            }
            translationY = slidePx
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(200L)
                .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                .start()
        }
        .start()
}

fun MaterialTextView.setTextImmediate(newText: CharSequence) {
    setTag(R.id.deepal_motion_pending_text, null)
    setTag(R.id.deepal_motion_text_deadline, null)
    animate().cancel()
    alpha = 1f
    translationY = 0f
    if (text?.toString() != newText.toString()) {
        text = newText
    }
}

fun MaterialToolbar.setTitleAnimated(newTitle: CharSequence) {
    val previousTitle = title?.toString().orEmpty()
    val targetTitle = newTitle.toString()
    if (previousTitle == targetTitle) return
    title = newTitle
    if (!isAttachedToWindow || !isLaidOut || !ToolboxMotion.isMotionEnabled(context)) return
    val titleView = (0 until childCount)
        .map { getChildAt(it) }
        .filterIsInstance<TextView>()
        .firstOrNull { it.text?.toString() == targetTitle }
        ?: return
    titleView.animate().cancel()
    titleView.alpha = 0f
    titleView.translationY = context.dp(6f).toFloat()
    titleView.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(MotionPolicy.DURATION_SHORT_MS)
        .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
        .start()
}

fun View.crossfadeIn(durationMs: Long = MotionPolicy.DURATION_MICRO_MS, fromScale: Float = 0.9f) {
    visibility = View.VISIBLE
    if (!ToolboxMotion.isMotionEnabled(context)) {
        alpha = 1f
        scaleX = 1f
        scaleY = 1f
        return
    }
    animate().cancel()
    alpha = 0f
    scaleX = fromScale
    scaleY = fromScale
    animate()
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setDuration(durationMs)
        .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
        .start()
}

fun View.pulseSubtle(peakScale: Float = 1.07f) {
    if (!isAttachedToWindow || !isLaidOut || !ToolboxMotion.isMotionEnabled(context)) return
    animate().cancel()
    animate()
        .scaleX(peakScale)
        .scaleY(peakScale)
        .setDuration(85L)
        .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
        .withEndAction {
            if (!isAttachedToWindow) {
                scaleX = 1f
                scaleY = 1f
                return@withEndAction
            }
            animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(170L)
                .setInterpolator(ToolboxMotion.SPRING_RELEASE)
                .start()
        }
        .start()
}

fun View.fadeAlphaTo(targetAlpha: Float, durationMs: Long = MotionPolicy.DURATION_MICRO_MS) {
    val clamped = targetAlpha.coerceIn(0f, 1f)
    if (!isAttachedToWindow || !isLaidOut || !ToolboxMotion.isMotionEnabled(context)) {
        animate().cancel()
        alpha = clamped
        return
    }
    animate().cancel()
    animate()
        .alpha(clamped)
        .setDuration(durationMs)
        .setInterpolator(ToolboxMotion.STANDARD)
        .start()
}
