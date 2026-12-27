package dev.deepal.toolbox.ui

import android.content.Context
import android.graphics.*
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.layout.PanePolicy
import kotlin.math.roundToInt

/** 所有数字和状态线都取自同一份只读快照。空间不足时按阅读顺序纵向滚动。 */
internal class OverviewView(
    context: Context, private val state: OverviewState, private val quick: View?,
    private val about: () -> Unit, private val open: (String, MediaTab?) -> Unit
) : ScrollView(context) {
    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var lastSize = 0L
    private var columns = false
    private var narrow = false
    private var unit = 1f
    private val gap get() = px(8)
    private fun px(dp: Int) = (dp * unit * resources.displayMetrics.density).roundToInt()
    private fun color(id: Int) = context.getColor(id)
    private val ink = color(R.color.overview_ink)
    private val navy = color(R.color.overview_navy)
    private val warm = color(R.color.overview_warm)
    private val blue = color(R.color.overview_blue)
    private val lime = color(R.color.overview_lime)
    private fun row(vertical: Boolean = false) = LinearLayout(context).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
    }
    private fun LinearLayout.put(child: View, weight: Float = 0f, space: Int = 0, fill: Boolean = false) {
        val vertical = orientation == LinearLayout.VERTICAL
        val w = if (vertical) MATCH_PARENT else if (weight > 0f) 0 else WRAP_CONTENT
        addView(child, LinearLayout.LayoutParams(w, if (fill && !vertical) MATCH_PARENT else WRAP_CONTENT, weight).apply {
            if (vertical) topMargin = space else marginStart = space
        })
    }

    init {
        isFillViewport = true
        addView(root, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val key = (w.toLong() shl 32) or h.toLong()
        if (key != lastSize && w > 0 && h > 0) {
            lastSize = key
            val width = w / resources.displayMetrics.density
            val height = h / resources.displayMetrics.density
            val font = resources.configuration.fontScale
            columns = PanePolicy.overviewColumns(width, height, font)
            narrow = width < 460 * font
            unit = if (columns) minOf(height / 438f, width / 790f).coerceIn(.9f, 1.48f) else 1f
            root.removeAllViews()
            root.setPadding(px(10), 0, px(10), px(10))
            quick?.let { root.put(it) }
            val blocks = row(!columns)
            blocks.put(adapt(), if (columns) 1.105f else 0f, fill = true)
            val side = row(true)
            side.put(media(), 1.79f)
            side.put(boot(), 1f, gap)
            blocks.put(side, if (columns) 1f else 0f, gap, fill = true)
            root.put(blocks, if (columns) 2.79f else 0f, if (quick == null) 0 else gap)
            root.put(actions(), if (columns) .92f else 0f, gap)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun label(text: CharSequence, size: Float, color: Int, bold: Boolean = false) =
        context.caption(text, (size * unit).coerceAtLeast(12.5f), color, bold)

    private fun stamp(icon: Glyph, bg: Int, fg: Int, size: Int, circle: Boolean = true) =
        ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(icon.drawable(context, fg, (size * unit * .56f).roundToInt()))
            minimumWidth = px(size)
            minimumHeight = px(size)
            background = context.face(bg, size * unit * if (circle) .5f else .32f)
        }

    private fun flag(text: String, live: Boolean, media: Boolean = false) =
        label(text.removePrefix("已"), 12.5f, color(when {
            media && live -> R.color.overview_on_hot
            media -> R.color.overview_warm
            live -> R.color.overview_on_live
            else -> R.color.overview_on_off
        }), true).apply {
            gravity = Gravity.CENTER
            background = context.face(when {
                media && live -> color(R.color.overview_hot)
                media -> 0x17000000
                live -> color(R.color.overview_live)
                else -> color(R.color.overview_off)
            }, 30f)
            setPadding(px(6), px(4), px(6), px(4))
        }

    private fun adapt() = row(true).apply {
        val r = unit * 24
        background = context.face(blue, r, r * 1.9f, r, r)
        clipToOutline = true
        val brand = row().apply {
            setPadding(px(18), 0, 0, 0)
            minimumHeight = px(104)
            val identity = row(true)
            val name = SpannableString("深蓝 L06 工具箱").apply {
                setSpan(ForegroundColorSpan(lime), 3, 6, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(1.3f), 3, 6, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            identity.put(label(name, if (narrow) 20f else 27f, Color.WHITE, true))
            val count = state.count?.let { "$it 项开启" } ?: "部分状态未知"
            val summary = SpannableString("${state.backend} ${state.detection}  ·  $count").apply {
                val start = length - count.length
                if (state.count != null) {
                    setSpan(ForegroundColorSpan(lime), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(RelativeSizeSpan(1.15f), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            identity.put(label(summary, 14f, Color.WHITE), space = px(4))
            put(identity, 1.9f)
            put(BrandMark(context, state.groups), 1f, fill = true)
            tap(about)
        }
        put(brand, 1.23f)
        fun entry(id: String, title: String, text: String, enabled: Boolean?, icon: Glyph, first: Boolean) {
            val box = row().apply {
                val a = if (first) r * .76f else 5f
                val b = if (first) 5f else r * .76f
                background = context.face(color(if (first) R.color.overview_auto else R.color.overview_land), a, a, b, b)
                setPadding(px(10), px(7), px(10), px(7))
                minimumHeight = px(76)
                val live = enabled == true
                if (!narrow) put(stamp(icon, if (live) lime else color(R.color.overview_active),
                    if (live) Color.rgb(20,39,85) else navy, 46, live))
                val copy = row(true)
                copy.put(label(title, 18f, navy, true))
                copy.put(label(text, 14f, navy), space = px(3))
                if (narrow) copy.put(flag(enabled.switchLabel(), live), space = px(3))
                put(copy, 1f, if (narrow) 0 else gap)
                if (!narrow) put(flag(enabled.switchLabel(), live), space = px(3))
                put(stamp(Glyph.NEXT, Color.TRANSPARENT, navy, 26))
                tap { open(id, null) }
            }
            addView(box, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f).apply {
                setMargins(px(10), if (first) 0 else px(4), px(10), if (first) 0 else px(10))
            })
        }
        entry("auto-scale", "应用自动缩放", state.autoText, state.auto, Glyph.SCALE, true)
        entry("force-landscape", "强制锁定横屏", state.landscapeText, state.landscape, Glyph.WIDE, false)
    }

    private fun heading(icon: Glyph, title: String, detail: String) = row().apply {
        val music = icon == Glyph.MUSIC
        minimumHeight = context.dp(48f)
        if (!narrow) put(stamp(icon, color(if (music) R.color.overview_hot else R.color.overview_apricot),
            if (music) color(R.color.overview_on_hot) else warm, 34, music))
        put(label(title, 19f, warm, true), 1f, if (narrow) 0 else gap)
        put(label(detail, 13f, warm))
        put(stamp(Glyph.NEXT, Color.TRANSPARENT, warm, 24))
    }

    private fun media() = row(true).apply {
        background = context.face(color(R.color.overview_melon), 24f * unit, 38f * unit, 6f, 6f)
        setPadding(px(10), 0, px(10), px(10))
        val summary = state.mediaCount?.let { if (it == 0) "全部关闭" else "$it 项已开启" } ?: "部分状态未知"
        put(heading(Glyph.MUSIC, "媒体增强", summary).apply { tap { open("hud-lyrics", null) } }, 1f)
        val icons = listOf(Glyph.HUD, Glyph.CARD, Glyph.ISLAND, Glyph.AMBIENT)
        for (pair in MediaTab.entries.chunked(if (narrow) 1 else 2)) {
            val strip = row()
            for (tab in pair) {
                val active = state.media[tab.ordinal] == true
                val cell = row().apply {
                    val r = unit * 16
                    val bg = color(if (active) R.color.overview_highlight else R.color.overview_feature)
                    background = context.face(bg, if (tab == MediaTab.HUD) r else 5f, if (tab == MediaTab.CARD) r else 5f,
                        if (tab == MediaTab.AMBIENT) r else 5f, if (tab == MediaTab.ISLAND) r else 5f)
                    setPadding(px(6), px(4), px(6), px(4))
                    put(stamp(icons[tab.ordinal], Color.TRANSPARENT, warm, 28))
                    val text = state.mediaText(tab)
                    val copy = row(true)
                    copy.put(label(tab.label, 14f, warm, true))
                    if (text.length > 4) copy.put(label(text, 12.5f, warm))
                    put(copy, 1f, px(2))
                    if (text.length <= 4) put(flag(text, active, true))
                    tap { open("hud-lyrics", tab) }
                }
                strip.put(cell, 1f, if (strip.childCount == 0) 0 else px(4), true)
            }
            put(strip, 1f, px(4))
        }
    }

    private fun boot() = row(true).apply {
        background = context.face(color(R.color.overview_peach), 6f, 6f, 36f * unit, 24f * unit)
        setPadding(px(12), 0, px(12), px(8))
        put(heading(Glyph.BOOT, "后台与开机", state.backgroundText))
        val facts = row(narrow)
        for ((title, enabled) in listOf("保持后台" to state.background, "开机恢复" to state.boot)) {
            val line = row()
            line.put(label(title, 14f, warm, true), 1f)
            line.put(flag(enabled.switchLabel(), enabled == true))
            facts.put(line, if (narrow) 0f else 1f, if (facts.childCount == 0) 0 else gap)
        }
        put(facts)
        tap { open("background-boot", null) }
    }

    private fun actions() = row(!columns).apply {
        fun action(icon: Glyph, title: String, detail: String, bg: Int, tint: Int, fg: Int, weight: Float, onTap: () -> Unit) {
            val box = row().apply {
                val r = 24f * unit
                background = when (icon) {
                    Glyph.EDIT -> context.face(color(bg), r, 6f, 6f, r)
                    Glyph.INSTALL -> context.face(color(bg), 6f, r, r, 6f)
                    else -> context.face(color(bg), 96f).apply { setStroke(px(1), color(R.color.overview_line)) }
                }
                minimumHeight = px(76)
                setPadding(px(12), px(8), px(12), px(8))
                if (!narrow) put(stamp(icon, color(tint), color(fg), 44, icon != Glyph.EDIT))
                val copy = row(true)
                val textColor = if (icon == Glyph.INSTALL) color(R.color.overview_iris) else ink
                copy.put(label(title, 18f, textColor, true))
                copy.put(label(detail, 13.5f, textColor), space = px(3))
                put(copy, 1f, gap)
                put(stamp(Glyph.NEXT, Color.TRANSPARENT, textColor, 24))
                tap(onTap)
            }
            put(box, if (columns) weight else 0f, if (childCount == 0) 0 else gap, true)
        }
        action(Glyph.EDIT, "修改 APK", "分屏兼容 · 应用内 DPI", R.color.overview_sheet,
            R.color.overview_soft, R.color.overview_on_active, 1.14f) { open("split-apk", null) }
        action(Glyph.INSTALL, "安装 APK", "本机或其他设备", R.color.overview_ice,
            R.color.overview_violet, R.color.overview_sheet, 1f) { open("adb-install", null) }
        action(Glyph.TUNE, "执行方式", state.backend, R.color.overview_track,
            R.color.overview_primary, R.color.overview_on_primary, .86f, about)
    }
}

private class BrandMark(context: Context, val groups: List<Boolean?>) : View(context) {
    private val logo = context.getDrawable(R.drawable.ic_toolbox)!!.mutate().apply { setTint(Color.WHITE) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val plane = Path()
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.save()
        canvas.scale(w / 190, h / 120)
        fun sweep(x: Float, a: Float, b: Float, c: Float, tint: Int) {
            plane.rewind()
            plane.moveTo(x,120f)
            plane.cubicTo(a, if (x == 0f) 105f else 92f, b,30f,c,0f)
            plane.lineTo(190f,0f)
            plane.lineTo(190f,120f)
            plane.close()
            paint.color = context.getColor(tint)
            canvas.drawPath(plane, paint)
        }
        sweep(0f,53f,26f,101f,R.color.overview_edge)
        sweep(15f,65f,39f,121f,R.color.overview_plane)
        canvas.restore()
        val side = minOf(w * .77f, h * .89f)
        val x = (w * .485f - side / 2).roundToInt()
        val y = (h * .42f - side / 2).roundToInt()
        logo.setBounds(x, y, x + side.roundToInt(), y + side.roundToInt())
        logo.draw(canvas)
        groups.forEachIndexed { i, enabled ->
            val left = w * (.20f + i * .1482f)
            val r = h * if (enabled == true) .027f else .018f
            paint.color = when (enabled) {
                true -> context.getColor(R.color.overview_lime)
                false -> context.getColor(R.color.overview_idle)
                null -> Color.WHITE
            }
            canvas.drawRoundRect(left, h*.8225f-r, left+w*.1254f, h*.8225f+r, r, r, paint)
        }
    }
}
