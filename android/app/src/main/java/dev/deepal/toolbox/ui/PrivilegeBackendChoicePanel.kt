package dev.deepal.toolbox.ui

import android.content.res.ColorStateList
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.RadioGroup
import androidx.core.graphics.ColorUtils
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.radiobutton.MaterialRadioButton
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.autoscale.AutoScaleSwitchStatus
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.privilege.PrivilegeAvailability
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBackendChoicePolicy
import dev.deepal.toolbox.privilege.PrivilegeBackendSelection
import dev.deepal.toolbox.privilege.PrivilegeBackendState
import dev.deepal.toolbox.privilege.PrivilegeBackendAction
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 关于页唯一的全局 Material 3 直选组件。 */
class PrivilegeBackendChoicePanel(private val activity: MainActivity) : LinearLayout(activity.uiContext) {
    private val context = activity.uiContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val options = mutableMapOf<PrivilegeBackend, MaterialRadioButton>()
    private val radioGroup = RadioGroup(context).apply { orientation = VERTICAL }
    private val progress = LinearProgressIndicator(context).apply {
        isIndeterminate = true
        visibility = GONE
    }
    private val actionHost = LinearLayout(context).apply { orientation = VERTICAL }
    private val recoveryHost = LinearLayout(context).apply { orientation = VERTICAL }
    private val detail = context.caption("正在检测执行方式…", 14f, context.colorOf(R.color.tool_muted))
    private val result = context.caption("", 12f, context.colorOf(R.color.tool_muted)).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var latestState: PrivilegeBackendState? = null
    private var availabilities = PrivilegeBackend.entries.associateWith { PrivilegeAvailability.NOT_CONNECTED }
    private var displayBackend = PrivilegeRuntime.selected(context)
    private var switching = false
    private var probeJob: Job? = null
    private var refreshJob: Job? = null
    private var rendering = false
    private var actionKey: Pair<PrivilegeBackendAction, Boolean>? = null
    private var recoveryKey: Triple<PrivilegeBackend?, PrivilegeBackendAction, Boolean>? = null
    private var recovering = false
    private val selection = PrivilegeBackendSelection(
        selected = { PrivilegeRuntime.selected(activity.applicationContext) },
        switch = { target, callback -> PrivilegeRuntime.switchAsync(activity.applicationContext, target, callback) },
        onChanged = { selected, pending, status ->
            val update = {
                switching = pending
                displayBackend = selected
                if (pending) {
                    activity.backendSample = null
                    result.text = "正在切换到 ${optionsStateLabel(selected)}…"
                } else if (status != null) {
                    val message = PrivilegeBackendChoicePolicy.resultMessage(selected, status)
                    result.setTextAnimated(message)
                    ToolboxDiagnostics.event(
                        "privilege_ui",
                        "backend_switch",
                        if (status == AutoScaleSwitchStatus.COMPLETED || status == AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED || status == AutoScaleSwitchStatus.ALREADY_TARGET) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                        "selected=$selected result=$status"
                    )
                    refresh()
                }
                render()
            }
            if (Looper.myLooper() == Looper.getMainLooper()) update() else mainHandler.post(update)
        }
    )

    init {
        orientation = VERTICAL
        val primary = context.colorOf(R.color.tool_primary)
        val ink = context.colorOf(R.color.tool_ink)
        val disabled = ColorUtils.setAlphaComponent(ink, 97)
        val checked = intArrayOf(android.R.attr.state_checked)
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), checked, intArrayOf())
        val tint = ColorStateList(states, intArrayOf(disabled, primary, primary))
        val labels = ColorStateList(states, intArrayOf(disabled, context.colorOf(R.color.tool_on_container), ink))
        PrivilegeBackend.entries.forEach { backend ->
            val radio = MaterialRadioButton(context).apply {
                id = View.generateViewId()
                minimumHeight = context.toolPx(48f)
                minWidth = 0
                minimumWidth = 0
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isClickable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                contentDescription = "选择${backend.label}执行方式"
                buttonTintList = tint
                setTextColor(labels)
                background = StateListDrawable().apply {
                    addState(checked, context.roundedRipple(context.colorOf(R.color.tool_container), 16f, primary))
                    addState(intArrayOf(), context.roundedRipple(context.colorOf(R.color.tool_low), 16f, primary))
                }
                textSize = 16f
                setPadding(context.toolPx(4f), context.toolPx(8f), context.toolPx(4f), context.toolPx(8f))
            }
            radioGroup.addView(radio, RadioGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                if (radioGroup.childCount > 0) topMargin = context.toolPx(4f)
            })
            options[backend] = radio
        }
        radioGroup.setOnCheckedChangeListener { _, checked ->
            if (!rendering) options.entries.firstOrNull { it.value.id == checked }?.key?.let(::requestSwitch)
        }
        addView(radioGroup, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(4f)))
        context.addSpace(this, 12)
        addView(detail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        context.addSpace(this, 8)
        addView(actionHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(recoveryHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(result, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        render()
        addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                refresh()
                if (refreshJob == null) refreshJob = scope.launch {
                    while (isAttachedToWindow) {
                        delay(1_000L)
                        render()
                        refresh()
                    }
                }
            }

            override fun onViewDetachedFromWindow(view: View) {
                scope.coroutineContext.cancelChildren()
                probeJob = null
                refreshJob = null
            }
        })
    }

    private var summary: ((String, Boolean) -> Unit)? = null

    internal fun bindSummary(onStatus: (String, Boolean) -> Unit) {
        summary = onStatus
        actionKey = null
        render()
    }

    internal fun refreshAfterConfig() {
        if (isAttachedToWindow) refresh()
    }

    private fun requestSwitch(target: PrivilegeBackend) {
        if (switching || recovering || PrivilegeRuntime.operationState != PrivilegeOperationState.IDLE || target == displayBackend) {
            render()
            return
        }
        ToolboxDiagnostics.event("privilege_ui", "backend_switch", DiagnosticResult.START, "target=$target")
        if (!selection.choose(target)) return
    }

    private fun optionsStateLabel(backend: PrivilegeBackend): String =
        if (backend == PrivilegeBackend.LOCAL_ADB) "本机 ADB（推荐）" else "Shizuku"

    private fun refresh() {
        if (!isAttachedToWindow || probeJob?.isActive == true) return
        probeJob = scope.launch {
            val selected = PrivilegeRuntime.selected(activity.applicationContext)
            val recoveryOld = PrivilegeRuntime.switchRecoveryRecord(activity.applicationContext).record?.oldBackend
            val probed = withContext(Dispatchers.IO) {
                PrivilegeBackend.entries.associateWith { backend ->
                    if (backend == selected || backend == recoveryOld) {
                        runCatching { PrivilegeRuntime.state(activity.applicationContext, backend) }.getOrNull()
                    } else PrivilegeRuntime.cachedState(activity.applicationContext, backend)
                }
            }
            if (!isAttachedToWindow) return@launch
            val currentSelected = PrivilegeRuntime.selected(activity.applicationContext)
            activity.backendSample = probed[selected]?.takeIf {
                currentSelected == selected && !switching && !recovering && recoveryOld == null
            }?.let { BackendSample(it, android.os.SystemClock.elapsedRealtime()) }
            latestState = probed[currentSelected] ?: PrivilegeRuntime.cachedState(activity.applicationContext, currentSelected)
            availabilities = PrivilegeBackend.entries.associateWith { backend ->
                probed[backend]?.availability ?: PrivilegeRuntime.cachedState(activity.applicationContext, backend).availability
            }
            if (!switching) displayBackend = currentSelected
            render()
        }
    }

    private fun render() {
        val current = latestState
        val operationState = PrivilegeRuntime.operationState
        val blocked = switching || recovering || operationState != PrivilegeOperationState.IDLE
        val optionsState = PrivilegeBackendChoicePolicy.options(
            selected = displayBackend,
            localAdb = availabilities[PrivilegeBackend.LOCAL_ADB] ?: PrivilegeAvailability.NOT_CONNECTED,
            shizuku = availabilities[PrivilegeBackend.SHIZUKU] ?: PrivilegeAvailability.NOT_INSTALLED,
            switching = switching || recovering,
            operationState = operationState
        )
        val status = when {
            switching -> "正在切换"
            recovering || current?.recoveryPending == true -> "待恢复"
            current == null -> "检测中"
            else -> optionsState.first { it.backend == displayBackend }.availabilityLabel
        }
        summary?.invoke("${displayBackend.label} · $status", !blocked)
        rendering = true
        optionsState.forEach { option ->
            val radio = options[option.backend] ?: return@forEach
            radio.text = "${option.title} · ${option.availabilityLabel}"
            radio.contentDescription = "选择${option.title}执行方式，${option.availabilityLabel}"
            radio.isChecked = option.selected
            radio.isEnabled = option.enabled
        }
        rendering = false
        progress.visibility = if (switching || recovering || operationState == PrivilegeOperationState.SWITCHING) VISIBLE else GONE
        val stateMessage = current?.takeIf { it.backend == displayBackend }?.message ?: when (displayBackend) {
            PrivilegeBackend.LOCAL_ADB -> "本机 ADB 未就绪时，可在下方配置端口或无线调试。"
            PrivilegeBackend.SHIZUKU -> "Shizuku 不可用时，可在下方启动、安装或授权。"
        }
        detail.text = "当前选择：${displayBackend.label}\n" + when {
            switching -> "正在切换，完成后可继续操作。"
            blocked -> "系统操作正在进行，完成或取消后可切换。"
            current?.recoveryPending == true -> "$stateMessage\n自动缩放等待旧服务恢复，其它操作仍使用所选方式。"
            else -> stateMessage
        }
        val action = PrivilegeBackendChoicePolicy.action(displayBackend,
            availabilities[displayBackend] ?: PrivilegeAvailability.NOT_CONNECTED)
        val nextActionKey = action to blocked
        if (nextActionKey != actionKey) {
            actionKey = nextActionKey
            actionHost.removeAllViews()
            if (action != PrivilegeBackendAction.NONE &&
                (summary == null || action != PrivilegeBackendAction.CONFIGURE_ADB)) {
                addAvailabilityAction(action, !blocked)
            }
        }
        val old = PrivilegeRuntime.switchRecoveryRecord(activity.applicationContext).record?.oldBackend
        val oldAction = old?.let {
            PrivilegeBackendChoicePolicy.action(it, availabilities[it] ?: PrivilegeAvailability.NOT_CONNECTED)
        } ?: PrivilegeBackendAction.NONE
        val nextRecoveryKey = Triple(old, oldAction, blocked)
        if (nextRecoveryKey != recoveryKey) {
            recoveryKey = nextRecoveryKey
            recoveryHost.removeAllViews()
            if (old != null) {
                PrivilegeBackendActions.button(activity, oldAction) { refresh() }?.let { button ->
                    button.isEnabled = !blocked
                    recoveryHost.addView(button, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }
                recoveryHost.addView(context.toolButton("恢复旧执行方式（${old.label}）", Glyph.RETRY, ButtonStyle.TONAL) {
                    recovering = true
                    result.text = "正在恢复旧窗口并等待旧服务退出…"
                    ToolboxDiagnostics.event("privilege_ui", "backend_recover", DiagnosticResult.START, "old=$old")
                    render()
                    PrivilegeRuntime.recoverAsync(activity.applicationContext) { status ->
                        mainHandler.post {
                            recovering = false
                            result.text = when (status) {
                                AutoScaleSwitchStatus.RECOVERED, AutoScaleSwitchStatus.NOTHING_TO_RECOVER -> "旧服务恢复和退出已确认，可继续使用当前执行方式。"
                                else -> "旧服务恢复或退出尚未确认（$status）。请保持 ${old.label} 可用，稍后重试。"
                            }
                            ToolboxDiagnostics.event("privilege_ui", "backend_recover",
                                if (status == AutoScaleSwitchStatus.RECOVERED) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                                "old=$old result=$status")
                            refresh()
                            render()
                        }
                    }
                }.apply { isEnabled = !blocked }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
    }

    private fun addAvailabilityAction(action: PrivilegeBackendAction, enabled: Boolean) {
        val button = PrivilegeBackendActions.button(activity, action) { refresh() } ?: return
        button.isEnabled = enabled
        actionHost.addView(button, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
}
