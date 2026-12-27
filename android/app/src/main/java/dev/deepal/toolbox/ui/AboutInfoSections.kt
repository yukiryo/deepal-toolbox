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

    fun addTo(parent: LinearLayout, addGuide: ((LinearLayout) -> Unit)? = null) {
        val hero = section(parent)
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_toolbox)
            imageTintList = ColorStateList.valueOf(context.colorOf(R.color.deepal_primary))
        }
        val intro = context.cardColumn().apply {
            addView(context.text("深蓝L06工具箱", TextStyles.TitleLarge, TextTone.PRIMARY))
            context.addSpace(this, 6)
            val version = context.statusBadge("v${resolveVersionName()} · Build ${BuildConfig.VERSION_CODE}", BadgeTone.ACTIVE)
            if (compact) {
                version.setSingleLine(false)
                version.maxLines = 2
            }
            addView(version, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            context.addSpace(this, 8)
            val description = if (compact) "在手机上连接深蓝 L06 车机，安装应用、传送文件或保存截屏。无需注册账号。"
                else "专为深蓝 L06 车机打造的原生实用工具箱，核心功能本地运行（仅歌词搜索与版本更新联网），无需注册账号，不收集个人隐私。"
            addView(context.text(description, TextStyles.BodyMedium, TextTone.SECONDARY))
        }
        hero.addView(infoRow(icon, intro), fillWrap())

        val author = section(parent)
        author.addView(authorRow(), fillWrap())
        addGuide?.invoke(parent)

        val diagnostics = section(parent, "诊断与反馈")
        context.addSpace(diagnostics, 6)
        diagnostics.addView(context.text("遇到功能异常时，可导出已自动脱敏的本地诊断日志，便于快速定位问题。", TextStyles.BodyMedium))
        context.addSpace(diagnostics, 12)
        val export = context.button("导出诊断日志", ButtonStyle.TONAL, onExport)
        diagnostics.addView(export, fillWrap())
        export.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                exportCollector?.cancel()
                exportCollector = activity.lifecycleScope.launch {
                    activity.exportDiagnosticsBusy.collect { busy ->
                        export.isEnabled = !busy
                        export.text = if (busy) "正在整理诊断日志…" else "导出诊断日志"
                    }
                }
            }
            override fun onViewDetachedFromWindow(v: View) = dispose()
        })

        context.addSupportingNotice(
            if (compact) context.addPaneCard(parent) else parent,
            "注意事项",
            listOf(
                "本项目基于 GNU GPL-3.0 协议开源，欢迎在遵循 GPL-3.0 协议的前提下自由学习、使用、修改与分发。",
                "行车安全第一，所有应用调试与功能配置请在车辆静止并挂入 P 档时进行。",
                "卸载工具箱会清除本机重签名身份，后续修改的安装包覆盖更新旧版时需留意签名与数据。"
            )
        )
    }

    private fun section(parent: LinearLayout, title: String? = null): LinearLayout =
        if (compact) context.addPaneCard(parent, title) else context.addSupportingSection(parent, title)

    private fun fillWrap() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun infoRow(image: ImageView, labels: LinearLayout): LinearLayout = LinearLayout(context).apply {
        val stack = compact && context.resources.configuration.fontScale >= 1.3f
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
