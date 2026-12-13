package dev.deepal.toolbox.landscape

import android.content.Context
import android.content.Intent
import android.os.Build
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeUnavailableException
import dev.deepal.toolbox.adb.LocalAdbUnavailableException
import dev.deepal.toolbox.privilege.PrivilegeShellSession
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeoutException

data class LandscapeSyncResult(
    val ok: Boolean,
    val enabled: Boolean,
    val selectedApps: List<LandscapeApp>,
    val ledger: List<LandscapeSyncPolicy.LandscapeLedgerEntry>,
    val readbacks: Map<String, LandscapeDumpParser.PackageReadback>,
    val appliedCount: Int,
    val resetCount: Int,
    val message: String
)

data class LandscapeReadbackResult(
    val ok: Boolean,
    val readbacks: Map<String, LandscapeDumpParser.PackageReadback>,
    val message: String
)

data class LandscapePruneResult(
    val kept: List<LandscapeApp>,
    val removed: List<LandscapeApp>,
    val autoDisabled: Boolean,
    val pendingResetQueued: Boolean
)

enum class BootReconcileOutcome {
    NOT_NEEDED,
    UNSUPPORTED,
    WAITING_BACKEND,
    COMPLETED,
    FAILED
}

data class BootReconcileResult(
    val outcome: BootReconcileOutcome,
    val message: String
)

/**
 * 基于所选执行方式 的 Android 14+ 系统级按包横屏协调器。
 *
 * 通过 `am compat enable/disable/reset` 与 `dumpsys platform_compat` 精准管理所选应用，
 * 不启动前台常驻服务，不修改系统全局旋转或显示配置，也不强杀目标应用。
 */
object LandscapeCompatController {
    private const val MODULE = "landscape"
    private const val COMMAND_TIMEOUT_SECONDS = 9L
    private const val MAX_STDOUT_CHARS = 12 * 1024
    private const val MAX_STDERR_CHARS = 6 * 1024
    private const val MAX_DUMP_LINE_CHARS = 131_072

    private val mutex = Mutex()

    fun isPlatformSupported(): Boolean = Build.VERSION.SDK_INT >= 34

    fun launchableApps(context: Context): List<Pair<String, String>> = runCatching {
        val manager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        manager.queryIntentActivities(intent, 0)
            .mapNotNull { resolve ->
                val activity = resolve.activityInfo ?: return@mapNotNull null
                val packageName = activity.packageName
                if (packageName == context.packageName) return@mapNotNull null
                val label = runCatching { resolve.loadLabel(manager).toString() }.getOrDefault(packageName)
                packageName to label
            }
            .distinctBy { it.first }
            .sortedBy { it.second }
    }.getOrDefault(emptyList())

    suspend fun syncSelection(
        context: Context,
        enabled: Boolean,
        selectedApps: List<LandscapeApp>,
        forceReapply: Boolean = false
    ): LandscapeSyncResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val operation = PrivilegeRuntime.acquire(appContext, PrivilegeOperation.LANDSCAPE)
        try {
        mutex.withLock {
            val prefs = ToolboxPreferences.landscape(appContext)
            val cleanedApps = LandscapeCompatRules.normalizeApps(selectedApps, appContext.packageName)
            var ledger = ToolboxPreferences.readLandscapeLedger(prefs)

            val plan = LandscapeSyncPolicy.planSync(
                desiredEnabled = enabled,
                selectedApps = cleanedApps,
                ledger = ledger,
                isInstalled = { pkg -> isPackageInstalled(appContext, pkg) },
                forceReapplyAll = forceReapply
            )
            val keptSelected = plan.keptSelected
            val effectiveEnabled = enabled && keptSelected.isNotEmpty()
            ToolboxPreferences.setLandscapeApps(appContext, keptSelected)

            if (!isPlatformSupported()) {
                if (!effectiveEnabled) {
                    ToolboxPreferences.setLandscapeEnabled(appContext, false)
                    return@withLock LandscapeSyncResult(
                        ok = true,
                        enabled = false,
                        selectedApps = keptSelected,
                        ledger = ledger,
                        readbacks = emptyMap(),
                        appliedCount = 0,
                        resetCount = 0,
                        message = "当前系统低于 Android 14，仅更新应用列表。"
                    )
                }
                ToolboxPreferences.setLandscapeEnabled(appContext, false)
                ToolboxDiagnostics.event(
                    MODULE,
                    "sync",
                    DiagnosticResult.FAILURE,
                    "系统版本不支持（需要 Android 14+）；当前SDK=${Build.VERSION.SDK_INT}"
                )
                return@withLock LandscapeSyncResult(
                    ok = false,
                    enabled = false,
                    selectedApps = keptSelected,
                    ledger = ledger,
                    readbacks = emptyMap(),
                    appliedCount = 0,
                    resetCount = 0,
                    message = "需要 Android 14 及以上系统才能使用系统级横屏兼容。"
                )
            }

            if (enabled && keptSelected.isEmpty()) {
                ToolboxPreferences.setLandscapeEnabled(appContext, false)
                return@withLock LandscapeSyncResult(
                    ok = false,
                    enabled = false,
                    selectedApps = keptSelected,
                    ledger = ledger,
                    readbacks = emptyMap(),
                    appliedCount = 0,
                    resetCount = 0,
                    message = "请先添加至少一个要横屏的应用。"
                )
            }

            val adbStatus = PrivilegeRuntime.state(appContext)
            if (!adbStatus.ready) {
                if (effectiveEnabled && !prefs.getBoolean("desiredEnabled", false) && plan.toApply.isNotEmpty()) {
                    // 用户首次点击开启时若所选执行方式 未就绪，拒绝开启并保留列表，避免假成功
                    ToolboxPreferences.setLandscapeEnabled(appContext, false)
                    ToolboxDiagnostics.event(
                        MODULE,
                        "sync",
                        DiagnosticResult.FAILURE,
                        "所选执行方式 未就绪，未开启横屏兼容；状态=${adbStatus.backend.name}"
                    )
                    return@withLock LandscapeSyncResult(
                        ok = false,
                        enabled = false,
                        selectedApps = keptSelected,
                        ledger = ledger,
                        readbacks = emptyMap(),
                        appliedCount = 0,
                        resetCount = 0,
                        message = adbStatus.message
                    )
                }

                // 已启用下修改列表或用户停用但所选执行方式 暂离线：落盘配置并将移出项记为待精准还原
                ToolboxPreferences.setLandscapeEnabled(appContext, effectiveEnabled)
                val now = System.currentTimeMillis()
                val updatedMap = LinkedHashMap<String, LandscapeSyncPolicy.LandscapeLedgerEntry>().apply {
                    ledger.forEach { put(it.packageName, it) }
                    plan.toReset.forEach { entry ->
                        put(entry.packageName, entry.copy(status = LandscapeSyncPolicy.LedgerStatus.PENDING_RESET, updatedAtMs = now))
                    }
                }
                val persistedLedger = updatedMap.values.toList()
                ToolboxPreferences.writeLandscapeLedger(appContext, persistedLedger)
                ToolboxDiagnostics.event(
                    MODULE,
                    "sync",
                    DiagnosticResult.START,
                    "已保存本地配置（所选执行方式 离线待同步）；启用=$effectiveEnabled；列表=${keptSelected.size}；待还原=${plan.toReset.size}"
                )
                return@withLock LandscapeSyncResult(
                    ok = true,
                    enabled = effectiveEnabled,
                    selectedApps = keptSelected,
                    ledger = persistedLedger,
                    readbacks = emptyMap(),
                    appliedCount = 0,
                    resetCount = 0,
                    message = "已保存变更；${adbStatus.message}，就绪后将自动同步并精准还原。"
                )
            }

            ToolboxPreferences.setLandscapeEnabled(appContext, effectiveEnabled)
            val ledgerMap = LinkedHashMap<String, LandscapeSyncPolicy.LandscapeLedgerEntry>().apply {
                ledger.forEach { put(it.packageName, it) }
            }

            var resetOkPackages = 0
            var resetFailPackages = 0
            var applyOkPackages = 0
            var applyFailPackages = 0
            var readbacks: Map<String, LandscapeDumpParser.PackageReadback> = emptyMap()
            var sessionError: Throwable? = null
            try {
                PrivilegeRuntime.runSessionInterruptible(appContext, operation) { session ->
                    for (entry in plan.toReset) {
                        val (ok, _) = executePackageReset(appContext, session, entry, ledgerMap)
                        if (ok) resetOkPackages++ else resetFailPackages++
                    }
                    for (app in plan.toApply) {
                        val (ok, _) = executePackageApply(appContext, session, app, ledgerMap)
                        if (ok) applyOkPackages++ else applyFailPackages++
                    }
                    val readbackTargets = LinkedHashSet<String>().apply {
                        keptSelected.forEach { add(it.packageName) }
                        plan.toReset.forEach { add(it.packageName) }
                        ledgerMap.keys.forEach { add(it) }
                    }
                    if (readbackTargets.isNotEmpty()) {
                        readbacks = readSystemStateInternal(session, readbackTargets).readbacks
                    }
                }
            } catch (error: Throwable) {
                sessionError = error
                ToolboxDiagnostics.eventChain(MODULE, "sync", "所选执行方式 执行横屏同步中断", error)
                val now = System.currentTimeMillis()
                plan.toReset.forEach { entry ->
                    if (ledgerMap.containsKey(entry.packageName)) {
                        ledgerMap[entry.packageName] = entry.copy(
                            status = LandscapeSyncPolicy.LedgerStatus.PENDING_RESET,
                            updatedAtMs = now
                        )
                    }
                }
            }

            val finalLedger = ledgerMap.values.toList()
            ToolboxPreferences.writeLandscapeLedger(appContext, finalLedger)

            val allSucceeded = sessionError == null && resetFailPackages == 0 && applyFailPackages == 0
            val message = if (sessionError != null) {
                "所选执行方式 会话中断（${sessionError.message ?: sessionError.javaClass.simpleName}），已保存台账待就绪后同步。"
            } else {
                buildSyncMessage(
                    enabled = effectiveEnabled,
                    applyOk = applyOkPackages,
                    applyFail = applyFailPackages,
                    resetOk = resetOkPackages,
                    resetFail = resetFailPackages,
                    pendingCount = finalLedger.count { it.status == LandscapeSyncPolicy.LedgerStatus.PENDING_RESET }
                )
            }
            ToolboxDiagnostics.event(
                MODULE,
                "sync",
                if (allSucceeded) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                "启用=$effectiveEnabled；列表=${keptSelected.size}；写入成功=$applyOkPackages 失败=$applyFailPackages；" +
                    "还原成功=$resetOkPackages 失败=$resetFailPackages；剩余台账=${finalLedger.size}"
            )
            LandscapeSyncResult(
                ok = allSucceeded,
                enabled = effectiveEnabled,
                selectedApps = keptSelected,
                ledger = finalLedger,
                readbacks = readbacks,
                appliedCount = applyOkPackages,
                resetCount = resetOkPackages,
                message = message
            )
        }
        } finally { operation.close() }
    }

    suspend fun resetAll(context: Context): LandscapeSyncResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val operation = PrivilegeRuntime.acquire(appContext, PrivilegeOperation.LANDSCAPE)
        try {
        mutex.withLock {
            val prefs = ToolboxPreferences.landscape(appContext)
            val savedApps = ToolboxPreferences.readLandscapeApps(prefs)
            val existingLedger = ToolboxPreferences.readLandscapeLedger(prefs)
            ToolboxPreferences.setLandscapeEnabled(appContext, false)

            val mergedTargets = LinkedHashMap<String, LandscapeSyncPolicy.LandscapeLedgerEntry>()
            val now = System.currentTimeMillis()
            existingLedger.forEach { mergedTargets[it.packageName] = it }
            savedApps.forEach { app ->
                mergedTargets.putIfAbsent(
                    app.packageName,
                    LandscapeSyncPolicy.LandscapeLedgerEntry(
                        packageName = app.packageName,
                        label = app.label,
                        status = LandscapeSyncPolicy.LedgerStatus.PENDING_RESET,
                        updatedAtMs = now
                    )
                )
            }

            if (mergedTargets.isEmpty()) {
                ToolboxDiagnostics.event(MODULE, "reset_all", DiagnosticResult.SUCCESS, "台账与已选应用均为空，无需还原")
                return@withLock LandscapeSyncResult(
                    ok = true,
                    enabled = false,
                    selectedApps = savedApps,
                    ledger = emptyList(),
                    readbacks = emptyMap(),
                    appliedCount = 0,
                    resetCount = 0,
                    message = "当前没有需要还原的台账记录。"
                )
            }

            if (!isPlatformSupported()) {
                ToolboxDiagnostics.event(MODULE, "reset_all", DiagnosticResult.FAILURE, "Android 版本低于 14，无法执行系统还原")
                return@withLock LandscapeSyncResult(
                    ok = false,
                    enabled = false,
                    selectedApps = savedApps,
                    ledger = existingLedger,
                    readbacks = emptyMap(),
                    appliedCount = 0,
                    resetCount = 0,
                    message = "需要 Android 14 及以上系统才能执行精准还原。"
                )
            }

            val adbStatus = PrivilegeRuntime.state(appContext)
            if (!adbStatus.ready) {
                val queued = mergedTargets.values.map {
                    it.copy(status = LandscapeSyncPolicy.LedgerStatus.PENDING_RESET, updatedAtMs = now)
                }
                ToolboxPreferences.writeLandscapeLedger(appContext, queued)
                ToolboxDiagnostics.event(
                    MODULE,
                    "reset_all",
                    DiagnosticResult.FAILURE,
                    "所选执行方式 未就绪，已登记 ${queued.size} 项待自动精准还原；状态=${adbStatus.backend.name}"
                )
                return@withLock LandscapeSyncResult(
                    ok = false,
                    enabled = false,
                    selectedApps = savedApps,
                    ledger = queued,
                    readbacks = emptyMap(),
                    appliedCount = 0,
                    resetCount = 0,
                    message = "${adbStatus.message}，已保留台账待就绪后自动精准还原。"
                )
            }

            val ledgerMap = LinkedHashMap(mergedTargets)
            var resetOk = 0
            var resetFail = 0
            var readbacks: Map<String, LandscapeDumpParser.PackageReadback> = emptyMap()
            var sessionError: Throwable? = null
            try {
                PrivilegeRuntime.runSessionInterruptible(appContext, operation) { session ->
                    for (entry in mergedTargets.values) {
                        val (ok, _) = executePackageReset(appContext, session, entry, ledgerMap)
                        if (ok) resetOk++ else resetFail++
                    }
                    readbacks = readSystemStateInternal(session, mergedTargets.keys).readbacks
                }
            } catch (error: Throwable) {
                sessionError = error
                ToolboxDiagnostics.eventChain(MODULE, "reset_all", "所选执行方式 精准还原中断", error)
                mergedTargets.values.forEach { entry ->
                    if (ledgerMap.containsKey(entry.packageName)) {
                        ledgerMap[entry.packageName] = entry.copy(
                            status = LandscapeSyncPolicy.LedgerStatus.PENDING_RESET,
                            updatedAtMs = now
                        )
                    }
                }
            }
            val finalLedger = ledgerMap.values.toList()
            ToolboxPreferences.writeLandscapeLedger(appContext, finalLedger)
            val okAll = sessionError == null && resetFail == 0 && finalLedger.isEmpty()
            ToolboxDiagnostics.event(
                MODULE,
                "reset_all",
                if (okAll) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                "精准还原全部：成功=$resetOk；失败=$resetFail；残留=${finalLedger.size}"
            )
            LandscapeSyncResult(
                ok = okAll,
                enabled = false,
                selectedApps = savedApps,
                ledger = finalLedger,
                readbacks = readbacks,
                appliedCount = 0,
                resetCount = resetOk,
                message = when {
                    sessionError != null ->
                        "所选执行方式 会话中断（${sessionError.message ?: sessionError.javaClass.simpleName}），仍有 ${finalLedger.size} 个保留在台账。"
                    okAll ->
                        "已精准还原全部 $resetOk 个应用，台账已清空。"
                    else ->
                        "已还原 $resetOk 个应用，仍有 ${finalLedger.size} 个失败保留在台账。"
                }
            )
        }
        } finally { operation.close() }
    }

    suspend fun readSystemState(
        context: Context,
        packages: Collection<String>
    ): LandscapeReadbackResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val operation = PrivilegeRuntime.acquire(appContext, PrivilegeOperation.LANDSCAPE)
        try {
        val targets = LandscapeCompatRules.normalizeTargetPackages(packages, appContext.packageName).toCollection(LinkedHashSet())
        if (targets.isEmpty()) {
            return@withContext LandscapeReadbackResult(true, emptyMap(), "暂无可回读的应用。")
        }
        if (!isPlatformSupported()) {
            return@withContext LandscapeReadbackResult(false, emptyMap(), "需要 Android 14 及以上系统。")
        }
        val adbStatus = PrivilegeRuntime.state(appContext)
        if (!adbStatus.ready) {
            return@withContext LandscapeReadbackResult(false, emptyMap(), adbStatus.message)
        }
        mutex.withLock {
            runCatching {
                PrivilegeRuntime.runSessionInterruptible(appContext, operation) { session ->
                    readSystemStateInternal(session, targets)
                }
            }.getOrElse { error ->
                ToolboxDiagnostics.eventChain(MODULE, "readback", "所选执行方式 回读失败", error)
                LandscapeReadbackResult(false, emptyMap(), error.message ?: "回读系统状态失败。")
            }
        }
        } finally { operation.close() }
    }

    suspend fun pruneUninstalled(context: Context): LandscapePruneResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val operation = PrivilegeRuntime.acquire(appContext, PrivilegeOperation.LANDSCAPE)
        try {
        mutex.withLock {
            val prefs = ToolboxPreferences.landscape(appContext)
            val savedApps = ToolboxPreferences.readLandscapeApps(prefs)
            val desiredEnabled = prefs.getBoolean("desiredEnabled", false)
            val ledger = ToolboxPreferences.readLandscapeLedger(prefs)

            val (kept, removed) = LandscapeCompatRules.pruneInstalledApps(savedApps) { pkg ->
                isPackageInstalled(appContext, pkg)
            }
            val removedPkgs = removed.mapTo(HashSet()) { it.packageName }
            val staleLedgerEntries = ledger.filter {
                it.packageName in removedPkgs || !isPackageInstalled(appContext, it.packageName)
            }

            if (removed.isEmpty() && staleLedgerEntries.isEmpty()) {
                return@withLock LandscapePruneResult(kept, emptyList(), autoDisabled = false, pendingResetQueued = false)
            }

            var autoDisabled = false
            if (removed.isNotEmpty()) {
                ToolboxPreferences.setLandscapeApps(appContext, kept)
                if (desiredEnabled && kept.isEmpty()) {
                    ToolboxPreferences.setLandscapeEnabled(appContext, false)
                    autoDisabled = true
                }
            }

            val ledgerMap = LinkedHashMap<String, LandscapeSyncPolicy.LandscapeLedgerEntry>().apply {
                ledger.forEach { put(it.packageName, it) }
            }
            var pendingQueued = false
            if (staleLedgerEntries.isNotEmpty()) {
                val adbStatus = PrivilegeRuntime.state(appContext)
                var doneBySession = false
                if (isPlatformSupported() && adbStatus.ready) {
                    doneBySession = runCatching {
                        PrivilegeRuntime.runSessionInterruptible(appContext, operation) { session ->
                            for (entry in staleLedgerEntries) {
                                executePackageReset(appContext, session, entry, ledgerMap)
                            }
                        }
                        true
                    }.onFailure { error ->
                        ToolboxDiagnostics.eventChain(MODULE, "prune_uninstalled", "所选执行方式 清理卸载项中断", error)
                    }.getOrDefault(false)
                }
                if (!doneBySession) {
                    val now = System.currentTimeMillis()
                    for (entry in staleLedgerEntries) {
                        // 对确认已不在本机的包可直接移出台账；若仍在机则等待所选执行方式 就绪时精准还原
                        if (!isPackageInstalled(appContext, entry.packageName)) {
                            ledgerMap.remove(entry.packageName)
                        } else if (ledgerMap.containsKey(entry.packageName)) {
                            ledgerMap[entry.packageName] = entry.copy(
                                status = LandscapeSyncPolicy.LedgerStatus.PENDING_RESET,
                                updatedAtMs = now
                            )
                            pendingQueued = true
                        }
                    }
                }
                ToolboxPreferences.writeLandscapeLedger(appContext, ledgerMap.values.toList())
            }

            ToolboxDiagnostics.event(
                MODULE,
                "prune_uninstalled",
                DiagnosticResult.SUCCESS,
                "已移除未安装横屏应用=${removed.size}；保留=${kept.size}；列表空自动停用=$autoDisabled；待还原入队=$pendingQueued"
            )
            LandscapePruneResult(
                kept = kept,
                removed = removed,
                autoDisabled = autoDisabled,
                pendingResetQueued = pendingQueued
            )
        }
        } finally { operation.close() }
    }

    suspend fun bootReconcile(context: Context): BootReconcileResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val operation = PrivilegeRuntime.acquire(appContext, PrivilegeOperation.BOOT_RESTORE)
        try {
        mutex.withLock {
            val prefs = ToolboxPreferences.landscape(appContext)
            var desiredEnabled = prefs.getBoolean("desiredEnabled", false)
            val savedApps = ToolboxPreferences.readLandscapeApps(prefs)
            val ledger = ToolboxPreferences.readLandscapeLedger(prefs)

            val (keptSelected, removedSelected) = LandscapeCompatRules.pruneInstalledApps(savedApps) { pkg ->
                isPackageInstalled(appContext, pkg)
            }
            if (removedSelected.isNotEmpty()) {
                ToolboxPreferences.setLandscapeApps(appContext, keptSelected)
                if (desiredEnabled && keptSelected.isEmpty()) {
                    ToolboxPreferences.setLandscapeEnabled(appContext, false)
                    desiredEnabled = false
                }
            }

            val ledgerMap = LinkedHashMap<String, LandscapeSyncPolicy.LandscapeLedgerEntry>()
            for (entry in ledger) {
                if (!isPackageInstalled(appContext, entry.packageName)) continue
                ledgerMap[entry.packageName] = entry
            }
            if (ledgerMap.size != ledger.size) {
                ToolboxPreferences.writeLandscapeLedger(appContext, ledgerMap.values.toList())
            }

            val selectedSet = keptSelected.mapTo(HashSet()) { it.packageName }
            val needsReset = if (desiredEnabled && keptSelected.isNotEmpty()) {
                ledgerMap.values.any { it.packageName !in selectedSet || it.status == LandscapeSyncPolicy.LedgerStatus.PENDING_RESET }
            } else {
                ledgerMap.isNotEmpty()
            }
            val needsApply = desiredEnabled && keptSelected.isNotEmpty()

            if (!needsReset && !needsApply) {
                return@withLock BootReconcileResult(BootReconcileOutcome.NOT_NEEDED, "无需校对强制横屏")
            }

            if (!isPlatformSupported()) {
                ToolboxDiagnostics.event(MODULE, "boot_reconcile", DiagnosticResult.FAILURE, "系统低于 Android 14，跳过强制横屏开机校对")
                return@withLock BootReconcileResult(BootReconcileOutcome.UNSUPPORTED, "系统低于 Android 14，跳过")
            }

            val adbStatus = PrivilegeRuntime.state(appContext)
            if (!adbStatus.ready) {
                return@withLock BootReconcileResult(BootReconcileOutcome.WAITING_BACKEND, adbStatus.message)
            }

            val inspectTargets = LinkedHashSet<String>().apply {
                keptSelected.forEach { add(it.packageName) }
                ledgerMap.keys.forEach { add(it) }
            }
            try {
                PrivilegeRuntime.runSessionInterruptible(appContext, operation) { session ->
                    val initialReadback = readSystemStateInternal(session, inspectTargets)
                    if (!initialReadback.ok) {
                        ToolboxDiagnostics.event(MODULE, "boot_reconcile", DiagnosticResult.FAILURE, "开机回读失败：${initialReadback.message}")
                        return@runSessionInterruptible BootReconcileResult(BootReconcileOutcome.FAILED, initialReadback.message)
                    }

                    var resetOk = 0
                    var resetFail = 0
                    val toResetEntries = if (desiredEnabled && keptSelected.isNotEmpty()) {
                        ledgerMap.values.filter { it.packageName !in selectedSet }
                    } else {
                        ledgerMap.values.toList()
                    }
                    for (entry in toResetEntries) {
                        val rb = initialReadback.readbacks[entry.packageName]
                        if (rb != null && rb.isClean) {
                            ledgerMap.remove(entry.packageName)
                            resetOk++
                        } else {
                            val (ok, _) = executePackageReset(appContext, session, entry, ledgerMap)
                            if (ok) resetOk++ else resetFail++
                        }
                    }

                    var applyOk = 0
                    var applyFail = 0
                    if (desiredEnabled && keptSelected.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        for (app in keptSelected) {
                            val rb = initialReadback.readbacks[app.packageName]
                            if (rb != null && rb.isFullyApplied) {
                                ledgerMap[app.packageName] = LandscapeSyncPolicy.LandscapeLedgerEntry(
                                    packageName = app.packageName,
                                    label = app.label,
                                    status = LandscapeSyncPolicy.LedgerStatus.APPLIED,
                                    updatedAtMs = now
                                )
                                continue
                            }
                            val (ok, _) = executePackageApply(appContext, session, app, ledgerMap)
                            if (ok) applyOk++ else applyFail++
                        }
                    }

                    ToolboxPreferences.writeLandscapeLedger(appContext, ledgerMap.values.toList())
                    val summary = "横屏开机校对完成：补写=$applyOk(失败=$applyFail)，清理=$resetOk(失败=$resetFail)"
                    ToolboxDiagnostics.event(
                        MODULE,
                        "boot_reconcile",
                        if (applyFail == 0 && resetFail == 0) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                        summary
                    )
                    BootReconcileResult(
                        outcome = if (applyFail == 0 && resetFail == 0) BootReconcileOutcome.COMPLETED else BootReconcileOutcome.FAILED,
                        message = summary
                    )
                }
            } catch (unavailable: PrivilegeUnavailableException) {
                BootReconcileResult(BootReconcileOutcome.WAITING_BACKEND, unavailable.message ?: "所选执行方式未就绪")
            } catch (unavailable: LocalAdbUnavailableException) {
                BootReconcileResult(BootReconcileOutcome.WAITING_BACKEND, unavailable.message ?: "所选执行方式 未就绪")
            } catch (error: Throwable) {
                ToolboxPreferences.writeLandscapeLedger(appContext, ledgerMap.values.toList())
                ToolboxDiagnostics.eventChain(MODULE, "boot_reconcile", "所选执行方式 开机校对异常", error)
                BootReconcileResult(BootReconcileOutcome.FAILED, error.message ?: "开机校对异常")
            }
        }
        } finally { operation.close() }
    }

    private fun executePackageApply(
        context: Context,
        session: PrivilegeShellSession,
        app: LandscapeApp,
        ledgerMap: MutableMap<String, LandscapeSyncPolicy.LandscapeLedgerEntry>
    ): Pair<Boolean, Int> {
        val commands = runCatching { LandscapeCompatRules.enableCommands(app.packageName, context.packageName) }
            .getOrElse { error ->
                ToolboxDiagnostics.eventChain(MODULE, "apply_pkg", "生成横屏写入命令失败", error)
                return false to 0
            }
        var succeeded = 0
        for ((ruleIndex, argv) in commands.withIndex()) {
            val res = runLocalCommand(session, argv, dumpTargets = emptySet())
            if (res.exitCode == 0 && !res.timedOut) {
                succeeded++
            } else {
                // 只保留可定位的固定字段：包名摘要、规则序号、退出码、超时与已完成数。
                // 命令参数与 stderr 会带出真实包名和本机路径，不再写进诊断。
                ToolboxDiagnostics.event(
                    MODULE,
                    "apply_pkg",
                    DiagnosticResult.FAILURE,
                    "app=${DiagnosticRedactor.digest(app.packageName)} rule=${ruleIndex + 1}/${commands.size} exit=${res.exitCode} timeout=${res.timedOut} applied=$succeeded"
                )
            }
        }
        val updated = LandscapeSyncPolicy.nextLedgerAfterApply(ledgerMap, app, succeeded, System.currentTimeMillis())
        ledgerMap.clear()
        ledgerMap.putAll(updated)
        if (succeeded == LandscapeCompatRules.RULES.size) {
            ToolboxDiagnostics.event(MODULE, "apply_pkg", DiagnosticResult.SUCCESS, "app=${DiagnosticRedactor.digest(app.packageName)} rules=5/5")
        }
        return (succeeded == LandscapeCompatRules.RULES.size) to succeeded
    }

    private fun executePackageReset(
        context: Context,
        session: PrivilegeShellSession,
        entry: LandscapeSyncPolicy.LandscapeLedgerEntry,
        ledgerMap: MutableMap<String, LandscapeSyncPolicy.LandscapeLedgerEntry>
    ): Pair<Boolean, Int> {
        val commands = runCatching { LandscapeCompatRules.resetCommands(entry.packageName, context.packageName) }
            .getOrElse { error ->
                ToolboxDiagnostics.eventChain(MODULE, "reset_pkg", "生成精准还原命令失败", error)
                return false to 0
            }
        var succeeded = 0
        for ((ruleIndex, argv) in commands.withIndex()) {
            val res = runLocalCommand(session, argv, dumpTargets = emptySet())
            if (res.exitCode == 0 && !res.timedOut) {
                succeeded++
            } else {
                // 同上：只留包名摘要、规则序号、退出码与超时，不记录命令与 stderr。
                ToolboxDiagnostics.event(
                    MODULE,
                    "reset_pkg",
                    DiagnosticResult.FAILURE,
                    "app=${DiagnosticRedactor.digest(entry.packageName)} rule=${ruleIndex + 1}/${commands.size} exit=${res.exitCode} timeout=${res.timedOut} reset=$succeeded"
                )
            }
        }
        val installed = isPackageInstalled(context, entry.packageName)
        val updated = LandscapeSyncPolicy.nextLedgerAfterReset(ledgerMap, entry, succeeded, installed, System.currentTimeMillis())
        ledgerMap.clear()
        ledgerMap.putAll(updated)
        val ok = succeeded == LandscapeCompatRules.RULES.size || !installed
        if (ok) {
            ToolboxDiagnostics.event(
                MODULE,
                "reset_pkg",
                DiagnosticResult.SUCCESS,
                "app=${DiagnosticRedactor.digest(entry.packageName)} reset=$succeeded/${LandscapeCompatRules.RULES.size} still_installed=$installed"
            )
        }
        return ok to succeeded
    }

    private fun readSystemStateInternal(
        session: PrivilegeShellSession,
        targets: Set<String>
    ): LandscapeReadbackResult {
        val res = runLocalCommand(session, LandscapeCompatRules.DUMP_COMMAND, dumpTargets = targets)
        if (res.exitCode != 0 || res.timedOut) {
            val detail = "dumpsys platform_compat 失败；exit=${res.exitCode}；timeout=${res.timedOut}"
            ToolboxDiagnostics.event(MODULE, "readback", DiagnosticResult.FAILURE, detail)
            return LandscapeReadbackResult(false, emptyMap(), "回读系统状态失败（exit=${res.exitCode}）。")
        }
        if (res.readerError != null) {
            ToolboxDiagnostics.eventChain(MODULE, "readback", "回读系统流解析异常", res.readerError)
            return LandscapeReadbackResult(false, emptyMap(), "回读系统状态解析异常：${res.readerError.javaClass.simpleName}")
        }
        val matchedAll = res.readbacks.count { (_, rb) -> rb.matchedExpectedCount >= LandscapeCompatRules.RULES.size }
        val summary = "targets=${res.readbacks.size} all_matched=$matchedAll"
        ToolboxDiagnostics.event(MODULE, "readback", DiagnosticResult.SUCCESS, summary)
        return LandscapeReadbackResult(true, res.readbacks, "系统回读完成。")
    }

    private data class CommandResult(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean,
        val readbacks: Map<String, LandscapeDumpParser.PackageReadback> = emptyMap(),
        val readerError: Throwable? = null
    )

    private fun runLocalCommand(
        session: PrivilegeShellSession,
        argv: List<String>,
        dumpTargets: Set<String>
    ): CommandResult {
        val command = argv.joinToString(" ") { shellQuote(it) }
        val timeoutMs = (COMMAND_TIMEOUT_SECONDS * 1_000L).toInt()
        return try {
            if (dumpTargets.isNotEmpty()) {
                val filter = LandscapeDumpParser.MultiPackageDumpFilter(dumpTargets)
                val exitCode = session.stream(command, timeoutMs = timeoutMs.coerceAtLeast(15_000)) { line ->
                    filter.accept(if (line.length > MAX_DUMP_LINE_CHARS) line.take(MAX_DUMP_LINE_CHARS) else line)
                }
                CommandResult(
                    exitCode = exitCode,
                    stdout = "",
                    stderr = "",
                    timedOut = false,
                    readbacks = filter.results()
                )
            } else {
                val res = session.exec(command, timeoutMs = timeoutMs)
                CommandResult(
                    exitCode = res.exitCode,
                    stdout = res.stdout.take(MAX_STDOUT_CHARS),
                    stderr = res.stderr.take(MAX_STDERR_CHARS),
                    timedOut = false
                )
            }
        } catch (timeout: TimeoutException) {
            throw timeout
        } catch (t: Throwable) {
            ToolboxDiagnostics.eventChain(MODULE, "command_error", "所选执行方式 命令执行异常", t)
            throw t
        }
    }

    private fun shellQuote(arg: String): String =
        "'" + arg.replace("'", "'\"'\"'") + "'"

    private fun isPackageInstalled(context: Context, packageName: String): Boolean =
        runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.isSuccess

    private fun buildSyncMessage(
        enabled: Boolean,
        applyOk: Int,
        applyFail: Int,
        resetOk: Int,
        resetFail: Int,
        pendingCount: Int
    ): String = when {
        applyFail > 0 || resetFail > 0 ->
            "部分操作未完成：写入成功 $applyOk 失败 $applyFail，还原成功 $resetOk 失败 $resetFail（待处理 $pendingCount 项）。"
        enabled && applyOk > 0 && resetOk > 0 ->
            "已写入 $applyOk 个应用横屏兼容，并精准还原 $resetOk 个移出应用。"
        enabled && applyOk > 0 ->
            "已写入 $applyOk 个应用横屏兼容；如应用已在后台，请手动划掉后重开。"
        enabled && resetOk > 0 ->
            "已精准还原 $resetOk 个移出应用，其余保持横屏。"
        !enabled && resetOk > 0 ->
            "已精准还原全部 $resetOk 个应用，台账已清空。"
        enabled ->
            "所选应用均已生效。"
        else ->
            "已停用强制横屏。"
    }
}
