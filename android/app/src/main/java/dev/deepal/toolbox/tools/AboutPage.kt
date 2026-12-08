package dev.deepal.toolbox.tools

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.net.Uri
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.Checkable
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.adb.LocalAdbRuntime
import dev.deepal.toolbox.adb.LocalAdbSettings
import dev.deepal.toolbox.adb.LocalAdbStatus
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.ExpandableOptionView
import dev.deepal.toolbox.ui.LocalAdbConfigDialog
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.addCardInset
import dev.deepal.toolbox.ui.addListRow
import dev.deepal.toolbox.ui.addPaneCard
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.addSupportingNotice
import dev.deepal.toolbox.ui.addSupportingSection
import dev.deepal.toolbox.ui.attachPressFeedback
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.cardColumn
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.iconPlate
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.roundedRipple
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.twoPanePageRoot
import dev.deepal.toolbox.ui.updateBadge
import dev.deepal.toolbox.update.GitHubProxyManager
import dev.deepal.toolbox.update.ProxyNode
import dev.deepal.toolbox.update.UpdateCheckResult
import dev.deepal.toolbox.update.UpdateDialog
import dev.deepal.toolbox.update.UpdateManager
import dev.deepal.toolbox.update.UpdatePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AboutPage(private val activity: MainActivity) : ToolPage {
    override var isBusy: Boolean = false
        private set
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var disposed = false
    private var tokenLogJob: Job? = null
    private var tokenInitLogged = false
    private var patExpanded = false
    private var patPanel: LinearLayout? = null
    private var patToggleBadge: MaterialTextView? = null
    private var tokenEditText: TextInputEditText? = null
    private var exportButton: MaterialButton? = null
    private var proxyOptionView: ExpandableOptionView? = null
    private var proxySummaryText: MaterialTextView? = null
    private var localAdbSummaryText: MaterialTextView? = null
    private var cachedLocalAdbStatus: LocalAdbStatus? = null

    init {
        refreshLayout()
    }

    override fun refreshLayout() {
        if (disposed) return
        val context = activity.uiContext
        val versionName = resolveVersionName()
        // 修正版 M3 两窗格：主窗格放版本更新与 GitHub 仓库配置，支持窗格固定 360dp 满高承接应用简介、作者、诊断导出与注意事项。
        // 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            focusContent = { focus -> buildUpdatePane(focus, versionName) },
            supportingContent = { supporting -> buildInfoPane(supporting, versionName) }
        )
        syncExportButton()
        scope.launch {
            val probed = withContext(Dispatchers.IO) {
                runCatching { LocalAdbRuntime.probe(activity.applicationContext) }.getOrNull()
            }
            if (!disposed && probed != null) {
                cachedLocalAdbStatus = probed
                localAdbSummaryText?.setTextAnimated(buildLocalAdbSummaryText(probed))
            }
        }
    }

    /** 主窗格：版本更新与 GitHub 仓库配置。 */
    private fun buildUpdatePane(focus: LinearLayout, versionName: String) {
        val context = activity.uiContext
        val updateCard = context.addPaneCard(focus, "版本更新与 GitHub 仓库")
        context.addCardInset(
            updateCard,
            context.text("支持从 GitHub Release 检测更新，并通过并发测速自动选择最快代理节点。", TextStyles.BodyMedium)
        )

        val speedTestButton = context.button("测速", style = ButtonStyle.TONAL) {}
        speedTestButton.apply {
            minimumHeight = context.dp(48f)
            setOnClickListener {
                isEnabled = false
                proxySummaryText?.setTextAnimated("正在并发测速中…")
                scope.launch {
                    val results = GitHubProxyManager.testAllProxies(activity, force = true)
                    if (disposed) return@launch
                    proxyOptionView?.setItems(buildProxyOptionLabels(), currentProxySelectedIndex()) { index ->
                        handleProxySelection(index)
                    }
                    refreshProxySummary()
                    isEnabled = true
                    val fastest = results.firstOrNull { it.isAvailable }
                    val msg = if (fastest != null) {
                        "测速完成，最优节点：${fastest.node.name} (${fastest.latencyMs}ms)"
                    } else {
                        "测速完成，节点响应超时，已回退直连"
                    }
                    activity.showMessage(msg)
                }
            }
        }
        context.addListRow(column = updateCard, title = "下载加速节点", trailing = speedTestButton)
        proxySummaryText = context.text(buildSpeedTestStatusText(), TextStyles.BodyMedium)
        context.addCardInset(updateCard, proxySummaryText!!)

        val proxyItems = buildProxyOptionLabels()
        proxyOptionView = ExpandableOptionView(context).apply {
            setHeaderText("当前策略：${GitHubProxyManager.getProxySummary(activity)}")
            setItems(proxyItems, currentProxySelectedIndex()) { index ->
                handleProxySelection(index)
            }
        }
        context.addCardInset(updateCard, proxyOptionView!!)

        val openConfig = {
            LocalAdbConfigDialog.show(activity) { status ->
                if (!disposed) {
                    cachedLocalAdbStatus = status
                    localAdbSummaryText?.setTextAnimated(buildLocalAdbSummaryText(status))
                }
            }
        }
        val localAdbConfigButton = context.button("配置", style = ButtonStyle.TONAL) {
            openConfig()
        }.apply {
            minimumHeight = context.dp(48f)
        }
        context.addListRow(
            column = updateCard,
            title = "本机 ADB 与无线调试",
            subtitle = "应用自缩放、强制横屏、自动更新与本机安装共用此通道",
            trailing = localAdbConfigButton,
            onClick = openConfig
        )
        localAdbSummaryText = context.text(
            buildLocalAdbSummaryText(cachedLocalAdbStatus ?: LocalAdbRuntime.cachedStatus()),
            TextStyles.BodyMedium,
            TextTone.SECONDARY
        )
        context.addCardInset(updateCard, localAdbSummaryText!!)

        val startupSwitch = MaterialSwitch(context).apply {
            isChecked = UpdatePreferences.isCheckOnStartup(activity)
            minimumHeight = context.dp(48f)
            setOnCheckedChangeListener { _, isChecked ->
                UpdatePreferences.setCheckOnStartup(activity, isChecked)
                logAction("update", "config", "启动检查更新=$isChecked", DiagnosticResult.SUCCESS)
            }
        }
        context.addListRow(updateCard, "启动时检查更新", trailing = startupSwitch)

        val periodicSwitch = MaterialSwitch(context).apply {
            isChecked = UpdatePreferences.isCheckPeriodic(activity)
            minimumHeight = context.dp(48f)
            setOnCheckedChangeListener { _, isChecked ->
                UpdatePreferences.setCheckPeriodic(activity, isChecked)
                logAction("update", "config", "定时检查更新=$isChecked", DiagnosticResult.SUCCESS)
            }
        }
        context.addListRow(updateCard, "定时检查更新（每 6 小时）", trailing = periodicSwitch)

        val savedToken = UpdatePreferences.getToken(activity)
        val initialPatConfigured = savedToken.trim().isNotEmpty()
        patToggleBadge = context.statusBadge(
            label = if (patExpanded) "收起" else if (initialPatConfigured) "已配置 · 展开" else "展开",
            tone = if (patExpanded || initialPatConfigured) BadgeTone.ACTIVE else BadgeTone.NEUTRAL
        )
        context.addListRow(
            column = updateCard,
            title = "GitHub 访问令牌（可选）",
            subtitle = "正常更新无需填写；遇 GitHub 限流时展开填写可提升配额。",
            trailing = patToggleBadge,
            onClick = { togglePatPanel() }
        )

        val tokenInputLayout = TextInputLayout(context).apply {
            hint = "GitHub 访问令牌 (PAT)"
            helperText = "仅用于提升 GitHub 限流配额，输入即生效，绝不写入日志"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            val corner = context.dp(14f).toFloat()
            setBoxCornerRadii(corner, corner, corner, corner)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val tokenInput = TextInputEditText(tokenInputLayout.context).apply {
            setSingleLine(true)
            inputType = TokenDisplayPolicy.PASSWORD_INPUT_TYPE
            transformationMethod = if (TokenDisplayPolicy.shouldMaskTransformation(TokenDisplayPolicy.DEFAULT_HIDDEN)) {
                PasswordTransformationMethod.getInstance()
            } else {
                null
            }
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setText(savedToken)
            minimumHeight = context.dp(52f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val value = s?.toString().orEmpty()
                    UpdatePreferences.setToken(activity, value)
                    syncPatToggleBadge(value.trim().isNotEmpty())
                    tokenLogJob?.cancel()
                    tokenLogJob = scope.launch {
                        delay(600L)
                        if (!disposed) {
                            logAction(
                                "update",
                                "token_updated",
                                "PAT 配置已更新；已配置=${value.trim().isNotEmpty()}",
                                DiagnosticResult.SUCCESS
                            )
                        }
                    }
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        tokenEditText = tokenInput
        tokenInputLayout.addView(
            tokenInput,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        tokenInputLayout.setEndIconOnClickListener { iconView ->
            val selectionStart = tokenInput.selectionStart
            val selectionEnd = tokenInput.selectionEnd
            val currentlyHidden = tokenInput.transformationMethod is PasswordTransformationMethod
            val nextHidden = TokenDisplayPolicy.nextHiddenState(currentlyHidden)
            tokenInput.transformationMethod = if (TokenDisplayPolicy.shouldMaskTransformation(nextHidden)) {
                PasswordTransformationMethod.getInstance()
            } else {
                null
            }
            if (selectionStart >= 0 && selectionEnd >= 0) {
                val maxLength = tokenInput.text?.length ?: 0
                tokenInput.setSelection(
                    selectionStart.coerceAtMost(maxLength),
                    selectionEnd.coerceAtMost(maxLength)
                )
            }
            (iconView as? Checkable)?.isChecked = !nextHidden
            tokenInputLayout.refreshEndIconDrawableState()
            logAction(
                "update",
                "token_visibility",
                TokenDisplayPolicy.formatVisibilityLogDetail(
                    hidden = nextHidden,
                    configured = tokenInput.text?.toString()?.trim()?.isNotEmpty() == true,
                    isInitial = false
                ),
                DiagnosticResult.SUCCESS
            )
        }
        if (!tokenInitLogged) {
            tokenInitLogged = true
            logAction(
                "update",
                "token_visibility",
                TokenDisplayPolicy.formatVisibilityLogDetail(
                    hidden = tokenInput.transformationMethod is PasswordTransformationMethod,
                    configured = initialPatConfigured,
                    isInitial = true
                ),
                DiagnosticResult.SUCCESS
            )
        }
        patPanel = context.cardColumn().apply {
            visibility = if (patExpanded) View.VISIBLE else View.GONE
            context.addCardInset(this, tokenInputLayout)
        }
        context.addCardInset(updateCard, patPanel!!)

        val checkButton = context.button("立即检查更新", style = ButtonStyle.FILLED) {}
        checkButton.setOnClickListener {
            checkButton.isEnabled = false
            checkButton.text = "正在检查更新…"
            scope.launch {
                val result = UpdateManager.checkUpdate(activity, forceManual = true)
                if (disposed) return@launch
                checkButton.isEnabled = true
                checkButton.text = "立即检查更新"
                when (result) {
                    is UpdateCheckResult.HasUpdate -> {
                        UpdateDialog.show(activity, result.release, activity.uiContext)
                    }
                    is UpdateCheckResult.NoUpdate -> {
                        activity.showMessage("当前已是最新版本 (v$versionName)")
                    }
                    is UpdateCheckResult.Error -> {
                        activity.showError(result.message)
                    }
                }
            }
        }
        context.addCardInset(updateCard, checkButton)
    }

    /** 支持窗格：应用简介、作者、诊断导出与注意事项（无嵌套卡片）。 */
    private fun buildInfoPane(supporting: LinearLayout, versionName: String) {
        val context = activity.uiContext
        val heroSection = context.addSupportingSection(supporting)
        val heroRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandIcon = context.iconPlate(
            iconRes = R.drawable.ic_toolbox,
            boxSizeDp = 52f,
            iconSizeDp = 28f,
            cornerDp = 26f,
            backgroundColor = R.color.deepal_primary,
            iconTint = R.color.deepal_on_primary
        )
        heroRow.addView(
            brandIcon,
            LinearLayout.LayoutParams(context.dp(52f), context.dp(52f)).apply {
                marginEnd = context.dp(14f)
            }
        )
        val heroTexts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        heroTexts.addView(context.text("深蓝L06工具箱", TextStyles.TitleLarge, TextTone.PRIMARY))
        context.addSpace(heroTexts, 6)
        heroTexts.addView(
            context.statusBadge("v$versionName · Build ${BuildConfig.VERSION_CODE}", BadgeTone.ACTIVE),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(heroTexts, 8)
        heroTexts.addView(
            context.text(
                "专为深蓝 L06 车机打造的原生实用工具箱，核心功能本地运行（仅歌词搜索与版本更新联网），无需注册账号，不收集个人隐私。",
                TextStyles.BodyMedium,
                TextTone.SECONDARY
            )
        )
        // allow-two-column: 简介行内图标与文字左右排布，不是双列面板
        heroRow.addView(heroTexts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        heroSection.addView(
            heroRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val authorSection = context.addSupportingSection(supporting)
        val authorRow = buildAuthorRow().apply {
            background = context.roundedRipple(Color.TRANSPARENT, cornerDp = 14f)
            isClickable = true
            isFocusable = true
            attachPressFeedback(0.975f)
            setOnClickListener {
                logAction("about", "author_link", "点击作者 GitHub 主页", DiagnosticResult.START)
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/yukiryo")))
                }.onFailure { error ->
                    ToolboxDiagnostics.eventChain("about", "link", "打开作者主页失败", error)
                    activity.showMessage("此设备未检测到浏览器，可前往 github.com/yukiryo")
                }
            }
        }
        authorSection.addView(
            authorRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val guideSection = context.addSupportingSection(supporting, "新手引导")
        context.addSpace(guideSection, 6)
        guideSection.addView(
            context.text("快速回顾 6 大工具说明与本机 ADB 等常用环境状态。", TextStyles.BodyMedium)
        )
        context.addSpace(guideSection, 12)
        val replayOnboardingButton = context.button("重新查看新手引导", style = ButtonStyle.TONAL) {
            logAction("about", "replay_onboarding", "用户在关于页手动重新查看新手引导", DiagnosticResult.START)
            activity.showOnboarding(manual = true)
        }
        guideSection.addView(
            replayOnboardingButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val diagSection = context.addSupportingSection(supporting, "诊断与反馈")
        context.addSpace(diagSection, 6)
        diagSection.addView(
            context.text("遇到功能异常时，可导出已自动脱敏的本地诊断日志，便于快速定位问题。", TextStyles.BodyMedium)
        )
        context.addSpace(diagSection, 12)
        exportButton = context.button("导出诊断日志", style = ButtonStyle.TONAL) {
            activity.exportDiagnostics { busy ->
                exportButton?.let { btn ->
                    btn.isEnabled = !busy
                    btn.text = if (busy) "正在整理诊断日志…" else "导出诊断日志"
                }
            }
        }
        diagSection.addView(
            exportButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        context.addSupportingNotice(
            supporting,
            "注意事项",
            listOf(
                "本项目基于 GNU GPL-3.0 协议开源，欢迎在遵循 GPL-3.0 协议的前提下自由学习、使用、修改与分发。",
                "行车安全第一，所有应用调试与功能配置请在车辆静止并挂入 P 档时进行。",
                "卸载工具箱会清除本机重签名身份，后续修改的安装包覆盖更新旧版时需留意签名与数据。"
            )
        )
    }

    private fun buildAuthorRow(): LinearLayout {
        val context = activity.uiContext
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(4f), context.dp(6f), context.dp(4f), context.dp(6f))
            val avatarSize = context.dp(52f)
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
            addView(
                avatar,
                LinearLayout.LayoutParams(avatarSize, avatarSize).apply { marginEnd = context.dp(14f) }
            )
            val info = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            info.addView(context.text("雪凌Yukiryo", TextStyles.TitleMedium))
            context.addSpace(info, 2)
            info.addView(context.text("mtf🏳️‍⚧️ · Indie Developer", TextStyles.BodyMedium))
            context.addSpace(info, 4)
            info.addView(context.text("github.com/yukiryo", TextStyles.LabelLarge, TextTone.ACCENT))
            // allow-two-column: 作者头像与简介左右排布，不是双列面板
            addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun buildProxyOptionLabels(): List<String> = buildList {
        val latencies = UpdatePreferences.getCachedSpeedTest(activity)?.latencies.orEmpty()
        fun withLatency(label: String, nodeId: String): String {
            val latency = latencies[nodeId] ?: return label
            return if (latency > 0L) "$label · ${latency}ms" else "$label · 超时"
        }
        add("自动测速选择（推荐）")
        add(withLatency("直连 GitHub (raw)", ProxyNode.RAW.id))
        GitHubProxyManager.BUILTIN_PROXIES.forEach { node ->
            add(withLatency(node.name, node.id))
        }
        add("自定义代理地址…")
    }

    private fun currentProxySelectedIndex(): Int {
        val mode = UpdatePreferences.getProxyMode(activity)
        val selectedId = UpdatePreferences.getSelectedProxyId(activity)
        return when (mode) {
            UpdatePreferences.PROXY_MODE_AUTO -> 0
            UpdatePreferences.PROXY_MODE_RAW -> 1
            UpdatePreferences.PROXY_MODE_SPECIFIC -> {
                val idx = GitHubProxyManager.BUILTIN_PROXIES.indexOfFirst { it.id == selectedId }
                if (idx >= 0) idx + 2 else 0
            }
            UpdatePreferences.PROXY_MODE_CUSTOM -> 2 + GitHubProxyManager.BUILTIN_PROXIES.size
            else -> 0
        }
    }

    private fun handleProxySelection(index: Int) {
        val customIndex = 2 + GitHubProxyManager.BUILTIN_PROXIES.size
        when (index) {
            0 -> {
                UpdatePreferences.setProxyMode(activity, UpdatePreferences.PROXY_MODE_AUTO)
                logAction("update", "proxy_mode", "切换代理策略=自动测速", DiagnosticResult.SUCCESS)
                refreshProxySummary()
            }
            1 -> {
                UpdatePreferences.setProxyMode(activity, UpdatePreferences.PROXY_MODE_RAW)
                logAction("update", "proxy_mode", "切换代理策略=直连", DiagnosticResult.SUCCESS)
                refreshProxySummary()
            }
            in 2 until customIndex -> {
                val proxy = GitHubProxyManager.BUILTIN_PROXIES[index - 2]
                UpdatePreferences.setProxyMode(activity, UpdatePreferences.PROXY_MODE_SPECIFIC)
                UpdatePreferences.setSelectedProxyId(activity, proxy.id)
                logAction("update", "proxy_mode", "切换代理策略=指定节点(${proxy.id})", DiagnosticResult.SUCCESS)
                refreshProxySummary()
            }
            customIndex -> promptCustomProxyUrl()
        }
    }

    private fun refreshProxySummary() {
        val summary = GitHubProxyManager.getProxySummary(activity)
        proxySummaryText?.setTextAnimated(buildSpeedTestStatusText())
        proxyOptionView?.setHeaderText("当前策略：$summary")
        proxyOptionView?.setSelectedIndex(currentProxySelectedIndex())
    }

    private fun buildSpeedTestStatusText(): String {
        val cached = UpdatePreferences.getCachedSpeedTest(activity)
        return when {
            cached == null -> "点击右侧测试各节点延迟"
            cached.bestLatency > 0L -> "最快节点：${cached.bestName} (${cached.bestLatency}ms)"
            else -> "最近测速超时，下载时自动回退直连"
        }
    }

    private fun promptCustomProxyUrl() {
        val context = activity.uiContext
        val box = TextInputLayout(context).apply {
            hint = "https://your-proxy.com/"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            val corner = context.dp(14f).toFloat()
            setBoxCornerRadii(corner, corner, corner, corner)
            val pad = context.dp(20f)
            setPadding(pad, context.dp(12f), pad, 0)
        }
        val input = TextInputEditText(box.context).apply {
            setText(UpdatePreferences.getCustomProxyUrl(activity))
            setSingleLine(true)
        }
        box.addView(input)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("设置自定义代理")
            .setMessage("请输入代理服务前缀 URL（仅支持 https:// 开头），留空则切回自动测速。")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val url = input.text?.toString()?.trim().orEmpty()
                when {
                    url.isBlank() -> {
                        UpdatePreferences.setCustomProxyUrl(activity, "")
                        UpdatePreferences.setProxyMode(activity, UpdatePreferences.PROXY_MODE_AUTO)
                        logAction("update", "proxy_custom", "清空自定义代理，回退自动测速", DiagnosticResult.SUCCESS)
                        refreshProxySummary()
                    }
                    CustomProxyUrlPolicy.isValidHttpsUrl(url) -> {
                        UpdatePreferences.setCustomProxyUrl(activity, url)
                        UpdatePreferences.setProxyMode(activity, UpdatePreferences.PROXY_MODE_CUSTOM)
                        logAction("update", "proxy_custom", "已保存自定义代理地址", DiagnosticResult.SUCCESS)
                        refreshProxySummary()
                    }
                    else -> {
                        activity.showError("代理地址格式不正确，仅支持 https:// 开头的地址。")
                        refreshProxySummary()
                    }
                }
            }
            .setNegativeButton("取消") { _, _ -> refreshProxySummary() }
            .create()
        dialog.show()
        activity.fitDialogWindow(dialog)
    }

    private fun buildLocalAdbSummaryText(status: LocalAdbStatus?): String {
        val port = LocalAdbSettings.getPort(activity)
        val wireless = LocalAdbSettings.isWirelessEnabled(activity)
        val wirelessLabel = if (wireless) "已启用本机无线调试兜底" else "未配置本机无线调试兜底"
        val statusText = status?.message ?: "正在检测本机 ADB 状态…"
        return "$statusText\n直连端口：$port · $wirelessLabel"
    }

    private fun togglePatPanel() {
        patExpanded = !patExpanded
        patPanel?.visibility = if (patExpanded) View.VISIBLE else View.GONE
        val configured = tokenEditText?.text?.toString()?.trim()?.isNotEmpty() == true
        syncPatToggleBadge(configured)
        logAction(
            "update",
            "token_panel",
            "切换 PAT 配置区展开状态=$patExpanded；已配置=$configured",
            DiagnosticResult.SUCCESS
        )
    }

    private fun syncPatToggleBadge(configured: Boolean) {
        val label = when {
            patExpanded -> "收起"
            configured -> "已配置 · 展开"
            else -> "展开"
        }
        val tone = if (patExpanded || configured) BadgeTone.ACTIVE else BadgeTone.NEUTRAL
        patToggleBadge?.updateBadge(label, tone)
    }

    private fun syncExportButton() {
        val busy = activity.isExportingDiagnostics
        exportButton?.let { btn ->
            btn.isEnabled = !busy
            btn.text = if (busy) "正在整理诊断日志…" else "导出诊断日志"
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

    override fun cancel() = dispose()

    override fun dispose() {
        if (disposed) return
        disposed = true
        tokenLogJob?.cancel()
        scope.cancel(CancellationException("页面已关闭"))
    }
}

object TokenDisplayPolicy {
    const val DEFAULT_HIDDEN: Boolean = true
    const val PASSWORD_INPUT_TYPE: Int =
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

    fun nextHiddenState(currentlyHidden: Boolean): Boolean = !currentlyHidden

    fun shouldMaskTransformation(hidden: Boolean): Boolean = hidden

    fun visibilityLabel(hidden: Boolean): String = if (hidden) "隐藏" else "明文"

    fun formatVisibilityLogDetail(hidden: Boolean, configured: Boolean, isInitial: Boolean): String {
        val state = visibilityLabel(hidden)
        return if (isInitial) {
            "关于页 PAT 初始化显示状态=$state；已配置=$configured"
        } else {
            "切换 PAT 显示状态=$state；已配置=$configured"
        }
    }
}

object CustomProxyUrlPolicy {
    fun isValidHttpsUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("https://", ignoreCase = true) && trimmed.length > "https://".length
    }
}
