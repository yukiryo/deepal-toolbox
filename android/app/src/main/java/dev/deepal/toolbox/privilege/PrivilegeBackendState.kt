package dev.deepal.toolbox.privilege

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
    val recoveryPending: Boolean = false
) {
    val ready: Boolean get() = availability == PrivilegeAvailability.READY
    val canAutoScale: Boolean get() = ready && !recoveryPending
    val session: PrivilegeSession get() = PrivilegeSession(backend, generation)
}

enum class PrivilegeOperationState { IDLE, OPERATING, SWITCHING, RECOVERING }

enum class PrivilegeOperation { INSTALL, UPDATE, LANDSCAPE, MEDIA_CARD, BOOT_RESTORE, AUTO_SCALE, SHELL, BACKEND_SWITCH, RECOVERY }
