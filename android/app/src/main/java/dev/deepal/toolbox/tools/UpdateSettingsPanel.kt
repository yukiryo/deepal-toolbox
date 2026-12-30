package dev.deepal.toolbox.tools

import android.graphics.Rect
import android.text.InputType
import android.text.method.TransformationMethod
import android.view.View
import android.view.inputmethod.EditorInfo

import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doOnTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.companion.CompanionRow
import dev.deepal.toolbox.companion.phoneItem
import dev.deepal.toolbox.companion.phoneCompact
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
        val expanded = mutableSetOf<String>()
        private var refreshStarted = false
        var testing = false
            private set

        fun beginRefresh(): Boolean {
            if (refreshStarted) return false
            refreshStarted = true
            return true
        }

        fun beginTest(): Boolean {
            if (testing) return false
            testing = true
            return true
        }

        fun finishTest() { testing = false }
        var tokenInitLogged = false
    }

    private val context = activity.uiContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var disposed = false
    private var tokenLogJob: Job? = null
    private val proxyOption = ExpandableOptionView(context).apply {
        radius = context.toolPx(16f).toFloat()
        strokeWidth = 0
        setCardBackgroundColor(context.colorOf(R.color.tool_low))
        setAlwaysExpanded(true)
    }
    private val proxySummary = summary(speedSummary())
    private val speedButton = context.toolButton("测速", Glyph.RETRY, ButtonStyle.TONAL) { testSpeed() }
    private val checkButton: View by lazy {
        if (compact) CompanionRow(context, Glyph.RETRY, "检查更新", version, ::checkForUpdate, last = false)
        else carCheck
    }
    private val version = "当前版本 v${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}"
    private lateinit var carCheck: View
    private val enableCheck = Runnable { if (!disposed) checkButton.isEnabled = true }
    private var patBadge: MaterialTextView? = null
    private lateinit var patPanel: LinearLayout
    private lateinit var tokenInput: TextInputEditText
    private var proxyLabel: MaterialTextView? = null

    private fun summary(text: String) = context.caption(text, 14f, context.colorOf(dev.deepal.toolbox.R.color.tool_muted))

    fun addTo(parent: LinearLayout) {
        val card = if (compact) {
            parent.phoneItem(context.caption("版本与更新", 14f, context.colorOf(R.color.tool_primary), true).apply {
                minimumHeight = context.toolPx(19f)
            })
            context.column(0).apply {
                parent.phoneItem(this)
                addView(checkButton)
                addUpdateSwitches(this)
                val label = summary("")
                proxyLabel = label
                val nodes = SettingsDisclosure(this, "下载加速节点", Glyph.WIFI, label,
                    state.expanded, "update.proxy_details")
                nodes.row.minimumHeight = phoneHeight()
                nodes.details.addView(proxySummary)
                context.addCardInset(nodes.details, speedButton)
                context.addCardInset(nodes.details, proxyOption)
            }
        } else {
            context.toolGroup(parent).apply {
                carCheck = mediaRow("检查更新", Glyph.RETRY, summary(version), action = ::checkForUpdate)
                addUpdateSwitches(this)
                val label = summary("")
                proxyLabel = label
                val nodes = SettingsDisclosure(this, "下载加速节点", Glyph.WIFI, label,
                    state.expanded, "update.proxy_details").details
                nodes.addView(proxySummary)
                context.addCardInset(nodes, speedButton)
                context.addCardInset(nodes, proxyOption)
            }
        }
        state.active = this
        state.proxyDialog?.let { activity.fitDialogWindow(it) }
        bindProxyOptions()
        syncSpeed()
        if (state.beginRefresh()) {
            activity.lifecycleScope.launch {
                try {
                    val refreshed = GitHubProxyManager.refreshRemoteProxyNodes(activity.applicationContext, force = false)
                    ensureActive()
                    if (refreshed) state.active?.bindProxyOptions()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    logAction("update", "proxy_refresh", "type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
                }
            }
        }
        addTokenSettings(card)
    }

    private fun addUpdateSwitches(card: LinearLayout) {
        addSwitch(card, "启动时检查更新", UpdatePreferences.isCheckOnStartup(activity), glyph = Glyph.OK) { enabled ->
            UpdatePreferences.setCheckOnStartup(activity, enabled)
            logAction("update", "config", "启动检查更新=$enabled", DiagnosticResult.SUCCESS)
        }
        addSwitch(card, "定时检查更新", UpdatePreferences.isCheckPeriodic(activity), "每 6 小时", glyph = Glyph.CLOCK) { enabled ->
            UpdatePreferences.setCheckPeriodic(activity, enabled)
            logAction("update", "config", "定时检查更新=$enabled", DiagnosticResult.SUCCESS)
        }
    }

    private fun addSwitch(
        card: LinearLayout,
        title: String,
        checked: Boolean,
        hint: String? = null,
        glyph: Glyph = Glyph.TUNE,
        onChanged: (Boolean) -> Unit
    ) {
        if (!compact) {
            context.addToolSwitch(card, title, checked, hint, glyph = glyph, onChange = onChanged)
            return
        }
        val row = context.addToolSwitch(card, title, checked, hint, glyph = glyph, onChange = onChanged)
        row.minimumHeight = if (hint == null) context.toolPx(if (context.phoneCompact) 56f else 60f) else phoneHeight()
    }

    private fun phoneHeight() = context.toolPx(if (context.phoneCompact) 65f else 69f)

    private fun syncSpeed() {
        speedButton.isEnabled = !state.testing
        proxySummary.setTextAnimated(if (state.testing) "正在按真实下载速度测速…" else speedSummary())
        if (compact) updateProxyHeader()
    }

    private fun testSpeed() {
        if (disposed || !state.beginTest()) return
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
                state.finishTest()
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
        val summary = when (index) {
            0 -> "自动测速（推荐）"
            1 -> "直连 GitHub"
            ProxySelectionPolicy.customIndex(nodes) -> "自定义代理"
            else -> nodes.getOrNull(index - 2)?.name ?: "自动测速（推荐）"
        }
        proxyLabel?.text = when {
            compact && state.testing -> "正在测速…"
            index == 0 -> "自动测速选择"
            else -> summary
        }
        proxyOption.setHeaderText(summary)
        proxyOption.setSelectedIndex(index)
    }

    private fun speedSummary(): String {
        val cached = UpdatePreferences.getCachedSpeedTest(activity)
        return when {
            cached == null -> if (compact) "测速后显示各节点下载速度" else "点击下方「测速」按真实下载速度择优"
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
            inputType = TokenDisplayPolicy.PASSWORD_INPUT_TYPE
            transformationMethod = MaskedInput
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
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
        val savedToken = UpdatePreferences.getToken(activity)
        val configured = savedToken.isNotBlank()
        val label = summary(patLabel(configured))
        patBadge = label
        val disclosure = SettingsDisclosure(card, "GitHub 访问令牌", Glyph.LINK, label,
            state.expanded, "update.token_panel", true)
        if (compact) disclosure.row.minimumHeight = phoneHeight()
        patPanel = disclosure.details
        patPanel.addView(context.text("正常更新无需填写。仅在 GitHub API 限流时用于提升配额。", TextStyles.BodyMedium, TextTone.SECONDARY))
        val box = outlinedInput("访问令牌 (PAT)").apply {
            helperText = "输入即生效，内容始终隐藏，不写入日志"
            isSaveEnabled = false
        }
        tokenInput = TextInputEditText(box.context).apply {
            setSingleLine(true)
            inputType = TokenDisplayPolicy.PASSWORD_INPUT_TYPE
            transformationMethod = MaskedInput
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            setText(savedToken)
            minimumHeight = context.dp(52f)
            doOnTextChanged { text, _, _, _ ->
                if (disposed) return@doOnTextChanged
                val value = text?.toString().orEmpty()
                UpdatePreferences.setToken(activity, value)
                showTokenState(value.isNotBlank())
                logTokenChange(value.isNotBlank())
            }
        }
        box.addView(tokenInput, LinearLayout.LayoutParams(-1, -2))
        if (!state.tokenInitLogged) {
            state.tokenInitLogged = true
            logVisibility(TokenDisplayPolicy.DEFAULT_HIDDEN, isInitial = true)
        }
        context.addCardInset(patPanel, box)
    }

    private fun showTokenState(configured: Boolean) {
        patBadge?.text = patLabel(configured)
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

    private fun patLabel(configured: Boolean) = if (configured) "可选 · 已配置" else "可选 · 未配置"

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

    }
}

/** 与系统密码框保持等长，连刚输入的最后一位也不短暂显示。 */
internal object MaskedInput : TransformationMethod {
    override fun getTransformation(source: CharSequence, view: View?): CharSequence =
        object : CharSequence {
            override val length get() = source.length
            override fun get(index: Int) = '•'
            override fun subSequence(startIndex: Int, endIndex: Int) = "•".repeat(endIndex - startIndex)
            override fun toString() = "•".repeat(length)
        }

    override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) = Unit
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
