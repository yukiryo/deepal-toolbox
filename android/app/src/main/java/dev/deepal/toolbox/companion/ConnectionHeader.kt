package dev.deepal.toolbox.companion

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import dev.deepal.toolbox.adb.RemoteSessionPhase
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.*

internal enum class LinkStage(val title: String, val glyph: Glyph, val tone: LinkTone? = null) {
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
    private val compact = resources.configuration.let { it.screenWidthDp <= 360 || it.screenHeightDp < 730 }
    private val accent = if (context.linkNight) 0xffd9ff6c.toInt() else 0xffdeff72.toInt()
    private val ink = if (context.linkNight) 0xff11254e.toInt() else 0xff10264c.toInt()
    private val status = context.caption("", 13f, ink, true).apply {
        setPadding(context.dp(10f), context.dp(5f), context.dp(10f), context.dp(5f))
        compoundDrawablePadding = context.dp(5f)
        gravity = Gravity.CENTER
    }
    private val message = context.caption("", 14f, if (context.linkNight) 0xffdce5ff.toInt() else 0xffe2eaff.toInt())
    private val art = ConnectionArtwork(context)
    private var current: LinkStage? = null

    init {
        orientation = VERTICAL
        val pad = context.dp(if (compact) 12f else 16f)
        setPadding(pad, context.dp(if (compact) 14f else 17f), pad, context.dp(if (compact) 12f else 15f))
        background = context.face(if (context.linkNight) 0xff18358d.toInt() else 0xff2549c6.toInt(),
            if (compact) 26f else 30f, if (compact) 36f else 42f)
        val brand = SpannableString("深蓝 L06").apply {
            setSpan(RelativeSizeSpan(1.19f), 3, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val stack = resources.configuration.fontScale > if (compact) 1.1f else 1.45f
        addView(LinearLayout(context).apply {
            orientation = if (stack) VERTICAL else HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            addView(context.caption(brand, if (compact) 21f else 23f, Color.WHITE, true),
                if (stack) LayoutParams(-1, -2) else LayoutParams(0, -2, 1f))
            addView(status, LayoutParams(-2, -2).apply { if (stack) topMargin = context.dp(5f) })
        }, LayoutParams(-1, -2))
        message.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(message, LayoutParams(-1, -2).apply { topMargin = context.dp(7f) })
        addView(art, LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = context.dp(6f)
        })
    }

    fun stylePrimary(button: MaterialButton, glyph: Glyph) {
        val busy = glyph == Glyph.DISMISS
        button.apply {
            val foreground = if (busy) LinkTone.BUSY.ink else ink
            backgroundTintList = ColorStateList.valueOf(if (busy) LinkTone.BUSY.pill else accent)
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
        val stage = state.linkStage()
        val copy = if (stage == LinkStage.OFFLINE && state.message.isBlank() && state.session.message.isBlank())
            "手机与车机需连接同一 Wi-Fi 或热点" else detail.message
        if (message.text != copy) message.text = copy
        if (current == stage) return
        current = stage
        val tone = stage.tone ?: if (context.linkNight) LinkTone.NIGHT else LinkTone.DAY
        art.bind(tone, stage.glyph)
        status.background = context.face(tone.pill, 30f)
        status.setTextColor(tone.ink)
        status.text = stage.title
        val badge = if (stage == LinkStage.OFFLINE) Glyph.LINK else stage.glyph
        status.setCompoundDrawablesRelativeWithIntrinsicBounds(badge.drawable(context, tone.ink, 16), null, null, null)
        ToolboxDiagnostics.event("companion_ui", "connection_header", DiagnosticResult.SUCCESS, "stage=$stage")
    }
}
