package dev.deepal.toolbox.tools

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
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
import dev.deepal.toolbox.ui.addSupportingNotice
import dev.deepal.toolbox.ui.addSupportingSection
import dev.deepal.toolbox.ui.beginSmoothLayoutChange
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.cardColumn
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.dividerView
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.findMotionRoot
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import dev.deepal.toolbox.ui.progress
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
    private var activeDialog: AlertDialog? = null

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
    private var lastAdbText: String? = null

    private val appRowButtons = mutableListOf<MaterialButton>()
    private lateinit var listHint: MaterialTextView
    private lateinit var appListRows: LinearLayout
    private lateinit var pendingResetRows: LinearLayout
    private lateinit var chooseApp: MaterialButton
    private lateinit var adbChip: MaterialTextView
    private lateinit var adbText: MaterialTextView
    private lateinit var probeBtn: MaterialButton
    private lateinit var configAdbBtn: MaterialButton
    private lateinit var stateChip: MaterialTextView
    private lateinit var stateText: MaterialTextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var toggle: MaterialButton
    private lateinit var readbackBtn: MaterialButton
    private lateinit var resetAllBtn: MaterialButton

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
        activeDialog?.let { activity.fitDialogWindow(it) }
        lastRenderSignature = null
        lastListHintText = null
        lastStateText = null
        lastAdbText = null
        appRowButtons.clear()
        val context = activity.uiContext
        readLocalSnapshot()
        // 修正版 M3 两窗格：主窗格放目标应用列表与精准状态，支持窗格固定 360dp 满高承接本机 ADB 状态、总开关与说明。
        // 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            title = "强制锁定横屏",
            subtitle = "通过全局所选执行方式为指定应用启用 Android 14 系统级横屏兼容，不改动系统全局方向，零后台常驻。",
            focusContent = { focus -> buildAppsPane(focus) },
            supportingContent = { supporting -> buildControlPane(supporting) }
        )
        renderAll()
    }

    /** 主窗格：已选应用列表、系统回读状态与待还原残留区（仅单层卡片，不套卡中卡）。 */
    private fun buildAppsPane(focus: LinearLayout) {
        val context = activity.uiContext
        val appsCard = context.addPaneCard(focus, "目标应用")
        listHint = context.text("正在读取已保存的应用。", TextStyles.BodyMedium)
        context.addCardInset(appsCard, listHint)

        appListRows = context.cardColumn().apply {
            visibility = View.GONE
        }
        context.addCardInset(appsCard, appListRows)

        pendingResetRows = context.cardColumn().apply {
            visibility = View.GONE
        }
        context.addCardInset(appsCard, pendingResetRows)

        chooseApp = context.button("选择应用", style = ButtonStyle.TONAL) { openAppPicker() }
        context.addCardInset(appsCard, chooseApp)
    }

    /** 支持窗格：本机 ADB 状态、横屏总开关、系统回读、全部还原与边界说明。 */
    private fun buildControlPane(supporting: LinearLayout) {
        val context = activity.uiContext
        val backendStatus = context.addSupportingSection(supporting, "系统操作状态")
        backendStatus.addView(PrivilegeBackendStatusPanel(activity))
        adbChip = context.statusBadge("检查中", BadgeTone.NEUTRAL)
        val adbSec = context.addSupportingSection(supporting, "所选方式状态", adbChip)
        context.addSpace(adbSec, 12)
        adbText = context.text("正在检测所选执行方式状态。", TextStyles.BodyMedium, TextTone.SECONDARY)
        adbSec.addView(adbText)
        context.addSpace(adbSec, 12)
        probeBtn = context.button("重新检测", style = ButtonStyle.TONAL) { reprobeLocalAdb() }
        adbSec.addView(
            probeBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(adbSec, 8)
        configAdbBtn = context.button("配置本机 ADB", style = ButtonStyle.OUTLINED) { openLocalAdbConfig() }
        adbSec.addView(
            configAdbBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        stateChip = context.statusBadge("未启用", BadgeTone.NEUTRAL)
        val controlSec = context.addSupportingSection(supporting, "横屏控制", stateChip)
        context.addSpace(controlSec, 12)
        stateText = context.text("正在读取横屏兼容状态。", TextStyles.BodyLarge, TextTone.PRIMARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        controlSec.addView(stateText)
        context.addSpace(controlSec, 10)
        progress = context.progress(indeterminate = true).apply {
            visibility = View.GONE
        }
        controlSec.addView(
            progress,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(controlSec, 12)
        toggle = context.button("启用强制横屏", style = ButtonStyle.FILLED) { toggleEnabled() }
        controlSec.addView(
            toggle,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(controlSec, 8)
        readbackBtn = context.button("回读系统状态", style = ButtonStyle.TONAL) { readSystemState() }
        controlSec.addView(
            readbackBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(controlSec, 8)
        resetAllBtn = context.button("一键还原全部台账", style = ButtonStyle.OUTLINED) { resetAll() }
        controlSec.addView(
            resetAllBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        context.addSupportingNotice(
            supporting,
            "使用说明",
            listOf(
                "仅对所选应用逐包写入 5 项 Android 14 系统级横屏兼容覆写，不修改系统全局方向或显示设置。",
                "写入后由系统持久化生效，无需后台常驻服务；不强杀目标应用，若已在后台运行请手动关闭后重开。",
                "停用、移除应用或卸载后自动逐项精准还原；若所选执行方式暂未就绪，将在下次就绪后自动补还。"
            )
        )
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
                if (rb.ok) readbacks = rb.readbacks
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
                    if (rb.ok) readbacks = rb.readbacks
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
            val dialog = AppPickerDialog.createMulti(
                context = activity.uiContext,
                title = "选择要强制横屏的应用",
                apps = entries,
                initialSelectedPackages = initialSelected
            ) { confirmed ->
                if (disposed) return@createMulti
                closeDialog()
                val nextApps = confirmed.map { LandscapeApp(it.packageName, it.label) }
                if (nextApps != selectedApps) {
                    applySelectionChange(desiredEnabled, nextApps)
                }
            }
            // 先结束本次 picker 加载锁，再展示弹窗（由 activeDialog 互斥接管）
            isBusy = false
            progress.setVisibilityAnimated(false)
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
            if (result.readbacks.isNotEmpty()) {
                readbacks = result.readbacks
            }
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
            if (result.readbacks.isNotEmpty()) {
                readbacks = result.readbacks
            }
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
            if (result.ok) {
                readbacks = result.readbacks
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
            if (result.readbacks.isNotEmpty()) {
                readbacks = result.readbacks
            }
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
        if (!silentProgress) {
            progress.setVisibilityAnimated(true)
        }
        renderAll()
        logAction(MODULE, stage, "开始：$name", DiagnosticResult.START)
        operationJob = scope.launch {
            try {
                action()
            } catch (error: Throwable) {
                if (error is CancellationException) {
                    logAction(MODULE, stage, "$name 已取消", DiagnosticResult.FAILURE)
                } else {
                    logResult(MODULE, stage, name, Result.failure<Unit>(error))
                    val readable = readableError(error)
                    actionMessage = readable
                    if (!disposed && !activity.isFinishing && !activity.isDestroyed) {
                        activity.showError(readable)
                    }
                }
            } finally {
                if (!disposed) {
                    isBusy = false
                    progress.setVisibilityAnimated(false)
                    adbStatus = withContext(Dispatchers.IO) {
                        runCatching { PrivilegeRuntime.state(activity.applicationContext) }.getOrDefault(adbStatus).also {
                            lastAdbProbeAtMs = android.os.SystemClock.elapsedRealtime()
                        }
                    }
                    readLocalSnapshot()
                    renderAll()
                }
            }
        }
    }

    private fun renderAll() {
        if (disposed || !::listHint.isInitialized) return
        val context = activity.uiContext

        val nextListHint = when {
            selectedApps.isEmpty() -> "还没有添加应用。请点击下方「选择应用」勾选需要在车机强制横屏的应用。"
            desiredEnabled -> "已选 ${selectedApps.size} 个应用（开关已开启）。增删应用会即时写入/还原；若目标已在后台，请手动关闭后重开。"
            else -> "已保存 ${selectedApps.size} 个应用（当前未启用）。点击右侧「启用强制横屏」下发系统级规则。"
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
        } else {
            val enabledAction = !isBusy && activeDialog == null
            appRowButtons.forEach { it.isEnabled = enabledAction }
        }

        val selectedState = PrivilegeRuntime.cachedState(activity.applicationContext)
        val nextAdbText = when {
            !platformSupported -> "此功能依赖 Android 14 及以上的系统兼容规则 API，当前系统不支持。"
            !receivedState -> "正在检测${selectedState.backend.label}服务状态。"
            !selectedState.ready -> selectedState.message
            else -> "${selectedState.backend.label}已就绪，可执行系统级横屏写入与精准还原。"
        }
        if (nextAdbText != lastAdbText) {
            lastAdbText = nextAdbText
            adbText.setTextAnimated(nextAdbText)
        }
        when {
            !receivedState -> adbChip.updateBadge("检查中", BadgeTone.NEUTRAL)
            !platformSupported -> adbChip.updateBadge("不支持", BadgeTone.ERROR)
            !selectedState.ready -> adbChip.updateBadge("未就绪", BadgeTone.WARNING)
            else -> adbChip.updateBadge("已就绪", BadgeTone.SUCCESS)
        }

        val pendingCount = ledger.count {
            it.status == LandscapeSyncPolicy.LedgerStatus.PENDING_RESET ||
                it.status == LandscapeSyncPolicy.LedgerStatus.PARTIAL
        }
        val legacyGlobalHint = desiredEnabled && selectedApps.isEmpty() && ledger.isEmpty()
        val baseState = when {
            !platformSupported -> "当前系统低于 Android 14，无法下发系统级横屏覆写。"
            legacyGlobalHint -> "已升级为按应用系统级横屏；不再使用全局悬浮窗。请选择目标应用后启用。"
            desiredEnabled && selectedApps.isNotEmpty() -> {
                val applied = ledger.count { it.status == LandscapeSyncPolicy.LedgerStatus.APPLIED }
                "强制横屏已启用：列表 ${selectedApps.size} 个应用（台账已写入 $applied 个）。"
            }
            pendingCount > 0 -> "当前未启用，仍有 $pendingCount 个应用待精准还原；保持所选执行方式可用后将自动清理或点下方「一键还原全部台账」。"
            ledger.isNotEmpty() -> "当前已停用；台账仍有 ${ledger.size} 个残留记录待精准还原。"
            else -> "强制横屏未启用。只按所选应用写入 5 项系统规则，不影响系统其他界面。"
        }
        val nextStateText = actionMessage?.takeIf { it.isNotBlank() }?.let { "$baseState\n最近结果：$it" } ?: baseState
        if (nextStateText != lastStateText) {
            lastStateText = nextStateText
            stateText.setTextAnimated(nextStateText)
        }

        when {
            !platformSupported -> stateChip.updateBadge("不支持", BadgeTone.ERROR)
            pendingCount > 0 -> stateChip.updateBadge("待还原", BadgeTone.WARNING)
            desiredEnabled && selectedApps.isNotEmpty() -> stateChip.updateBadge("已启用", BadgeTone.SUCCESS)
            else -> stateChip.updateBadge("未启用", BadgeTone.NEUTRAL)
        }

        val canInteract = !isBusy && activeDialog == null
        val adbSelected = PrivilegeRuntime.selected(activity.applicationContext) == PrivilegeBackend.LOCAL_ADB
        chooseApp.text = if (selectedApps.isEmpty()) "选择应用" else "选择应用（已选 ${selectedApps.size} 个）"
        chooseApp.isEnabled = canInteract
        probeBtn.visibility = if (adbSelected) View.VISIBLE else View.GONE
        configAdbBtn.visibility = if (adbSelected) View.VISIBLE else View.GONE
        probeBtn.isEnabled = canInteract && platformSupported
        configAdbBtn.isEnabled = canInteract && platformSupported

        toggle.text = if (desiredEnabled) "停用并全部还原" else "启用强制横屏"
        toggle.isEnabled = canInteract && platformSupported && (desiredEnabled || (selectedApps.isNotEmpty() && adbReady))

        readbackBtn.isEnabled = canInteract && platformSupported && adbReady &&
            (selectedApps.isNotEmpty() || ledger.isNotEmpty())
        resetAllBtn.isEnabled = canInteract && platformSupported && (desiredEnabled || selectedApps.isNotEmpty() || ledger.isNotEmpty())
    }

    private fun renderAppRows(context: android.content.Context) {
        if (appListRows.isAttachedToWindow && appListRows.isLaidOut) {
            appListRows.findMotionRoot()?.beginSmoothLayoutChange()
        }
        appListRows.removeAllViews()
        appRowButtons.clear()
        if (selectedApps.isEmpty()) {
            appListRows.visibility = View.GONE
            return
        }
        appListRows.visibility = View.VISIBLE
        val ledgerByPkg = ledger.associateBy { it.packageName }
        selectedApps.forEachIndexed { index, app ->
            if (index > 0) {
                appListRows.addView(
                    context.dividerView(),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(1f))
                )
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, context.dp(10f), 0, context.dp(10f))
            }
            val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            infoCol.addView(
                context.text(app.label, TextStyles.TitleMedium, TextTone.PRIMARY).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            infoCol.addView(
                context.text(app.packageName, TextStyles.BodySmall, TextTone.SECONDARY).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            val statusLine = formatAppStatusLine(ledgerByPkg[app.packageName], readbacks[app.packageName])
            infoCol.addView(
                context.text(statusLine.first, TextStyles.BodySmall, statusLine.second).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            row.addView(
                infoCol,
                // allow-two-column: 应用标题信息与移除按钮左右排布，不是双列面板
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(8f)
                }
            )
            val removeBtn = context.button("移除", style = ButtonStyle.TEXT) {
                removeApp(app)
            }.apply {
                minimumHeight = context.dp(48f)
                minimumWidth = 0
                minWidth = 0
                setPadding(context.dp(12f), 0, context.dp(12f), 0)
                setTextColor(context.colorOf(R.color.deepal_error))
                contentDescription = "从横屏列表移除 ${app.label}"
                isEnabled = !isBusy && activeDialog == null
            }
            appRowButtons.add(removeBtn)
            row.addView(
                removeBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            appListRows.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    private fun renderPendingResetRows(
        context: android.content.Context,
        pendingEntries: List<LandscapeSyncPolicy.LandscapeLedgerEntry>
    ) {
        pendingResetRows.removeAllViews()
        if (pendingEntries.isEmpty()) {
            pendingResetRows.visibility = View.GONE
            return
        }
        pendingResetRows.visibility = View.VISIBLE
        pendingResetRows.addView(
            context.dividerView(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(1f)).apply {
                topMargin = context.dp(6f)
                bottomMargin = context.dp(8f)
            }
        )
        pendingResetRows.addView(
            context.text("待精准还原应用（已移除/停用，等待所选执行方式恢复）：", TextStyles.BodySmall, TextTone.ERROR)
        )
        pendingEntries.forEach { entry ->
            val rb = readbacks[entry.packageName]
            val rbText = when {
                rb == null -> "待连接后精准还原 5 项"
                rb.isClean -> "系统已无覆写（待移除台账）"
                else -> "系统残留 ${rb.totalOverrideCount}/5 项"
            }
            pendingResetRows.addView(
                context.text("• ${entry.label}（${entry.packageName}）· $rbText", TextStyles.BodySmall, TextTone.SECONDARY)
            )
        }
    }

    private fun formatAppStatusLine(
        entry: LandscapeSyncPolicy.LandscapeLedgerEntry?,
        readback: LandscapeDumpParser.PackageReadback?
    ): Pair<String, TextTone> = when {
        readback != null && readback.isFullyApplied ->
            "系统已生效 5/5" to TextTone.ACCENT
        readback != null && readback.totalOverrideCount > 0 ->
            "系统已命中 ${readback.matchedExpectedCount}/5 项" to TextTone.SECONDARY
        readback != null && entry == null ->
            "系统无覆写记录" to TextTone.SECONDARY
        entry?.status == LandscapeSyncPolicy.LedgerStatus.APPLIED ->
            "已记录写入（待回读确认）" to TextTone.ACCENT
        entry?.status == LandscapeSyncPolicy.LedgerStatus.PARTIAL ->
            "上次部分写入，待补齐/还原" to TextTone.ERROR
        entry?.status == LandscapeSyncPolicy.LedgerStatus.PENDING_RESET ->
            "待精准还原" to TextTone.ERROR
        desiredEnabled ->
            "已勾选，等待同步写入" to TextTone.SECONDARY
        else ->
            "未写入系统覆写" to TextTone.SECONDARY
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
        ledger.forEach { append(it.packageName).append(':').append(it.status.name).append(';') }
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

    private fun showDialog(dialog: AlertDialog, generation: Long) {
        if (disposed || generation != dialogGeneration) return
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
                dialogGeneration++
                if (!disposed) renderAll()
            }
        }
        dialog.show()
        activity.fitDialogWindow(dialog)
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
