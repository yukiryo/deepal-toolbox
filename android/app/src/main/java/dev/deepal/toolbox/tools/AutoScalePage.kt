package dev.deepal.toolbox.tools

import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.autoscale.AutoScaleController
import dev.deepal.toolbox.autoscale.AutoScaleRule
import dev.deepal.toolbox.autoscale.AutoScaleState
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.ui.AppEntry
import dev.deepal.toolbox.ui.AppPickerDialog
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.LocalAdbConfigDialog
import dev.deepal.toolbox.ui.PrivilegeBackendStatusPanel
import dev.deepal.toolbox.ui.LabCoexistence
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.addCardInset
import dev.deepal.toolbox.ui.addPaneCard
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.addSupportingSection
import dev.deepal.toolbox.ui.beginSmoothLayoutChange
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.cardColumn
import dev.deepal.toolbox.ui.dividerView
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.findMotionRoot
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import dev.deepal.toolbox.ui.progress
import dev.deepal.toolbox.ui.pulseSubtle
import dev.deepal.toolbox.ui.safeError
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.twoPanePageRoot
import dev.deepal.toolbox.ui.updateBadge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AutoScalePage(private val activity: MainActivity) : ToolPage {
    private companion object {
        const val MODULE = "autoscale"
        const val POLL_INTERVAL_MS = 1_000L
        val QUICK_PRESETS = intArrayOf(50, 100, 125, 150)
    }

    override var isBusy: Boolean = false
        private set
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var operationJob: Job? = null
    private var disposed = false
    private var receivedState = false
    private var settingsLoaded = false
    private var savedRules: List<AutoScaleRule> = emptyList()
    private var state = AutoScaleState(false, false, false, emptyList(), "正在读取状态。", false, false)
    private var operationEpoch = 0L
    private var dialogGeneration = 0L
    private var activeDialog: AlertDialog? = null
    private var pollJob: Job? = null
    private var activeSliderDrags = 0

    private val ruleButtons = mutableListOf<MaterialButton>()
    private val ruleSliders = mutableListOf<ScaleSlider>()

    private lateinit var reconnectBtn: MaterialButton
    private lateinit var configAdbBtn: MaterialButton
    private lateinit var addApp: MaterialButton
    private lateinit var enable: MaterialButton
    private lateinit var disable: MaterialButton
    private lateinit var restore: MaterialButton
    private lateinit var stateText: MaterialTextView
    private lateinit var statusChip: MaterialTextView
    private lateinit var listHint: MaterialTextView
    private lateinit var componentHint: MaterialTextView
    private lateinit var ruleRows: LinearLayout
    private lateinit var progress: LinearProgressIndicator

    private val platformSupported: Boolean
        get() = Build.VERSION.SDK_INT >= 34

    init {
        refreshLayout()
        startPolling()
    }

    override fun refreshLayout() {
        if (disposed) return
        // 重排不改变选择请求的代次，列表加载和未确认的选择继续归原弹窗处理。
        activeDialog?.let { activity.fitDialogWindow(it) }
        val context = activity.uiContext
        // 修正版 M3 两窗格：主窗格放应用列表（无卡中卡），支持窗格固定 360dp 满高承接本机 ADB 与监测服务状态。
        // 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            title = "应用自动缩放",
            subtitle = "为多个应用分别设置 25%–200% 缩放比例，进入前台时自动生效，离开自动恢复（通过所选执行方式连接独立监测服务）。",
            focusContent = { focus -> buildApplicationsPane(focus) },
            supportingContent = { supporting -> buildStatusPane(supporting) }
        )
        renderRules()
        stateText.text = describeState()
        updateControls()
    }

    /** 主窗格：应用列表卡片（单层卡片 + 分隔线，不套卡中卡）。 */
    private fun buildApplicationsPane(focus: LinearLayout) {
        val context = activity.uiContext
        val applications = context.addPaneCard(focus, "应用列表")
        listHint = context.text("正在读取已保存的应用。", TextStyles.BodyMedium)
        context.addCardInset(applications, listHint)
        ruleRows = context.cardColumn()
        context.addCardInset(applications, ruleRows)
        addApp = context.button("添加应用", style = ButtonStyle.TONAL) { loadApps() }
        context.addCardInset(applications, addApp)
    }

    /** 支持窗格：本机 ADB 与独立监测服务状态、缩放控制操作（无嵌套卡片）。 */
    private fun buildStatusPane(supporting: LinearLayout) {
        val context = activity.uiContext
        val backendStatus = context.addSupportingSection(supporting, "系统操作状态")
        backendStatus.addView(PrivilegeBackendStatusPanel(activity))
        statusChip = context.statusBadge("检查中", BadgeTone.NEUTRAL)
        val serviceSec = context.addSupportingSection(supporting, "所选执行方式与监测服务", statusChip)
        context.addSpace(serviceSec, 12)
        stateText = context.text("正在读取状态。", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextIsSelectable(true)
        }
        serviceSec.addView(stateText)
        context.addSpace(serviceSec, 12)
        reconnectBtn = context.button("重新连接监测服务", style = ButtonStyle.TONAL) { reconnectDaemon() }
        serviceSec.addView(
            reconnectBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(serviceSec, 8)
        configAdbBtn = context.button("配置本机 ADB", style = ButtonStyle.OUTLINED) { openLocalAdbConfig() }
        serviceSec.addView(
            configAdbBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val actionSec = context.addSupportingSection(supporting, "操作")
        context.addSpace(actionSec, 12)
        enable = context.button("启用自动缩放", style = ButtonStyle.FILLED) { enableAutoScale() }
        actionSec.addView(
            enable,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(actionSec, 8)
        disable = context.button("停用并恢复", style = ButtonStyle.OUTLINED) { disableAutoScale() }
        actionSec.addView(
            disable,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(actionSec, 8)
        restore = context.button("立即恢复", style = ButtonStyle.TONAL) { restoreNow() }
        actionSec.addView(
            restore,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(actionSec, 12)
        progress = context.progress(indeterminate = true)
        actionSec.addView(
            progress,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(actionSec, 10)
        componentHint = context.text(
            "停用会恢复窗口并保留应用列表。调整的是应用任务窗口，系统显示密度保持不变。本机 ADB 中断时可能需要重新连接后恢复。",
            TextStyles.BodyMedium
        )
        actionSec.addView(componentHint)
    }

    private fun renderRules() {
        if (ruleRows.isAttachedToWindow && ruleRows.isLaidOut) {
            ruleRows.findMotionRoot()?.beginSmoothLayoutChange()
        }
        ruleRows.removeAllViews()
        ruleRows.visibility = if (savedRules.isEmpty()) View.GONE else View.VISIBLE
        ruleButtons.clear()
        ruleSliders.clear()
        activeSliderDrags = 0
        val context = activity.uiContext
        listHint.setTextAnimated(when {
            !settingsLoaded -> "正在读取已保存的应用。"
            savedRules.isEmpty() -> "还没有添加应用。添加后会直接显示滑块，再启用自动缩放。"
            else -> "已保存 ${savedRules.size} 个应用，拖动滑块或点击常用比例实时保存。"
        })
        savedRules.forEachIndexed { index, rule ->
            if (index > 0) {
                ruleRows.addView(
                    context.dividerView(),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        context.dp(1f)
                    ).apply {
                        topMargin = context.dp(6f)
                        bottomMargin = context.dp(6f)
                    }
                )
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, context.dp(4f), 0, context.dp(4f))
            }
            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            titleCol.addView(context.text(rule.label, TextStyles.TitleMedium, TextTone.PRIMARY))
            titleCol.addView(context.text(rule.packageName, TextStyles.BodySmall, TextTone.SECONDARY).apply {
                setTextIsSelectable(true)
            })
            // allow-two-column: 应用名称与缩放百分比左右排布，不是双列面板
            topRow.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val percentText = context.text("${rule.percent}%", TextStyles.TitleLarge, TextTone.ACCENT).apply {
                typeface = Typeface.DEFAULT_BOLD
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            topRow.addView(
                percentText,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = context.dp(12f)
                }
            )
            row.addView(
                topRow,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            context.addSpace(row, 6)

            val slider = ScaleSlider(context).apply {
                valueFrom = 25f
                valueTo = 200f
                stepSize = 1f
                value = rule.percent.toFloat()
                isTickVisible = false
                contentDescription = "${rule.label} 的缩放比例，滑块上的圆点可直接跳转到常用比例"
                minimumHeight = context.dp(56f)
                setPadding(0, context.dp(4f), 0, context.dp(4f))
            }
            val detent = AutoScaleDetentState(rule.percent.toFloat())
            var suppressChange = false
            slider.addOnChangeListener { _, newValue, fromUser ->
                if (suppressChange || disposed || isBusy) return@addOnChangeListener
                val rawPercent = AutoScaleDetent.normalize(newValue)
                if (!fromUser) {
                    percentText.text = "$rawPercent%"
                    return@addOnChangeListener
                }
                val step = detent.advance(newValue)
                if (step.click) slider.performHapticFeedback(slider.detentFeedback())
                if (step.percent != rawPercent) {
                    suppressChange = true
                    slider.value = step.percent.toFloat()
                    suppressChange = false
                }
                percentText.text = "${step.percent}%"
            }
            slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {
                    activeSliderDrags++
                }
                override fun onStopTrackingTouch(slider: Slider) {
                    activeSliderDrags = (activeSliderDrags - 1).coerceAtLeast(0)
                    commitSlider(rule, slider as ScaleSlider, percentText)
                }
            })
            slider.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) return@setOnFocusChangeListener
                scope.launch {
                    delay(200)
                    if (!disposed && !isBusy) commitSlider(rule, slider, percentText)
                }
            }
            slider.onMarkerTapped = { anchor ->
                if (!disposed && !isBusy) {
                    logAction(MODULE, "marker", "点击常用比例=$anchor%", DiagnosticResult.START)
                    detent.reset(anchor.toFloat())
                    slider.performHapticFeedback(slider.detentFeedback())
                    percentText.pulseSubtle(1.09f)
                    slider.animateValueTo(
                        targetPercent = anchor,
                        onStep = { step -> percentText.text = "$step%" },
                        onComplete = {
                            if (!disposed && !isBusy) commitSlider(rule, slider, percentText, overridePercent = anchor)
                        }
                    )
                }
            }
            row.addView(
                slider,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            context.addSpace(row, 6)

            val footerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            QUICK_PRESETS.forEach { preset ->
                val presetStyle = if (preset == rule.percent) ButtonStyle.TONAL else ButtonStyle.TEXT
                val presetBtn = context.button("$preset%", style = presetStyle) {
                    if (!disposed && !isBusy) {
                        detent.reset(preset.toFloat())
                        slider.performHapticFeedback(slider.detentFeedback())
                        percentText.pulseSubtle(1.09f)
                        slider.animateValueTo(
                            targetPercent = preset,
                            onStep = { step -> percentText.text = "$step%" },
                            onComplete = {
                                if (!disposed && !isBusy) commitSlider(rule, slider, percentText, overridePercent = preset)
                            }
                        )
                    }
                }.apply {
                    minimumHeight = context.dp(48f)
                    minimumWidth = 0
                    minWidth = 0
                    setPadding(context.dp(10f), 0, context.dp(10f), 0)
                }
                ruleButtons.add(presetBtn)
                footerRow.addView(
                    presetBtn,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = context.dp(4f)
                    }
                )
            }
            footerRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))

            val remove = context.button("移除", style = ButtonStyle.TEXT) { removeRule(rule) }.apply {
                minimumHeight = context.dp(48f)
                minimumWidth = 0
                minWidth = 0
                setPadding(context.dp(12f), 0, context.dp(12f), 0)
                setTextColor(context.getColor(dev.deepal.toolbox.R.color.deepal_error))
                contentDescription = "从自动缩放列表移除 ${rule.label}"
            }
            footerRow.addView(
                remove,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            row.addView(
                footerRow,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            ruleButtons.add(remove)
            ruleSliders.add(slider)
            ruleRows.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
        updateControls()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (!disposed) {
                if (!view.isAttachedToWindow) { delay(POLL_INTERVAL_MS); continue }
                val requestedEpoch = operationEpoch
                if (!isBusy) {
                    val pruned = if (
                        activeSliderDrags == 0 &&
                        (!receivedState || activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    ) {
                        pruneUninstalledAndNotify()
                    } else {
                        false
                    }
                    if (!pruned && !disposed && !isBusy && requestedEpoch == operationEpoch) {
                        val snapshot = withContext(Dispatchers.IO) {
                            runCatching {
                                AutoScaleController.state(activity.applicationContext)
                            }
                        }
                        snapshot.fold(
                            onSuccess = { nextState ->
                                if (!disposed && !isBusy && requestedEpoch == operationEpoch) {
                                    applyState(nextState)
                                }
                            },
                            onFailure = { error ->
                                logResult(MODULE, "poll", "读取自动缩放状态", Result.failure<Unit>(error))
                            }
                        )
                    }
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private fun applyState(nextState: AutoScaleState) {
        state = nextState
        receivedState = true
        if (activeSliderDrags == 0 && nextState.hasSettings && (!settingsLoaded || savedRules != nextState.rules)) {
            settingsLoaded = true
            savedRules = nextState.rules
            renderRules()
        }
        stateText.setTextAnimated(describeState())
        updateControls()
    }

    private fun reconnectDaemon() {
        runOperation("重新连接监测服务", "reconnect") {
            requirePlatform()
            withContext(Dispatchers.IO) {
                AutoScaleController.reconnect(activity.applicationContext)
            }
            delay(300L)
            refreshStateAfterOperation()
        }
    }

    private fun openLocalAdbConfig() {
        LocalAdbConfigDialog.show(activity) { status ->
            if (disposed) return@show
            if (status.ready) {
                AutoScaleController.reconnect(activity.applicationContext)
            }
            scope.launch {
                if (!disposed && !isBusy) {
                    refreshStateAfterOperation()
                }
            }
        }
    }

    private fun loadApps() {
        runOperation("添加应用", "apps") {
            requirePlatform()
            val requestedGeneration = dialogGeneration
            try {
                pruneUninstalledAndNotify()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logResult(MODULE, "prune_notice", "添加应用前清理已卸载规则", Result.failure<Unit>(error))
            }
            if (disposed || requestedGeneration != dialogGeneration) return@runOperation
            val found = withContext(Dispatchers.IO) {
                AutoScaleController.launchableApps(activity.applicationContext)
            }
            logAction(MODULE, "apps", "读取可添加应用：共 ${found.size} 个", DiagnosticResult.SUCCESS)
            if (disposed || requestedGeneration != dialogGeneration) return@runOperation
            val available = found
                .filter { app -> savedRules.none { rule -> rule.packageName == app.packageName } }
                .sortedBy { it.label }
            if (available.isEmpty()) {
                throw IllegalStateException("没有找到可添加的应用。已保存的应用可直接拖动滑块设置比例。")
            }
            val generation = closeDialog()
            val context = activity.uiContext
            val entries = available.map { AppEntry(it.packageName, it.label) }
            val dialog = AppPickerDialog.create(
                context = context,
                title = "添加应用",
                apps = entries
            ) { selected ->
                if (disposed) return@create
                closeDialog()
                val target = available.firstOrNull { it.packageName == selected.packageName }
                if (target != null) {
                    addApplication(target)
                }
            }
            showDialog(dialog, generation)
        }
    }

    private fun addApplication(app: AutoScaleRule) {
        logAction(MODULE, "add", "选择应用：${app.label}", DiagnosticResult.START)
        runOperation("添加应用", "add") {
            if (savedRules.any { it.packageName == app.packageName }) {
                throw IllegalStateException("该应用已在列表中，请直接拖动它的滑块。")
            }
            val result = withContext(Dispatchers.IO) {
                AutoScaleController.setRule(activity.applicationContext, app.packageName, app.label, 100)
            }
            logResult(MODULE, "add", "添加应用", result)
            result.getOrThrow()
            refreshStateAfterOperation()
            if (savedRules.any { it.packageName == app.packageName }) {
                activity.showMessage("已添加 ${app.label}，拖动滑块设置比例")
            }
            logAction(MODULE, "add", "添加应用：${app.label}", DiagnosticResult.SUCCESS)
        }
    }

    private fun commitSlider(
        rule: AutoScaleRule,
        slider: ScaleSlider,
        percentText: MaterialTextView,
        overridePercent: Int? = null
    ) {
        if (disposed || isBusy) return
        val percent = overridePercent ?: AutoScaleDetent.normalize(slider.value)
        percentText.text = "$percent%"
        if (rule.percent == percent) return
        logAction(MODULE, "save_percent", "保存比例=$percent%", DiagnosticResult.START)
        runOperation("保存比例", "save_percent") {
            val current = readCurrentState()
            if (current.rules.none { it.packageName == rule.packageName }) {
                throw IllegalStateException("此应用已从列表移除，请重新添加。")
            }
            val result = withContext(Dispatchers.IO) {
                AutoScaleController.setRule(activity.applicationContext, rule.packageName, rule.label, percent)
            }
            logResult(MODULE, "save_percent", "保存缩放比例", result)
            result.getOrThrow()
            refreshStateAfterOperation()
            if (savedRules.firstOrNull { it.packageName == rule.packageName }?.percent != percent) {
                renderRules()
                throw IllegalStateException("缩放比例未保存，请重试。")
            }
            activity.showMessage("${rule.label}：$percent% 已保存")
            logAction(MODULE, "save_percent", "比例=$percent% 已保存", DiagnosticResult.SUCCESS)
        }
    }

    private fun removeRule(rule: AutoScaleRule) {
        logAction(MODULE, "remove", "移除应用：${rule.label}", DiagnosticResult.START)
        runOperation("移除应用", "remove") {
            val result = withContext(Dispatchers.IO) {
                AutoScaleController.removeRule(activity.applicationContext, rule.packageName)
            }
            logResult(MODULE, "remove", "移除应用", result)
            result.getOrThrow()
            refreshStateAfterOperation()
            if (savedRules.isEmpty()) {
                val intentSaved = setBootDesired(false)
                if (!intentSaved) {
                    throw IllegalStateException("应用列表已清空，但开机自启意图未能保存。")
                }
            }
            activity.showMessage("已移除 ${rule.label}")
            logAction(MODULE, "remove", "移除应用：${rule.label}", DiagnosticResult.SUCCESS)
        }
    }

    private fun enableAutoScale() {
        if (disposed || isBusy) return
        LabCoexistence.confirm(activity) { if (!disposed && !isBusy) enableConfirmedAutoScale() }
    }

    private fun enableConfirmedAutoScale() {
        logAction(MODULE, "enable", "点击启用自动缩放", DiagnosticResult.START)
        runOperation("启用自动缩放", "enable") {
            requirePlatform()
            val pruned = pruneUninstalledAndNotify()
            val current = readCurrentState()
            if (current.rules.isEmpty()) {
                if (pruned) {
                    throw IllegalStateException("原已保存的应用均已卸载，请重新添加应用")
                }
                throw IllegalStateException("请先添加应用并保存缩放比例。")
            }
            if (!current.supported) {
                throw IllegalStateException(current.status.ifBlank { "当前系统暂不支持安全调整应用窗口。" })
            }
            if (!current.localAdbReady) {
                throw IllegalStateException(current.localAdbMessage.ifBlank { "所选执行方式未就绪，请先检查该方式的启动或授权状态。" })
            }
            if (!setBootDesired(true)) {
                throw IllegalStateException("自动缩放已请求启用，但开机恢复意图未能保存。请重试。")
            }
            val result = withContext(Dispatchers.IO) {
                AutoScaleController.setEnabled(activity.applicationContext, true)
            }
            logResult(MODULE, "enable", "启用自动缩放", result)
            result.getOrThrow()
            refreshStateAfterOperation()
            if (!state.enabled) {
                throw IllegalStateException("应用列表已保存，但自动缩放未启用。请查看所选执行方式与监测服务状态后重新启用。")
            }
            logAction(MODULE, "enable", "启用自动缩放", DiagnosticResult.SUCCESS)
        }
    }

    private fun disableAutoScale() {
        logAction(MODULE, "disable", "点击停用并恢复", DiagnosticResult.START)
        runOperation("停用并恢复", "disable") {
            requirePlatform()
            val intentSaved = setBootDesired(false)
            val result = withContext(Dispatchers.IO) {
                AutoScaleController.restore(activity.applicationContext)
            }
            logResult(MODULE, "disable", "停用并恢复", result)
            val error = result.exceptionOrNull()
            if (error != null) {
                if (!intentSaved) {
                    throw IllegalStateException("自动缩放已停止，但开机恢复意图未清除。\n${readableError(error)}")
                }
                throw IllegalStateException(readableError(error))
            }
            if (!intentSaved) {
                throw IllegalStateException("自动缩放已停止，但开机恢复意图未清除，请重试。")
            }
            refreshStateAfterOperation()
            logAction(MODULE, "disable", "停用并恢复", DiagnosticResult.SUCCESS)
        }
    }

    private fun restoreNow() {
        logAction(MODULE, "restore", "点击立即恢复", DiagnosticResult.START)
        runOperation("立即恢复", "restore") {
            requirePlatform()
            val result = withContext(Dispatchers.IO) {
                AutoScaleController.restore(activity.applicationContext)
            }
            logResult(MODULE, "restore", "立即恢复", result)
            result.getOrThrow()
            refreshStateAfterOperation()
            logAction(MODULE, "restore", "立即恢复", DiagnosticResult.SUCCESS)
        }
    }

    private suspend fun pruneUninstalledAndNotify(): Boolean {
        val appContext = activity.applicationContext
        val (wasEnabledOrDesired, removed) = withContext(Dispatchers.IO) {
            val enabledBefore = ToolboxPreferences.autoScale(appContext).getBoolean("enabled", false) ||
                ToolboxPreferences.autoScaleBootDesired(appContext)
            enabledBefore to AutoScaleController.pruneUninstalledRules(appContext)
        }
        if (removed.isEmpty() || disposed) return false
        logAction(MODULE, "prune_notice", "界面同步移除未安装应用：${removed.size} 个", DiagnosticResult.SUCCESS)
        val refreshed = withContext(Dispatchers.IO) {
            runCatching {
                AutoScaleController.state(appContext)
            }
        }
        if (disposed) return true
        refreshed.fold(
            onSuccess = { nextState ->
                applyState(nextState)
            },
            onFailure = { error ->
                logResult(MODULE, "prune_notice", "读取清理后自动缩放状态", Result.failure<Unit>(error))
            }
        )
        val autoStoppedNote = if (wasEnabledOrDesired && state.rules.isEmpty() && !state.enabled && !bootDesired()) {
            "列表为空，已自动停用"
        } else {
            null
        }
        val labels = removed.map { it.label.ifBlank { it.packageName } }
        AppPickerDialog.formatPrunedAppsNotice(labels, autoStoppedNote)?.let { notice ->
            activity.showMessage(notice)
        }
        return true
    }

    private suspend fun readCurrentState(): AutoScaleState {
        val next = withContext(Dispatchers.IO) {
            AutoScaleController.state(activity.applicationContext)
        }
        applyState(next)
        return next
    }

    private suspend fun refreshStateAfterOperation() {
        val next = withContext(Dispatchers.IO) {
            AutoScaleController.state(activity.applicationContext)
        }
        if (!disposed) applyState(next)
    }

    private fun setBootDesired(desired: Boolean): Boolean =
        ToolboxPreferences.setAutoScaleDesired(activity.applicationContext, desired)

    private fun bootDesired(): Boolean =
        ToolboxPreferences.autoScaleBootDesired(activity.applicationContext)

    private fun runOperation(name: String, stage: String, action: suspend () -> Unit) {
        if (isBusy || disposed || activeDialog != null) return
        operationEpoch++
        isBusy = true
        progress.setVisibilityAnimated(true)
        updateControls()
        logAction(MODULE, stage, "用户操作：$name", DiagnosticResult.START)
        operationJob = scope.launch {
            try {
                action()
            } catch (error: Throwable) {
                if (error is CancellationException) {
                    logAction(MODULE, stage, "$name 已取消", DiagnosticResult.FAILURE)
                } else {
                    logResult(MODULE, stage, name, Result.failure<Unit>(error))
                    if (!disposed && !activity.isFinishing && !activity.isDestroyed) {
                        activity.showError(readableError(error))
                    }
                }
            } finally {
                if (!disposed) {
                    isBusy = false
                    progress.setVisibilityAnimated(false)
                    stateText.setTextAnimated(describeState())
                    updateControls()
                }
            }
        }
    }

    private fun closeDialog(): Long {
        dialogGeneration++
        val previous = activeDialog
        activeDialog = null
        previous?.dismiss()
        return dialogGeneration
    }

    private fun showDialog(dialog: AlertDialog, generation: Long) {
        if (disposed || generation != dialogGeneration) return
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
                dialogGeneration++
                if (!disposed) updateControls()
            }
        }
        dialog.show()
        activity.fitDialogWindow(dialog)
        updateControls()
    }

    private fun updateControls() {
        if (disposed || !::reconnectBtn.isInitialized) return
        val available = !isBusy && activeDialog == null
        reconnectBtn.isEnabled = available && platformSupported && !state.capabilityAvailable
        configAdbBtn.isEnabled = available && platformSupported
        configAdbBtn.visibility = if (PrivilegeRuntime.selected(activity.applicationContext) == PrivilegeBackend.LOCAL_ADB) View.VISIBLE else View.GONE
        addApp.isEnabled = available && platformSupported && settingsLoaded
        ruleButtons.forEach { it.isEnabled = available && platformSupported && settingsLoaded }
        ruleSliders.forEach { it.isEnabled = available && platformSupported && settingsLoaded }
        val desired = bootDesired()
        val shouldOfferEnable = !desired && !state.enabled
        val shouldOfferStop = desired || state.enabled
        enable.isEnabled = available && state.supported && settingsLoaded &&
            savedRules.isNotEmpty() && shouldOfferEnable
        enable.setVisibilityAnimated(shouldOfferEnable)
        disable.isEnabled = available && platformSupported && shouldOfferStop
        disable.setVisibilityAnimated(shouldOfferStop)
        disable.text = if (desired && !state.enabled) "停用并清除开机恢复" else "停用并恢复"
        restore.isEnabled = available && platformSupported
        restore.setVisibilityAnimated(state.pendingRestore && !state.active)
        reconnectBtn.text = if (state.capabilityAvailable) "监测服务已连接" else "重新连接监测服务"
        when {
            !receivedState -> statusChip.updateBadge("检查中", BadgeTone.NEUTRAL)
            !platformSupported -> statusChip.updateBadge("不支持", BadgeTone.ERROR)
            !state.localAdbReady -> statusChip.updateBadge("未就绪", BadgeTone.WARNING)
            state.active -> statusChip.updateBadge("缩放中", BadgeTone.SUCCESS)
            state.enabled -> statusChip.updateBadge("已启用", BadgeTone.SUCCESS)
            state.capabilityAvailable -> statusChip.updateBadge("已连接", BadgeTone.ACTIVE)
            state.error.isNotBlank() && state.status.contains("失败") -> statusChip.updateBadge("连接失败", BadgeTone.ERROR)
            else -> statusChip.updateBadge("连接中", BadgeTone.NEUTRAL)
        }
        componentHint.setVisibilityAnimated(platformSupported)
        progress.setVisibilityAnimated(isBusy)
    }

    private fun describeState(): String {
        val description = describeStateCore()
        return if (state.pendingRestore && !state.active &&
            !description.contains("等待恢复") && !description.contains("正在恢复")
        ) {
            "$description\n仍有窗口等待恢复，请保持所选执行方式可用。"
        } else {
            description
        }
    }

    private fun describeStateCore(): String {
        val selectedBackend = PrivilegeRuntime.selected(activity.applicationContext)
        if (!receivedState) return "正在检查${selectedBackend.label}与窗口缩放能力。"
        if (!platformSupported) return "此功能仅支持 Android 14 及以上系统，当前设备不可用。"
        if (!state.localAdbReady) {
            return state.localAdbMessage.ifBlank { "${selectedBackend.label}未就绪。请先检查所选方式的状态。" }
        }
        if (!state.capabilityAvailable) {
            return if (state.error.isNotBlank()) {
                "${state.status.ifBlank { "正在连接独立监测服务" }}\n${state.error}"
            } else {
                state.status.ifBlank { "正在通过${selectedBackend.label}连接独立监测服务。" }
            }
        }
        if (!state.supported) return state.status.ifBlank { "此系统暂不支持安全调整应用窗口。" }
        if (state.active) {
            return "正在缩放列表内应用：${savedRules.size} 个规则。离开该应用时会自动恢复。"
        }
        if (state.pendingRestore && !state.enabled) {
            return "正在恢复之前应用的原始窗口配置，请保持所选执行方式可用。"
        }
        if (state.enabled) {
            return "已启用 ${savedRules.size} 个应用的自动缩放。\n${state.status.ifBlank { "等待列表内应用进入前台。" }}"
        }
        if (settingsLoaded && bootDesired()) {
            return "自动缩放当前未运行，但已保存 ${savedRules.size} 个应用并设为下次开机自动恢复。\n" +
                "可在保持所选执行方式就绪后点“立即恢复”，或点“停用并清除开机恢复”取消。"
        }
        return if (settingsLoaded && savedRules.isNotEmpty()) {
            "已保存 ${savedRules.size} 个应用的独立比例。自动缩放未启用。"
        } else {
            "监测服务已连接。添加应用并保存比例后，再启用自动缩放。"
        }
    }

    private fun requirePlatform() {
        if (!platformSupported) throw IllegalStateException("此功能仅支持 Android 14 及以上系统。")
    }

    private fun readableError(error: Throwable): String =
        if (error is IllegalStateException || error is IllegalArgumentException || error is java.text.ParseException) {
            error.message ?: "操作未完成：${safeError(error)}"
        } else {
            "操作未完成：${safeError(error)}"
        }

    override fun cancel() = dispose()

    override fun dispose() {
        if (disposed) return
        disposed = true
        operationEpoch++
        closeDialog()
        operationJob?.cancel(CancellationException("页面已关闭"))
        pollJob?.cancel()
        scope.cancel()
        ruleButtons.clear()
        ruleSliders.clear()
    }
}
