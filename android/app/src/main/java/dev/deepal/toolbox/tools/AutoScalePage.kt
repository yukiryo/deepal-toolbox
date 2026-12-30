package dev.deepal.toolbox.tools

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListAdapter
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.autoscale.AutoScaleController
import dev.deepal.toolbox.autoscale.AutoScaleRule
import dev.deepal.toolbox.autoscale.AutoScaleState
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.prefs.ToolboxPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ScaleDisplay(
    val service: String, val enabled: Boolean, val canToggle: Boolean, val canRestore: Boolean, val clearBoot: Boolean
)

internal fun scaleDisplay(
    state: AutoScaleState, platform: Boolean, received: Boolean, editable: Boolean,
    hasRules: Boolean, desired: Boolean, busy: Boolean
): ScaleDisplay {
    val service = when {
        !platform -> "需 Android 14 及以上"
        !received -> "检测中"
        !state.localAdbReady -> "未就绪 · 监测不可用"
        !state.capabilityAvailable -> if (state.error.isBlank()) "监测未连接" else "监测连接失败"
        !state.supported -> "系统不支持"
        state.active -> "正在缩放"
        state.pendingRestore -> "窗口待恢复"
        state.enabled -> "监测中"
        else -> "监测已连接"
    }
    val available = platform && received && !busy
    val clearBoot = !state.enabled && desired
    return ScaleDisplay(service, received && state.enabled,
        available && !clearBoot && (state.enabled || (editable && hasRules && state.supported &&
            state.localAdbReady && state.capabilityAvailable)),
        available && state.pendingRestore && !state.active, clearBoot)
}

/** 只在选择器打开期间保留界面状态。重建后仍由 AppPickerDialog 执行筛选、勾选和确认。 */
internal class ThemedAppPicker(
    private val activity: MainActivity,
    private val title: String,
    private val entries: List<AppEntry>,
    private val selected: MutableSet<String>? = null,
    private val onSelected: (List<AppEntry>) -> Unit
) {
    private var dialog: AlertDialog? = null
    private var shownContext: Context? = null
    private var onDismiss: (() -> Unit)? = null

    fun show(onDismiss: () -> Unit) {
        this.onDismiss = onDismiss
        showWithTheme()
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
        onDismiss = null
    }

    fun refreshTheme() {
        val current = dialog?.takeIf { it.isShowing } ?: return
        if (shownContext === activity.uiContext) {
            activity.fitDialogWindow(current)
            return
        }
        showWithTheme(current)
        logAction("app_picker", "refresh_theme", "multi=${selected != null}", DiagnosticResult.SUCCESS)
    }

    private fun showWithTheme(previous: AlertDialog? = null) {
        val context = activity.uiContext
        val oldRoot = previous?.window?.decorView as? ViewGroup
        val search = oldRoot?.descendants?.filterIsInstance<EditText>()?.firstOrNull()
        val oldList = oldRoot?.descendants?.filterIsInstance<ListView>()?.firstOrNull()
        val first = oldList?.firstVisiblePosition ?: 0
        val offset = oldList?.getChildAt(0)?.top ?: 0
        val focused = search?.hasFocus() == true
        lateinit var next: AlertDialog
        next = if (selected == null) {
            AppPickerDialog.create(context, title, entries) {
                if (dialog === next) onSelected(listOf(it))
            }
        } else {
            AppPickerDialog.createMulti(context, title, entries, selected) {
                if (dialog === next) onSelected(it)
            }
        }
        next.setOnDismissListener {
            if (dialog === next) {
                dialog = null
                onDismiss?.invoke()
            }
        }
        next.show()
        activity.fitDialogWindow(next)
        val root = next.window?.decorView as? ViewGroup
        val list = root?.descendants?.filterIsInstance<ListView>()?.firstOrNull()
        if (selected != null && list != null) trackSelections(list, selected)
        if (search != null && root != null) {
            root.descendants.filterIsInstance<EditText>().firstOrNull()?.apply {
                setText(search.text.toString())
                setSelection(search.selectionStart.coerceIn(0, length()), search.selectionEnd.coerceIn(0, length()))
                if (focused) requestFocus()
            }
            list?.setSelectionFromTop(first, offset)
        }
        shownContext = context
        dialog = next
        previous?.dismiss()
    }

    // 在原适配器完成绑定后监听复选框。复用前解绑，避免滚出屏幕或切换搜索词时改到上一个应用。
    private fun trackSelections(list: ListView, pending: MutableSet<String>) {
        val source = list.adapter ?: return
        list.adapter = object : ListAdapter by source {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                fun checkBox(row: View?) = (row as? ViewGroup)?.children?.filterIsInstance<CheckBox>()?.firstOrNull()
                checkBox(convertView)?.setOnCheckedChangeListener(null)
                val row = source.getView(position, convertView, parent)
                val item = source.getItem(position) as AppEntry
                checkBox(row)?.setOnCheckedChangeListener { _, checked ->
                    if (checked) pending.add(item.packageName) else pending.remove(item.packageName)
                }
                return row
            }
        }
    }
}

internal fun Context.removeAppButton(onClick: () -> Unit) =
    toolButton("移除", Glyph.DISMISS, ButtonStyle.TEXT, onClick).apply {
        cornerRadius = context.toolPx(20f)
        minimumWidth = 0
        minWidth = 0
        setPadding(context.toolPx(12f), 0, context.toolPx(12f), 0)
        val colors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(context.colorOf(R.color.deepal_error), ColorUtils.setAlphaComponent(context.colorOf(R.color.tool_ink), 97))
        )
        setTextColor(colors)
        iconTint = colors
    }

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
    private var activeDialog: ThemedAppPicker? = null
    private var loadingApps = false
    private var pollJob: Job? = null
    private var activeSliderDrags = 0

    private val rowsByPackage = mutableMapOf<String, RuleRow>()

    private lateinit var reconnectBtn: MaterialButton
    private lateinit var configAdbBtn: MaterialButton
    private lateinit var addApp: MaterialButton
    private lateinit var backendRow: ToolStatusRow
    private lateinit var toggle: ToolStateSwitch
    private lateinit var clearBoot: MaterialButton
    private lateinit var restore: View
    private lateinit var restoreLabel: MaterialTextView
    private val expandedRules = mutableSetOf<String>()
    private var lastDisplay: ScaleDisplay? = null
    private lateinit var stateText: MaterialTextView
    private lateinit var listHint: MaterialTextView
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
        // 仅替换弹窗外观，不改变选择请求的代次。
        activeDialog?.refreshTheme()
        rowsByPackage.values.forEach { it.slider.cancelSnap() }
        rowsByPackage.clear()
        activeSliderDrags = 0
        val context = activity.uiContext
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            groupedActions = true,
            focusContent = { focus -> buildApplicationsPane(focus) },
            supportingContent = { supporting -> buildStatusPane(supporting) }
        )
        renderRules()
        stateText.text = describeState()
        updateControls()
    }

    private fun buildApplicationsPane(focus: LinearLayout) {
        val context = activity.uiContext
        val applications = context.toolGroup(focus)
        listHint = context.caption("", 15f, context.colorOf(R.color.tool_muted), false).apply {
            background = context.face(context.colorOf(R.color.tool_panel), 32f)
            val inset = context.toolPx(18f)
            setPadding(inset, inset, inset, inset)
        }
        applications.addView(listHint, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        ruleRows = context.cardColumn()
        applications.addView(ruleRows, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        addApp = context.toolButton("添加应用", Glyph.APP, ButtonStyle.TONAL) { loadApps() }
        applications.addView(addApp, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.toolPx(12f) })
    }

    private fun buildStatusPane(supporting: LinearLayout) {
        val context = activity.uiContext
        backendRow = ToolStatusRow(activity, supporting, MODULE)
        val details = backendRow.details
        details.addView(PrivilegeBackendStatusPanel(activity, compact = true))
        stateText = context.caption("", 14f, context.colorOf(R.color.tool_muted))
        context.addCardInset(details, stateText)
        reconnectBtn = context.toolButton("重新连接监测服务", Glyph.RETRY, ButtonStyle.TONAL) { reconnectDaemon() }
        context.addCardInset(details, reconnectBtn)
        configAdbBtn = context.toolButton("配置本机 ADB", Glyph.TUNE, ButtonStyle.TONAL) { openLocalAdbConfig() }
        context.addCardInset(details, configAdbBtn)
        context.addCardInset(details, context.caption("前台应用按比例缩放，离开后自动恢复。停用会恢复窗口并保留应用列表。", 14f,
            context.colorOf(R.color.tool_muted)))

        val group = context.toolGroup(supporting)
        (group.layoutParams as LinearLayout.LayoutParams).topMargin = context.toolPx(12f)
        toggle = ToolStateSwitch(group, "应用自动缩放", "Android 14 及以上", glyph = Glyph.SCALE) {
            if (state.enabled) disableAutoScale() else enableAutoScale()
        }
        restoreLabel = context.caption("立即恢复", 16f, context.colorOf(R.color.tool_ink), true)
        restore = context.addToolRow(group, restoreLabel, glyph = Glyph.RETRY, last = true) { restoreNow() }
        progress = context.progress(indeterminate = true)
        supporting.addView(progress)
        clearBoot = context.toolButton("停用并清除开机恢复", Glyph.DISMISS, ButtonStyle.TONAL) { disableAutoScale() }
        context.addCardInset(supporting, clearBoot)
    }

    private fun renderRules() {
        val packages = savedRules.mapTo(mutableSetOf()) { it.packageName }
        expandedRules.retainAll(packages)
        for (pkg in rowsByPackage.keys - packages) {
            val removed = rowsByPackage.remove(pkg) ?: continue
            removed.slider.cancelSnap()
            ruleRows.removeView(removed.row)
        }
        ruleRows.visibility = if (savedRules.isEmpty()) View.GONE else View.VISIBLE
        listHint.visibility = if (savedRules.isEmpty()) View.VISIBLE else View.GONE
        listHint.text = if (settingsLoaded) "尚未添加应用\n可分别设置 25%–200% 的比例" else "正在读取已保存的应用…"
        savedRules.forEachIndexed { index, rule ->
            val item = rowsByPackage.getOrPut(rule.packageName) { RuleRow(rule) }
            if (ruleRows.getChildAt(index) !== item.row) {
                if (item.row.parent === ruleRows) ruleRows.removeView(item.row)
                ruleRows.addView(item.row, index)
            }
            item.bind(rule, first = index == 0, last = index == savedRules.lastIndex)
        }
    }

    // 回调始终读取当前规则。只更新比例时保留行对象、焦点、展开状态和预设的滚动位置。
    private inner class RuleRow(private var rule: AutoScaleRule) {
        private val context = activity.uiContext
        val row = context.cardColumn().apply {
            val padH = context.toolPx(16f)
            val padV = context.toolPx(14f)
            setPadding(padH, padV, padH, padV)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        private val title = context.caption(rule.label, 16f, context.colorOf(R.color.tool_ink), true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val packageSummary = context.caption(rule.packageName, 12.5f, context.colorOf(R.color.tool_muted)).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        private val percentText = context.caption("", 26f, context.colorOf(R.color.tool_primary), true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val slider = ScaleSlider(context).apply {
            valueFrom = 25f
            valueTo = 200f
            stepSize = 1f
            value = rule.percent.toFloat()
            isTickVisible = false
            minimumHeight = context.toolPx(48f)
        }
        private val detent = AutoScaleDetentState(slider.value)
        private val extra = context.cardColumn()
        private val more = context.button("更多", ButtonStyle.TEXT) {
            if (disposed || isBusy || activeDialog != null) return@button
            row.beginSmoothLayoutChange(durationMs = 220L)
            if (!expandedRules.add(rule.packageName)) expandedRules.remove(rule.packageName)
            bindMore()
            logAction(MODULE, "rule_details", "expanded=${rule.packageName in expandedRules}", DiagnosticResult.SUCCESS)
        }.apply {
            cornerRadius = context.toolPx(20f)
            minimumHeight = context.toolPx(48f)
        }
        private val remove = context.removeAppButton { removeRule(rule) }
        private val presets = QUICK_PRESETS.associateWith { preset ->
            context.button("$preset%", ButtonStyle.TEXT) { snapTo(preset) }.apply {
                cornerRadius = context.toolPx(20f)
                minimumHeight = context.toolPx(48f)
                minimumWidth = 0
                minWidth = 0
                setPadding(context.toolPx(10f), 0, context.toolPx(10f), 0)
                val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_selected), intArrayOf())
                val ink = context.colorOf(R.color.tool_ink)
                setTextColor(ColorStateList(states, intArrayOf(ColorUtils.setAlphaComponent(ink, 97),
                    context.colorOf(R.color.tool_on_container), context.colorOf(R.color.tool_primary))))
                backgroundTintList = ColorStateList(states, intArrayOf(Color.TRANSPARENT,
                    context.colorOf(R.color.tool_container), Color.TRANSPARENT))
            }
        }

        init {
            val heading = context.cardColumn().apply {
                addView(title)
                addView(packageSummary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = context.toolPx(2f)
                })
            }
            val plate = ToolIconPlate(context, Glyph.SCALE, active = true)
            row.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                isBaselineAligned = false
                addView(plate, LinearLayout.LayoutParams(context.toolPx(40f), context.toolPx(40f)).apply {
                    marginEnd = context.toolPx(12f)
                })
                // allow-two-column: 行内图标底板、标题包名、大号比例与更多按钮
                addView(heading, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginEnd = context.toolPx(8f)
                })
                addView(percentText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = context.toolPx(4f)
                })
                addView(more)
            })
            context.addSpace(row, 8)
            row.addView(slider, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            bindSlider()

            fun extraParams(width: Int = MATCH_PARENT) = LinearLayout.LayoutParams(width, WRAP_CONTENT).apply {
                topMargin = context.toolPx(8f)
            }
            extra.addView(context.caption(rule.packageName, 14f, context.colorOf(R.color.tool_muted)).apply {
                setTextIsSelectable(true)
            }, extraParams())
            val footer = LinearLayout(context)
            presets.values.forEach { button ->
                footer.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = context.toolPx(4f)
                })
            }
            extra.addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(footer)
            }, extraParams())
            extra.addView(remove, extraParams(WRAP_CONTENT))
            row.addView(extra)
        }

        fun bind(next: AutoScaleRule, first: Boolean, last: Boolean) {
            val top = if (first) 30f else 8f
            val bottom = if (last) 30f else 8f
            row.background = context.face(context.colorOf(R.color.tool_panel), top, top, bottom, bottom)
            (row.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                val gap = if (first) 0 else context.toolPx(4f)
                if (lp.topMargin != gap) {
                    lp.topMargin = gap
                    row.layoutParams = lp
                }
            }
            val updateLabel = percentText.text.isEmpty() || rule.label != next.label
            rule = next
            if (updateLabel) {
                title.text = next.label
                packageSummary.text = next.packageName
                slider.contentDescription = "${next.label} 的缩放比例，滑块上的圆点可直接跳转到常用比例"
                remove.contentDescription = "从自动缩放列表移除 ${next.label}"
                bindMore()
            }
            if (slider.value != next.percent.toFloat() || percentText.text.toString() != "${next.percent}%") {
                showSavedPercent()
            }
            presets.forEach { (preset, button) -> button.isSelected = preset == next.percent }
        }

        private fun bindMore() {
            val open = rule.packageName in expandedRules
            more.text = if (open) "收起" else "更多"
            more.contentDescription = "${rule.label}，${more.text}，包名、预设和移除"
            extra.visibility = if (open) View.VISIBLE else View.GONE
        }

        private fun showSavedPercent() {
            slider.cancelSnap()
            detent.reset(rule.percent.toFloat())
            slider.value = rule.percent.toFloat()
            percentText.text = "${rule.percent}%"
        }

        fun setAvailable(available: Boolean) {
            if (!available && slider.isSnapping) showSavedPercent()
            more.setToolAvailable(available)
            remove.setToolAvailable(available)
            presets.values.forEach { it.setToolAvailable(available) }
            slider.setToolAvailable(available)
        }

        private fun snapTo(percent: Int) {
            if (disposed || isBusy || activeDialog != null || !slider.isEnabled) return
            detent.reset(percent.toFloat())
            slider.performHapticFeedback(slider.detentFeedback())
            percentText.pulseSubtle(1.09f)
            slider.animateValueTo(percent, onStep = { percentText.text = "$it%" }) {
                commitSlider(rule, slider, percentText, overridePercent = percent)
            }
        }

        private fun bindSlider() {
            slider.addOnChangeListener { _, newValue, fromUser ->
                if (!fromUser || disposed || isBusy) return@addOnChangeListener
                val step = detent.advance(newValue)
                if (step.click) slider.performHapticFeedback(slider.detentFeedback())
                if (step.percent != AutoScaleDetent.normalize(newValue)) slider.value = step.percent.toFloat()
                percentText.text = "${step.percent}%"
            }
            slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {
                    activeSliderDrags++
                }
                override fun onStopTrackingTouch(slider: Slider) {
                    activeSliderDrags = (activeSliderDrags - 1).coerceAtLeast(0)
                    commitSlider(rule, this@RuleRow.slider, percentText)
                }
            })
            slider.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) return@setOnFocusChangeListener
                scope.launch {
                    delay(200)
                    if (!slider.hasFocus() && !slider.isSnapping && activeSliderDrags == 0) {
                        commitSlider(rule, slider, percentText)
                    }
                }
            }
            slider.onMarkerTapped = { anchor ->
                logAction(MODULE, "marker", "点击常用比例=$anchor%", DiagnosticResult.START)
                snapTo(anchor)
            }
        }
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
            val entries = available.map { AppEntry(it.packageName, it.label) }
            val dialog = ThemedAppPicker(activity, "添加应用", entries) { selected ->
                if (!disposed && generation == dialogGeneration) {
                    closeDialog()
                    available.firstOrNull { it.packageName == selected.single().packageName }?.let(::addApplication)
                }
            }
            showDialog(dialog, generation)
        }
    }

    private fun addApplication(app: AutoScaleRule) {
        logAction(MODULE, "add", "选择应用", DiagnosticResult.START)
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
            logAction(MODULE, "add", "添加应用", DiagnosticResult.SUCCESS)
        }
    }

    private fun commitSlider(
        rule: AutoScaleRule,
        slider: ScaleSlider,
        percentText: MaterialTextView,
        overridePercent: Int? = null
    ) {
        if (disposed || isBusy || activeDialog != null || rowsByPackage[rule.packageName]?.slider !== slider) return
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
        logAction(MODULE, "remove", "移除应用", DiagnosticResult.START)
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
            logAction(MODULE, "remove", "移除应用", DiagnosticResult.SUCCESS)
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
        loadingApps = stage == "apps"
        progress.setVisibilityAnimated(true)
        updateControls()
        logAction(MODULE, stage, "用户操作：$name", DiagnosticResult.START)
        operationJob = scope.launch {
            var showRemedy = false
            try {
                action()
            } catch (error: Throwable) {
                if (error is CancellationException) {
                    logAction(MODULE, stage, "$name 已取消", DiagnosticResult.FAILURE)
                } else {
                    if (stage == "save_percent") renderRules()
                    showRemedy = stage == "enable" && receivedState && !state.localAdbReady
                    logResult(MODULE, stage, name, Result.failure<Unit>(error))
                    if (!disposed && !activity.isFinishing && !activity.isDestroyed) {
                        activity.showError(readableError(error))
                    }
                }
            } finally {
                if (!disposed) {
                    isBusy = false
                    loadingApps = false
                    progress.setVisibilityAnimated(false)
                    stateText.setTextAnimated(describeState())
                    updateControls()
                    if (showRemedy) backendRow.revealRemedy()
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

    private fun showDialog(dialog: ThemedAppPicker, generation: Long) {
        if (disposed || generation != dialogGeneration) return
        activeDialog = dialog
        dialog.show {
            if (activeDialog === dialog) {
                activeDialog = null
                dialogGeneration++
                if (!disposed) updateControls()
            }
        }
        updateControls()
    }

    private fun updateControls() {
        if (disposed || !::reconnectBtn.isInitialized) return
        val available = !isBusy && activeDialog == null
        reconnectBtn.isEnabled = available && platformSupported && !state.capabilityAvailable
        configAdbBtn.isEnabled = available && platformSupported
        configAdbBtn.visibility = if (PrivilegeRuntime.selected(activity.applicationContext) == PrivilegeBackend.LOCAL_ADB) View.VISIBLE else View.GONE
        val editable = available && platformSupported && settingsLoaded
        val addLabel = if (loadingApps) "正在读取应用…" else "添加应用"
        if (addApp.text != addLabel) addApp.text = addLabel
        addApp.setToolAvailable(editable)
        rowsByPackage.values.forEach { it.setAvailable(editable) }
        val display = scaleDisplay(state, platformSupported, receivedState, settingsLoaded,
            savedRules.isNotEmpty(), bootDesired(), !available)
        if (display != lastDisplay) {
            lastDisplay = display
            logAction(MODULE, "controls", "ready=${state.localAdbReady} monitor=${state.capabilityAvailable} " +
                "enabled=${display.enabled} pending=${state.pendingRestore} busy=$isBusy", DiagnosticResult.SUCCESS)
        }
        val backend = PrivilegeRuntime.selected(activity.applicationContext).label
        val execution = if (receivedState && platformSupported && state.localAdbReady) "$backend · 已就绪" else backend
        val notReady = receivedState && platformSupported && !state.localAdbReady
        backendRow.bindSummary("$execution · ${if (isBusy) "处理中…" else display.service}", notReady, configAdbBtn)
        backendRow.setAvailable(available)
        val help = backendRow.takeIf { notReady && editable && savedRules.isNotEmpty() && !display.clearBoot }
        toggle.render(display.enabled, display.canToggle, blockedBy = help)
        clearBoot.visibility = if (display.clearBoot) View.VISIBLE else View.GONE
        clearBoot.isEnabled = available && platformSupported && receivedState
        restore.setToolAvailable(display.canRestore)
        restoreLabel.text = when {
            !receivedState || !platformSupported -> "立即恢复"
            state.pendingRestore && !state.active -> "立即恢复 · 窗口待恢复"
            else -> "立即恢复 · 无需恢复"
        }
        reconnectBtn.text = if (state.capabilityAvailable) "监测服务已连接" else "重新连接监测服务"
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
                "点“停用并清除开机恢复”可取消开机恢复。"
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
        rowsByPackage.values.forEach { it.slider.cancelSnap() }
        rowsByPackage.clear()
    }
}
