package dev.deepal.toolbox.companion

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.slider.Slider
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.*
import java.text.NumberFormat

internal class CarPreviewScreen(
    private val context: Context,
    private val preview: CompanionPreviewPolicy,
    private val exit: () -> Unit
) {
    private val toolbar = MaterialToolbar(context)
    private val page = FrameLayout(context)

    fun createView(): CoordinatorLayout {
        val shell = context.column(0)
        toolbar.apply {
            title = "车机界面预览"
            minimumHeight = context.dp(56f)
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            navigationIcon?.setTint(context.colorOf(R.color.deepal_on_surface))
            setNavigationOnClickListener { back() }
        }
        shell.addView(toolbar, fillWrap())
        shell.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
        render(PageDirection.NONE)
        preview.shown()
        return CoordinatorLayout(context).apply {
            setBackgroundColor(context.colorOf(R.color.deepal_surface))
            addView(shell, CoordinatorLayout.LayoutParams(-1, -1))
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
                val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                shell.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsetsCompat.CONSUMED
            }
            doOnAttach { ViewCompat.requestApplyInsets(it) }
        }
    }

    fun back() {
        if (preview.goHome()) render(PageDirection.BACKWARD) else exit()
    }

    private fun render(direction: PageDirection) {
        val state = preview.state ?: return
        val tool = state.tool
        val config = context.resources.configuration
        val wide = tool == null && previewColumns(config.screenWidthDp, config.screenHeightDp, config.fontScale) == 2
        toolbar.navigationContentDescription = if (tool == null) "退出预览并清空示例" else "返回预览首页"
        val body = context.column(0).apply {
            val inset = context.dp(16f)
            setPadding(inset, context.dp(12f), inset, context.dp(24f))
        }
        if (tool == null) {
            body.addView(context.text("仅使用示例数据，退出后清空。", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
                background = context.face(context.colorOf(R.color.overview_track), 16f)
                setPadding(context.dp(12f), context.dp(10f), context.dp(12f), context.dp(10f))
            }, fillWrap())
            context.addSpace(body, 12)
            val rows = tools.entries.chunked(if (wide) 2 else 1)
            rows.forEachIndexed { index, group ->
                if (index > 0) context.addSpace(body, 3)
                val row = LinearLayout(context)
                group.forEach { (destination, item) ->
                    val tile = compactToolRow(item, index == 0, index == rows.lastIndex) {
                        preview.open(destination)
                        render(PageDirection.FORWARD)
                    }
                    row.addView(tile, LinearLayout.LayoutParams(0, -1, 1f).apply {
                        if (row.childCount > 0) marginStart = context.dp(14f)
                    })
                }
                body.addView(row, fillWrap())
            }
        } else {
            body.addView(toolHeader(tools.getValue(tool)), fillWrap())
            context.addSpace(body, 12)
            body.addView(context.card(sample(tool, state)), fillWrap())
            context.addSpace(body, 14)
            body.addView(context.text("仅在预览中生效，不会更改手机或车机。", TextStyles.BodyMedium), fillWrap())
        }
        context.addSpace(body, 16)
        body.addView(context.button("退出预览", ButtonStyle.TONAL, exit), fillWrap())
        page.transitionPage(context.scroll(body, if (wide) 1040 else 600), direction, animate = direction != PageDirection.NONE)
    }

    private fun toolHeader(item: Tool) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        val inset = context.dp(16f)
        setPadding(inset, inset, inset, inset)
        addView(context.iconPlate(item.icon))
        val labels = context.column(0).apply {
            addView(context.text(item.title, TextStyles.TitleMedium))
            context.addSpace(this, 3)
            addView(context.text(item.summary, TextStyles.BodyMedium))
        }
        addView(labels, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = inset })
    }

    private fun compactToolRow(item: Tool, first: Boolean, last: Boolean, onClick: () -> Unit) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        val inset = context.dp(12f)
        setPadding(inset, context.dp(8f), inset, context.dp(8f))
        val top = if (first) 18f else 5f
        val bottom = if (last) 18f else 5f
        background = context.face(context.colorOf(R.color.overview_sheet), top, top, bottom, bottom)
        val accent = context.colorOf(R.color.overview_primary)
        addView(ImageView(context).apply {
            setImageResource(item.icon)
            setColorFilter(accent)
        }, LinearLayout.LayoutParams(context.dp(22f), context.dp(22f)))
        addView(context.caption(item.title, 16f, context.colorOf(R.color.overview_ink), true),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = inset; marginEnd = context.dp(6f) })
        addView(ImageView(context).apply {
            setImageDrawable(Glyph.NEXT.drawable(context, accent, 20))
        }, LinearLayout.LayoutParams(context.dp(24f), context.dp(24f)))
        tap(onClick)
    }

    private fun sample(tool: PreviewTool, state: CompanionPreviewState) = context.column(18).apply {
        val title = when (tool) {
            PreviewTool.MODIFY_APK -> "旅行助手.apk"
            PreviewTool.APP_SCALING -> "地图助手"
            PreviewTool.LANDSCAPE_LOCK -> "选择横屏应用"
            PreviewTool.MEDIA_ENHANCEMENT -> "星河漫游 · 示例歌手"
            PreviewTool.INSTALL_APK -> "地图助手.apk"
            PreviewTool.BACKGROUND_BOOT -> "运行与恢复"
        }
        context.addCardHeader(this, title, titleAppearance = TextStyles.TitleMedium)
        context.addSpace(this, 8)
        val result = context.text("", TextStyles.BodyMedium, TextTone.ACCENT).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        PreviewOption.entries.filter { it.tool == tool }.forEach { option ->
            addView(context.materialSwitch(option.label, option in state.enabled) { enabled ->
                preview.setOption(option, enabled)
                result.text = if (enabled) "示例已开启" else "示例已关闭"
            }, fillWrap())
        }
        when (tool) {
            PreviewTool.APP_SCALING -> {
                val percentage = NumberFormat.getPercentInstance()
                val label = context.text(percentage.format(state.scalePercent / 100.0), TextStyles.BodyLarge)
                addView(label, fillWrap())
                addView(Slider(context).apply {
                    contentDescription = "示例应用缩放比例"
                    valueFrom = 25f
                    valueTo = 200f
                    stepSize = 1f
                    value = state.scalePercent.toFloat()
                    setLabelFormatter { percentage.format(it / 100.0) }
                    addOnChangeListener { _, value, fromUser ->
                        if (fromUser) {
                            preview.setScale(value.toInt())
                            label.text = percentage.format(value / 100.0)
                        }
                    }
                }, LinearLayout.LayoutParams(-1, context.dp(56f)))
            }
            PreviewTool.INSTALL_APK, PreviewTool.MODIFY_APK -> {
                val install = tool == PreviewTool.INSTALL_APK
                val completion = if (install) "安装演示完成" else "修改演示完成"
                if (tool in state.completed) result.text = completion
                addView(context.button(if (install) "模拟安装" else "模拟修改") {
                    preview.runExample(tool)
                    result.text = completion
                }, fillWrap())
            }
            else -> Unit
        }
        if (tool != PreviewTool.APP_SCALING) addView(result, fillWrap())
    }

    private fun fillWrap() = LinearLayout.LayoutParams(-1, -2)

    private data class Tool(val title: String, val summary: String, val icon: Int)

    private companion object {
        val tools = mapOf(
            PreviewTool.APP_SCALING to Tool("应用自动缩放", "为不同应用设置缩放比例", R.drawable.ic_text_size),
            PreviewTool.LANDSCAPE_LOCK to Tool("强制锁定横屏", "让指定应用以横屏打开", R.drawable.ic_landscape),
            PreviewTool.MEDIA_ENHANCEMENT to Tool("媒体增强", "歌词、媒体卡片与氛围灯", R.drawable.ic_hud_lyrics),
            PreviewTool.MODIFY_APK to Tool("修改 APK", "添加分屏兼容或应用内 DPI 调节", R.drawable.ic_split),
            PreviewTool.INSTALL_APK to Tool("安装 APK", "在车机上安装应用", R.drawable.ic_adb_install),
            PreviewTool.BACKGROUND_BOOT to Tool("后台与开机", "保持运行，开机后恢复功能", R.drawable.ic_background)
        )
    }
}
