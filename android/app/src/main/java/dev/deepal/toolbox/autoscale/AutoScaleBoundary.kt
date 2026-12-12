package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.privilege.PrivilegeBackend
import org.json.JSONObject

/**
 * 服务退出与恢复读回的窄边界。把“发出退出”与“确认恢复后退出”分开，
 * 让注册被拒或客户端死亡时的失败恢复继续运行，而不是由主入口提前结束进程。
 */
internal class AutoScaleServiceShutdown(
    private val restore: () -> Boolean,
    private val exit: () -> Unit
) {
    private var requested = false
    private var exited = false

    fun request() {
        requested = true
        retry()
    }

    fun retry() {
        if (!requested || exited) return
        if (runCatching { restore() }.getOrDefault(false)) {
            exited = true
            exit()
        }
    }
}

/** 旧实例身份仍有效时才接受恢复确认；成功读回后立即同步本地 pending 标记。 */
internal class AutoScaleRestoreAwaiter(
    private val backend: PrivilegeBackend,
    private val version: Int,
    private val current: () -> Boolean,
    private val read: () -> String?,
    private val confirmed: () -> Boolean,
    private val now: () -> Long,
    private val pause: () -> Unit
) {
    fun await(timeoutMs: Long): Boolean {
        val deadline = now() + timeoutMs
        while (now() < deadline) {
            if (!current()) return false
            val raw = read() ?: return false
            when (AutoScaleBridgePolicy.stateDisposition(raw, backend, version)) {
                AutoScaleBridgePolicy.StateDisposition.Retry -> Unit
                AutoScaleBridgePolicy.StateDisposition.Reject -> return false
                AutoScaleBridgePolicy.StateDisposition.Accept -> {
                    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return false
                    if (!json.optBoolean("pendingRestore", true)) {
                        // 身份可能在读状态期间死亡/被替换；不得把旧实例的确认写给新实例。
                        if (!current()) return false
                        if (!confirmed()) return false
                        return true
                    }
                }
            }
            pause()
        }
        return false
    }
}
