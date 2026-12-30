package dev.deepal.toolbox.tools

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.landscape.LandscapeApp
import dev.deepal.toolbox.landscape.LandscapeCompatController
import dev.deepal.toolbox.landscape.LandscapeCompatRules
import dev.deepal.toolbox.landscape.LandscapeDumpParser
import dev.deepal.toolbox.landscape.LandscapeSyncPolicy
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBackendState
import dev.deepal.toolbox.privilege.PrivilegeRuntime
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

internal data class LandscapeDisplay(
    val status: String, val canToggle: Boolean, val canRead: Boolean, val canReset: Boolean
)

internal fun landscapeDisplay(
    platform: Boolean, ready: Boolean, busy: Boolean, desired: Boolean, selected: Int,
    records: Int, pending: Int, confirmed: Int
): LandscapeDisplay {
    val available = platform && !busy
    val status = when {
        !platform -> "需 Android 14 及以上"
        busy -> "处理中…"
        pending > 0 -> "待处理 $pending 项"
        !desired && records > 0 -> "待还原 $records 项"
        !desired -> "未启用"
        selected == 0 -> "未选择应用"
        !ready -> "等待执行方式就绪"
        confirmed == 0 -> "待核对系统状态"
        confirmed == selected -> "已回读 $confirmed/$selected 生效"
        else -> "已回读 $confirmed/$selected 生效，待核对"
    }
    return LandscapeDisplay(status, available && (desired || (ready && selected > 0)),
        available && ready && (selected > 0 || records > 0), available && (desired || records > 0))
}

class ForceLandscapePage(private val activity: MainActivity) : ToolPage {
    private companion object {
        const val MODULE = "landscape"
        const val POLL_INTERVAL_MS = 1_000L
    }

    override var isBusy: Boolean = false
        private set
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var operationJob: Job? = null
    private var pollJob: Job? = null
    private var disposed = false
    private var operationEpoch = 0L
    private var dialogGeneration = 0L
    private var activeDialog: ThemedAppPicker? = null
    private var loadingApps = false

    private var desiredEnabled = false
    private var selectedApps: List<LandscapeApp> = emptyList()
    private var ledger: List<LandscapeSyncPolicy.LandscapeLedgerEntry> = emptyList()
    private var readbacks: Map<String, LandscapeDumpParser.PackageReadback> = emptyMap()
    private var adbStatus: PrivilegeBackendState = PrivilegeRuntime.cachedState(activity.applicationContext)
    private var lastAdbProbeAtMs = 0L
    private var receivedState = false
    private var initialReadbackAttempted = false
    private var actionMessage: String? = null
    private var lastRenderSignature: String? = null
    private var lastListHintText: String? = null
    private var lastStateText: String? = null
    private var lastDisplay: LandscapeDisplay? = null

    private val appRowButtons = mutableListOf<MaterialButton>()
    private lateinit var listHint: MaterialTextView
    private lateinit var appListRows: LinearLayout
    private lateinit var pendingResetRows: LinearLayout
    private lateinit var chooseApp: View
    private lateinit var chooseLabel: MaterialTextView
    private lateinit var backendRow: ToolStatusRow
    private lateinit var probeBtn: MaterialButton
    private lateinit var configAdbBtn: MaterialButton
    private lateinit var stateText: MaterialTextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var toggle: ToolStateSwitch
    private lateinit var readbackBtn: View
    private lateinit var resetAllBtn: View

    private val platformSupported: Boolean
        get() = LandscapeCompatController.isPlatformSupported()

    private val adbReady: Boolean
        get() = PrivilegeRuntime.cachedState(activity.applicationContext).ready

    init {
        readLocalSnapshot()
        refreshLayout()
        startPolling()
    }

    override fun refreshLayout() {
        if (disposed) return
        activeDialog?.refreshTheme()
        lastRenderSignature = null
        lastListHintText = null
        lastStateText = null
        appRowButtons.clear()
        val context = activity.uiContext
        readLocalSnapshot()
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            groupedActions = true,
            focusContent = { focus -> buildAppsPane(focus) },
            supportingContent = { supporting -> buildControlPane(supporting) }
        )
        renderAll()
    }

    private fun buildAppsPane(focus: LinearLayout) {
        val context = activity.uiContext
        val group = context.toolGroup(focus)
        listHint = context.caption("", 14f, context.colorOf(R.color.tool_muted))
        chooseLabel = context.caption("选择应用", 16f, context.colorOf(R.color.tool_ink), true)
        chooseApp = context.addToolRow(group, chooseLabel, listHint, Glyph.APP) { openAppPicker() }
        chooseApp.minimumHeight = context.toolPx(68f)
        readbackBtn = context.addToolRow(group, context.caption("回读系统状态", 16f, context.colorOf(R.color.tool_ink), true),
            glyph = Glyph.RETRY, last = true) { readSystemState() }
        appListRows = context.toolGroup(focus)
        (appListRows.layoutParams as LinearLayout.LayoutParams).topMargin = context.toolPx(12f)
    }

    private fun buildControlPane(supporting: LinearLayout) {
        val context = activity.uiContext
        backendRow = ToolStatusRow(activity, supporting, MODULE)
        val details = backendRow.details
        details.addView(PrivilegeBackendStatusPanel(activity, compact = true))
        probeBtn = context.toolButton("重新检测", Glyph.RETRY, ButtonStyle.TONAL) { reprobeLocalAdb() }
        context.addCardInset(details, probeBtn)
        configAdbBtn = context.toolButton("配置本机 ADB", Glyph.TUNE, ButtonStyle.TONAL) { openLocalAdbConfig() }
        context.addCardInset(details, configAdbBtn)
        context.addCardInset(details, context.caption(
            "仅写入所选应用的 5 项 Android 14 横屏规则。已在后台的应用需关闭后重开。执行方式恢复后会补还未完成项。",
            14f, context.colorOf(R.color.tool_muted)))

        val controls = context.toolGroup(supporting)
        (controls.layoutParams as LinearLayout.LayoutParams).topMargin = context.toolPx(12f)
        toggle = ToolStateSwitch(controls, "强制锁定横屏", null, glyph = Glyph.WIDE) { toggleEnabled() }
        resetAllBtn = context.addToolRow(controls,
            context.caption("一键还原全部台账", 16f, context.colorOf(R.color.tool_ink), true),
            glyph = Glyph.RETRY, last = true) { resetAll() }
        context.addCardInset(supporting, context.toolNotice("关闭开关会停用并全部还原。"))
        progress = context.progress(indeterminate = true).apply { visibility = if (isBusy) View.VISIBLE else View.GONE }
        supporting.addView(progress)
        stateText = context.caption("", 14f, context.colorOf(R.color.tool_ink)).apply {
            background = context.face(context.colorOf(R.color.tool_panel), 22f)
            val pad = context.toolPx(14f)
            setPadding(pad, context.toolPx(12f), pad, context.toolPx(12f))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        context.addCardInset(supporting, stateText)
        pendingResetRows = context.toolGroup(supporting)
        (pendingResetRows.layoutParams as LinearLayout.LayoutParams).topMargin = context.toolPx(12f)
    }

    private fun readLocalSnapshot() {
        val prefs = ToolboxPreferences.landscape(activity)
        desiredEnabled = prefs.getBoolean("desiredEnabled", false)
        selectedApps = ToolboxPreferences.readLandscapeApps(prefs)
        ledger = ToolboxPreferences.readLandscapeLedger(prefs)
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var firstTick = true
            while (!disposed) {
                if (!firstTick) {
                    delay(POLL_INTERVAL_MS)
                    if (disposed) break
                }
                if (!view.isAttachedToWindow) { firstTick = false; continue }
                val epochAtStart = operationEpoch
                if (!isBusy && activeDialog == null) {
                    val shouldPrune = firstTick || activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    if (shouldPrune) {
                        pruneUninstalledAndNotify()
                    }
                    if (!disposed && !isBusy && activeDialog == null && epochAtStart == operationEpoch) {
                        val nowElapsed = android.os.SystemClock.elapsedRealtime()
                        val shouldProbe = firstTick || !receivedState || nowElapsed - lastAdbProbeAtMs >= 4_000L
                        val nextPair = withContext(Dispatchers.IO) {
                            runCatching {
                                val appContext = activity.applicationContext
                                val prefs = ToolboxPreferences.landscape(appContext)
                                val nextStatus = if (shouldProbe) {
                                    PrivilegeRuntime.state(appContext).also {
                                        lastAdbProbeAtMs = android.os.SystemClock.elapsedRealtime()
                                    }
                                } else {
                                    PrivilegeRuntime.cachedState(appContext)
                                }
                                Triple(
                                    prefs.getBoolean("desiredEnabled", false),
                                    ToolboxPreferences.readLandscapeApps(prefs),
                                    ToolboxPreferences.readLandscapeLedger(prefs)
                                ) to nextStatus
                            }
                        }
                        nextPair.onSuccess { (localTriple, nextAdbStatus) ->
                            if (!disposed && !isBusy && epochAtStart == operationEpoch) {
                                val wasReady = adbReady
                                desiredEnabled = localTriple.first
                                selectedApps = localTriple.second
                                ledger = localTriple.third
                                adbStatus = nextAdbStatus
                                receivedState = true
                                renderAll()

                                // 首次就绪或本机 ADB 刚从离线恢复时，自动执行一次轻量对账或回读
                                if (platformSupported && adbReady && (!initialReadbackAttempted || !wasReady)) {
                                    initialReadbackAttempted = true
                                    triggerAutoReconcileOrReadback()
                                }
                            }
                        }
                    }
                }
                firstTick = false
            }
        }
    }

    private fun triggerAutoReconcileOrReadback() {
        val hasPendingReset = ledger.any {
            it.status == LandscapeSyncPolicy.LedgerStatus.PENDING_RESET ||
                it.status == LandscapeSyncPolicy.LedgerStatus.PARTIAL
        }
        val targets = buildInspectTargets()
        if (!hasPendingReset && !(desiredEnabled && selectedApps.isNotEmpty()) && targets.isEmpty()) return

        runOperation("同步横屏状态", "auto_reconcile", silentProgress = true) {
            val appContext = activity.applicationContext
            if (hasPendingReset || (desiredEnabled && selectedApps.isNotEmpty())) {
                val res = LandscapeCompatController.bootReconcile(appContext)
                actionMessage = if (res.message.isNotBlank() && res.message != "无需校对强制横屏") res.message else actionMessage
            }
            val refreshedTargets = buildInspectTargetsAfterLocalRead()
            if (refreshedTargets.isNotEmpty()) {
                val rb = LandscapeCompatController.readSystemState(appContext, refreshedTargets)
                readbacks = rb.readbacks
            }
            readLocalSnapshot()
        }
    }

    private suspend fun pruneUninstalledAndNotify() {
        val appContext = activity.applicationContext
        val outcome = withContext(Dispatchers.IO) {
            runCatching { LandscapeCompatController.pruneUninstalled(appContext) }.getOrNull()
        } ?: return
        if (disposed || outcome.removed.isEmpty()) return
        readLocalSnapshot()
        renderAll()
        val labels = outcome.removed.map { it.label.ifBlank { it.packageName } }
        val note = if (outcome.autoDisabled) "列表为空，已自动停用" else null
        AppPickerDialog.formatPrunedAppsNotice(labels, note)?.let { activity.showMessage(it) }
    }

    private fun reprobeLocalAdb() {
        runOperation("重新检测", "probe") {
            requirePlatform()
            val status = withContext(Dispatchers.IO) {
                PrivilegeRuntime.state(activity.applicationContext).also {
                    lastAdbProbeAtMs = android.os.SystemClock.elapsedRealtime()
                }
            }
            adbStatus = status
            receivedState = true
            if (status.ready) {
                actionMessage = status.message
                val hasPending = ledger.any { it.status != LandscapeSyncPolicy.LedgerStatus.APPLIED }
                if (hasPending || (desiredEnabled && selectedApps.isNotEmpty())) {
                    LandscapeCompatController.bootReconcile(activity.applicationContext)
                }
                val targets = buildInspectTargetsAfterLocalRead()
                if (targets.isNotEmpty()) {
                    val rb = LandscapeCompatController.readSystemState(activity.applicationContext, targets)
                    readbacks = rb.readbacks
                }
                readLocalSnapshot()
            } else {
                actionMessage = status.message
            }
        }
    }

    private fun openLocalAdbConfig() {
        LocalAdbConfigDialog.show(activity) { status ->
            if (disposed) return@show
            adbStatus = PrivilegeRuntime.cachedState(activity.applicationContext)
            lastAdbProbeAtMs = android.os.SystemClock.elapsedRealtime()
            receivedState = true
            renderAll()
            if (status.ready && platformSupported && !isBusy) {
                triggerAutoReconcileOrReadback()
            }
        }
    }

    private fun openAppPicker() {
        if (disposed || isBusy || activeDialog != null) return
        val requestedGeneration = dialogGeneration
        runOperation("选择应用", "picker") {
            pruneUninstalledAndNotify()
            if (disposed || requestedGeneration != dialogGeneration) return@runOperation
            readLocalSnapshot()
            val apps = withContext(Dispatchers.IO) {
                LandscapeCompatController.launchableApps(activity.applicationContext)
            }
            if (disposed || requestedGeneration != dialogGeneration) return@runOperation
            if (apps.isEmpty()) {
                throw IllegalStateException("没有找到可选择的应用。")
            }
            val entries = apps.map { AppEntry(it.first, it.second) }
            val initialSelected = selectedApps.mapTo(HashSet()) { it.packageName }
            val generation = closeDialog()
            val dialog = ThemedAppPicker(activity, "选择要强制横屏的应用", entries, initialSelected) { confirmed ->
                if (!disposed && generation == dialogGeneration) {
                    closeDialog()
                    val nextApps = confirmed.map { LandscapeApp(it.packageName, it.label) }
                    if (nextApps != selectedApps) {
                        applySelectionChange(desiredEnabled, nextApps)
                    } else {
                        renderAll()
                    }
                }
            }
            logAction(MODULE, "picker", "available=${entries.size}", DiagnosticResult.SUCCESS)
            showDialog(dialog, generation)
        }
    }

    private fun removeApp(app: LandscapeApp) {
        if (disposed || isBusy || activeDialog != null) return
        val nextApps = selectedApps.filterNot { it.packageName == app.packageName }
        applySelectionChange(desiredEnabled, nextApps)
    }

    private fun applySelectionChange(targetEnabled: Boolean, nextApps: List<LandscapeApp>) {
        runOperation("更新横屏应用列表", "sync_selection") {
            val result = LandscapeCompatController.syncSelection(
                context = activity.applicationContext,
                enabled = targetEnabled,
                selectedApps = nextApps
            )
            desiredEnabled = result.enabled
            selectedApps = result.selectedApps
            ledger = result.ledger
            readbacks = result.readbacks
            actionMessage = result.message
            if (result.ok) {
                activity.showMessage(result.message)
            } else {
                activity.showError(result.message)
            }
        }
    }

    private fun toggleEnabled() {
        if (disposed || isBusy || activeDialog != null) return
        if (desiredEnabled) toggleConfirmedEnabled()
        else LabCoexistence.confirm(activity) { if (!disposed && !isBusy) toggleConfirmedEnabled() }
    }

    private fun toggleConfirmedEnabled() {
        if (disposed || isBusy || activeDialog != null) return
        val nextEnabled = !desiredEnabled
        if (nextEnabled) {
            if (!platformSupported) {
                activity.showError("需要 Android 14 及以上系统才能使用系统级横屏兼容。")
                return
            }
            if (selectedApps.isEmpty()) {
                activity.showError("请先点击「选择应用」添加至少一个应用。")
                return
            }
            if (!adbReady) {
                backendRow.revealRemedy()
                activity.showError(PrivilegeRuntime.cachedState(activity.applicationContext).message)
                return
            }
        }
        runOperation(if (nextEnabled) "启用强制横屏" else "停用并全部还原", "toggle") {
            pruneUninstalledAndNotify()
            readLocalSnapshot()
            if (nextEnabled && selectedApps.isEmpty()) {
                throw IllegalStateException("所选应用均已卸载，请重新选择应用。")
            }
            val result = if (nextEnabled) {
                LandscapeCompatController.syncSelection(
                    context = activity.applicationContext,
                    enabled = true,
                    selectedApps = selectedApps,
                    forceReapply = true
                )
            } else {
                LandscapeCompatController.resetAll(activity.applicationContext)
            }
            desiredEnabled = result.enabled
            selectedApps = result.selectedApps
            ledger = result.ledger
            readbacks = result.readbacks
            actionMessage = result.message
            if (result.ok) {
                activity.showMessage(result.message)
            } else {
                activity.showError(result.message)
            }
        }
    }

    private fun readSystemState() {
        val targets = buildInspectTargets()
        if (targets.isEmpty()) {
            activity.showMessage("当前没有已选应用或台账记录。")
            return
        }
        runOperation("回读系统状态", "readback") {
            requirePlatform()
            if (!adbReady) throw IllegalStateException(PrivilegeRuntime.cachedState(activity.applicationContext).message)
            val result = LandscapeCompatController.readSystemState(activity.applicationContext, targets)
            actionMessage = result.message
            readbacks = result.readbacks
            if (result.ok) {
                val appliedApps = selectedApps.count { readbacks[it.packageName]?.isFullyApplied == true }
                val summary = if (selectedApps.isNotEmpty()) {
                    "回读完成：${appliedApps}/${selectedApps.size} 个应用已全部生效 5/5。"
                } else {
                    "回读完成。"
                }
                actionMessage = summary
                activity.showMessage(summary)
            } else {
                activity.showError(result.message)
            }
        }
    }

    private fun resetAll() {
        runOperation("一键还原全部台账", "reset_all") {
            requirePlatform()
            val result = LandscapeCompatController.resetAll(activity.applicationContext)
            desiredEnabled = result.enabled
            selectedApps = result.selectedApps
            ledger = result.ledger
            readbacks = result.readbacks
            actionMessage = result.message
            if (result.ok) {
                activity.showMessage(result.message)
            } else {
                activity.showError(result.message)
            }
        }
    }

    private fun runOperation(
        name: String,
        stage: String,
        silentProgress: Boolean = false,
        action: suspend () -> Unit
    ) {
        if (isBusy || disposed || activeDialog != null) return
        operationEpoch++
        isBusy = true
        loadingApps = stage == "picker"
        if (!silentProgress) {
            progress.setVisibilityAnimated(true)
        }
        renderAll()
        logAction(MODULE, stage, "开始：$name", DiagnosticResult.START)
        operationJob = scope.launch {
            var showRemedy = false
            try {
                action()
            } catch (error: Throwable) {
                if (error is CancellationException) {
                    logAction(MODULE, stage, "$name 已取消", DiagnosticResult.FAILURE)
                } else {
                    logResult(MODULE, stage, name, Result.failure<Unit>(error))
                    val readable = readableError(error)
                    showRemedy = stage == "readback" && !adbReady
                    actionMessage = readable
                    if (!disposed && !activity.isFinishing && !activity.isDestroyed) {
                        activity.showError(readable)
                    }
                }
            } finally {
                if (!disposed) {
                    // 选择器已接管互斥，不能让其回调撞上后台刷新。
                    if (activeDialog == null) adbStatus = withContext(Dispatchers.IO) {
                        runCatching { PrivilegeRuntime.state(activity.applicationContext) }.getOrDefault(adbStatus).also {
                            lastAdbProbeAtMs = android.os.SystemClock.elapsedRealtime()
                        }
                    }
                    isBusy = false
                    loadingApps = false
                    progress.setVisibilityAnimated(false)
                    readLocalSnapshot()
                    renderAll()
                    if (showRemedy) backendRow.revealRemedy()
                }
            }
        }
    }

    private fun renderAll() {
        if (disposed || !::listHint.isInitialized) return
        val context = activity.uiContext

        val nextListHint = when {
            selectedApps.isEmpty() -> "尚未选择 · 可多选"
            desiredEnabled -> "已选 ${selectedApps.size} 个 · 增删会即时写入或还原"
            else -> "已选 ${selectedApps.size} 个 · 尚未启用"
        }
        if (nextListHint != lastListHintText) {
            lastListHintText = nextListHint
            listHint.setTextAnimated(nextListHint)
        }

        val pendingEntries = buildPendingResetEntries()
        val signature = buildRenderSignature(pendingEntries)
        if (signature != lastRenderSignature) {
            lastRenderSignature = signature
            renderAppRows(context)
            renderPendingResetRows(context, pendingEntries)
        }

        val selectedState = PrivilegeRuntime.cachedState(activity.applicationContext)
        val pendingCount = ledger.count { entry ->
            !desiredEnabled || selectedApps.none { it.packageName == entry.packageName } ||
                entry.status != LandscapeSyncPolicy.LedgerStatus.APPLIED
        }
        val canInteract = !isBusy && activeDialog == null
        val ready = receivedState && selectedState.ready
        val confirmed = selectedApps.count { readbacks[it.packageName]?.isFullyApplied == true }
        val display = landscapeDisplay(platformSupported, ready, isBusy, desiredEnabled,
            selectedApps.size, ledger.size, pendingCount, confirmed)
        if (lastDisplay != display) {
            lastDisplay = display
            logAction(MODULE, "controls", "ready=$ready desired=$desiredEnabled busy=$isBusy " +
                "selected=${selectedApps.size} confirmed=$confirmed pending=$pendingCount", DiagnosticResult.SUCCESS)
        }
        val availability = when {
            !receivedState -> "检测中"
            ready -> "已就绪"
            else -> "未就绪"
        }
        val notReady = receivedState && !selectedState.ready
        backendRow.bindSummary("${selectedState.backend.label} · $availability · ${display.status}", notReady, configAdbBtn)
        backendRow.setAvailable(canInteract)
        val nextStateText = buildList {
            if (desiredEnabled && selectedApps.isEmpty()) add("请先选择需要强制横屏的应用。")
            if (pendingCount > 0) add("仍有 $pendingCount 个应用待处理，请查看台账和回读结果。")
            if (!isBusy) actionMessage?.takeIf { it.isNotBlank() }?.let { add("最近结果：$it") }
        }.joinToString("\n")
        if (nextStateText != lastStateText) {
            lastStateText = nextStateText
            stateText.setVisibilityAnimated(nextStateText.isNotEmpty())
            stateText.setTextAnimated(nextStateText)
        }
        val adbSelected = PrivilegeRuntime.selected(activity.applicationContext) == PrivilegeBackend.LOCAL_ADB
        val chooseText = if (loadingApps) "正在读取应用…" else "选择应用"
        if (chooseLabel.text != chooseText) chooseLabel.text = chooseText
        chooseApp.setToolAvailable(canInteract && platformSupported)
        appRowButtons.forEach { it.setToolAvailable(canInteract) }
        probeBtn.visibility = if (adbSelected) View.VISIBLE else View.GONE
        configAdbBtn.visibility = if (adbSelected) View.VISIBLE else View.GONE
        probeBtn.isEnabled = canInteract && platformSupported
        configAdbBtn.isEnabled = canInteract && platformSupported
        val help = backendRow.takeIf { notReady && canInteract && platformSupported }
        toggle.render(desiredEnabled, canInteract && display.canToggle, blockedBy = help?.takeIf { selectedApps.isNotEmpty() })
        readbackBtn.setToolAvailable(canInteract && display.canRead,
            blockedBy = help?.takeIf { selectedApps.isNotEmpty() || ledger.isNotEmpty() })
        resetAllBtn.setToolAvailable(canInteract && display.canReset)
    }

    private fun LinearLayout.addListRow(index: Int, count: Int, vertical: Boolean = false): LinearLayout {
        val top = if (index == 0) 30f else 8f
        val bottom = if (index == count - 1) 30f else 8f
        val row = LinearLayout(context).apply {
            if (vertical) orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            background = context.face(context.colorOf(R.color.tool_panel), top, top, bottom, bottom)
            setPadding(context.toolPx(16f), context.toolPx(10f), context.toolPx(16f), context.toolPx(10f))
            minimumHeight = context.toolPx(68f)
        }
        addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            if (index > 0) topMargin = context.toolPx(4f)
        })
        return row
    }

    private fun Context.packageLabel(packageName: String) =
        caption(packageName, 13f, colorOf(R.color.tool_muted)).apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }

    private fun renderAppRows(context: Context) {
        appListRows.beginSmoothLayoutChange()
        appListRows.removeAllViews()
        appRowButtons.clear()
        appListRows.visibility = if (selectedApps.isEmpty()) View.GONE else View.VISIBLE
        val ledgerByPkg = ledger.associateBy { it.packageName }
        selectedApps.forEachIndexed { index, app ->
            val row = appListRows.addListRow(index, selectedApps.size)
            row.addView(ToolIconPlate(context, Glyph.WIDE, active = true),
                LinearLayout.LayoutParams(context.toolPx(40f), context.toolPx(40f)).apply {
                    marginEnd = context.toolPx(12f)
                })
            val infoCol = context.cardColumn()
            infoCol.addView(context.caption(app.label, 16f, context.colorOf(R.color.tool_ink), true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            infoCol.addView(context.packageLabel(app.packageName))
            val (status, color) = formatAppStatusLine(ledgerByPkg[app.packageName], readbacks[app.packageName])
            infoCol.addView(context.caption(status, 13f, context.colorOf(color)).apply {
                setTextIsSelectable(true)
            })
            // allow-two-column: 行内应用信息与移除按钮
            row.addView(infoCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = context.toolPx(8f)
            })
            val remove = context.removeAppButton { removeApp(app) }.apply {
                contentDescription = "从横屏列表移除 ${app.label}"
            }
            appRowButtons.add(remove)
            row.addView(remove)
        }
    }

    private fun renderPendingResetRows(
        context: Context,
        pendingEntries: List<LandscapeSyncPolicy.LandscapeLedgerEntry>
    ) {
        pendingResetRows.removeAllViews()
        pendingResetRows.visibility = if (pendingEntries.isEmpty()) View.GONE else View.VISIBLE
        if (pendingEntries.isEmpty()) return
        pendingResetRows.addView(context.caption("待精准还原应用（已移除/停用，等待所选执行方式恢复）",
            14f, context.colorOf(R.color.deepal_error), true),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = context.toolPx(8f) })
        pendingEntries.forEachIndexed { index, entry ->
            val rb = readbacks[entry.packageName]
            val (label, detail) = when {
                rb == null -> "待还原 5 项" to "待连接后精准还原 5 项"
                rb.isClean -> "待移除台账" to "系统已无覆写，待移除台账"
                else -> "残留 ${rb.totalOverrideCount}/5 项" to "系统残留 ${rb.totalOverrideCount}/5 项"
            }
            val row = pendingResetRows.addListRow(index, pendingEntries.size, vertical = true)
            val heading = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                isBaselineAligned = false
            }
            val title = context.caption(entry.label, 15f, context.colorOf(R.color.tool_ink), true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            // allow-two-column: 行内应用名和待还原状态
            heading.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = context.toolPx(8f)
            })
            val tone = if (rb?.isClean == true) R.color.tool_primary else R.color.deepal_error
            heading.addView(context.caption(label, 13f, context.colorOf(tone), true).apply {
                contentDescription = detail
                isSingleLine = true
                background = context.face(context.colorOf(R.color.tool_low), 20f)
                setPadding(context.toolPx(8f), context.toolPx(4f), context.toolPx(8f), context.toolPx(4f))
            })
            row.addView(heading)
            row.addView(context.packageLabel(entry.packageName))
        }
    }

    private fun formatAppStatusLine(
        entry: LandscapeSyncPolicy.LandscapeLedgerEntry?,
        readback: LandscapeDumpParser.PackageReadback?
    ): Pair<String, Int> = when {
        entry?.status == LandscapeSyncPolicy.LedgerStatus.PENDING_RESET ->
            "待精准还原" to R.color.deepal_error
        entry?.status == LandscapeSyncPolicy.LedgerStatus.PARTIAL ->
            "部分完成 · 待处理" to R.color.deepal_error
        readback != null && readback.isFullyApplied ->
            "系统已生效 5/5" to R.color.tool_primary
        readback != null && readback.totalOverrideCount > 0 ->
            "系统已命中 ${readback.matchedExpectedCount}/5 项" to R.color.tool_muted
        readback != null ->
            "系统无覆写记录" to R.color.tool_muted
        entry?.status == LandscapeSyncPolicy.LedgerStatus.APPLIED ->
            "已记录写入（待回读确认）" to R.color.tool_primary
        desiredEnabled ->
            "已勾选，等待同步写入" to R.color.tool_muted
        else ->
            "未写入系统覆写" to R.color.tool_muted
    }

    private fun buildPendingResetEntries(): List<LandscapeSyncPolicy.LandscapeLedgerEntry> {
        val selectedPkgs = selectedApps.mapTo(HashSet()) { it.packageName }
        return if (desiredEnabled && selectedApps.isNotEmpty()) {
            ledger.filter { it.packageName !in selectedPkgs }
        } else {
            ledger
        }
    }

    private fun buildRenderSignature(pendingEntries: List<LandscapeSyncPolicy.LandscapeLedgerEntry>): String = buildString {
        append(desiredEnabled).append('|')
        selectedApps.forEach { append(it.packageName).append('=').append(it.label).append(';') }
        append('|')
        ledger.forEach { append(it.packageName).append('=').append(it.label).append(':').append(it.status.name).append(';') }
        append('|')
        readbacks.forEach { (pkg, rb) ->
            append(pkg).append(':').append(rb.matchedExpectedCount).append('/').append(rb.totalOverrideCount).append(';')
        }
        append('|').append(pendingEntries.size)
    }

    private fun buildInspectTargets(): LinkedHashSet<String> = LinkedHashSet<String>().apply {
        selectedApps.forEach { add(it.packageName) }
        ledger.forEach { add(it.packageName) }
    }

    private fun buildInspectTargetsAfterLocalRead(): LinkedHashSet<String> {
        val prefs = ToolboxPreferences.landscape(activity.applicationContext)
        val apps = ToolboxPreferences.readLandscapeApps(prefs)
        val entries = ToolboxPreferences.readLandscapeLedger(prefs)
        return LinkedHashSet<String>().apply {
            apps.forEach { add(it.packageName) }
            entries.forEach { add(it.packageName) }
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
                if (!disposed) renderAll()
            }
        }
        renderAll()
    }

    private fun requirePlatform() {
        if (!platformSupported) {
            throw IllegalStateException("此功能仅支持 Android 14 及以上系统。")
        }
    }

    private fun readableError(error: Throwable): String =
        if (error is IllegalStateException || error is IllegalArgumentException) {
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
        appRowButtons.clear()
    }
}
