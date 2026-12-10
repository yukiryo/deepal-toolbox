package dev.deepal.toolbox.autoscale

import android.content.Context
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeDiagnostics
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeRestoreState
import dev.deepal.toolbox.privilege.PrivilegeSwitchJournal
import dev.deepal.toolbox.privilege.PrivilegeSwitchRecovery
import dev.deepal.toolbox.privilege.PrivilegeSwitchRecord
import dev.deepal.toolbox.privilege.PrivilegeSwitchStatus

/** 旧自动缩放实例的可达性；只有 CONNECTED / 有实证的 CONFIRMED_GONE 才允许继续。 */
enum class AutoScaleOldInstanceState { CONNECTED, CONFIRMED_GONE, UNKNOWN }

enum class AutoScaleSwitchStatus {
    COMPLETED,
    ALREADY_TARGET,
    BUSY,
    BLOCKED_CORRUPT,
    BLOCKED_OTHER_BARRIER,
    BARRIER_WRITE_FAILED,
    RESTORE_FAILED,
    EXIT_TIMEOUT,
    JOURNAL_UPDATE_FAILED,
    CHOICE_SAVE_FAILED,
    COMPLETE_FAILED,
    OFFLINE_SAVED_PAUSED,
    RECOVERED,
    NOTHING_TO_RECOVER,
    PAUSED,
    FAILED
}

/**
 * 自动缩放双后端安全交接：
 * - 在线：冻结轮询 → RESTORE → 回读 pendingRestore=false → 请求退出 → 等待 Binder 退出 → 落盘确认 → 保存选择 → 清除屏障 → 发布新会话。
 * - 离线：允许保存新选择；有待恢复记录或存活不明时保留跨重启屏障，禁止启动第二守护。
 * 恢复/退出超时保留屏障与原选择，释放门禁后旧后端仍可继续恢复。
 */
class AutoScaleHandover(
    private val journal: PrivilegeSwitchJournal,
    private val gate: PrivilegeOperationGate,
    private val port: Port,
    private val saveChoice: (PrivilegeBackend) -> Boolean,
    private val diagnostics: PrivilegeDiagnostics = PrivilegeDiagnostics.DEFAULT,
    private val restoreTimeoutMs: Long = 15_000L,
    private val exitTimeoutMs: Long = 10_000L
) {
    interface Port {
        fun instanceId(old: PrivilegeBackend): String? = null
        fun executionUid(old: PrivilegeBackend): Int = -1
        fun bootCount(): Int = -1
        fun oldState(old: PrivilegeBackend): AutoScaleOldInstanceState
        fun pendingRestoreFlag(): Boolean
        fun sendRestore(): Boolean
        fun awaitRestored(timeoutMs: Long): Boolean
        fun requestExit(old: PrivilegeBackend): Boolean
        fun awaitExit(old: PrivilegeBackend, timeoutMs: Long): Boolean
    }

    fun switchTo(target: PrivilegeBackend): AutoScaleSwitchStatus {
        val lease = gate.tryBeginSwitch()
            ?: return reject("switch", target, "busy", AutoScaleSwitchStatus.BUSY)
        try {
            val session = lease.session
            val recovery = journal.read()
            if (recovery.status == PrivilegeSwitchStatus.CORRUPT) {
                return reject("switch", target, "corrupt_barrier", AutoScaleSwitchStatus.BLOCKED_CORRUPT)
            }
            var record = recovery.record
            if (record != null) {
                val resuming = record.oldBackend == session.backend && record.targetBackend == target
                val alreadyCommitted = session.backend == target && record.targetBackend == target
                if (!resuming && !alreadyCommitted) {
                    return reject("switch", target, "other_barrier", AutoScaleSwitchStatus.BLOCKED_OTHER_BARRIER)
                }
                if (!resuming) {
                    // 选择与新会话已提交，只需按记录清理屏障；不改写选择、不再触碰旧实例身份。
                    return finishCommittedBarrier(record)
                }
            } else {
                if (target == session.backend) return AutoScaleSwitchStatus.ALREADY_TARGET
                val checkpoint = journal.generation
                    ?: return reject("switch", target, "invalid_generation", AutoScaleSwitchStatus.BLOCKED_CORRUPT)
                val candidate = PrivilegeSwitchRecord(
                    oldBackend = session.backend,
                    targetBackend = target,
                    generation = maxOf(checkpoint, session.generation) + 1,
                    oldInstanceId = port.instanceId(session.backend),
                    restoreState = PrivilegeRestoreState.UNKNOWN,
                    bootCount = port.bootCount(),
                    oldExecutionUid = port.executionUid(session.backend)
                )
                if (!journal.begin(candidate)) {
                    return reject("switch", target, "begin_failed", AutoScaleSwitchStatus.BARRIER_WRITE_FAILED)
                }
                record = candidate
            }
            return execute(lease, record, target)
        } catch (error: Throwable) {
            diagnostics.event("switch_exception", DiagnosticResult.FAILURE, "target=${target.name}", error)
            return AutoScaleSwitchStatus.FAILED
        } finally {
            lease.close()
        }
    }

    /** 不改变选择，仅按已有屏障恢复：在线恢复+退出，离线仅在确认安全时清除。 */
    fun recover(): AutoScaleSwitchStatus = recoverOrReconnect(false)

    /** 同方式重连也先落屏障并完成恢复/退出；失败保留句柄、记录和重试入口。 */
    fun reconnect(): AutoScaleSwitchStatus = recoverOrReconnect(true)

    private fun recoverOrReconnect(reconnect: Boolean): AutoScaleSwitchStatus {
        val lease = gate.tryBeginRecovery()
            ?: return reject("recover", null, "busy", AutoScaleSwitchStatus.BUSY)
        try {
            var recovery = journal.read()
            if (reconnect && recovery.status == PrivilegeSwitchStatus.CLEAR) {
                val session = lease.session
                val checkpoint = journal.generation ?: return AutoScaleSwitchStatus.BLOCKED_CORRUPT
                val record = PrivilegeSwitchRecord(session.backend, session.backend,
                    maxOf(checkpoint, session.generation) + 1, port.instanceId(session.backend),
                    PrivilegeRestoreState.UNKNOWN, bootCount = port.bootCount(),
                    oldExecutionUid = port.executionUid(session.backend), reconnect = true)
                if (!journal.begin(record)) return AutoScaleSwitchStatus.BARRIER_WRITE_FAILED
                recovery = journal.read()
            }
            when (recovery.status) {
                PrivilegeSwitchStatus.CLEAR -> return AutoScaleSwitchStatus.NOTHING_TO_RECOVER
                PrivilegeSwitchStatus.PENDING -> Unit
                else -> return reject("recover", null, "corrupt_barrier", AutoScaleSwitchStatus.BLOCKED_CORRUPT)
            }
            var record = recovery.record
                ?: return AutoScaleSwitchStatus.NOTHING_TO_RECOVER
            if (record.bootCount > 0 && port.bootCount() > 0 && record.bootCount != port.bootCount()) {
                // 同一系统重启证据：原进程与任务窗口覆写均不跨重启保留，不需访问旧身份目录。
                record = record.copy(restoreState = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
                if (!journal.update(record)) return updateFailed(record)
                log("recover_boot_changed", record)
                return completeRecovered(record)
            }
            if (record.restoreState == PrivilegeRestoreState.CONFIRMED && record.exitConfirmed) {
                return completeRecovered(record)
            }
            when (port.oldState(record.oldBackend)) {
                AutoScaleOldInstanceState.CONNECTED -> {
                    if (record.restoreState != PrivilegeRestoreState.CONFIRMED) {
                        if (!port.sendRestore()) return restoreFailed(record)
                        if (!port.awaitRestored(restoreTimeoutMs)) return restoreFailed(record)
                        record = record.copy(restoreState = PrivilegeRestoreState.CONFIRMED)
                        if (!journal.update(record)) return updateFailed(record)
                    }
                    port.requestExit(record.oldBackend)
                    if (!port.awaitExit(record.oldBackend, exitTimeoutMs)) return exitTimeout(record)
                    record = record.copy(exitConfirmed = true)
                    if (!journal.update(record)) return updateFailed(record)
                    return completeRecovered(record)
                }
                AutoScaleOldInstanceState.CONFIRMED_GONE -> {
                    if (record.restoreState != PrivilegeRestoreState.CONFIRMED && port.pendingRestoreFlag()) return paused(record, "recover")
                    record = record.copy(restoreState = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
                    if (!journal.update(record)) return updateFailed(record)
                    return completeRecovered(record)
                }
                AutoScaleOldInstanceState.UNKNOWN -> return paused(record, "recover")
            }
        } catch (error: Throwable) {
            diagnostics.event("recover_exception", DiagnosticResult.FAILURE, "reason=exception", error)
            return AutoScaleSwitchStatus.FAILED
        } finally {
            lease.close()
        }
    }

    private fun completeRecovered(record: PrivilegeSwitchRecord): AutoScaleSwitchStatus =
        if (journal.complete(record.generation)) {
            log("recover_completed", record)
            AutoScaleSwitchStatus.RECOVERED
        } else {
            AutoScaleSwitchStatus.COMPLETE_FAILED
        }

    private fun execute(
        lease: PrivilegeOperationGate.Lease,
        initial: PrivilegeSwitchRecord,
        target: PrivilegeBackend
    ): AutoScaleSwitchStatus {
        var record = initial
        // 已落盘的双确认（恢复完成 + 旧实例退出）是崩溃前实测证据，重启后直接沿用。
        if (record.restoreState == PrivilegeRestoreState.CONFIRMED && record.exitConfirmed) {
            return finish(lease, record, target)
        }
        when (port.oldState(record.oldBackend)) {
            AutoScaleOldInstanceState.CONNECTED -> {
                if (record.restoreState != PrivilegeRestoreState.CONFIRMED) {
                    if (!port.sendRestore()) return restoreFailed(record)
                    if (!port.awaitRestored(restoreTimeoutMs)) return restoreFailed(record)
                    record = record.copy(restoreState = PrivilegeRestoreState.CONFIRMED)
                    if (!journal.update(record)) return updateFailed(record)
                }
                if (!record.exitConfirmed) {
                    port.requestExit(record.oldBackend)
                    if (!port.awaitExit(record.oldBackend, exitTimeoutMs)) return exitTimeout(record)
                    record = record.copy(exitConfirmed = true)
                    if (!journal.update(record)) return updateFailed(record)
                }
                return finish(lease, record, target)
            }
            AutoScaleOldInstanceState.CONFIRMED_GONE -> {
                if (record.restoreState != PrivilegeRestoreState.CONFIRMED || !record.exitConfirmed) {
                    if (record.restoreState != PrivilegeRestoreState.CONFIRMED && port.pendingRestoreFlag()) return offlinePaused(lease, record, target)
                    record = record.copy(restoreState = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
                    if (!journal.update(record)) return updateFailed(record)
                }
                return finish(lease, record, target)
            }
            AutoScaleOldInstanceState.UNKNOWN -> return offlinePaused(lease, record, target)
        }
    }

    private fun finishCommittedBarrier(record: PrivilegeSwitchRecord): AutoScaleSwitchStatus {
        if (record.restoreState == PrivilegeRestoreState.CONFIRMED && record.exitConfirmed) {
            return if (journal.complete(record.generation)) {
                log("switch_barrier_completed", record)
                AutoScaleSwitchStatus.COMPLETED
            } else {
                AutoScaleSwitchStatus.COMPLETE_FAILED
            }
        }
        return when (port.oldState(record.oldBackend)) {
            AutoScaleOldInstanceState.CONFIRMED_GONE -> {
                if (record.restoreState != PrivilegeRestoreState.CONFIRMED && port.pendingRestoreFlag()) return paused(record, "switch")
                val confirmed = record.copy(
                    restoreState = PrivilegeRestoreState.CONFIRMED,
                    exitConfirmed = true
                )
                if (!journal.update(confirmed)) return updateFailed(confirmed)
                if (journal.complete(confirmed.generation)) {
                    log("switch_barrier_completed", confirmed)
                    AutoScaleSwitchStatus.COMPLETED
                } else {
                    AutoScaleSwitchStatus.COMPLETE_FAILED
                }
            }
            AutoScaleOldInstanceState.CONNECTED,
            AutoScaleOldInstanceState.UNKNOWN -> paused(record, "switch")
        }
    }

    private fun finish(
        lease: PrivilegeOperationGate.Lease,
        record: PrivilegeSwitchRecord,
        target: PrivilegeBackend
    ): AutoScaleSwitchStatus {
        if (!saveChoice(target)) {
            diagnostics.event(
                "switch_choice_save_failed",
                DiagnosticResult.FAILURE,
                "target=${target.name} generation=${record.generation}"
            )
            return AutoScaleSwitchStatus.CHOICE_SAVE_FAILED
        }
        if (!journal.complete(record.generation)) return AutoScaleSwitchStatus.COMPLETE_FAILED
        gate.commitBackend(lease, target)
        log("switch_completed", record)
        return AutoScaleSwitchStatus.COMPLETED
    }

    private fun offlinePaused(
        lease: PrivilegeOperationGate.Lease,
        record: PrivilegeSwitchRecord,
        target: PrivilegeBackend
    ): AutoScaleSwitchStatus {
        if (!saveChoice(target)) {
            diagnostics.event(
                "switch_choice_save_failed",
                DiagnosticResult.FAILURE,
                "target=${target.name} generation=${record.generation}"
            )
            return AutoScaleSwitchStatus.CHOICE_SAVE_FAILED
        }
        gate.commitBackend(lease, target)
        paused(record, "switch")
        return AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED
    }

    private fun restoreFailed(record: PrivilegeSwitchRecord): AutoScaleSwitchStatus {
        log("switch_restore_failed", record)
        return AutoScaleSwitchStatus.RESTORE_FAILED
    }

    private fun exitTimeout(record: PrivilegeSwitchRecord): AutoScaleSwitchStatus {
        log("switch_exit_timeout", record)
        return AutoScaleSwitchStatus.EXIT_TIMEOUT
    }

    private fun updateFailed(record: PrivilegeSwitchRecord): AutoScaleSwitchStatus {
        log("switch_journal_update_failed", record)
        return AutoScaleSwitchStatus.JOURNAL_UPDATE_FAILED
    }

    private fun paused(record: PrivilegeSwitchRecord, action: String): AutoScaleSwitchStatus {
        log("${action}_paused", record)
        return AutoScaleSwitchStatus.PAUSED
    }

    private fun reject(
        action: String,
        target: PrivilegeBackend?,
        reason: String,
        status: AutoScaleSwitchStatus
    ): AutoScaleSwitchStatus {
        diagnostics.event(
            "${action}_rejected",
            DiagnosticResult.FAILURE,
            "target=${target?.name} reason=$reason"
        )
        return status
    }

    private fun log(stage: String, record: PrivilegeSwitchRecord) {
        val failure = stage.endsWith("failed") || stage.endsWith("timeout") || stage.endsWith("paused")
        diagnostics.event(
            stage,
            if (failure) DiagnosticResult.FAILURE else DiagnosticResult.SUCCESS,
            "old=${record.oldBackend.name} target=${record.targetBackend.name} " +
                "generation=${record.generation} restore=${record.restoreState.name} " +
                "exit_confirmed=${record.exitConfirmed}"
        )
    }
}

/** 切换/恢复屏障期间冻结自动缩放轮询、自愈、后台巡检与开机重试。 */
object AutoScaleFreeze {
    fun frozen(gateState: PrivilegeOperationState, recovery: PrivilegeSwitchRecovery): Boolean =
        gateState != PrivilegeOperationState.IDLE || recovery.blocksAutoScale

    /** 仅切换/恢复阶段（不包含普通操作）。 */
    fun switching(state: PrivilegeOperationState): Boolean =
        state == PrivilegeOperationState.SWITCHING || state == PrivilegeOperationState.RECOVERING

    /** 读取失败按冻结处理，绝不因日志/存储异常放行旧重试。 */
    fun frozen(context: Context): Boolean = runCatching {
        frozen(
            PrivilegeOperationGate.process.state,
            PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(context)).read()
        )
    }.getOrDefault(true)
}
