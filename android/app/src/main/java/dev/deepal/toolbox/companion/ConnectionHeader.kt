package dev.deepal.toolbox.companion

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import dev.deepal.toolbox.R
import dev.deepal.toolbox.adb.RemoteSessionPhase
import dev.deepal.toolbox.companion.CompanionUiPolicy.Primary
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.*

internal enum class LinkStage(val title: String, val glyph: Glyph, val tone: LinkTone = LinkTone.IDLE) {
    OFFLINE("未连接", Glyph.WIFI),
    SCANNING("搜索中", Glyph.SEARCH, LinkTone.BUSY),
    FOUND("发现车机", Glyph.CAR),
    EMPTY("未发现", Glyph.ALERT, LinkTone.WARNING),
    CONNECTING("正在连接", Glyph.CLOCK, LinkTone.BUSY),
    RECONNECTING("正在重连", Glyph.RETRY, LinkTone.BUSY),
    ONLINE("已连接", Glyph.OK, LinkTone.CONNECTED),
    ERROR("连接异常", Glyph.ALERT, LinkTone.WARNING),
    DISCONNECTING("正在断开", Glyph.CLOCK, LinkTone.BUSY)
}

internal fun CompanionState.linkStage(): LinkStage = when {
    action == CompanionAction.SCAN -> LinkStage.SCANNING
    action == CompanionAction.DISCONNECT -> LinkStage.DISCONNECTING
    session.phase == RemoteSessionPhase.RECONNECTING -> LinkStage.RECONNECTING
    session.phase == RemoteSessionPhase.CONNECTING || action == CompanionAction.CONNECT -> LinkStage.CONNECTING
    session.connected -> LinkStage.ONLINE
    session.phase == RemoteSessionPhase.ERROR && session.message.isNotBlank() -> LinkStage.ERROR
    candidates.isNotEmpty() -> LinkStage.FOUND
    connectionHint.isNotBlank() -> LinkStage.EMPTY
    else -> LinkStage.OFFLINE
}

internal class ConnectionHeader(context: Context) : LinearLayout(context) {
    private val compact = context.phoneCompact
    private val big = resources.configuration.fontScale > 1.3f
    private val accent = context.colorOf(R.color.companion_hero_accent)
    private val ink = context.colorOf(R.color.companion_hero_on_accent)
    private val statusFace = context.face(context.colorOf(LinkTone.IDLE.pill), 30f)
    private var statusColor: ValueAnimator? = null
    private var primaryColor: ValueAnimator? = null
    private val status = context.caption("", if (big) 12f else 13f, ink, true).apply {
        background = statusFace
        setPadding(context.dp(10f), context.dp(5f), context.dp(10f), context.dp(5f))
        compoundDrawablePadding = context.dp(5f)
        gravity = Gravity.CENTER
    }
    private val message = context.caption("", 14f, context.colorOf(R.color.companion_hero_detail))
    private val art = ConnectionArtwork(context)
    private var current: LinkStage? = null
    private var currentAction: Primary? = null
    private val primary = context.button("", ButtonStyle.FILLED) { }


    init {
        orientation = VERTICAL
        val pad = context.dp(if (compact) 12f else 16f)
        setPadding(pad, context.dp(if (compact) 14f else 17f), pad, context.dp(if (compact) 12f else 15f))
        background = context.face(context.colorOf(R.color.companion_hero_surface),
            if (compact) 26f else 30f, if (compact) 36f else 42f)
        val brand = SpannableString("深蓝 L06").apply {
            setSpan(RelativeSizeSpan(1.19f), 3, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val stack = resources.configuration.fontScale > if (compact) 1.15f else 1.45f
        addView(LinearLayout(context).apply {
            orientation = if (stack) VERTICAL else HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            addView(context.caption(brand, if (!big) 23f else if (compact) 17f else 18.5f, context.colorOf(R.color.companion_hero_on_surface), true),
                if (stack) LayoutParams(-1, -2) else LayoutParams(0, -2, 1f))
            addView(status, LayoutParams(-2, -2).apply { if (stack) topMargin = context.dp(5f) })
        }, LayoutParams(-1, -2).apply {
            marginStart = context.toolPx(3f)
            marginEnd = marginStart
        })
        message.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(message, LayoutParams(-1, -2).apply {
            topMargin = context.toolPx(7f)
            marginStart = context.toolPx(3f)
            marginEnd = marginStart
        })
        addView(art, LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = context.toolPx(if (big && compact) 4f else 6f)
        })
        addView(primary, LayoutParams(-1, -2).apply { topMargin = context.toolPx(if (big && compact) 7f else 9f) })
    }

    fun onPrimary(action: (Primary) -> Unit) {
        primary.setOnClickListener { currentAction?.let(action) }
    }

    private fun transitionColor(from: Int?, to: Int, paint: (Int) -> Unit): ValueAnimator? {
        if (from == null || from == to || !isLaidOut || !isShown || !ToolboxMotion.isMotionEnabled(context)) {
            paint(to)
            return null
        }
        return ValueAnimator.ofObject(ArgbEvaluator(), from, to).apply {
            duration = 200L
            interpolator = ToolboxMotion.STANDARD
            addUpdateListener { paint(it.animatedValue as Int) }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        statusColor?.end()
        primaryColor?.end()
        statusColor = null
        primaryColor = null
        super.onDetachedFromWindow()
    }

    private fun stylePrimary(key: Primary) {
        if (key == currentAction) return
        currentAction = key
        val (label, glyph) = when (key) {
            Primary.SEARCH -> "搜索当前网络" to Glyph.SEARCH
            Primary.RESCAN -> "重新搜索" to Glyph.RETRY
            Primary.CONNECT -> "连接车机" to Glyph.LINK
            Primary.CHOOSE -> "选择车机" to Glyph.CAR
            Primary.RETRY -> "重试连接" to Glyph.RETRY
            Primary.INSTALL -> "去安装应用" to Glyph.INSTALL
            Primary.CANCEL_SCAN -> "取消搜索" to Glyph.DISMISS
            Primary.CANCEL -> "取消并断开" to Glyph.DISMISS
            Primary.LEAVING -> "正在断开" to Glyph.LINK
        }
        val busy = glyph == Glyph.DISMISS || key == Primary.LEAVING
        primary.apply {
            text = label
            textSize = 16f
            includeFontPadding = false
            letterSpacing = 0f
            iconSize = context.toolPx(23f)
            iconPadding = context.toolPx(9f)
            val foreground = if (busy) context.colorOf(LinkTone.BUSY.ink) else ink
            primaryColor?.cancel()
            val target = if (busy) context.colorOf(LinkTone.BUSY.pill) else accent
            primaryColor = transitionColor(backgroundTintList?.defaultColor, target) {
                backgroundTintList = ColorStateList.valueOf(it)
            }
            setTextColor(foreground)
            icon = glyph.drawable(context, foreground, 23)
            iconTint = ColorStateList.valueOf(foreground)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            insetTop = 0
            insetBottom = 0
            minHeight = context.dp(50f)
            minimumHeight = minHeight
            cornerRadius = context.dp(32f)
            setPadding(context.dp(12f), context.dp(10f), context.dp(12f), context.dp(10f))
        }
    }

    fun bind(state: CompanionState, detail: CompanionStatus) {
        stylePrimary(CompanionUiPolicy.primary(state))
        primary.setToolAvailable(currentAction != Primary.LEAVING && !state.quickInstall.busy)
        val stage = state.linkStage()
        val copy = if (stage == LinkStage.OFFLINE && state.message.isBlank() && state.session.message.isBlank())
            "手机与车机需连接同一 Wi-Fi 或热点" else detail.message
        message.setTextAnimated(copy)
        if (current == stage) return
        current = stage
        val tone = stage.tone
        val statusInk = context.colorOf(tone.ink)
        art.bind(tone, stage.glyph)
        statusColor?.cancel()
        statusColor = transitionColor(statusFace.color?.defaultColor, context.colorOf(tone.pill)) {
            statusFace.setColor(it)
        }
        status.setTextColor(statusInk)
        status.text = stage.title
        val badge = if (stage == LinkStage.OFFLINE) Glyph.LINK else stage.glyph
        status.setCompoundDrawablesRelativeWithIntrinsicBounds(if (big) null else badge.drawable(context, statusInk, 16), null, null, null)
        ToolboxDiagnostics.event("companion_ui", "connection_header", DiagnosticResult.SUCCESS, "stage=$stage")
    }
}
