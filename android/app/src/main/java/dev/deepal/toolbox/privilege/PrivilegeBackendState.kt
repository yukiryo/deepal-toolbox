package dev.deepal.toolbox.privilege

import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

/** 统一诊断出口；测试可观察真实字段，日志异常始终不改变业务结果。 */
class PrivilegeDiagnostics(private val write: (String, DiagnosticResult, String, Throwable?) -> Unit) {
    fun event(stage: String, result: DiagnosticResult, detail: String, error: Throwable? = null) {
        runCatching { write(stage, result, detail, error) }
    }

    companion object {
        val DEFAULT = PrivilegeDiagnostics { stage, result, detail, error ->
            ToolboxDiagnostics.event("privilege", stage, result, detail, error)
        }
    }
}

enum class PrivilegeAvailability {
    NOT_CONFIGURED, NOT_CONNECTED, NOT_INSTALLED, NOT_STARTED, PERMISSION_REQUIRED, VERSION_TOO_OLD, READY
}

data class PrivilegeSession(val backend: PrivilegeBackend, val generation: Long) {
    init { require(generation >= 0) }
}

data class PrivilegeBackendState(
    val backend: PrivilegeBackend,
    val availability: PrivilegeAvailability,
    val generation: Long = 0,
    val recoveryPending: Boolean = false,
    val message: String = "正在检测执行方式…"
) {
    val ready: Boolean get() = availability == PrivilegeAvailability.READY
    val canAutoScale: Boolean get() = ready && !recoveryPending
    val session: PrivilegeSession get() = PrivilegeSession(backend, generation)
}

enum class PrivilegeOperationState { IDLE, OPERATING, SWITCHING, RECOVERING }

enum class PrivilegeOperation { INSTALL, UPDATE, LANDSCAPE, MEDIA_CARD, BOOT_RESTORE, AUTO_SCALE, SHELL, BACKEND_SWITCH, RECOVERY }
