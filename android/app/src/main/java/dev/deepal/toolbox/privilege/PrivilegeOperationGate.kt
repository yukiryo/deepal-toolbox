package dev.deepal.toolbox.privilege

import dev.deepal.toolbox.diagnostics.DiagnosticResult

/** 进程内共用门禁。异步/协程嵌套显式传 Lease，不依赖线程局部变量或页面 busy。 */
class PrivilegeOperationGate(
    initialSession: PrivilegeSession = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 0),
    private val diagnostics: PrivilegeDiagnostics = PrivilegeDiagnostics.DEFAULT
) {
    private val lock = Any()
    private var currentSession = initialSession
    private var active: OperationContext? = null

    internal class OperationContext(
        val operation: PrivilegeOperation,
        val state: PrivilegeOperationState,
        var session: PrivilegeSession,
        var leases: Int = 0,
        var committed: Boolean = false
    )

    class Lease internal constructor(
        internal val gate: PrivilegeOperationGate,
        internal val context: OperationContext,
        val operation: PrivilegeOperation,
        internal val isRoot: Boolean
    ) : AutoCloseable {
        internal var closed = false
        val session: PrivilegeSession get() = synchronized(gate.lock) { context.session }

        override fun close() = synchronized(gate.lock) {
            if (!closed) {
                closed = true
                context.leases--
                if (context.leases == 0 && gate.active === context) {
                    gate.active = null
                    gate.log("release", DiagnosticResult.SUCCESS, context)
                }
            }
        }
    }

    val state: PrivilegeOperationState get() = synchronized(lock) { active?.state ?: PrivilegeOperationState.IDLE }
    val session: PrivilegeSession get() = synchronized(lock) { currentSession }
    val activeOperation: PrivilegeOperation? get() = synchronized(lock) { active?.operation }

    fun tryAcquire(operation: PrivilegeOperation, parent: Lease? = null): Lease? = synchronized(lock) {
        require(operation != PrivilegeOperation.BACKEND_SWITCH && operation != PrivilegeOperation.RECOVERY)
        if (parent != null) {
            if (!owns(parent)) {
                reject("acquire_rejected", operation, "invalid_parent")
                return@synchronized null
            }
            return@synchronized retain(active!!, operation, false)
        }
        acquire(operation, PrivilegeOperationState.OPERATING)
    }

    fun tryBeginSwitch(): Lease? = synchronized(lock) {
        acquire(PrivilegeOperation.BACKEND_SWITCH, PrivilegeOperationState.SWITCHING)
    }

    fun tryBeginRecovery(): Lease? = synchronized(lock) {
        acquire(PrivilegeOperation.RECOVERY, PrivilegeOperationState.RECOVERING)
    }

    /** 调用方必须先同步提交选择与恢复屏障，再发布新会话；本方法不承担存储/切换业务。 */
    fun commitBackend(lease: Lease, backend: PrivilegeBackend): PrivilegeSession = synchronized(lock) {
        val context = requireRoot(lease, PrivilegeOperation.BACKEND_SWITCH)
        requireState(!context.committed, lease.operation, "already_committed")
        requireState(backend != currentSession.backend, lease.operation, "same_backend")
        requireState(currentSession.generation < Long.MAX_VALUE, lease.operation, "generation_exhausted")
        currentSession = PrivilegeSession(backend, Math.addExact(currentSession.generation, 1))
        context.session = currentSession
        context.committed = true
        log("backend_committed", DiagnosticResult.SUCCESS, context)
        currentSession
    }

    /** 启动时先持有恢复门禁，再从已提交偏好和屏障代次装配进程会话。 */
    fun restoreSession(lease: Lease, saved: PrivilegeSession) = synchronized(lock) {
        val context = requireRoot(lease, PrivilegeOperation.RECOVERY)
        requireState(saved.generation >= currentSession.generation, lease.operation, "stale_generation")
        requireState(saved.generation != currentSession.generation || currentSession.generation == 0L ||
            saved.backend == currentSession.backend, lease.operation, "generation_backend_mismatch")
        currentSession = saved
        context.session = saved
        log("session_restored", DiagnosticResult.SUCCESS, context)
    }

    fun isCurrent(candidate: PrivilegeSession): Boolean = synchronized(lock) {
        candidate == currentSession && active?.state != PrivilegeOperationState.SWITCHING &&
            active?.state != PrivilegeOperationState.RECOVERING
    }

    private fun owns(lease: Lease): Boolean = lease.gate === this && !lease.closed && lease.context === active

    private fun requireRoot(lease: Lease, operation: PrivilegeOperation): OperationContext {
        requireState(owns(lease) && lease.isRoot && lease.operation == operation && active?.operation == operation,
            operation, "root_lease_required")
        return active!!
    }

    private fun requireState(allowed: Boolean, requested: PrivilegeOperation, reason: String) {
        if (!allowed) {
            reject("session_rejected", requested, reason)
            throw IllegalStateException(reason)
        }
    }

    private fun reject(stage: String, requested: PrivilegeOperation, reason: String) {
        diagnostics.event(stage, DiagnosticResult.FAILURE,
            "requested=$requested holder=${active?.operation} reason=$reason backend=${currentSession.backend} generation=${currentSession.generation}")
    }

    private fun acquire(operation: PrivilegeOperation, state: PrivilegeOperationState): Lease? {
        active?.let {
            reject("busy", operation, "operation_in_progress")
            return null
        }
        val context = OperationContext(operation, state, currentSession)
        active = context
        log("acquire", DiagnosticResult.START, context)
        return retain(context, operation, true)
    }

    private fun retain(context: OperationContext, operation: PrivilegeOperation, isRoot: Boolean): Lease {
        context.leases++
        return Lease(this, context, operation, isRoot)
    }

    private fun log(stage: String, result: DiagnosticResult, context: OperationContext) {
        diagnostics.event(stage, result,
            "operation=${context.operation} state=${context.state} backend=${currentSession.backend} generation=${currentSession.generation}")
    }

    companion object {
        /** 全部本机特权调用点必须使用此实例；独立构造仅供测试/启动状态装配。 */
        val process = PrivilegeOperationGate()
    }
}
