package dev.deepal.toolbox.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class GuideToolSummary(
    val title: String,
    val description: String,
    val iconRes: Int
)

private val GUIDE_TOOLS = listOf(
    GuideToolSummary("修改 APK", "为应用加入 L06 分屏兼容或应用内 DPI 组件", R.drawable.ic_split),
    GuideToolSummary("应用自动缩放", "按应用单独设置缩放比例，打开时自动生效", R.drawable.ic_text_size),
    GuideToolSummary("强制锁定横屏", "系统级按应用横屏兼容，零后台常驻", R.drawable.ic_landscape),
    GuideToolSummary("媒体增强", "同步歌词到 HUD、主页媒体卡片、桌面灵动岛与氛围灯音乐律动", R.drawable.ic_hud_lyrics),
    GuideToolSummary("安装 APK", "支持本机 ADB / Shizuku、系统安装界面与无线 ADB 远程安装", R.drawable.ic_adb_install),
    GuideToolSummary("后台与开机", "保持后台稳定运行，开机或唤醒后自动恢复功能", R.drawable.ic_background)
)

object OnboardingDialog {
    private const val MODULE = "onboarding"
    private const val DIALOG_MAX_WIDTH_DP = 560f
    private data class ActiveSession(
        val manual: Boolean,
        val showPhoneQuickInstall: Boolean,
        val onQuickInstallToCar: (() -> Unit)?,
        val onFinished: (String) -> Unit,
        var currentStep: Int = OnboardingPolicy.STEP_WELCOME,
        var suppressed: Boolean = false
    )

    private var activeDialog: AlertDialog? = null
    private var activeRefreshJob: Job? = null
    private var activeSession: ActiveSession? = null
    private var suppressDismissAction = false

    fun dismissIfShowing() {
        activeRefreshJob?.cancel()
        activeRefreshJob = null
        activeSession?.suppressed = true
        activeSession = null
        LocalAdbConfigDialog.dismissIfShowing()
        val dialog = activeDialog
        activeDialog = null
        if (dialog != null && dialog.isShowing) {
            suppressDismissAction = true
            dialog.setOnDismissListener(null)
            runCatching { dialog.dismiss() }
            suppressDismissAction = false
        }
    }

    /** 深浅色或缩放重建壳层时按新 uiContext 原步重建引导弹窗，避免停留在旧主题且防止 WindowLeaked。 */
    fun refreshIfShowing(activity: MainActivity, uiContext: Context, scalePercent: Int) {
        val dialog = activeDialog
        val session = activeSession
        if (dialog == null || !dialog.isShowing || session == null || activity.isFinishing || activity.isDestroyed) {
            return
        }
        activeRefreshJob?.cancel()
        activeRefreshJob = null
        activeDialog = null
        session.suppressed = true
        suppressDismissAction = true
        dialog.setOnDismissListener(null)
        runCatching { dialog.dismiss() }
        suppressDismissAction = false
        show(
            activity = activity,
            uiContext = uiContext,
            scalePercent = scalePercent,
            manual = session.manual,
            showPhoneQuickInstall = session.showPhoneQuickInstall,
            onQuickInstallToCar = session.onQuickInstallToCar,
            initialStep = session.currentStep,
            onFinished = session.onFinished
        )
    }

    // 保留第五个位置参数为 onFinished 的既有调用签名。
    fun show(
        activity: MainActivity,
        uiContext: Context,
        scalePercent: Int,
        manual: Boolean,
        onFinished: (String) -> Unit
    ) = show(activity, uiContext, scalePercent, manual,
        showPhoneQuickInstall = false, onQuickInstallToCar = null, onFinished = onFinished)

    fun show(
        activity: MainActivity,
        uiContext: Context,
        scalePercent: Int,
        manual: Boolean,
        showPhoneQuickInstall: Boolean = false,
        onQuickInstallToCar: (() -> Unit)? = null,
        initialStep: Int = OnboardingPolicy.STEP_WELCOME,
        onFinished: (String) -> Unit = {}
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (activeDialog?.isShowing == true) return
        suppressDismissAction = false
        val session = ActiveSession(
            manual = manual,
            showPhoneQuickInstall = showPhoneQuickInstall,
            onQuickInstallToCar = onQuickInstallToCar,
            onFinished = onFinished,
            currentStep = OnboardingPolicy.normalizeStep(initialStep)
        )
        activeSession = session

        val context = uiContext
        val dm = context.resources.displayMetrics
        val density = if (dm.density > 0f) dm.density else 1f
        val screenWidthDp = dm.widthPixels / density
        val dialogWidthDp = DisplayScalePolicy.dialogTargetWidthDp(screenWidthDp, DIALOG_MAX_WIDTH_DP)
            ?: screenWidthDp

        val root = CappedDialogRoot(context, MODULE, maxHeightRatio = 0.90f, verticalPaddingDp = 11f)
        val compactWidth = dialogWidthDp < 420f || context.resources.configuration.fontScale >= 1.3f

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_toolbox)
                imageTintList = ColorStateList.valueOf(context.colorOf(R.color.home_m3e_on_primary))
                background = context.face(context.colorOf(R.color.home_m3e_primary), 999f)
                val p = context.dp(6f)
                setPadding(p, p, p, p)
            },
            LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)).apply {
                marginEnd = context.dp(10f)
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
        val activeColor = context.colorOf(R.color.tool_primary)
        val inactiveColor = context.colorOf(R.color.home_m3e_outline_variant)
        val barAnimations = arrayOfNulls<ValueAnimator>(OnboardingPolicy.TOTAL_STEPS)
        val stepBars = List(OnboardingPolicy.TOTAL_STEPS) { idx ->
            View(context).apply {
                background = context.face(if (idx == 0) activeColor else inactiveColor, 999f)
            }.also { bar ->
                barsRow.addView(
                    bar,
                    LinearLayout.LayoutParams(0, context.dp(5f), 1f).apply {
                        if (idx < OnboardingPolicy.TOTAL_STEPS - 1) marginEnd = context.dp(6f)
                    }
                )
            }
        }
        root.addView(
            barsRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(5f)
                bottomMargin = context.dp(5f)
            }
        )

        val stepContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val contentScroll = ScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(context.dp(14f))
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
                bottomMargin = context.dp(4f)
            }
        )

        var currentStep = session.currentStep
        var finishReason: String? = null
        var dialogRef: AlertDialog? = null

        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val skipButton = context.toolButton("跳过", Glyph.DISMISS, ButtonStyle.TEXT) {
            finishReason = OnboardingPolicy.REASON_SKIPPED
            dialogRef?.dismiss()
        }
        val prevButton = context.toolButton("上一步", Glyph.BACK, ButtonStyle.OUTLINED) {}.apply {
            visibility = View.GONE
        }
        val nextButton = context.toolButton(
            OnboardingPolicy.primaryButtonLabel(OnboardingPolicy.STEP_WELCOME),
            Glyph.NEXT, ButtonStyle.FILLED
        ) {}
        listOf(skipButton, prevButton, nextButton).forEach { button ->
            val inset = context.toolPx(if (compactWidth) 6f else 12f)
            button.setPaddingRelative(inset, button.paddingTop, inset, button.paddingBottom)
            if (compactWidth) {
                button.icon = null
                button.minWidth = context.toolPx(48f)
                button.minimumWidth = context.toolPx(48f)
            }
        }
        actionRow.addView(skipButton)
        if (!compactWidth) actionRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        fun stepButtonParams(weight: Float) = if (compactWidth) {
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
        } else {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        actionRow.addView(prevButton, stepButtonParams(3f))
        actionRow.addView(nextButton, stepButtonParams(4f).apply { marginStart = context.dp(8f) })
        root.addView(
            actionRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.fixedActionRows = listOf(actionRow)

        fun stopRefreshLoop() {
            activeRefreshJob?.cancel()
            activeRefreshJob = null
        }

        fun buildInfoCard(title: String, body: String): View {
            val inner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = context.dp(12f)
                setPadding(p, context.dp(7f), p, context.dp(7f))
                addView(context.text(title, TextStyles.TitleSmall, TextTone.PRIMARY).apply {
                    includeFontPadding = false
                })
                context.addSpace(this, 1)
                addView(context.text(body, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
                    includeFontPadding = false
                })
            }
            inner.background = context.face(context.colorOf(R.color.tool_dialog_card), 16f)
            return inner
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
                        boxSizeDp = 36f,
                        iconSizeDp = 18f,
                        cornerDp = 12f,
                        backgroundColor = R.color.tool_container,
                        iconTint = R.color.tool_on_container
                    ),
                    LinearLayout.LayoutParams(context.dp(36f), context.dp(36f)).apply {
                        marginEnd = context.dp(10f)
                    }
                )
                val labels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                labels.addView(context.text(tool.title, TextStyles.TitleSmall, TextTone.PRIMARY))
                context.addSpace(labels, 2)
                labels.addView(context.text(tool.description, TextStyles.BodySmall, TextTone.SECONDARY))
                addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            row.background = context.face(context.colorOf(R.color.tool_dialog_card), 16f)
            return row
        }

        fun renderStep1() {
            if (OnboardingPolicy.showPhoneQuickInstallBanner(currentStep, showPhoneQuickInstall) && onQuickInstallToCar != null) {
                val quickCard = context.cardColumn().apply {
                    val padding = context.dp(16f)
                    setPadding(padding, padding, padding, padding)
                }
                context.addCardHeader(quickCard, "检测到当前在手机上运行",
                    context.statusBadge("手机快捷安装", BadgeTone.ACTIVE), titleAppearance = TextStyles.TitleMedium)
                context.addCardInset(quickCard, context.text(
                    "可离线直接将本工具箱（v${BuildConfig.VERSION_NAME}）一键无线安装到深蓝 L06 车机，免选 APK、免开无线调试。",
                    TextStyles.BodyMedium, TextTone.ON_PRIMARY_CONTAINER))
                context.addCardInset(quickCard, context.toolButton("立即一键安装到车机", Glyph.INSTALL, ButtonStyle.FILLED) {
                    finishReason = OnboardingPolicy.REASON_PHONE_QUICK_INSTALL
                    dialogRef?.dismiss()
                })
                quickCard.background = context.face(context.colorOf(R.color.tool_container), 16f)
                stepContainer.addView(quickCard,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                context.addSpace(stepContainer, 12)
            }
            stepContainer.addView(
                context.text(
                    "专为深蓝 L06 车机打造的开源实用工具箱，核心功能本地运行（仅歌词搜索与版本更新联网），无需注册账号，不收集个人隐私。",
                    TextStyles.BodyMedium,
                    TextTone.SECONDARY
                ).apply { includeFontPadding = false },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            context.addSpace(stepContainer, 5)
            val cards = listOf(
                "行车安全第一" to "所有应用调试与功能配置请在车辆静止并挂入 P 档时进行。",
                "GPL-3.0 免费开源" to "本项目基于 GNU GPL-3.0 协议免费开源，请认准官方 GitHub 仓库下载，谨防非官方收费倒卖。",
                "外观随心调节" to "右上角可随时切换夜间模式和界面大小；若车机上字号偏小，直接调大即可。"
            )
            cards.forEachIndexed { index, (title, desc) ->
                stepContainer.addView(
                    buildInfoCard(title, desc),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        if (index < cards.lastIndex) bottomMargin = context.dp(5f)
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
            tipInner.background = context.face(context.colorOf(R.color.tool_container), 16f)
            stepContainer.addView(
                tipInner,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }

        fun buildCheckCard(
            title: String,
            badge: MaterialTextView,
            detail: MaterialTextView,
            vararg buttons: MaterialButton
        ): View = context.cardColumn().apply {
            background = context.face(context.colorOf(R.color.tool_dialog_card), 16f)
            val p = context.dp(14f)
            setPadding(p, context.dp(12f), p, context.dp(12f))
            context.addCardHeader(this, title, badge, titleAppearance = TextStyles.TitleSmall)
            context.addSpace(this, 6)
            addView(detail)
            val actions = LinearLayout(context).apply {
                orientation = if (compactWidth) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            buttons.forEachIndexed { index, btn ->
                btn.minimumHeight = if (compactWidth) context.dp(48f) else context.dp(52f)
                val params = if (compactWidth) {
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index > 0) marginStart = context.dp(8f)
                    }
                }
                params.topMargin = context.dp(10f)
                actions.addView(btn, params)
            }
            addView(actions)
        }

        // 仅在首次进入第 3 步时创建。切回上一步会让状态面板脱离窗口并暂停自身检测。
        class Prerequisites {
            private val mediaBadge = context.statusBadge("", BadgeTone.NEUTRAL)
            private val backgroundBadge = context.statusBadge("", BadgeTone.NEUTRAL)
            private val backgroundDetail = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY)
            private val grantMedia = context.toolButton("前往授权", Glyph.MUSIC, ButtonStyle.TONAL) {
                ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "引导页打开通知使用权设置")
                HudGateway.openAccessSettings(activity).onFailure {
                    activity.showMessage("未能直接打开通知使用权设置，请在系统设置中开启")
                }
            }
            private val battery = context.toolButton("关闭电池优化", Glyph.BOOT, ButtonStyle.TONAL) {
                ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "引导页请求忽略电池优化")
                activity.requestBackgroundPermissions()
            }
            private val notifications = context.toolButton("开启通知", Glyph.ALERT, ButtonStyle.TONAL) {
                ToolboxDiagnostics.event(MODULE, "action", DiagnosticResult.START, "引导页打开通知设置")
                activity.openBackgroundNotificationSettings()
            }
            private var mediaGranted: Boolean? = null
            private var backgroundSpec: OnboardingPolicy.BackgroundDisplaySpec? = null

            val content = context.cardColumn().apply {
                addView(context.text(
                    "以下权限与调试能力按需准备即可，现在不设置也能直接开始使用，之后在对应工具页随时可补设。",
                    TextStyles.BodyMedium, TextTone.SECONDARY
                ))
                context.addSpace(this, 10)
                addView(PrivilegeBackendStatusPanel(activity).apply {
                    background = context.face(context.colorOf(R.color.tool_dialog_card), 16f)
                    val inset = context.dp(14f)
                    setPadding(inset, context.dp(12f), inset, context.dp(12f))
                })
                context.addSpace(this, 8)
                addView(buildCheckCard(
                    "媒体读取权限（通知使用权）", mediaBadge,
                    context.text("用于 HUD 歌词桥与主页媒体卡片读取当前播放歌曲信息。", TextStyles.BodyMedium, TextTone.SECONDARY),
                    grantMedia
                ))
                context.addSpace(this, 8)
                addView(buildCheckCard(
                    "后台保活权限（电池优化与运行通知）", backgroundBadge, backgroundDetail, battery, notifications
                ))
            }

            fun refresh() {
                val granted = HudGateway.state(activity).notificationAccess
                if (granted != mediaGranted) {
                    mediaGranted = granted
                    mediaBadge.updateBadge(
                        if (granted) "已授权" else "未授权",
                        if (granted) BadgeTone.SUCCESS else BadgeTone.WARNING
                    )
                    grantMedia.visibility = if (granted) View.GONE else View.VISIBLE
                }

                val batteryExempt = runCatching {
                    val power = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
                    power.isIgnoringBatteryOptimizations(activity.packageName)
                }.getOrDefault(false)
                val spec = OnboardingPolicy.resolveBackgroundDisplay(
                    batteryExempt, NotificationManagerCompat.from(activity).areNotificationsEnabled()
                )
                if (spec != backgroundSpec) {
                    backgroundSpec = spec
                    backgroundBadge.updateBadge(spec.badgeLabel, if (spec.ready) BadgeTone.SUCCESS else BadgeTone.WARNING)
                    backgroundDetail.text = spec.detailText
                    battery.visibility = if (spec.showBatteryButton) View.VISIBLE else View.GONE
                    notifications.visibility = if (spec.showNotificationButton) View.VISIBLE else View.GONE
                }
            }
        }
        val prerequisites by lazy(LazyThreadSafetyMode.NONE) { Prerequisites() }

        fun startRefreshLoop() {
            activeRefreshJob = activity.lifecycleScope.launch {
                while (dialogRef?.isShowing == true && currentStep == OnboardingPolicy.STEP_PREREQS) {
                    delay(1_000L)
                    if (activity.isFinishing || activity.isDestroyed) break
                    if (currentStep == OnboardingPolicy.STEP_PREREQS && dialogRef?.isShowing == true) {
                        prerequisites.refresh()
                    }
                }
            }
        }

        fun renderStep(step: Int, animateContent: Boolean) {
            val prevStep = currentStep
            currentStep = OnboardingPolicy.normalizeStep(step)
            session.currentStep = currentStep
            val animate = animateContent && currentStep != prevStep && ToolboxMotion.isMotionEnabled(context)
            titleView.text = OnboardingPolicy.stepTitle(currentStep)
            stepBadgeView.updateBadge(OnboardingPolicy.stepBadge(currentStep), BadgeTone.ACTIVE)
            stepBars.forEachIndexed { idx, bar ->
                val shape = bar.background as GradientDrawable
                barAnimations[idx]?.cancel()
                val target = if (idx < currentStep) activeColor else inactiveColor
                val from = shape.color?.defaultColor ?: target
                if (animate && from != target) {
                    barAnimations[idx] = ValueAnimator.ofArgb(from, target).apply {
                        duration = 180L
                        addUpdateListener { shape.setColor(it.animatedValue as Int) }
                        start()
                    }
                } else {
                    shape.setColor(target)
                }
            }
            if (animate) actionRow.beginSmoothLayoutChange()
            prevButton.visibility = if (OnboardingPolicy.showBackButton(currentStep)) View.VISIBLE else View.GONE
            nextButton.text = OnboardingPolicy.primaryButtonLabel(currentStep)
            if (!compactWidth) {
                val glyph = if (currentStep == OnboardingPolicy.TOTAL_STEPS) Glyph.OK else Glyph.NEXT
                nextButton.icon = glyph.drawable(context, nextButton.currentTextColor, 21)
            }

            stopRefreshLoop()
            stepContainer.animate().cancel()
            contentScroll.scrollTo(0, 0)
            stepContainer.removeAllViews()
            when (currentStep) {
                OnboardingPolicy.STEP_WELCOME -> renderStep1()
                OnboardingPolicy.STEP_TOOLS -> renderStep2()
                OnboardingPolicy.STEP_PREREQS -> {
                    prerequisites.refresh()
                    stepContainer.addView(prerequisites.content)
                    startRefreshLoop()
                }
            }
            if (animate) {
                val offset = context.toolPx(18f).toFloat()
                stepContainer.translationX = if (step > prevStep) offset else -offset
                stepContainer.alpha = 0f
                stepContainer.animate().translationX(0f).alpha(1f)
                    .setDuration(240L)
                    .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                    .start()
            } else {
                stepContainer.translationX = 0f
                stepContainer.alpha = 1f
            }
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

        renderStep(session.currentStep, animateContent = false)

        val builtDialog = MaterialAlertDialogBuilder(context)
            .setView(root)
            .setOnDismissListener {
                stopRefreshLoop()
                barAnimations.forEach { it?.cancel() }
                stepContainer.animate().cancel()
                if (activeDialog === dialogRef) activeDialog = null
                if (session.suppressed || suppressDismissAction) return@setOnDismissListener
                if (activeSession === session) activeSession = null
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
                if (reason == OnboardingPolicy.REASON_PHONE_QUICK_INSTALL && !activity.isFinishing && !activity.isDestroyed) {
                    onQuickInstallToCar?.invoke()
                }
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
