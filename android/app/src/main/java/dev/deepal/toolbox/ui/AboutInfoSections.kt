package dev.deepal.toolbox.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.companion.CompanionRow
import dev.deepal.toolbox.companion.phoneItem
import dev.deepal.toolbox.companion.phoneCompact
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class AboutInfoSections(
    private val activity: MainActivity,
    @Suppress("UNUSED_PARAMETER") compact: Boolean,
    private val onExport: () -> Unit
) {
    private val context = activity.uiContext
    private var exportCollector: Job? = null

    private val notices = listOf(
        "本项目基于 GNU GPL-3.0 协议开源，欢迎在遵循 GPL-3.0 协议的前提下自由学习、使用、修改与分发。",
        "行车安全第一，所有应用调试与功能配置请在车辆静止并挂入 P 档时进行。",
        "卸载工具箱会清除本机重签名身份，后续修改的安装包覆盖更新旧版时需留意签名与数据。"
    )

    fun addCarRows(parent: LinearLayout, expanded: MutableSet<String>) {
        val group = context.toolGroup(parent)
        fun detail(text: String) = context.caption(text, 14f, context.colorOf(R.color.tool_muted))
        val label = context.caption("导出诊断日志", 16f, context.colorOf(R.color.tool_ink), true)
        val export = context.addToolRow(group, label, detail("仅导出已脱敏的记录"), Glyph.LOG, action = onExport)
        export.minimumHeight = context.toolPx(68f)
        bindExport(export) { label.text = it }
        val body = SettingsDisclosure(group, "关于与开源声明", Glyph.INFO,
            detail("雪凌Yukiryo · GPL-3.0"), expanded, "about.info_details", true, tertiaryIcon = true).details
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_toolbox)
            imageTintList = ColorStateList.valueOf(context.colorOf(R.color.home_m3e_on_primary))
            background = context.face(context.colorOf(R.color.home_m3e_primary), 999f)
            val inset = context.toolPx(9f)
            setPadding(inset, inset, inset, inset)
        }
        body.addView(infoRow(icon, context.cardColumn().apply {
            addView(context.text("深蓝 L06 工具箱", TextStyles.TitleMedium))
            addView(detail("v${resolveVersionName()} · Build ${BuildConfig.VERSION_CODE}"))
        }), fillWrap())
        context.addCardInset(body, detail("核心功能在本地运行，歌词搜索和版本更新需要联网。无需注册账号，不收集个人隐私。"))
        context.addCardInset(body, authorRow())
        notices.forEach { context.addCardInset(body, detail(it)) }
    }

    // 手机端由「更多」页展示品牌，保留其命名参数。
    fun addTo(parent: LinearLayout, @Suppress("UNUSED_PARAMETER") includeBrand: Boolean, expanded: MutableSet<String>) {
        val detail = "仅导出已脱敏的记录"
        val group = context.column(0)
        parent.phoneItem(group)
        val export = CompanionRow(context, Glyph.LOG, "导出诊断日志", detail, onExport, last = false)
        group.addView(export, fillWrap())
        bindExport(export) { export.bind(it, detail) }
        val disclosure = SettingsDisclosure(group, "关于与开源声明", Glyph.INFO,
            context.caption("雪凌Yukiryo · GPL-3.0", 14f, context.colorOf(R.color.tool_muted)),
            expanded, "about.compact_details", true, tertiaryIcon = true)
        disclosure.row.minimumHeight = context.toolPx(if (context.phoneCompact) 65f else 69f)
        val details = disclosure.details
        context.addCardInset(details, authorRow())
        notices.forEach { context.addCardInset(details, context.caption(it, 14f, context.colorOf(R.color.tool_muted))) }
    }

    private fun bindExport(export: View, setLabel: (String) -> Unit) {
        export.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                exportCollector?.cancel()
                exportCollector = activity.lifecycleScope.launch {
                    activity.exportDiagnosticsBusy.collect { busy ->
                        export.setToolAvailable(!busy)
                        setLabel(if (busy) "正在整理诊断日志…" else "导出诊断日志")
                    }
                }
            }
            override fun onViewDetachedFromWindow(v: View) = dispose()
        })
    }

    private fun fillWrap() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun infoRow(image: ImageView, labels: LinearLayout): LinearLayout = LinearLayout(context).apply {
        val stack = context.resources.configuration.fontScale >= 1.3f
        orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(image, LinearLayout.LayoutParams(context.dp(52f), context.dp(52f)).apply {
            if (stack) bottomMargin = context.dp(10f) else marginEnd = context.dp(14f)
        })
        addView(labels, if (stack) fillWrap() else LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun authorRow(): LinearLayout {
        val avatar = ImageView(context).apply {
            setImageResource(R.drawable.author_avatar)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        val info = context.cardColumn().apply {
            addView(context.text("雪凌Yukiryo", TextStyles.TitleMedium))
            context.addSpace(this, 2)
            addView(context.text("mtf · Indie Developer", TextStyles.BodyMedium))
            context.addSpace(this, 4)
            addView(context.text("github.com/yukiryo", TextStyles.LabelLarge, TextTone.ACCENT))
        }
        return infoRow(avatar, info).apply {
            setPadding(context.dp(4f), context.dp(6f), context.dp(4f), context.dp(6f))
            background = context.roundedRipple(Color.TRANSPARENT, cornerDp = 14f)
            isFocusable = true
            attachPressFeedback(0.975f)
            setOnClickListener {
                logAction("about", "author_link", "点击作者 GitHub 主页", DiagnosticResult.START)
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/yukiryo")))
                }.onSuccess {
                    logAction("about", "author_link", "已打开作者主页", DiagnosticResult.SUCCESS)
                }.onFailure { error ->
                    ToolboxDiagnostics.eventChain("about", "author_link", "打开作者主页失败", error)
                    activity.showMessage("此设备未检测到浏览器，可前往 github.com/yukiryo")
                }
            }
        }
    }

    private fun resolveVersionName(): String = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.packageManager.getPackageInfo(activity.packageName, PackageManager.PackageInfoFlags.of(0)).versionName
        } else {
            @Suppress("DEPRECATION")
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
        }
    }.getOrNull() ?: BuildConfig.VERSION_NAME

    fun dispose() {
        exportCollector?.cancel()
        exportCollector = null
    }
}
