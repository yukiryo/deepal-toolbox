package dev.deepal.toolbox.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.shizuku.ShizukuGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min

private data class GuideToolSummary(
    val title: String,
    val description: String,
    val iconRes: Int
)

private val GUIDE_TOOLS = listOf(
    GuideToolSummary("修改 APK", "为应用加入 L06 分屏兼容或应用内 DPI 组件", R.drawable.ic_split),
    GuideToolSummary("应用自动缩放", "按应用单独设置缩放比例，打开时自动生效（需 Shizuku）", R.drawable.ic_text_size),
    GuideToolSummary("强制锁定横屏", "系统级按应用横屏兼容，零后台常驻（需 Shizuku）", R.drawable.ic_landscape),
    GuideToolSummary("媒体增强", "同步逐句歌词到 HUD、主页媒体卡片与氛围灯音乐律动", R.drawable.ic_hud_lyrics),
    GuideToolSummary("安装 APK", "支持本机 Shizuku、本机 ADB 与无线 ADB 远程安装", R.drawable.ic_adb_install),
    GuideToolSummary("后台与开机", "保持后台稳定运行，开机或唤醒后自动恢复功能", R.drawable.ic_background)
)

object OnboardingDialog {
    private const val MODULE = "onboarding"
    private const val DIALOG_MAX_WIDTH_DP = 560f
    private var activeDialog: AlertDialog? = null
    private var activeRefreshJob: Job? = null
    private var suppressDismissAction = false

    fun dismissIfShowing() {
        activeRefreshJob?.cancel()
        activeRefreshJob = null
        val dialog = activeDialog
        activeDialog = null
        if (dialog != null && dialog.isShowing) {
            suppressDismissAction = true
            runCatching { dialog.dismiss() }
            suppressDismissAction = false
        }
    }

    fun show(
        activity: MainActivity,
        uiContext: Context,
        scalePercent: Int,
        manual: Boolean,
        onFinished: (String) -> Unit = {}
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (activeDialog?.isShowing == true) return
        suppressDismissAction = false

        val context = uiContext
        val dm = context.resources.displayMetrics
        val density = if (dm.density > 0f) dm.density else 1f
        val screenWidthDp = dm.widthPixels / density
        val viewportHeightDp = dm.heightPixels / density
        val maxDialogHeightDp = viewportHeightDp * 0.84f
        val dialogWidthDp = DisplayScalePolicy.dialogTargetWidthDp(screenWidthDp, DIALOG_MAX_WIDTH_DP)
            ?: screenWidthDp

        val root = OnboardingDialogRoot(context, maxDialogHeightDp).apply {
            orientation = LinearLayout.VERTICAL
            val padding = context.dp(24f)
            setPadding(padding, padding, padding, padding)
            markMotionRoot()
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            context.iconPlate(
                iconRes = R.drawable.ic_toolbox,
                boxSizeDp = 36f,
                iconSizeDp = 20f,
                cornerDp = 18f,
                backgroundColor = R.color.deepal_primary,
                iconTint = R.color.deepal_on_primary
            ),
            LinearLayout.LayoutParams(context.dp(36f), context.dp(36f)).apply {
                marginEnd = context.dp(12f)
            }
        )
        val titleView = context.text(
            OnboardingPolicy.stepTitle(OnboardingPolicy.STEP_WELCOME),
            TextStyles.HeadlineSmall,
            TextTone.PRIMARY
        )
        headerRow.addView(
            titleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val stepBadgeView = context.statusBadge(
            OnboardingPolicy.stepBadge(OnboardingPolicy.STEP_WELCOME),
            BadgeTone.ACTIVE
        )
        headerRow.addView(
            stepBadgeView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(10f)
            }
        )
        root.addView(
            headerRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val barsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val stepBars = List(OnboardingPolicy.TOTAL_STEPS) { idx ->
            View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = context.dp(999f).toFloat()
                    setColor(
                        context.colorOf(
                            if (idx == 0) R.color.deepal_primary else R.color.deepal_surface_container_highest
                        )
                    )
                }
            }.also { bar ->
                barsRow.addView(
                    bar,
                    LinearLayout.LayoutParams(0, context.dp(4f), 1f).apply {
                        if (idx < OnboardingPolicy.TOTAL_STEPS - 1) marginEnd = context.dp(6f)
                    }
                )
            }
        }
        root.addView(
            barsRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(12f)
                bottomMargin = context.dp(14f)
            }
        )

        val stepContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val contentScroll = ScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            clipToPadding = false
            addView(
                stepContainer,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
        root.scrollContent = contentScroll
        root.addView(
            contentScroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(14f)
            }
        )

        var currentStep = OnboardingPolicy.STEP_WELCOME
        var finishReason: String? = null
        var dialogRef: AlertDialog? = null
        var shizukuActionBusy = false
        var lastStep3Signature: String? = null
        var lastFallbackMessage: String? = null

        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val skipButton = context.button("跳过", style = ButtonStyle.TEXT) {
            finishReason = OnboardingPolicy.REASON_SKIPPED
            dialogRef?.dismiss()
        }.apply {
            minimumHeight = context.dp(48f)
            setPadding(context.dp(12f), 0, context.dp(12f), 0)
        }
        val spacer = View(context)
        val prevButton = context.button("上一步", style = ButtonStyle.OUTLINED) {}.apply {
            minimumHeight = context.dp(48f)
            visibility = View.GONE
        }
        val nextButton = context.button(
            OnboardingPolicy.primaryButtonLabel(OnboardingPolicy.STEP_WELCOME),
            style = ButtonStyle.FILLED
        ) {}.apply {
            minimumHeight = context.dp(48f)
        }
        actionRow.addView(skipButton)
        actionRow.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        actionRow.addView(prevButton)
        actionRow.addView(
            nextButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(8f)
            }
        )
        root.addView(
            actionRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.fixedActionRows = listOf(actionRow)
        root.compactActionButtons = listOf(skipButton, prevButton, nextButton)

        fun stopRefreshLoop() {
            activeRefreshJob?.cancel()
            activeRefreshJob = null
        }

        fun badgeToneForShizuku(kind: OnboardingPolicy.ShizukuStatusKind): BadgeTone = when (kind) {
            OnboardingPolicy.ShizukuStatusKind.READY -> BadgeTone.SUCCESS
            OnboardingPolicy.ShizukuStatusKind.UNAUTHORIZED,
            OnboardingPolicy.ShizukuStatusKind.STOPPED -> BadgeTone.WARNING
            OnboardingPolicy.ShizukuStatusKind.UNINSTALLED -> BadgeTone.NEUTRAL
        }

        fun openExternalUrl(label: String, url: String, onFallbackChanged: () -> Unit) {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                activity.startActivity(intent)
                ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.SUCCESS, "引导页打开外部链接：$label")
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain(MODULE, "action", "引导页打开链接失败，回退复制剪贴板：$label", error)
                val copied = runCatching {
                    val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText(label, url))
                    clipboard != null
                }.getOrDefault(false)
                lastFallbackMessage = if (copied) {
                    "车机未检测到可用浏览器，已将「$label」链接复制到剪贴板，可在手机下载后传入车机：\n$url"
                } else {
                    "车机未检测到可用浏览器，请手动记下「$label」地址：\n$url"
                }
                activity.showMessage(
                    if (copied) "此设备未检测到浏览器，已复制链接到剪贴板" else "此设备未检测到可用浏览器"
                )
                onFallbackChanged()
            }
        }

        fun openShizukuApp() {
            val intent = activity.packageManager.getLaunchIntentForPackage(ToolboxPreferences.SHIZUKU_PACKAGE)
            if (intent == null) {
                ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.FAILURE, "引导页未找到 Shizuku 启动入口")
                activity.showMessage("未能打开 Shizuku，可点击下载或查看官网教程")
                return
            }
            runCatching {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                activity.startActivity(intent)
                ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.SUCCESS, "引导页打开 Shizuku 应用")
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain(MODULE, "action", "引导页打开 Shizuku 失败", error)
                activity.showMessage("无法打开 Shizuku，请在桌面手动启动")
            }
        }

        fun buildInfoCard(title: String, body: String): View {
            val inner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = context.dp(14f)
                setPadding(p, context.dp(12f), p, context.dp(12f))
                addView(context.text(title, TextStyles.TitleSmall, TextTone.PRIMARY))
                context.addSpace(this, 4)
                addView(context.text(body, TextStyles.BodyMedium, TextTone.SECONDARY))
            }
            return context.card(inner, CardStyle.OUTLINED)
        }

        fun buildToolMiniCard(tool: GuideToolSummary): View {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                val p = context.dp(12f)
                setPadding(p, context.dp(10f), p, context.dp(10f))
                addView(
                    context.iconPlate(
                        iconRes = tool.iconRes,
                        boxSizeDp = 34f,
                        iconSizeDp = 18f,
                        cornerDp = 10f
                    ),
                    LinearLayout.LayoutParams(context.dp(34f), context.dp(34f)).apply {
                        marginEnd = context.dp(10f)
                    }
                )
                val labels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                labels.addView(context.text(tool.title, TextStyles.TitleSmall, TextTone.PRIMARY))
                context.addSpace(labels, 2)
                labels.addView(context.text(tool.description, TextStyles.BodySmall, TextTone.SECONDARY))
                addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            return context.card(row, CardStyle.OUTLINED)
        }

        fun renderStep1() {
            stepContainer.addView(
                context.text(
                    "专为深蓝 L06 车机打造的开源实用工具箱，核心功能本地运行（仅歌词搜索与版本更新联网），无需注册账号，不收集个人隐私。",
                    TextStyles.BodyMedium,
                    TextTone.SECONDARY
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            context.addSpace(stepContainer, 12)
            val cards = listOf(
                "行车安全第一" to "所有应用调试与功能配置请在车辆静止并挂入 P 档时进行。",
                "GPL-3.0 免费开源" to "本项目基于 GNU GPL-3.0 协议免费开源，请认准官方 GitHub 仓库下载，谨防非官方收费倒卖。",
                "外观随心调节" to "右上角可随时切换夜间模式和界面大小；若车机上字号偏小，直接调大即可。"
            )
            cards.forEachIndexed { index, (title, desc) ->
                stepContainer.addView(
                    buildInfoCard(title, desc),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        if (index < cards.lastIndex) bottomMargin = context.dp(8f)
                    }
                )
            }
        }

        fun renderStep2() {
            val columns = OnboardingPolicy.toolGridColumns(dialogWidthDp, scalePercent)
            GUIDE_TOOLS.chunked(columns).forEachIndexed { rowIdx, pair ->
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                pair.forEachIndexed { colIdx, tool ->
                    row.addView(
                        buildToolMiniCard(tool),
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                            if (colIdx < columns - 1) marginEnd = context.dp(8f)
                        }
                    )
                }
                if (pair.size < columns) {
                    row.addView(View(context), LinearLayout.LayoutParams(0, 1, (columns - pair.size).toFloat()))
                }
                stepContainer.addView(
                    row,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        if (rowIdx > 0) topMargin = context.dp(8f)
                    }
                )
            }
            context.addSpace(stepContainer, 12)
            val tipInner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = context.dp(12f)
                setPadding(p, context.dp(10f), p, context.dp(10f))
                addView(
                    context.text(
                        "概念区分：工具箱右上角「界面大小」、目标应用内「应用内 DPI」、「应用自动缩放」彼此独立，互不影响。",
                        TextStyles.BodyMedium,
                        TextTone.ON_PRIMARY_CONTAINER
                    )
                )
            }
            stepContainer.addView(
                context.card(tipInner, CardStyle.TONAL),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
        fun buildCheckCard(
            title: String,
            badgeText: String,
            badgeTone: BadgeTone,
            description: String,
            buttons: List<MaterialButton>,
            footerView: View? = null,
            fallbackView: View? = null
        ): View {
            val inner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = context.dp(14f)
                setPadding(p, context.dp(12f), p, context.dp(12f))
                val head = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                head.addView(
                    context.text(title, TextStyles.TitleSmall, TextTone.PRIMARY),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
                head.addView(
                    context.statusBadge(badgeText, badgeTone),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = context.dp(8f)
                    }
                )
                addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                context.addSpace(this, 6)
                addView(context.text(description, TextStyles.BodyMedium, TextTone.SECONDARY))
                if (buttons.isNotEmpty()) {
                    val btnRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    buttons.forEachIndexed { idx, btn ->
                        btn.minimumHeight = context.dp(42f)
                        btnRow.addView(
                            btn,
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (idx < buttons.lastIndex) marginEnd = context.dp(8f)
                            }
                        )
                    }
                    addView(
                        btnRow,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = context.dp(10f)
                        }
                    )
                }
                footerView?.let { footer ->
                    addView(
                        footer,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = context.dp(8f)
                        }
                    )
                }
                fallbackView?.let { fallback ->
                    addView(
                        fallback,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = context.dp(8f)
                        }
                    )
                }
            }
            return context.card(inner, CardStyle.OUTLINED)
        }

        fun isBatteryExempt(): Boolean = runCatching {
            val power = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
            power.isIgnoringBatteryOptimizations(activity.packageName)
        }.getOrDefault(false)

        fun renderStep3(force: Boolean) {
            if (currentStep != OnboardingPolicy.STEP_PREREQS) return
            val szState = ShizukuGateway.state(activity)
            val hudState = HudGateway.state(activity)
            val batteryExempt = isBatteryExempt()
            val notifGranted = NotificationManagerCompat.from(activity).areNotificationsEnabled()
            val signature = listOf(
                szState.installed,
                szState.running,
                szState.granted,
                szState.preV11,
                shizukuActionBusy,
                hudState.notificationAccess,
                batteryExempt,
                notifGranted,
                lastFallbackMessage.orEmpty()
            ).joinToString("|")
            if (!force && signature == lastStep3Signature) return
            lastStep3Signature = signature

            stepContainer.removeAllViews()
            stepContainer.addView(
                context.text(
                    "以下权限按需准备即可，现在不设置也能直接开始使用，之后在对应工具页随时可补设。",
                    TextStyles.BodyMedium,
                    TextTone.SECONDARY
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            context.addSpace(stepContainer, 10)

            val szSpec = OnboardingPolicy.resolveShizukuDisplay(
                installed = szState.installed,
                running = szState.running,
                granted = szState.granted,
                preV11 = szState.preV11
            )
            val szButtons = buildList {
                szSpec.primaryActionLabel?.let { label ->
                    val btn = context.button(label, style = ButtonStyle.FILLED) {
                        when (szSpec.primaryAction) {
                            OnboardingPolicy.ShizukuAction.DOWNLOAD -> {
                                ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "点击下载 Shizuku")
                                openExternalUrl("Shizuku 官方下载页", OnboardingPolicy.SHIZUKU_RELEASES_URL) {
                                    renderStep3(force = true)
                                }
                            }
                            OnboardingPolicy.ShizukuAction.OPEN_APP -> {
                                ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "点击打开 Shizuku")
                                openShizukuApp()
                            }
                            OnboardingPolicy.ShizukuAction.AUTHORIZE -> {
                                if (shizukuActionBusy) return@button
                                shizukuActionBusy = true
                                ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "引导页申请 Shizuku 授权")
                                renderStep3(force = true)
                                activity.lifecycleScope.launch {
                                    val granted = ShizukuGateway.requestPermissionAndAwait(activity).getOrDefault(false)
                                    shizukuActionBusy = false
                                    ToolboxDiagnostics.event(
                                        MODULE,
                                        "action",
                                        if (granted) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                                        "引导页 Shizuku 授权结果=$granted"
                                    )
                                    renderStep3(force = true)
                                }
                            }
                            OnboardingPolicy.ShizukuAction.NONE -> Unit
                        }
                    }.apply {
                        if (szSpec.primaryAction == OnboardingPolicy.ShizukuAction.AUTHORIZE) {
                            isEnabled = !shizukuActionBusy
                            if (shizukuActionBusy) text = "等待授权…"
                        }
                    }
                    add(btn)
                }
                if (szSpec.showGuideLink) {
                    add(
                        context.button("官网与教程", style = ButtonStyle.TONAL) {
                            ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "点击 Shizuku 官网与教程")
                            openExternalUrl("Shizuku 中文官网", OnboardingPolicy.SHIZUKU_GUIDE_URL) {
                                renderStep3(force = true)
                            }
                        }
                    )
                }
            }
            val urlNote = context.text(
                "官方下载：${OnboardingPolicy.SHIZUKU_RELEASES_DISPLAY} · 教程：${OnboardingPolicy.SHIZUKU_GUIDE_DISPLAY}",
                TextStyles.BodySmall,
                TextTone.SECONDARY
            ).apply { setTextIsSelectable(true) }
            val fallbackCard = lastFallbackMessage?.let { msg ->
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    val pad = context.dp(10f)
                    setPadding(pad, pad, pad, pad)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = context.dp(12f).toFloat()
                        setColor(context.colorOf(R.color.deepal_warning_container))
                    }
                    addView(
                        MaterialTextView(context).apply {
                            setTextAppearance(TextStyles.BodySmall)
                            setTextColor(context.colorOf(R.color.deepal_on_warning_container))
                            text = msg
                            setTextIsSelectable(true)
                        }
                    )
                }
            }
            stepContainer.addView(
                buildCheckCard(
                    title = "Shizuku（自动缩放 / 强制横屏 / 静默安装）",
                    badgeText = szSpec.badgeLabel,
                    badgeTone = badgeToneForShizuku(szSpec.kind),
                    description = "使用应用自动缩放、系统级强制横屏或静默安装 APK 时需要先安装并启动。",
                    buttons = szButtons,
                    footerView = urlNote,
                    fallbackView = fallbackCard
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(8f)
                }
            )

            val mediaGranted = hudState.notificationAccess
            val mediaButtons = if (mediaGranted) {
                emptyList()
            } else {
                listOf(
                    context.button("前往授权", style = ButtonStyle.TONAL) {
                        ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "引导页打开通知使用权设置")
                        HudGateway.openAccessSettings(activity).onFailure {
                            activity.showMessage("未能直接打开通知使用权设置，请在系统设置中开启")
                        }
                    }
                )
            }
            stepContainer.addView(
                buildCheckCard(
                    title = "媒体读取权限（通知使用权）",
                    badgeText = if (mediaGranted) "已授权" else "未授权",
                    badgeTone = if (mediaGranted) BadgeTone.SUCCESS else BadgeTone.WARNING,
                    description = "用于 HUD 歌词桥与主页媒体卡片读取当前播放歌曲信息。",
                    buttons = mediaButtons
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(8f)
                }
            )

            val bgSpec = OnboardingPolicy.resolveBackgroundDisplay(batteryExempt, notifGranted)
            val bgButtons = buildList {
                if (bgSpec.showBatteryButton) {
                    add(
                        context.button("关闭电池优化", style = ButtonStyle.TONAL) {
                            ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "引导页请求忽略电池优化")
                            activity.requestBackgroundPermissions()
                        }
                    )
                }
                if (bgSpec.showNotificationButton) {
                    add(
                        context.button("开启通知", style = ButtonStyle.TONAL) {
                            ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "引导页打开通知设置")
                            activity.openBackgroundNotificationSettings()
                        }
                    )
                }
            }
            stepContainer.addView(
                buildCheckCard(
                    title = "后台保活权限（电池优化与运行通知）",
                    badgeText = bgSpec.badgeLabel,
                    badgeTone = if (bgSpec.ready) BadgeTone.SUCCESS else BadgeTone.WARNING,
                    description = bgSpec.detailText,
                    buttons = bgButtons
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }

        fun startRefreshLoop() {
            stopRefreshLoop()
            activeRefreshJob = activity.lifecycleScope.launch {
                while (dialogRef?.isShowing == true && currentStep == OnboardingPolicy.STEP_PREREQS) {
                    delay(1_000L)
                    if (activity.isFinishing || activity.isDestroyed) break
                    if (currentStep == OnboardingPolicy.STEP_PREREQS && dialogRef?.isShowing == true) {
                        renderStep3(force = false)
                    }
                }
            }
        }

        fun renderStep(step: Int, animateContent: Boolean) {
            currentStep = OnboardingPolicy.normalizeStep(step)
            titleView.text = OnboardingPolicy.stepTitle(currentStep)
            stepBadgeView.updateBadge(OnboardingPolicy.stepBadge(currentStep), BadgeTone.ACTIVE)
            stepBars.forEachIndexed { idx, bar ->
                (bar.background as? GradientDrawable)?.setColor(
                    context.colorOf(
                        if (idx < currentStep) R.color.deepal_primary else R.color.deepal_surface_container_highest
                    )
                )
            }
            prevButton.visibility = if (OnboardingPolicy.showBackButton(currentStep)) View.VISIBLE else View.GONE
            nextButton.text = OnboardingPolicy.primaryButtonLabel(currentStep)

            contentScroll.scrollTo(0, 0)
            lastStep3Signature = null
            if (currentStep != OnboardingPolicy.STEP_PREREQS) {
                stopRefreshLoop()
                stepContainer.removeAllViews()
                when (currentStep) {
                    OnboardingPolicy.STEP_WELCOME -> renderStep1()
                    OnboardingPolicy.STEP_TOOLS -> renderStep2()
                }
            } else {
                renderStep3(force = true)
                startRefreshLoop()
            }
            if (animateContent) stepContainer.fadeInShort()
            ToolboxDiagnostics.event(MODULE, "step", DiagnosticResult.SUCCESS, "展示引导第 $currentStep/${OnboardingPolicy.TOTAL_STEPS} 步")
        }

        prevButton.setOnClickListener {
            if (currentStep > OnboardingPolicy.STEP_WELCOME) {
                renderStep(currentStep - 1, animateContent = true)
            }
        }
        nextButton.setOnClickListener {
            if (currentStep < OnboardingPolicy.TOTAL_STEPS) {
                renderStep(currentStep + 1, animateContent = true)
            } else {
                finishReason = OnboardingPolicy.REASON_COMPLETED
                dialogRef?.dismiss()
            }
        }

        renderStep(OnboardingPolicy.STEP_WELCOME, animateContent = false)

        val builtDialog = MaterialAlertDialogBuilder(context)
            .setView(root)
            .setOnDismissListener {
                stopRefreshLoop()
                if (activeDialog === dialogRef) activeDialog = null
                if (suppressDismissAction) return@setOnDismissListener
                val reason = finishReason ?: OnboardingPolicy.REASON_CANCELLED
                if (!manual && !ToolboxPreferences.isOnboardingCompleted(activity)) {
                    ToolboxPreferences.markOnboardingCompleted(activity, BuildConfig.VERSION_CODE, reason)
                }
                ToolboxDiagnostics.event(
                    MODULE,
                    "finish",
                    DiagnosticResult.SUCCESS,
                    "关闭新用户引导；原因=$reason，手动重看=$manual"
                )
                if (reason == OnboardingPolicy.REASON_SKIPPED) {
                    activity.showMessage("已跳过新手引导，可随时在「关于」页重新查看")
                }
                onFinished(reason)
            }
            .create()

        dialogRef = builtDialog
        activeDialog = builtDialog
        builtDialog.show()
        activity.fitDialogWindow(builtDialog, maxWidthDp = DIALOG_MAX_WIDTH_DP)
        ToolboxDiagnostics.event(
            MODULE,
            "open",
            DiagnosticResult.SUCCESS,
            "打开新用户引导；手动重看=$manual，当前缩放=${scalePercent}%"
        )
    }
}

private class OnboardingDialogRoot(
    context: Context,
    private val maxHeightDp: Float
) : LinearLayout(context) {
    var scrollContent: View? = null
    var fixedActionRows: List<View> = emptyList()
    var compactActionButtons: List<MaterialButton> = emptyList()
    private val buttonInsets = mutableMapOf<MaterialButton, Pair<Int, Int>>()
    private val buttonVerticalPadding = mutableMapOf<MaterialButton, Pair<Int, Int>>()
    private var compactMode = false
    private var lastWidthMeasureSpec = Int.MIN_VALUE
    private var lastHeightMeasureSpec = Int.MIN_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val contentParams = scrollContent?.layoutParams as? LayoutParams
        val specsChanged = widthMeasureSpec != lastWidthMeasureSpec || heightMeasureSpec != lastHeightMeasureSpec
        if (!compactMode || specsChanged) {
            restoreStandardLayout(contentParams)
            compactMode = false
        } else {
            contentParams?.apply {
                height = LayoutParams.WRAP_CONTENT
                weight = 0f
            }
        }
        lastWidthMeasureSpec = widthMeasureSpec
        lastHeightMeasureSpec = heightMeasureSpec
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)
        val heightCapPx = context.dp(maxHeightDp)
        val effectiveCap = when (heightMode) {
            MeasureSpec.AT_MOST, MeasureSpec.EXACTLY -> min(heightCapPx, heightSize)
            else -> heightCapPx
        }
        if (measuredHeight <= effectiveCap) {
            if (compactMode) {
                restoreStandardLayout(contentParams)
                compactMode = false
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            }
            if (measuredHeight <= effectiveCap) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }
        }

        val minimumScrollHeight = min(context.dp(48f), effectiveCap / 6)
        val contentHeight = scrollContent?.measuredHeight ?: 0
        val fixedHeight = measuredHeight - contentHeight
        val naturalScrollHeight = effectiveCap - fixedHeight
        if (!compactMode && naturalScrollHeight >= minimumScrollHeight) {
            contentParams?.height = naturalScrollHeight
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(effectiveCap, MeasureSpec.EXACTLY))
            return
        }

        if (!compactMode) {
            val compactPadding = min(context.dp(24f), (effectiveCap * 0.05f).toInt())
            setPadding(paddingLeft, compactPadding, paddingRight, compactPadding)
            val compactGap = min(context.dp(8f), (effectiveCap * 0.02f).toInt())
            contentParams?.bottomMargin = compactGap
            compactMode = true
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }

        val compactContentHeight = scrollContent?.measuredHeight ?: 0
        val actionRowsHeight = fixedActionRows.sumOf { it.measuredHeight }
        val nonActionFixedHeight = measuredHeight - compactContentHeight - actionRowsHeight
        val compactButtonHeight = (effectiveCap - nonActionFixedHeight - minimumScrollHeight)
            .coerceIn(0, context.dp(48f))
        compactActionButtons.forEach { button ->
            if (button.minimumHeight != compactButtonHeight) button.minimumHeight = compactButtonHeight
            if (button.insetTop != 0) button.insetTop = 0
            if (button.insetBottom != 0) button.insetBottom = 0
            if (button.paddingTop != 0 || button.paddingBottom != 0) {
                button.setPadding(button.paddingLeft, 0, button.paddingRight, 0)
            }
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))

        val finalContentHeight = scrollContent?.measuredHeight ?: 0
        val finalFixedHeight = measuredHeight - finalContentHeight
        val scrollHeight = (effectiveCap - finalFixedHeight).coerceAtLeast(0)
        contentParams?.height = scrollHeight
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(effectiveCap, MeasureSpec.EXACTLY)
        )
    }

    private fun restoreStandardLayout(contentParams: LayoutParams?) {
        val standardPadding = context.dp(24f)
        if (paddingTop != standardPadding || paddingBottom != standardPadding) {
            setPadding(paddingLeft, standardPadding, paddingRight, standardPadding)
        }
        contentParams?.apply {
            height = LayoutParams.WRAP_CONTENT
            weight = 0f
            bottomMargin = context.dp(14f)
        }
        compactActionButtons.forEach { button ->
            if (button.minimumHeight != context.dp(48f)) button.minimumHeight = context.dp(48f)
            val insets = buttonInsets.getOrPut(button) { button.insetTop to button.insetBottom }
            if (button.insetTop != insets.first) button.insetTop = insets.first
            if (button.insetBottom != insets.second) button.insetBottom = insets.second
            val verticalPadding = buttonVerticalPadding.getOrPut(button) { button.paddingTop to button.paddingBottom }
            if (button.paddingTop != verticalPadding.first || button.paddingBottom != verticalPadding.second) {
                button.setPadding(button.paddingLeft, verticalPadding.first, button.paddingRight, verticalPadding.second)
            }
        }
    }
}
