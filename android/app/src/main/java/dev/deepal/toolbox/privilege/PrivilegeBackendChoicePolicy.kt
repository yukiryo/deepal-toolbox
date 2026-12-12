package dev.deepal.toolbox.privilege

import dev.deepal.toolbox.autoscale.AutoScaleSwitchStatus

/** 点击即交给切换协调器落盘；可用状态不改变用户的选择。 */
class PrivilegeBackendSelection(
    private val selected: () -> PrivilegeBackend,
    private val switch: (PrivilegeBackend, (AutoScaleSwitchStatus) -> Unit) -> Unit,
    private val onChanged: (PrivilegeBackend, Boolean, AutoScaleSwitchStatus?) -> Unit = { _, _, _ -> }
) {
    private var requestGeneration = 0L
    var displayed: PrivilegeBackend = selected()
        private set
    var switching: Boolean = false
        private set
    var result: AutoScaleSwitchStatus? = null
        private set

    fun choose(target: PrivilegeBackend): Boolean {
        if (switching) return false
        displayed = selected()
        if (target == displayed) return false
        val request = ++requestGeneration
        switching = true
        displayed = target
        result = null
        onChanged(displayed, switching, result)
        val finish: (AutoScaleSwitchStatus) -> Unit = finish@{ status ->
            if (request != requestGeneration || !switching) return@finish
            switching = false
            displayed = selected()
            result = status
            onChanged(displayed, switching, result)
        }
        try {
            switch(target, finish)
        } catch (_: Exception) {
            finish(AutoScaleSwitchStatus.FAILED)
        }
        return true
    }
}

data class PrivilegeBackendOption(
    val backend: PrivilegeBackend,
    val title: String,
    val availability: PrivilegeAvailability,
    val availabilityLabel: String,
    val selected: Boolean,
    val enabled: Boolean
) {
    val available: Boolean get() = availability == PrivilegeAvailability.READY
}

enum class PrivilegeBackendAction { NONE, CONFIGURE_ADB, INSTALL_SHIZUKU, START_SHIZUKU, AUTHORIZE_SHIZUKU }

/** 关于页全局选择和各页状态动作共用的展示策略。 */
object PrivilegeBackendChoicePolicy {
    fun options(
        selected: PrivilegeBackend,
        localAdb: PrivilegeAvailability,
        shizuku: PrivilegeAvailability,
        switching: Boolean,
        operationState: PrivilegeOperationState = PrivilegeOperationState.IDLE
    ): List<PrivilegeBackendOption> = listOf(
        option(PrivilegeBackend.LOCAL_ADB, localAdb, selected, switching || operationState != PrivilegeOperationState.IDLE),
        option(PrivilegeBackend.SHIZUKU, shizuku, selected, switching || operationState != PrivilegeOperationState.IDLE)
    )

    fun action(backend: PrivilegeBackend, availability: PrivilegeAvailability): PrivilegeBackendAction = when {
        availability == PrivilegeAvailability.READY -> PrivilegeBackendAction.NONE
        backend == PrivilegeBackend.LOCAL_ADB -> PrivilegeBackendAction.CONFIGURE_ADB
        availability == PrivilegeAvailability.NOT_INSTALLED -> PrivilegeBackendAction.INSTALL_SHIZUKU
        availability == PrivilegeAvailability.PERMISSION_REQUIRED -> PrivilegeBackendAction.AUTHORIZE_SHIZUKU
        else -> PrivilegeBackendAction.START_SHIZUKU
    }

    fun resultMessage(target: PrivilegeBackend, result: AutoScaleSwitchStatus): String = when (result) {
        AutoScaleSwitchStatus.COMPLETED,
        AutoScaleSwitchStatus.ALREADY_TARGET -> "当前执行方式：${target.label}。"
        AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED -> "已切换到 ${target.label}；自动缩放等待旧服务恢复后再启动。"
        AutoScaleSwitchStatus.BUSY -> "系统操作正在进行，请完成或取消后再切换执行方式。"
        AutoScaleSwitchStatus.RESTORE_FAILED,
        AutoScaleSwitchStatus.EXIT_TIMEOUT,
        AutoScaleSwitchStatus.PAUSED -> "执行方式已保留；自动缩放正在等待旧服务恢复。"
        else -> "切换未完成，仍保留当前执行方式（${target.label}）。"
    }

    private fun option(
        backend: PrivilegeBackend,
        availability: PrivilegeAvailability,
        selected: PrivilegeBackend,
        switching: Boolean
    ) = PrivilegeBackendOption(
        backend = backend,
        title = if (backend == PrivilegeBackend.LOCAL_ADB) "本机 ADB（推荐）" else "Shizuku",
        availability = availability,
        availabilityLabel = when (availability) {
            PrivilegeAvailability.READY -> "可用"
            PrivilegeAvailability.NOT_CONFIGURED -> "未配置"
            PrivilegeAvailability.NOT_CONNECTED -> "未连接"
            PrivilegeAvailability.NOT_INSTALLED -> "未安装"
            PrivilegeAvailability.NOT_STARTED -> "未启动"
            PrivilegeAvailability.PERMISSION_REQUIRED -> "待授权"
            PrivilegeAvailability.VERSION_TOO_OLD -> "版本过低"
        },
        selected = selected == backend,
        enabled = !switching
    )
}
