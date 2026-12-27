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
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.companion.CompanionRow
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class AboutInfoSections(
    private val activity: MainActivity,
    private val compact: Boolean,
    private val onExport: () -> Unit
) {
    private val context = activity.uiContext
    private var exportCollector: Job? = null

    /** 单列时品牌与版本仍在首屏，支持窗格只承载作者、诊断和使用说明。 */
    fun addBrandTo(parent: LinearLayout) {
        val hero = context.addPaneCard(parent)
        if (compact) {
            val pad = context.dp(20f)
            hero.setPadding(pad, pad, pad, pad)
            hero.background = context.face(context.colorOf(R.color.overview_blue), 28f, 40f, 28f, 28f)
        } else {
            context.styleM3ePaneCard(hero, null, R.color.overview_blue)
        }
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_toolbox)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = context.face(context.colorOf(if (compact) R.color.overview_primary else R.color.overview_edge), 22f)
            val pad = context.dp(8f)
            setPadding(pad, pad, pad, pad)
        }
        val build = "v${resolveVersionName()} · Build ${BuildConfig.VERSION_CODE}"
        val intro = context.cardColumn()
        if (compact) {
            intro.addView(context.text("深蓝L06工具箱", TextStyles.TitleLarge, TextTone.PRIMARY).apply { setTextColor(Color.WHITE) })
            context.addSpace(intro, 6)
            intro.addView(context.statusBadge(build, BadgeTone.ACTIVE).apply {
                setSingleLine(false)
                maxLines = 2
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            context.addSpace(intro, 8)
            intro.addView(context.text("在手机上连接深蓝 L06 车机，安装应用、传送文件或保存截屏。无需注册账号。", TextStyles.BodyMedium).apply {
                setTextColor(0xFFE8ECFF.toInt())
            })
        } else {
            val version = context.caption(build, 14f, Color.rgb(24, 54, 114), true).apply {
                background = context.face(context.colorOf(R.color.overview_lime), 24f)
                gravity = Gravity.CENTER
                setPadding(context.dp(10f), context.dp(3f), context.dp(10f), context.dp(3f))
            }
            val narrow = activity.pageWidthDp < 480f || context.resources.configuration.fontScale >= 1.3f
            val heading = context.addCardHeader(intro, "深蓝 L06 工具箱", if (narrow) null else version)
            (heading.getChildAt(0) as TextView).apply {
                setTextColor(Color.WHITE)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                includeFontPadding = false
            }
            if (narrow) {
                context.addSpace(intro, 5)
                intro.addView(version, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            context.addSpace(intro, 5)
            intro.addView(context.caption(
                "核心功能在本地运行，歌词搜索和版本更新需要联网。无需注册账号，不收集个人隐私。",
                14f, Color.WHITE
            ))
        }
        hero.addView(infoRow(icon, intro), fillWrap())
    }

    fun addTo(
        parent: LinearLayout,
        addGuide: ((LinearLayout) -> Unit)? = null,
        includeBrand: Boolean = true
    ) {
        if (compact && includeBrand) addBrandTo(parent)
        if (compact) {
            val detail = "仅导出已脱敏的记录"
            val export = CompanionRow(context, Glyph.TUNE, "导出诊断日志", detail, onExport)
            parent.addView(export, fillWrap())
            bindExport(export) { export.bind(it, detail) }
        }
        val author = if (compact) context.addPaneCard(parent, "关于与开源声明")
            else context.addM3eSupportingSection(parent, "作者", Glyph.INFO)
        context.addSpace(author, 8)
        author.addView(authorRow(), fillWrap())

        if (!compact) {
            val diagnostics = context.addM3eSupportingSection(parent, "诊断与反馈", Glyph.TUNE)
            context.addSpace(diagnostics, 6)
            diagnostics.addView(context.text("遇到功能异常时，可导出已自动脱敏的本地诊断日志，便于快速定位问题。", TextStyles.BodyMedium))
            context.addSpace(diagnostics, 12)
            val export = context.button("导出诊断日志", ButtonStyle.TONAL, onExport)
            diagnostics.addView(export, fillWrap())
            bindExport(export) { export.text = it }
        }

        addGuide?.invoke(parent)
        if (compact) {
            context.addSupportingNotice(
                context.addPaneCard(parent),
                "注意事项",
                listOf(
                    "本项目基于 GNU GPL-3.0 协议开源，欢迎在遵循 GPL-3.0 协议的前提下自由学习、使用、修改与分发。",
                    "行车安全第一，所有应用调试与功能配置请在车辆静止并挂入 P 档时进行。",
                    "卸载工具箱会清除本机重签名身份，后续修改的安装包覆盖更新旧版时需留意签名与数据。"
                )
            )
        } else {
            context.addM3eSupportingNotice(
                parent,
                "注意事项",
                Glyph.INFO,
                listOf(
                    "本项目基于 GNU GPL-3.0 协议开源，欢迎在遵循 GPL-3.0 协议的前提下自由学习、使用、修改与分发。",
                    "行车安全第一，所有应用调试与功能配置请在车辆静止并挂入 P 档时进行。",
                    "卸载工具箱会清除本机重签名身份，后续修改的安装包覆盖更新旧版时需留意签名与数据。"
                )
            )
        }
    }

    private fun bindExport(export: View, setLabel: (String) -> Unit) {
        export.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                exportCollector?.cancel()
                exportCollector = activity.lifecycleScope.launch {
                    activity.exportDiagnosticsBusy.collect { busy ->
                        export.isEnabled = !busy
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
            addView(context.text("mtf🏳️‍⚧️ · Indie Developer", TextStyles.BodyMedium))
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
