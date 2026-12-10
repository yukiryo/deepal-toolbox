package dev.deepal.toolbox.privilege

import android.content.Context
import dev.deepal.toolbox.adb.LocalAdbRuntime
import dev.deepal.toolbox.adb.LocalAdbSettings
import dev.deepal.toolbox.adb.LocalShellResult
import dev.deepal.toolbox.autoscale.AutoScaleBridge
import dev.deepal.toolbox.autoscale.AutoScaleSwitchStatus
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.shizuku.ShizukuGateway
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

class PrivilegeBusyException : IllegalStateException("系统操作正在进行，请完成或取消后再切换执行方式")
class PrivilegeUnavailableException(message: String) : IllegalStateException(message)

interface PrivilegeShellSession {
    val backend: PrivilegeBackend
    fun exec(command: String, timeoutMs: Int = 15_000): LocalShellResult
    fun stream(command: String, timeoutMs: Int = 20_000, onLine: (String) -> Unit): Int
}

/** 全部本机入口共用；状态查看只检测，授权必须由用户主动发起。 */
object PrivilegeRuntime {
    private val initializationLock = Any()
    private val initialized = ConcurrentHashMap.newKeySet<String>()
    private val states = ConcurrentHashMap<PrivilegeBackend, PrivilegeBackendState>()
    private val gate get() = PrivilegeOperationGate.process
    val operationState: PrivilegeOperationState get() = gate.state

    fun initialize(context: Context): Boolean = synchronized(initializationLock) {
        val app = context.applicationContext
        if (app.packageName in initialized) return@synchronized true
        if (!ToolboxPreferences.migratePrivilegeBackend(app)) return@synchronized false
        val journal = PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app))
        val generation = journal.generation ?: return@synchronized false
        val lease = gate.tryBeginRecovery() ?: return@synchronized false
        lease.use { gate.restoreSession(it, PrivilegeSession(ToolboxPreferences.getPrivilegeBackend(app), generation)) }
        initialized.add(app.packageName)
        true
    }

    fun selected(context: Context): PrivilegeBackend = ToolboxPreferences.getPrivilegeBackend(context.applicationContext)

    fun cachedState(context: Context): PrivilegeBackendState = cachedState(context, selected(context))

    fun cachedState(context: Context, backend: PrivilegeBackend): PrivilegeBackendState {
        val session = gate.session
        val recovery = runCatching { PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(context)).read().blocksAutoScale }
            .getOrDefault(true)
        return (states[backend] ?: PrivilegeBackendState(backend, PrivilegeAvailability.NOT_CONNECTED))
            .copy(generation = session.generation, recoveryPending = recovery)
    }

    fun state(context: Context): PrivilegeBackendState = state(context, selected(context))

    /** Availability probe is read-only and can inspect either option without changing the selected backend. */
    fun state(context: Context, backend: PrivilegeBackend): PrivilegeBackendState {
        check(initialize(context)) { "执行方式初始化未完成，请解锁设备后重试" }
        val status = when (backend) {
            PrivilegeBackend.LOCAL_ADB -> {
                val adb = LocalAdbRuntime.probe(context)
                PrivilegeBackendState(backend, when {
                    adb.ready -> PrivilegeAvailability.READY
                    LocalAdbSettings.isWirelessEnabled(context) -> PrivilegeAvailability.NOT_CONNECTED
                    else -> PrivilegeAvailability.NOT_CONFIGURED
                }, message = adb.message)
            }
            PrivilegeBackend.SHIZUKU -> {
                val shizuku = ShizukuGateway.state(context)
                PrivilegeBackendState(backend, when {
                    !shizuku.androidSupported -> PrivilegeAvailability.VERSION_TOO_OLD
                    !shizuku.installed -> PrivilegeAvailability.NOT_INSTALLED
                    !shizuku.running -> PrivilegeAvailability.NOT_STARTED
                    shizuku.preV11 -> PrivilegeAvailability.VERSION_TOO_OLD
                    !shizuku.granted -> PrivilegeAvailability.PERMISSION_REQUIRED
                    else -> PrivilegeAvailability.READY
                }, message = shizuku.message)
            }
        }
        states[backend] = status
        return cachedState(context, backend)
    }

    fun acquire(context: Context, operation: PrivilegeOperation, parent: PrivilegeOperationGate.Lease? = null): PrivilegeOperationGate.Lease {
        check(initialize(context)) { "执行方式初始化未完成" }
        return gate.tryAcquire(operation, parent) ?: throw PrivilegeBusyException()
    }

    fun switchAsync(context: Context, target: PrivilegeBackend, callback: (AutoScaleSwitchStatus) -> Unit) {
        if (!initialize(context)) { callback(AutoScaleSwitchStatus.FAILED); return }
        AutoScaleBridge.switchBackendAsync(context, target, callback)
    }

    fun switchRecoveryRecord(context: Context): PrivilegeSwitchRecovery =
        PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(context.applicationContext)).read()

    fun recoverAsync(context: Context, callback: (AutoScaleSwitchStatus) -> Unit) {
        if (!initialize(context)) { callback(AutoScaleSwitchStatus.FAILED); return }
        AutoScaleBridge.recoverBackendAsync(context.applicationContext, callback)
    }

    fun cancelOperations() {
        // 门禁持有期间不能变更所选方式，所以取消严格跟随当前实际通道。
        PrivilegeBackendRouter.route(gate.session.backend,
            localAdb = { dev.deepal.toolbox.adb.LocalAdbInstaller.cancel() },
            shizuku = { ShizukuShellTransport.cancel() })
    }

    fun <T> runSession(context: Context, parent: PrivilegeOperationGate.Lease? = null,
        block: (PrivilegeShellSession) -> T): T {
        check(initialize(context)) { "执行方式初始化未完成" }
        PrivilegeDiagnostics.DEFAULT.event("shell_session", DiagnosticResult.START, "backend=${gate.session.backend} generation=${gate.session.generation}")
        try {
            return PrivilegeBackendRouter.runSession(gate, parent,
                localAdb = { LocalAdbRuntime.runSession(context) { adb ->
                    block(object : PrivilegeShellSession {
                        override val backend = PrivilegeBackend.LOCAL_ADB
                        override fun exec(command: String, timeoutMs: Int) = adb.exec(command, timeoutMs)
                        override fun stream(command: String, timeoutMs: Int, onLine: (String) -> Unit) = adb.stream(command, timeoutMs, onLine)
                    })
                } },
                shizuku = {
                    val status = ShizukuGateway.state(context)
                    if (!status.running || !status.granted || status.preV11) throw PrivilegeUnavailableException(status.message)
                    block(ShizukuShellTransport.session())
                })
        } catch (error: Throwable) {
            PrivilegeDiagnostics.DEFAULT.event("shell_session", DiagnosticResult.FAILURE,
                "backend=${gate.session.backend} error=${error.javaClass.simpleName}", error)
            throw error
        }
    }

    suspend fun <T> runSessionInterruptible(context: Context, parent: PrivilegeOperationGate.Lease? = null,
        block: (PrivilegeShellSession) -> T): T = runInterruptible(Dispatchers.IO) { runSession(context, parent, block) }

    fun execShell(context: Context, command: String, timeoutMs: Int = 15_000,
        parent: PrivilegeOperationGate.Lease? = null): LocalShellResult = runSession(context, parent) { it.exec(command, timeoutMs) }
}

object PrivilegeBootPolicy {
    const val RETRY_MS = 3_000L
    fun waitLimitMs(backend: PrivilegeBackend): Long = if (backend == PrivilegeBackend.LOCAL_ADB) 60_000L else 300_000L
}
