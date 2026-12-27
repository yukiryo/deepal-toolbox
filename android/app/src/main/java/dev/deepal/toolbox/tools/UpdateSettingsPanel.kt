package dev.deepal.toolbox.tools

import android.graphics.Color
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Checkable
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doOnTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.companion.CompanionRow
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.update.GitHubProxyManager
import dev.deepal.toolbox.update.ProxyNode
import dev.deepal.toolbox.update.SpeedTextPolicy
import dev.deepal.toolbox.update.UpdatePreferences
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal class UpdateSettingsPanel(
    private val activity: MainActivity,
    private val state: State,
    private val compact: Boolean
) {
    class State {
        var active: UpdateSettingsPanel? = null
        var proxyDialog: AlertDialog? = null
        var refreshing = false
        var testing = false
        var patExpanded = false
        var tokenInitLogged = false
    }

    private val context = activity.uiContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var disposed = false
    private var tokenLogJob: Job? = null
    private val proxyOption = ExpandableOptionView(context)
    private val proxySummary = context.text(speedSummary(), TextStyles.BodyMedium)
    private val speedButton = context.button("测速", ButtonStyle.TONAL) { testSpeed() }
    private val checkButton: View = if (compact) CompanionRow(
        context, Glyph.RETRY, "检查更新", "当前版本 v${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}", ::checkForUpdate
    ) else context.button("立即检查更新") { checkForUpdate() }
    private val enableCheck = Runnable { checkButton.isEnabled = true }
    private val patPanel = context.cardColumn()
    private lateinit var patBadge: MaterialTextView
    private lateinit var tokenInput: TextInputEditText

    fun addTo(parent: LinearLayout) {
        val card = if (compact) {
            context.column(0).apply {
                addView(context.text("版本与更新", TextStyles.TitleMedium, TextTone.PRIMARY))
                context.addSpace(this, 8)
                addView(checkButton)
                addUpdateSwitches(this)
                parent.addView(this)
            }
        } else {
            context.addM3ePaneCard(parent, "版本更新与 GitHub 仓库", Glyph.INSTALL)
        }
        speedButton.minimumHeight = context.dp(48f)
        if (compact) {
            context.addM3eRow(card, "下载加速节点", speedButton, detail = proxySummary, glyph = Glyph.WIFI)
        } else {
            val description = "支持从 GitHub Release 检测更新，按真实下载速度并发测速选择最快节点，并在线刷新节点列表。"
            context.addCardInset(card, context.text(description, TextStyles.BodyMedium))
            context.addM3eRow(card, "下载加速节点", speedButton)
            context.addCardInset(card, proxySummary)
        }
        state.active = this
        state.proxyDialog?.let { activity.fitDialogWindow(it) }
        bindProxyOptions()
        syncSpeed()
        if (!state.refreshing) {
            state.refreshing = true
            activity.lifecycleScope.launch {
                try {
                    val refreshed = runCatching {
                        GitHubProxyManager.refreshRemoteProxyNodes(activity.applicationContext, force = false)
                    }.getOrDefault(false)
                    ensureActive()
                    if (refreshed) state.active?.bindProxyOptions()
                } finally {
                    state.refreshing = false
                }
            }
        }
        context.addCardInset(card, proxyOption)
        if (!compact) addUpdateSwitches(card)
        addTokenSettings(card)
        if (!compact) context.addCardInset(card, checkButton)
    }

    private fun addUpdateSwitches(card: LinearLayout) {
        addSwitch(card, "启动时检查更新", UpdatePreferences.isCheckOnStartup(activity)) { enabled ->
            UpdatePreferences.setCheckOnStartup(activity, enabled)
            logAction("update", "config", "启动检查更新=$enabled", DiagnosticResult.SUCCESS)
        }
        addSwitch(card, "定时检查更新（每 6 小时）", UpdatePreferences.isCheckPeriodic(activity)) { enabled ->
            UpdatePreferences.setCheckPeriodic(activity, enabled)
            logAction("update", "config", "定时检查更新=$enabled", DiagnosticResult.SUCCESS)
        }
    }

    private fun addSwitch(card: LinearLayout, title: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
        val control = MaterialSwitch(context).apply {
            isChecked = checked
            minimumHeight = context.dp(48f)
            if (compact) contentDescription = title
            setOnCheckedChangeListener { _, enabled -> onChanged(enabled) }
        }
        context.addM3eRow(card, title, control, glyph = if (compact) Glyph.RETRY else null)
    }

    private fun syncSpeed() {
        speedButton.isEnabled = !state.testing
        proxySummary.setTextAnimated(if (state.testing) "正在按真实下载速度测速…" else speedSummary())
    }

    private fun testSpeed() {
        if (disposed || state.testing) return
        state.testing = true
        syncSpeed()
        activity.lifecycleScope.launch {
            try {
                val results = GitHubProxyManager.testAllProxies(activity.applicationContext, force = true)
                ensureActive()
                state.active?.bindProxyOptions()
                val fastest = results.firstOrNull { it.isAvailable }
                val message = if (fastest == null) "测速完成，节点响应超时，已回退直连"
                    else "测速完成，最快节点：${fastest.node.name}（${SpeedTextPolicy.formatSpeedDetail(fastest.speedBps, fastest.latencyMs)}）"
                activity.showMessage(message)
            } catch (cancelled: CancellationException) {
                logAction("update", "speed_test", "页面已关闭，取消测速", DiagnosticResult.FAILURE)
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                ToolboxDiagnostics.eventChain("update", "speed_test", "测速失败", error)
                activity.showMessage("测速失败，请稍后重试。")
            } finally {
                state.testing = false
                state.active?.syncSpeed()
            }
        }
    }

    private fun bindProxyOptions() {
        val nodes = configuredNodes()
        val cached = UpdatePreferences.getCachedSpeedTest(activity)
        val latencies = cached?.latencies.orEmpty()
        val speeds = cached?.speeds.orEmpty()
        fun withSpeed(label: String, id: String): String {
            val latency = latencies[id] ?: return label
            if (latency <= 0L) return "$label · 超时"
            return "$label · ${SpeedTextPolicy.formatSpeedDetail(speeds[id] ?: 0L, latency)}"
        }
        val items = buildList {
            add("自动测速选择（推荐）")
            add(withSpeed("直连 GitHub (raw)", ProxyNode.RAW.id))
            nodes.forEach { node -> add(withSpeed(node.name, node.id)) }
            add("自定义代理地址…")
        }
        proxyOption.setItems(items, selectedIndex(nodes), ::selectProxy)
        updateProxyHeader()
    }

    private fun configuredNodes(): List<ProxyNode> =
        GitHubProxyManager.getConfiguredProxyNodes(activity)

    private fun selectedIndex(nodes: List<ProxyNode> = configuredNodes()) = ProxySelectionPolicy.selectedIndex(
        UpdatePreferences.getProxyMode(activity), UpdatePreferences.getSelectedProxyId(activity), nodes
    )

    private fun selectProxy(index: Int) {
        val nodes = configuredNodes()
        when (index) {
            0 -> {
                UpdatePreferences.setProxyMode(activity, UpdatePreferences.PROXY_MODE_AUTO)
                logAction("update", "proxy_mode", "切换代理策略=自动测速", DiagnosticResult.SUCCESS)
            }
            1 -> {
                UpdatePreferences.setProxyMode(activity, UpdatePreferences.PROXY_MODE_RAW)
                logAction("update", "proxy_mode", "切换代理策略=直连", DiagnosticResult.SUCCESS)
            }
            ProxySelectionPolicy.customIndex(nodes) -> return promptCustomProxyUrl()
            else -> {
                val node = nodes.getOrNull(index - 2) ?: return
                UpdatePreferences.setProxyMode(activity, UpdatePreferences.PROXY_MODE_SPECIFIC)
                UpdatePreferences.setSelectedProxyId(activity, node.id)
                logAction("update", "proxy_mode", "切换代理策略=指定节点(${node.id})", DiagnosticResult.SUCCESS)
            }
        }
        updateProxyHeader()
    }

    private fun updateProxyHeader() {
        val nodes = configuredNodes()
        val index = selectedIndex(nodes)
        val summary = if (compact) when (index) {
            0 -> "自动测速（推荐）"
            1 -> "直连 GitHub"
            ProxySelectionPolicy.customIndex(nodes) -> "自定义代理"
            else -> nodes.getOrNull(index - 2)?.name ?: "自动测速（推荐）"
        } else "当前策略：${GitHubProxyManager.getProxySummary(activity)}"
        proxyOption.setHeaderText(summary)
        proxyOption.setSelectedIndex(index)
    }

    private fun speedSummary(): String {
        val cached = UpdatePreferences.getCachedSpeedTest(activity)
        return when {
            cached == null -> if (compact) "测速后显示各节点下载速度" else "点击右侧按真实下载速度测速"
            cached.bestLatency > 0L -> "最快节点：${cached.bestName}（${SpeedTextPolicy.formatSpeedDetail(cached.bestSpeed, cached.bestLatency)}）"
            else -> "最近测速超时，下载时自动回退直连"
        }
    }

    private fun promptCustomProxyUrl() {
        if (disposed || state.proxyDialog != null) return
        val box = outlinedInput("https://your-proxy.com/").apply {
            setPadding(context.dp(20f), context.dp(12f), context.dp(20f), 0)
        }
        val input = TextInputEditText(box.context).apply {
            setSingleLine(true)
            setText(UpdatePreferences.getCustomProxyUrl(activity))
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
                    }
                    CustomProxyUrlPolicy.isValidHttpsUrl(url) -> {
                        UpdatePreferences.setCustomProxyUrl(activity, url)
                        UpdatePreferences.setProxyMode(activity, UpdatePreferences.PROXY_MODE_CUSTOM)
                        logAction("update", "proxy_custom", "已保存自定义代理地址", DiagnosticResult.SUCCESS)
                    }
                    else -> {
                        logAction("update", "proxy_custom", "代理地址格式不正确", DiagnosticResult.FAILURE)
                        activity.showError("代理地址格式不正确，仅支持 https:// 开头的地址。")
                    }
                }
            }
            .setNegativeButton("取消", null)
            .setOnDismissListener { dismissed ->
                if (state.proxyDialog === dismissed) {
                    state.proxyDialog = null
                    state.active?.updateProxyHeader()
                }
            }
            .create()
        state.proxyDialog = dialog
        dialog.show()
        activity.fitDialogWindow(dialog)
    }

    private fun outlinedInput(label: String) = TextInputLayout(context).apply {
        hint = label
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        val corner = context.dp(14f).toFloat()
        setBoxCornerRadii(corner, corner, corner, corner)
    }

    private fun addTokenSettings(card: LinearLayout) {
        val title = "GitHub 访问令牌（可选）"
        val subtitle = "正常更新无需填写；仅当检查更新回退到 GitHub API 遇限流时展开填写可提升配额。"
        val savedToken = UpdatePreferences.getToken(activity)
        val configured = savedToken.isNotBlank()
        patBadge = context.statusBadge(patLabel(configured), patTone(configured))
        context.addM3eRow(card, title, patBadge,
            detail = context.text(if (compact) "正常更新无需填写" else subtitle, TextStyles.BodyMedium, TextTone.SECONDARY),
            glyph = if (compact) Glyph.LINK else Glyph.INFO, last = compact
        )
        card.getChildAt(card.childCount - 1)?.setOnClickListener { togglePatPanel() }
        val box = outlinedInput(if (compact) "访问令牌 (PAT)" else "GitHub 访问令牌 (PAT)").apply {
            helperText = "仅用于提升 GitHub 限流配额，输入即生效，绝不写入日志"
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            isSaveEnabled = false
        }
        tokenInput = TextInputEditText(box.context).apply {
            setSingleLine(true)
            inputType = TokenDisplayPolicy.PASSWORD_INPUT_TYPE
            transformationMethod = PasswordTransformationMethod.getInstance()
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            setText(savedToken)
            minimumHeight = context.dp(52f)
            doOnTextChanged { text, _, _, _ ->
                val value = text?.toString().orEmpty()
                UpdatePreferences.setToken(activity, value)
                val hasToken = value.isNotBlank()
                patBadge.updateBadge(patLabel(hasToken), patTone(hasToken))
                logTokenChange(hasToken)
            }
        }
        box.addView(tokenInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.setEndIconOnClickListener { icon ->
            val start = tokenInput.selectionStart
            val end = tokenInput.selectionEnd
            val hidden = TokenDisplayPolicy.nextHiddenState(tokenInput.transformationMethod is PasswordTransformationMethod)
            tokenInput.transformationMethod = if (TokenDisplayPolicy.shouldMaskTransformation(hidden)) {
                PasswordTransformationMethod.getInstance()
            } else null
            if (start >= 0 && end >= 0) {
                val length = tokenInput.length()
                tokenInput.setSelection(start.coerceAtMost(length), end.coerceAtMost(length))
            }
            (icon as? Checkable)?.isChecked = !hidden
            box.refreshEndIconDrawableState()
            logVisibility(hidden, isInitial = false)
        }
        if (!state.tokenInitLogged) {
            state.tokenInitLogged = true
            logVisibility(TokenDisplayPolicy.DEFAULT_HIDDEN, isInitial = true)
        }
        patPanel.visibility = if (state.patExpanded) View.VISIBLE else View.GONE
        if (compact) patPanel.addView(context.text(subtitle, TextStyles.BodyMedium, TextTone.SECONDARY))
        context.addCardInset(patPanel, box)
        context.addCardInset(card, patPanel)
    }

    private fun logTokenChange(configured: Boolean) {
        tokenLogJob?.cancel()
        tokenLogJob = scope.launch {
            delay(600L)
            logAction("update", "token_updated", TokenDisplayPolicy.formatConfigurationLogDetail(configured), DiagnosticResult.SUCCESS)
        }
    }

    private fun logVisibility(hidden: Boolean, isInitial: Boolean) {
        val detail = TokenDisplayPolicy.formatVisibilityLogDetail(hidden, !tokenInput.text.isNullOrBlank(), isInitial, compact)
        logAction("update", "token_visibility", detail, DiagnosticResult.SUCCESS)
    }

    private fun togglePatPanel() {
        state.patExpanded = !state.patExpanded
        patPanel.visibility = if (state.patExpanded) View.VISIBLE else View.GONE
        val configured = !tokenInput.text.isNullOrBlank()
        patBadge.updateBadge(patLabel(configured), patTone(configured))
        logAction("update", "token_panel", "切换 PAT 配置区展开状态=${state.patExpanded}；已配置=$configured", DiagnosticResult.SUCCESS)
    }

    private fun patLabel(configured: Boolean) = when {
        state.patExpanded -> "收起"
        configured -> "已配置 · 展开"
        else -> "展开"
    }

    private fun patTone(configured: Boolean) = if (state.patExpanded || configured) BadgeTone.ACTIVE else BadgeTone.NEUTRAL

    private fun checkForUpdate() {
        if (disposed) return
        checkButton.isEnabled = false
        activity.checkManualUpdate()
        checkButton.postDelayed(enableCheck, 1500L)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        if (state.active === this) state.active = null
        scope.cancel()
        checkButton.removeCallbacks(enableCheck)
        if (activity.isFinishing || activity.isDestroyed) {
            state.proxyDialog?.dismiss()
            state.proxyDialog = null
        }
        if (::tokenInput.isInitialized) tokenInput.transformationMethod = PasswordTransformationMethod.getInstance()
    }
}

internal object ProxySelectionPolicy {
    fun customIndex(nodes: List<ProxyNode>): Int = nodes.size + 2

    fun selectedIndex(
        mode: String,
        selectedId: String,
        nodes: List<ProxyNode> = GitHubProxyManager.BUILTIN_PROXIES
    ): Int = when (mode) {
        UpdatePreferences.PROXY_MODE_RAW -> 1
        UpdatePreferences.PROXY_MODE_SPECIFIC -> {
            val index = nodes.indexOfFirst { it.id == selectedId }
            if (index >= 0) index + 2 else 0
        }
        UpdatePreferences.PROXY_MODE_CUSTOM -> customIndex(nodes)
        else -> 0
    }
}

object TokenDisplayPolicy {
    const val DEFAULT_HIDDEN: Boolean = true
    const val PASSWORD_INPUT_TYPE: Int =
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

    fun nextHiddenState(currentlyHidden: Boolean): Boolean = !currentlyHidden

    fun shouldMaskTransformation(hidden: Boolean): Boolean = hidden

    fun visibilityLabel(hidden: Boolean): String = if (hidden) "隐藏" else "明文"

    fun formatConfigurationLogDetail(configured: Boolean): String = "PAT 配置已更新；已配置=$configured"

    fun formatVisibilityLogDetail(hidden: Boolean, configured: Boolean, isInitial: Boolean, compact: Boolean = false): String {
        val state = visibilityLabel(hidden)
        return if (isInitial) {
            val page = if (compact) "更多" else "关于"
            "${page}页 PAT 初始化显示状态=$state；已配置=$configured"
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
