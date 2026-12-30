package dev.deepal.toolbox.companion

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.appcompat.widget.Toolbar
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.ui.home.CarHomeLayout
import dev.deepal.toolbox.ui.home.HomeActions
import dev.deepal.toolbox.ui.home.buildCarHomeView
import java.text.NumberFormat

internal class CarPreviewScreen(
    private val context: Context,
    private val preview: CompanionPreviewPolicy,
    private val exit: () -> Unit
) {
    private val toolbar = MaterialToolbar(context)
    private lateinit var toolbarExitButton: MaterialButton
    private lateinit var root: CoordinatorLayout
    private var disposed = false
    private var activeSnackbar: Snackbar? = null
    private val feedbackCallback = object : Snackbar.Callback() {
        override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
            if (activeSnackbar === transientBottomBar) activeSnackbar = null
        }
    }
    private val page = FrameLayout(context)
    private val ink = context.colorOf(R.color.tool_ink)
    private val muted = context.colorOf(R.color.tool_muted)

    fun createView(): CoordinatorLayout {
        val shell = context.column(0)
        toolbarExitButton = context.toolButton("退出预览", Glyph.BACK, ButtonStyle.TONAL, ::exitPreview).apply {
            icon = null
            textSize = 14f
            minimumHeight = context.toolPx(48f)
            cornerRadius = context.toolPx(24f)
            setPadding(context.toolPx(16f), context.toolPx(6f), context.toolPx(16f), context.toolPx(6f))
            contentDescription = "退出预览"
            visibility = View.GONE
        }
        toolbar.apply {
            title = "车机界面预览"
            minimumHeight = context.toolPx(if (context.phoneCompact) 55f else 62f)
            setContentInsetsRelative(context.phoneInset, context.phoneInset)
            setTitleTextColor(ink)
            setSubtitleTextColor(muted)
            navigationIcon = Glyph.BACK.drawable(context, ink)
            setNavigationOnClickListener { back() }
            addView(toolbarExitButton, Toolbar.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = context.phoneInset
            })
        }
        shell.addView(toolbar, fillWrap())
        shell.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
        root = CoordinatorLayout(context).apply {
            setBackgroundColor(context.colorOf(R.color.tool_surface))
            addView(shell, CoordinatorLayout.LayoutParams(-1, -1))
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
                val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                shell.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsetsCompat.CONSUMED
            }
            doOnAttach { ViewCompat.requestApplyInsets(it) }
        }
        render(PageDirection.NONE)
        preview.shown()
        return root
    }

    fun back() {
        if (disposed) return
        dismissFeedback()
        if (preview.goHome()) render(PageDirection.BACKWARD) else exitPreview()
    }

    private fun exitPreview() {
        if (disposed) return
        dispose()
        exit()
    }

    // 重建只释放旧界面，离线示例的生命周期仍由预览状态管理。
    fun dispose() {
        if (disposed) return
        disposed = true
        dismissFeedback()
        toolbar.setNavigationOnClickListener(null)
        if (::toolbarExitButton.isInitialized) toolbarExitButton.setOnClickListener(null)
        if (::root.isInitialized) ViewCompat.setOnApplyWindowInsetsListener(root, null)
        page.removeAllViews()
    }

    private fun dismissFeedback() {
        activeSnackbar?.removeCallback(feedbackCallback)?.dismiss()
        activeSnackbar = null
    }

    private fun showFeedback(message: String) {
        if (disposed || !::root.isInitialized) return
        dismissFeedback()
        activeSnackbar = showStyledSnackbar(root, message, duration = Snackbar.LENGTH_LONG)
            .addCallback(feedbackCallback)
    }

    private fun render(direction: PageDirection) {
        val state = preview.state ?: return
        dismissFeedback()
        val tool = state.tool
        val config = context.resources.configuration
        val columns = previewColumns(config.screenWidthDp, config.screenHeightDp, config.fontScale)
        val topBarExit = previewTopBarExit(config.screenWidthDp, config.screenHeightDp)
        val compactActions = previewCompactDetailActions(config.screenWidthDp, config.screenHeightDp, config.fontScale)
        val landscapeHome = topBarExit && tool == null
        toolbar.minimumHeight = context.toolPx(when {
            landscapeHome -> 48f
            context.phoneCompact -> 55f
            else -> 62f
        })
        toolbar.subtitle = if (landscapeHome) "仅使用示例数据，退出后清空。" else null
        toolbarExitButton.visibility = if (topBarExit) View.VISIBLE else View.GONE
        toolbar.navigationContentDescription = if (tool == null) "退出预览并清空示例" else "返回预览首页"
        val body = context.phoneColumn().apply {
            if (landscapeHome) {
                setPadding(paddingLeft, context.toolPx(4f), paddingRight, context.toolPx(10f))
            }
        }
        if (!landscapeHome) {
            val notice = context.toolNotice("仅使用示例数据，退出后清空。").apply {
                if (compactActions && tool != null) {
                    minimumHeight = context.toolPx(40f)
                    setPadding(context.toolPx(14f), context.toolPx(8f), context.toolPx(14f), context.toolPx(8f))
                }
            }
            body.phoneItem(notice)
        }
        if (tool == null) {
            body.phoneItem(
                homeLayoutShowcase(state, config.screenWidthDp, config.screenHeightDp, config.fontScale, landscapeHome),
                if (landscapeHome) context.toolPx(8f) else context.phoneGap
            )
            body.phoneItem(directory(state, columns))
        } else {
            body.phoneItem(detail(tool, state, compactActions))
        }
        if (!topBarExit) {
            body.phoneItem(context.toolButton("退出预览", Glyph.BACK, ButtonStyle.TONAL, ::exitPreview).apply {
                icon = null
                textSize = 16f
            })
        }
        val maxWidth = when {
            tool == null && columns == 2 -> 1040
            compactActions -> 680
            else -> 600
        }
        page.transitionPage(context.scroll(body, maxWidth), direction, animate = direction != PageDirection.NONE)
    }

    private fun openTool(tool: PreviewTool) {
        if (disposed) return
        preview.open(tool)
        render(PageDirection.FORWARD)
    }

    private fun homeLayoutShowcase(
        state: CompanionPreviewState,
        widthDp: Int,
        heightDp: Int,
        fontScale: Float,
        landscapeCompact: Boolean
    ): LinearLayout {
        val container = context.column(0)
        val previewHost = FrameLayout(context).apply {
            // 同心外框：34dp 外圆角 - 8dp 内边距 = 26dp，确保完整包容内部车机主页主卡圆角而不顶撞。
            background = context.face(context.colorOf(R.color.home_m3e_surface), 34f)
            val pad = context.toolPx(8f)
            setPadding(pad, pad, pad, pad)
        }
        val chips = mutableMapOf<CarHomeLayout, MaterialTextView>()

        fun paintChips(current: CarHomeLayout) {
            val primary = context.colorOf(R.color.home_m3e_primary)
            val onPrimary = context.colorOf(R.color.home_m3e_on_primary)
            val container = context.colorOf(R.color.tool_container_surface)
            val entries = CarHomeLayout.entries
            entries.forEachIndexed { idx, layout ->
                val chip = chips[layout] ?: return@forEachIndexed
                val active = layout == current
                chip.isSelected = active
                val startR = if (active || idx == 0) 999f else 10f
                val endR = if (active || idx == entries.lastIndex) 999f else 10f
                chip.background = context.face(if (active) primary else container, startR, endR, endR, startR)
                chip.updateTapShape()
                chip.setTextColor(if (active) onPrimary else muted)
                chip.contentDescription = "${layout.title}，${if (active) "当前预览" else "点击切换"}"
            }
        }

        fun mountHome(current: CompanionPreviewState) {
            previewHost.removeAllViews()
            val spec = previewCarHomeCanvasSpec(widthDp, heightDp, fontScale)
            val overviewState = buildPreviewOverviewState(current)
            val homeView = buildCarHomeView(
                context = context,
                layout = current.homeLayout,
                state = overviewState,
                columns = spec.useColumns,
                narrow = spec.narrow,
                unit = spec.unit,
                actions = HomeActions(
                    openAbout = {
                        showFeedback("当前预览「${current.homeLayout.title}」 · 示例执行方式：本机 ADB")
                    },
                    openTool = { id, _ ->
                        val target = when (id) {
                            "auto-scale" -> PreviewTool.APP_SCALING
                            "force-landscape" -> PreviewTool.LANDSCAPE_LOCK
                            "hud-lyrics" -> PreviewTool.MEDIA_ENHANCEMENT
                            "split-apk" -> PreviewTool.MODIFY_APK
                            "adb-install" -> PreviewTool.INSTALL_APK
                            "background-boot" -> PreviewTool.BACKGROUND_BOOT
                            else -> null
                        }
                        if (target != null) openTool(target)
                    }
                )
            )
            val heightPx = spec.homeHeightDp?.let { context.toolPx(it) } ?: WRAP_CONTENT
            previewHost.addView(homeView, FrameLayout.LayoutParams(MATCH_PARENT, heightPx))
        }

        val switcherRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            CarHomeLayout.entries.forEachIndexed { idx, layout ->
                val chip = context.caption(layout.title, 13f, ink, bold = true).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    minimumHeight = context.toolPx(48f)
                    setPadding(context.toolPx(13f), 0, context.toolPx(13f), 0)
                    tap(999f) {
                        if (disposed) return@tap
                        preview.setHomeLayout(layout)
                        val updated = preview.state ?: return@tap
                        paintChips(updated.homeLayout)
                        mountHome(updated)
                        showFeedback("已切换预览样式：${layout.title}（退出后清空）")
                    }
                }
                chips[layout] = chip
                addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    if (idx > 0) marginStart = context.toolPx(3f)
                })
            }
        }
        val switcherScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(context.toolPx(24f))
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(switcherRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        paintChips(state.homeLayout)
        mountHome(state)

        container.addView(switcherScroll, fillWrap())
        container.addView(previewHost, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = context.toolPx(if (landscapeCompact) 6f else 10f)
        })
        return container
    }

    private fun directory(state: CompanionPreviewState, columns: Int): LinearLayout {
        if (columns == 1) {
            return context.column(0).apply {
                PreviewTool.entries.forEach { tool ->
                    val item = tool.item()
                    val done = tool in state.completed
                    val title = context.caption(item.title, 16f, ink, true)
                    val summary = if (done) context.caption("示例已完成", 14f, muted) else null
                    context.addToolRow(this, title, summary, item.icon, last = tool == PreviewTool.entries.last()) {
                        openTool(tool)
                    }.apply {
                        val horizontal = context.toolPx(14f)
                        setPadding(horizontal, paddingTop, horizontal, paddingBottom)
                        if (done) minimumHeight = context.toolPx(69f)
                    }
                }
            }
        }
        val pairs = PreviewTool.entries.chunked(columns)
        return context.column(0).apply {
            pairs.forEachIndexed { rowIndex, rowTools ->
                val first = rowIndex == 0
                val last = rowIndex == pairs.lastIndex
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    isBaselineAligned = false
                }
                val rowHeight = context.toolPx(previewCatalogRowHeightDp(state.completed, rowTools).toFloat())
                row.minimumHeight = rowHeight
                rowTools.forEachIndexed { colIndex, tool ->
                    val item = tool.item()
                    val done = tool in state.completed
                    val title = context.caption(item.title, 16f, ink, true)
                    val summary = if (done) context.caption("示例已完成", 14f, muted) else null
                    val tile = context.buildToolRow(title, summary, item.icon, first = first, last = last) {
                        openTool(tool)
                    }.apply {
                        val horizontal = context.toolPx(14f)
                        setPadding(horizontal, paddingTop, horizontal, paddingBottom)
                        minimumHeight = rowHeight
                    }
                    row.addView(tile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (colIndex > 0) marginStart = context.dp(14f)
                    })
                }
                addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (!first) topMargin = context.toolPx(4f)
                })
            }
        }
    }

    private fun detail(tool: PreviewTool, state: CompanionPreviewState, compactActions: Boolean) = context.column(0).apply {
        val item = tool.item()
        val gap = context.toolPx(if (compactActions) 10f else 12f)
        val padH = context.toolPx(if (compactActions) 16f else 18f)
        val padV = context.toolPx(if (compactActions) 14f else 16f)
        setPadding(padH, padV, padH, padV)
        background = context.face(context.colorOf(R.color.tool_panel), 32f)
        addView(context.caption(item.title, 21f, ink, true).apply {
            minimumHeight = context.toolPx(27f)
        }, fillWrap())
        val example = context.column(0).apply { visibility = if (tool in state.tried) View.VISIBLE else View.GONE }
        val result = context.caption("", 14f, muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        lateinit var trial: MaterialButton
        fun showResult() {
            val current = preview.state ?: return
            val done = tool in current.completed
            trial.text = if (done) "示例已完成" else "试用示例"
            result.text = when {
                !done -> "示例已更改，点按「试用示例」更新结果。"
                tool == PreviewTool.MODIFY_APK -> "修改演示完成"
                tool == PreviewTool.INSTALL_APK -> "安装演示完成"
                else -> "仅在预览中生效，不会更改手机或车机。"
            }
        }
        trial = context.toolButton("试用示例", Glyph.OK, ButtonStyle.FILLED) {
            val current = preview.state ?: return@toolButton
            if (disposed || current.tool != tool) return@toolButton
            if (tool in current.completed) {
                preview.notifyCompletedReclick(tool)?.let { feedback ->
                    result.text = feedback
                    showFeedback(feedback)
                }
                return@toolButton
            }
            preview.runExample(tool)
            beginSmoothLayoutChange(220L)
            example.visibility = View.VISIBLE
            showResult()
        }.apply {
            textSize = if (compactActions) 15f else 16f
            minimumHeight = context.toolPx(48f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val backHome = context.toolButton("返回预览首页", Glyph.BACK, ButtonStyle.TONAL) {
            if (preview.state?.tool == tool) back()
        }.apply {
            textSize = if (compactActions) 15f else 16f
            minimumHeight = context.toolPx(48f)
        }
        if (compactActions) {
            val actions = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
                addView(trial, LinearLayout.LayoutParams(0, -2, 1f))
                addView(backHome, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginStart = context.toolPx(10f)
                })
            }
            phoneItem(actions, gap)
        } else {
            phoneItem(trial, gap)
            phoneItem(backHome, gap)
        }
        phoneItem(example, gap)
        example.phoneItem(context.caption(item.sample, 16f, ink, true), gap)
        if (tool == PreviewTool.APP_SCALING) {
            val percentage = NumberFormat.getPercentInstance()
            val label = context.caption(percentage.format(state.scalePercent / 100.0), 16f, ink)
            example.phoneItem(label, gap)
            example.addView(Slider(context).apply {
                contentDescription = "示例应用缩放比例"
                val primary = ColorStateList.valueOf(context.colorOf(R.color.tool_primary))
                trackActiveTintList = primary
                thumbTintList = primary
                haloTintList = primary.withAlpha(32)
                trackInactiveTintList = ColorStateList.valueOf(context.colorOf(R.color.tool_high))
                valueFrom = 25f
                valueTo = 200f
                stepSize = 1f
                value = state.scalePercent.toFloat()
                setLabelFormatter { percentage.format(it / 100.0) }
                addOnChangeListener { _, value, fromUser ->
                    if (fromUser && !disposed) {
                        preview.setScale(value.toInt())
                        label.text = percentage.format(value / 100.0)
                        showResult()
                    }
                }
            }, LinearLayout.LayoutParams(-1, context.dp(56f)))
        }
        val options = PreviewOption.entries.filter { it.tool == tool }
        if (options.isNotEmpty()) {
            val group = context.column(0)
            options.forEach { option ->
                context.addToolSwitch(group, option.label, option in state.enabled, last = option == options.last()) { enabled ->
                    if (disposed) return@addToolSwitch
                    preview.setOption(option, enabled)
                    showResult()
                }
            }
            example.phoneItem(group, gap)
        }
        if (tool in state.tried) showResult()
        example.phoneItem(result, gap)
    }

    private fun fillWrap() = LinearLayout.LayoutParams(-1, -2)

    private data class Item(val title: String, val icon: Glyph, val sample: String)

    private fun PreviewTool.item() = when (this) {
        PreviewTool.APP_SCALING -> Item("应用自动缩放", Glyph.SCALE, "地图助手")
        PreviewTool.LANDSCAPE_LOCK -> Item("强制锁定横屏", Glyph.WIDE, "选择横屏应用")
        PreviewTool.MEDIA_ENHANCEMENT -> Item("媒体增强", Glyph.MUSIC, "星河漫游 · 示例歌手")
        PreviewTool.MODIFY_APK -> Item("修改 APK", Glyph.EDIT, "旅行助手.apk")
        PreviewTool.INSTALL_APK -> Item("安装 APK", Glyph.INSTALL, "地图助手.apk")
        PreviewTool.BACKGROUND_BOOT -> Item("后台与开机", Glyph.BOOT, "运行与恢复")
    }
}
