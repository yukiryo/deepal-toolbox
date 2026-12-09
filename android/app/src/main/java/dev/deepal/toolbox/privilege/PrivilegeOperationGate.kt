package dev.deepal.toolbox.privilege

import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

/** 进程内共用门禁。异步/协程嵌套显式传 Lease，不依赖线程局部变量或页面 busy。 */
class PrivilegeOperationGate(
    initialSession: PrivilegeSession = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 0)
) {
    private val lock = Any()
    private var currentSession = initialSession
    private var active: OperationContext? = null

    internal class OperationContext(
        val operation: PrivilegeOperation,
        val state: PrivilegeOperationState,
        val session: PrivilegeSession,
        var leases: Int = 0,
        var committed: Boolean = false
    )

    class Lease internal constructor(
        internal val gate: PrivilegeOperationGate,
        internal val context: OperationContext
    ) : AutoCloseable {
        internal var closed = false
        val session: PrivilegeSession get() = context.session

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
            if (!owns(parent)) return@synchronized null
            return@synchronized retain(active!!)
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
        check(owns(lease) && active?.state == PrivilegeOperationState.SWITCHING) { "Switch lease required" }
        val context = active!!
        check(!context.committed) { "Backend already committed" }
        currentSession = PrivilegeSession(backend, Math.addExact(currentSession.generation, 1))
        context.committed = true
        log("backend_committed", DiagnosticResult.SUCCESS, context)
        currentSession
    }

    /** 启动时先持有恢复门禁，再从已提交偏好和屏障代次装配进程会话。 */
    fun restoreSession(lease: Lease, saved: PrivilegeSession) = synchronized(lock) {
        check(owns(lease) && active?.state == PrivilegeOperationState.RECOVERING) { "Recovery lease required" }
        check(saved.generation >= currentSession.generation) { "Stale recovery generation" }
        currentSession = saved
        log("session_restored", DiagnosticResult.SUCCESS, active!!)
    }

    fun isCurrent(candidate: PrivilegeSession): Boolean = synchronized(lock) {
        candidate == currentSession && active?.state != PrivilegeOperationState.SWITCHING &&
            active?.state != PrivilegeOperationState.RECOVERING
    }

    private fun owns(lease: Lease): Boolean = lease.gate === this && !lease.closed && lease.context === active

    private fun acquire(operation: PrivilegeOperation, state: PrivilegeOperationState): Lease? {
        active?.let {
            log("busy", DiagnosticResult.FAILURE, it)
            return null
        }
        val context = OperationContext(operation, state, currentSession)
        active = context
        log("acquire", DiagnosticResult.START, context)
        return retain(context)
    }

    private fun retain(context: OperationContext): Lease {
        context.leases++
        return Lease(this, context)
    }

    private fun log(stage: String, result: DiagnosticResult, context: OperationContext) {
        ToolboxDiagnostics.event("privilege", stage, result,
            "operation=${context.operation} state=${context.state} backend=${currentSession.backend} generation=${currentSession.generation}")
    }

    companion object {
        /** 全部本机特权调用点必须使用此实例；独立构造仅供测试/启动状态装配。 */
        val process = PrivilegeOperationGate()
    }
}
