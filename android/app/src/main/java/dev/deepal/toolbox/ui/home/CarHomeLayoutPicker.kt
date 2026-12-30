package dev.deepal.toolbox.ui.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils.TruncateAt
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.ui.ConditionalScrollView
import dev.deepal.toolbox.ui.Glyph
import dev.deepal.toolbox.ui.caption
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.face
import dev.deepal.toolbox.ui.tap
import dev.deepal.toolbox.ui.toolPx

/**
 * 关于页「车机主页样式」可视化直选卡片组：
 * - 不弹对话框，直接在分组卡片内呈现 4 套布局的纯平结构缩略图
 * - 标题行整宽留给主标题（仅选中态行尾显示紧凑勾选图标），避免 L06 默认规格下标题截断
 * - 就地更新圆角底色与勾选态并锁住父级 ScrollView 滚动位置，切换时不跳回顶部
 */
internal class CarHomeLayoutPicker(
    private val activity: MainActivity,
    private val singleColumn: Boolean = false
) : LinearLayout(activity.uiContext) {
    private val uiContext = activity.uiContext
    private var selected: CarHomeLayout = ToolboxPreferences.getCarHomeLayout(activity)
    private val subtitleView: MaterialTextView
    private val cardRefs = mutableMapOf<CarHomeLayout, CardSlot>()

    private data class CardSlot(
        val root: LinearLayout,
        val bg: GradientDrawable,
        val title: MaterialTextView,
        val subtitle: MaterialTextView,
        val check: ImageView
    )

    init {
        orientation = VERTICAL
        setTag(R.id.deepal_motion_reveal_item, true)
        background = uiContext.face(uiContext.colorOf(R.color.tool_panel), 32f)
        val pad = uiContext.toolPx(12f)
        setPadding(pad, uiContext.toolPx(14f), pad, pad)

        // Header row
        val header = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(uiContext.toolPx(4f), 0, uiContext.toolPx(4f), 0)
            addView(
                dev.deepal.toolbox.ui.ToolIconPlate(uiContext, Glyph.HOME, active = true),
                LayoutParams(uiContext.toolPx(40f), uiContext.toolPx(40f)).apply {
                    marginEnd = uiContext.toolPx(12f)
                }
            )
            addView(
                uiContext.caption("车机主页样式", 16f, uiContext.colorOf(R.color.tool_ink), bold = true),
                LayoutParams(0, WRAP_CONTENT, 1f)
            )
        }
        subtitleView = uiContext.caption(selected.title, 13f, uiContext.colorOf(R.color.tool_primary), bold = true)
        header.addView(subtitleView, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = uiContext.toolPx(8f)
        })
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        addView(
            uiContext.caption("点击即可切换，返回「总览」立即生效。", 13f, uiContext.colorOf(R.color.tool_muted)).apply {
                setPadding(uiContext.toolPx(4f), 0, uiContext.toolPx(4f), 0)
            },
            LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = uiContext.toolPx(6f)
                bottomMargin = uiContext.toolPx(12f)
            }
        )

        val compact = singleColumn || uiContext.resources.configuration.fontScale >= 1.35f
        val perRow = if (compact) 1 else 2
        val gap = uiContext.toolPx(10f)
        CarHomeLayout.entries.chunked(perRow).forEachIndexed { rowIndex, rowItems ->
            val row = LinearLayout(uiContext).apply {
                orientation = HORIZONTAL
                isBaselineAligned = false
            }
            rowItems.forEachIndexed { colIndex, layout ->
                val card = buildOptionCard(layout)
                row.addView(
                    card,
                    LayoutParams(0, MATCH_PARENT, 1f).apply {
                        if (colIndex > 0) marginStart = gap
                    }
                )
            }
            addView(
                row,
                LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (rowIndex > 0) topMargin = gap
                }
            )
        }
        refreshSelectionVisuals()
    }

    private fun buildOptionCard(layout: CarHomeLayout): LinearLayout {
        val cardBg = uiContext.face(uiContext.colorOf(R.color.tool_low), 18f)
        val titleView = uiContext.caption(layout.title, 13.5f, uiContext.colorOf(R.color.tool_ink), bold = true).apply {
            maxLines = 1
            ellipsize = TruncateAt.END
        }
        val checkView = ImageView(uiContext).apply {
            scaleType = ImageView.ScaleType.CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(Glyph.OK.drawable(uiContext, uiContext.colorOf(R.color.tool_on_container), 15))
        }
        val subView = uiContext.caption(layout.subtitle, 12f, uiContext.colorOf(R.color.tool_muted)).apply {
            maxLines = 2
            ellipsize = TruncateAt.END
        }

        val thumbFrame = FrameLayout(uiContext).apply {
            addView(CarHomeLayoutThumbnailView(uiContext, layout), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (layout == CarHomeLayout.DEFAULT) {
                val defaultTag = uiContext.caption("默认", 10.5f, uiContext.colorOf(R.color.home_m3e_on_primary), bold = true).apply {
                    gravity = Gravity.CENTER
                    letterSpacing = 0f
                    background = uiContext.face(uiContext.colorOf(R.color.home_m3e_primary), 999f)
                    setPadding(uiContext.toolPx(6f), uiContext.toolPx(2f), uiContext.toolPx(6f), uiContext.toolPx(2f))
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(
                    defaultTag,
                    FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                        topMargin = uiContext.toolPx(5f)
                        marginEnd = uiContext.toolPx(5f)
                    }
                )
            }
        }

        val card = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            background = cardBg
            val p = uiContext.toolPx(9f)
            setPadding(p, p, p, uiContext.toolPx(10f))
            addView(thumbFrame, LayoutParams(MATCH_PARENT, uiContext.toolPx(72f)))
            val titleRow = LinearLayout(uiContext).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(titleView, LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginEnd = uiContext.toolPx(4f)
                })
                addView(checkView, LayoutParams(uiContext.toolPx(16f), uiContext.toolPx(16f)))
            }
            addView(titleRow, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = uiContext.toolPx(9f)
            })
            addView(subView, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = uiContext.toolPx(3f)
            })
            tap(18f) { selectLayout(layout) }
        }
        cardRefs[layout] = CardSlot(card, cardBg, titleView, subView, checkView)
        return card
    }

    private fun findAncestorScrollView(): ScrollView? {
        var current = parent
        while (current is View) {
            if (current is ScrollView) return current
            current = current.parent
        }
        return null
    }

    private fun selectLayout(next: CarHomeLayout) {
        val scroller = findAncestorScrollView()
        (scroller as? ConditionalScrollView)?.lockScrollPosition(durationMs = 1_000L)
        val changed = next != selected
        selected = next
        val saved = ToolboxPreferences.setCarHomeLayout(activity, next)
        ToolboxDiagnostics.event(
            "display",
            "car_home_layout",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "car_home_layout=${next.key} changed=$changed saved=$saved"
        )
        refreshSelectionVisuals()
        if (saved) {
            activity.showMessage("车机主页已切换为「${next.title}」，返回总览生效")
        } else {
            activity.showMessage("主页样式保存未完成，请重试")
        }
    }

    private fun refreshSelectionVisuals() {
        if (subtitleView.text?.toString() != selected.title) {
            subtitleView.text = selected.title
        }
        val container = uiContext.colorOf(R.color.tool_container)
        val onContainer = uiContext.colorOf(R.color.tool_on_container)
        val low = uiContext.colorOf(R.color.tool_low)
        val ink = uiContext.colorOf(R.color.tool_ink)
        val muted = uiContext.colorOf(R.color.tool_muted)

        cardRefs.forEach { (layout, slot) ->
            val isChosen = layout == selected
            slot.root.isSelected = isChosen
            slot.bg.setColor(if (isChosen) container else low)
            slot.bg.setStroke(0, android.graphics.Color.TRANSPARENT)
            slot.root.invalidate()
            slot.title.setTextColor(if (isChosen) onContainer else ink)
            slot.subtitle.setTextColor(if (isChosen) onContainer else muted)
            slot.subtitle.alpha = if (isChosen) 0.85f else 1f
            // 使用 INVISIBLE 保持标题行尺寸恒定，既不挤压标题也不触发 ScrollView 跳顶重排。
            slot.check.visibility = if (isChosen) VISIBLE else INVISIBLE
            slot.root.contentDescription =
                "${layout.title}，${layout.subtitle}，${if (isChosen) "已选中" else "未选中"}"
        }
    }
}

/** 纯平 M3E 布局结构缩略图（零渐变、零阴影、复用真实 home_m3e_* 色板）。 */
internal class CarHomeLayoutThumbnailView(
    context: Context,
    private val layout: CarHomeLayout
) : View(context) {
    private val p = HomePalette(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private val path = Path()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 同心公式：外卡 18dp - 内边距 9dp = 9dp，确保缩略图四角与选项卡严格同心。
        val outerR = context.toolPx(9f).toFloat()
        paint.color = p.surface
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, outerR, outerR, paint)

        val pad = h * 0.085f
        val left = pad
        val top = pad
        val cw = w - pad * 2f
        val ch = h - pad * 2f
        val gap = h * 0.055f

        when (layout) {
            CarHomeLayout.TILE_DECK -> drawTileDeck(canvas, left, top, cw, ch, gap)
            CarHomeLayout.VEHICLE_STAGE -> drawVehicleStage(canvas, left, top, cw, ch, gap)
            CarHomeLayout.EDITORIAL_BENTO -> drawEditorialBento(canvas, left, top, cw, ch, gap)
            CarHomeLayout.CLASSIC_EXPRESSIVE -> drawClassicExpressive(canvas, left, top, cw, ch, gap)
        }
    }

    private fun drawBlock(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float, color: Int) {
        paint.color = color
        rect.set(x, y, x + w, y + h)
        canvas.drawRoundRect(rect, r, r, paint)
    }

    private fun drawTileDeck(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, gap: Float) {
        val col1W = (w - gap * 2f) * 0.29f
        val col2W = (w - gap * 2f) * 0.34f
        val col3W = w - gap * 2f - col1W - col2W

        // Col 1: blue hero + cookie + bottom pill
        val heroH = (h - gap) * 0.80f
        drawBlock(canvas, x, y, col1W, heroH, h * 0.13f, p.primary)
        val cookieSize = minOf(col1W * 0.62f, heroH * 0.56f)
        rect.set(
            x + (col1W - cookieSize) * 0.5f,
            y + (heroH - cookieSize) * 0.48f,
            x + (col1W + cookieSize) * 0.5f,
            y + (heroH + cookieSize) * 0.48f
        )
        HomeExpressiveGeometry.buildScallopPath(
            path,
            HomeExpressiveGeometry.COOKIE_9_LOBES,
            HomeExpressiveGeometry.COOKIE_9_AMPLITUDE,
            HomeExpressiveGeometry.COOKIE_9_PHASE,
            rect
        )
        paint.color = p.cookieBg
        canvas.drawPath(path, paint)
        drawBlock(canvas, x, y + heroH + gap, col1W, h - heroH - gap, h * 0.5f, p.secondaryContainer)

        // Col 2: 4 segmented slices
        val c2X = x + col1W + gap
        val sGap = gap * 0.45f
        val sliceH = (h - sGap * 3f) / 4f
        for (i in 0 until 4) {
            val sy = y + i * (sliceH + sGap)
            drawBlock(canvas, c2X, sy, col2W, sliceH, h * 0.07f, if (i < 2) p.primaryContainer else p.surfaceLowest)
        }

        // Col 3: 2x2 morphing tiles + bottom tertiary boot card
        val c3X = c2X + col2W + gap
        val gridH = (h - gap) * 0.66f
        val tGap = gap * 0.7f
        val tw = (col3W - tGap) * 0.5f
        val th = (gridH - tGap) * 0.5f
        val activeFlags = listOf(true, false, true, true)
        activeFlags.forEachIndexed { idx, on ->
            val tx = c3X + (idx % 2) * (tw + tGap)
            val ty = y + (idx / 2) * (th + tGap)
            drawBlock(
                canvas, tx, ty, tw, th,
                if (on) minOf(tw, th) * 0.38f else minOf(tw, th) * 0.18f,
                if (on) p.primaryContainer else p.surfaceLowest
            )
        }
        drawBlock(canvas, c3X, y + gridH + gap, col3W, h - gridH - gap, h * 0.11f, p.tertiaryContainer)
    }

    private fun drawVehicleStage(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, gap: Float) {
        val leftW = (w - gap) * 0.43f
        val rightW = w - gap - leftW

        // Left: blue stage with arch + car silhouette + 2 dock cards
        val stageH = (h - gap) * 0.74f
        drawBlock(canvas, x, y, leftW, stageH, h * 0.15f, p.primary)
        // Flat arch
        val archW = leftW * 0.74f
        val archH = stageH * 0.58f
        drawBlock(canvas, x + (leftW - archW) * 0.5f, y + stageH - archH, archW, archH, archW * 0.48f, p.primaryTone)
        // Minimal L06 front car block
        val carW = leftW * 0.56f
        val carH = stageH * 0.28f
        drawBlock(canvas, x + (leftW - carW) * 0.5f, y + stageH * 0.44f, carW, carH, carH * 0.35f, p.primaryContainer)
        // Bottom 2 docks
        val dockY = y + stageH + gap
        val dockH = h - stageH - gap
        val dockW = (leftW - gap * 0.8f) * 0.5f
        drawBlock(canvas, x, dockY, dockW, dockH, h * 0.11f, p.tertiaryContainer)
        drawBlock(canvas, x + dockW + gap * 0.8f, dockY, dockW, dockH, h * 0.11f, p.secondaryContainer)

        // Right: 2x2 pills + 4 vertical capsules
        val rx = x + leftW + gap
        val topH = (h - gap) * 0.48f
        val tGap = gap * 0.7f
        val aw = (rightW - tGap) * 0.5f
        val ah = (topH - tGap) * 0.5f
        for (i in 0 until 4) {
            val on = i < 2
            drawBlock(
                canvas,
                rx + (i % 2) * (aw + tGap),
                y + (i / 2) * (ah + tGap),
                aw, ah,
                if (on) ah * 0.5f else ah * 0.25f,
                if (on) p.primaryContainer else p.surfaceLowest
            )
        }
        val medY = y + topH + gap
        val medH = h - topH - gap
        val mw = (rightW - tGap * 3f) / 4f
        listOf(true, false, true, true).forEachIndexed { idx, on ->
            drawBlock(
                canvas,
                rx + idx * (mw + tGap),
                medY,
                mw,
                medH,
                if (on) mw * 0.48f else mw * 0.22f,
                if (on) p.tertiaryContainer else p.surfaceLowest
            )
        }
    }

    private fun drawEditorialBento(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, gap: Float) {
        val topH = (h - gap * 2f) * 0.23f
        val midH = (h - gap * 2f) * 0.52f
        val botH = h - gap * 2f - topH - midH

        // Top: pale brand card + dark full pill
        val brandW = (w - gap) * 0.68f
        drawBlock(canvas, x, y, brandW, topH, h * 0.12f, p.primaryContainer)
        val cloverS = topH * 0.64f
        drawBlock(canvas, x + topH * 0.2f, y + (topH - cloverS) * 0.5f, cloverS, cloverS, cloverS * 0.35f, p.cloverBg)
        drawBlock(canvas, x + brandW + gap, y, w - brandW - gap, topH, topH * 0.5f, p.primary)

        // Mid: 50/50
        val midY = y + topH + gap
        val halfW = (w - gap) * 0.5f
        val sGap = gap * 0.45f
        val adaptH = (midH - sGap) * 0.5f
        drawBlock(canvas, x, midY, halfW, adaptH, h * 0.09f, p.secondaryContainer)
        drawBlock(canvas, x, midY + adaptH + sGap, halfW, adaptH, h * 0.09f, p.secondaryContainer)

        val mx = x + halfW + gap
        val mGap = gap * 0.6f
        val mw = (halfW - mGap) * 0.5f
        val mh = (midH - mGap) * 0.5f
        listOf(true, false, true, true).forEachIndexed { idx, on ->
            drawBlock(
                canvas,
                mx + (idx % 2) * (mw + mGap),
                midY + (idx / 2) * (mh + mGap),
                mw, mh,
                if (on) mh * 0.5f else mh * 0.24f,
                if (on) p.tertiaryContainer else p.surfaceLowest
            )
        }

        // Bottom: 50/50
        val botY = midY + midH + gap
        val apkW = (halfW - sGap) * 0.5f
        drawBlock(canvas, x, botY, apkW, botH, h * 0.09f, p.surfaceLowest)
        drawBlock(canvas, x + apkW + sGap, botY, apkW, botH, h * 0.09f, p.surfaceLowest)
        drawBlock(canvas, mx, botY, halfW, botH, h * 0.11f, p.surfaceLowest)
        val chipW = halfW * 0.24f
        val chipH = botH * 0.45f
        drawBlock(canvas, mx + halfW - chipW * 2.3f, botY + (botH - chipH) * 0.5f, chipW, chipH, chipH * 0.5f, p.liveContainer)
        drawBlock(canvas, mx + halfW - chipW * 1.15f, botY + (botH - chipH) * 0.5f, chipW, chipH, chipH * 0.5f, p.liveContainer)
    }

    private fun drawClassicExpressive(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, gap: Float) {
        val topH = (h - gap) * 0.76f
        val botH = h - topH - gap
        val leftW = (w - gap) * 0.51f
        val rightW = w - gap - leftW

        // Top-left blue hero with 2 inner bars
        drawBlock(canvas, x, y, leftW, topH, h * 0.13f, p.primary)
        val inPad = leftW * 0.08f
        val barH = topH * 0.24f
        val barW = leftW - inPad * 2f
        drawBlock(canvas, x + inPad, y + topH - barH * 2f - inPad * 1.4f, barW, barH, h * 0.06f, p.surfaceLowest)
        drawBlock(canvas, x + inPad, y + topH - barH - inPad, barW, barH, h * 0.06f, p.primaryContainer)

        // Top-right media + boot
        val rx = x + leftW + gap
        val medH = (topH - gap) * 0.65f
        drawBlock(canvas, rx, y, rightW, medH, h * 0.13f, p.tertiaryContainer)
        val mPad = rightW * 0.08f
        val mGap = gap * 0.55f
        val tw = (rightW - mPad * 2f - mGap) * 0.5f
        val th = (medH * 0.56f - mGap) * 0.5f
        val gridY = y + medH * 0.34f
        listOf(true, false, true, true).forEachIndexed { idx, on ->
            drawBlock(
                canvas,
                rx + mPad + (idx % 2) * (tw + mGap),
                gridY + (idx / 2) * (th + mGap),
                tw, th,
                if (on) th * 0.5f else th * 0.24f,
                if (on) p.tertiaryActive else p.surfaceLowest
            )
        }
        drawBlock(canvas, rx, y + medH + gap, rightW, topH - medH - gap, h * 0.11f, p.secondaryContainer)

        // Bottom 3-piece connected segmented row
        val botY = y + topH + gap
        val sGap = gap * 0.45f
        val bw = (w - sGap * 2f) / 3f
        drawBlock(canvas, x, botY, bw, botH, h * 0.09f, p.surfaceLowest)
        drawBlock(canvas, x + bw + sGap, botY, bw, botH, h * 0.05f, p.surfaceLowest)
        drawBlock(canvas, x + (bw + sGap) * 2f, botY, bw, botH, h * 0.09f, p.primaryContainer)
    }
}
