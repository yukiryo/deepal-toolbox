package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.privilege.PrivilegeBackend

/** Monotonic connection attempt state, shared by the worker and nonblocking UI snapshots. */
internal class ConnectionState(private val clock: Clock) {

    fun interface Clock {
        fun now(): Long
    }

    private var generation = 0L
    private var startedAt = 0L
    private var failedAt = 0L
    private var consecutiveFailures = 0
    private var phase = IDLE
    private var failure = ""

    @Synchronized
    fun begin(): Long {
        generation++
        startedAt = clock.now()
        phase = WAITING
        failure = ""
        return generation
    }

    private fun markFailed(message: String) {
        phase = FAILED
        failedAt = clock.now()
        consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(10)
        failure = message
    }

    private fun expire() {
        if (phase == WAITING && clock.now() - startedAt >= TIMEOUT_MS) {
            markFailed("独立监测服务在 25 秒内未能连接，请检查本机 ADB 状态后点击“重新连接监测服务”。")
        }
    }

    @Synchronized
    fun canBind(attempt: Long): Boolean {
        expire()
        return attempt == generation && phase == WAITING
    }

    @Synchronized
    fun connected(attempt: Long): Boolean {
        if (!canBind(attempt)) return false
        phase = CONNECTED
        failedAt = 0L
        consecutiveFailures = 0
        failure = ""
        return true
    }

    @Synchronized
    fun fail(attempt: Long, message: String): Boolean {
        expire()
        if (attempt != generation || phase == IDLE || phase == FAILED) return false
        markFailed(message)
        return true
    }

    @Synchronized
    fun lost(attempt: Long, message: String): Boolean {
        expire()
        if (attempt != generation || phase == IDLE || phase == FAILED) return false
        if (phase == CONNECTED) {
            generation++
            phase = IDLE
            failure = message
        } else {
            markFailed(message)
        }
        return true
    }

    @Synchronized
    fun reset() {
        generation++
        phase = IDLE
        failedAt = 0L
        consecutiveFailures = 0
        failure = ""
    }

    @Synchronized
    fun ready(attempt: Long): Boolean {
        expire()
        return attempt == generation && phase == CONNECTED
    }

    @Synchronized
    fun needsStart(): Boolean {
        expire()
        return phase == IDLE
    }

    @Synchronized
    fun autoRecoverDelayMs(): Long {
        if (phase != FAILED || consecutiveFailures <= 0) return Long.MAX_VALUE
        val index = (consecutiveFailures - 1).coerceIn(0, RECOVER_BACKOFF_MS.lastIndex)
        return RECOVER_BACKOFF_MS[index]
    }

    @Synchronized
    fun canAutoRecover(): Boolean {
        expire()
        if (phase != FAILED || failedAt <= 0L) return false
        val now = clock.now()
        return now >= failedAt && (now - failedAt) >= autoRecoverDelayMs()
    }

    @Synchronized
    fun error(): String {
        expire()
        return failure
    }

    /** 统一处理真实服务返回的首个初始化快照与协议拒绝，拒绝进入可重试失败。 */
    @Synchronized
    fun observeSnapshot(
        attempt: Long,
        backend: PrivilegeBackend,
        version: Int,
        snapshot: String
    ): AutoScaleBridgePolicy.StateDisposition {
        val disposition = AutoScaleBridgePolicy.stateDisposition(snapshot, backend, version)
        if (disposition is AutoScaleBridgePolicy.StateDisposition.Reject) {
            fail(attempt, "监测服务版本或执行方式不匹配，请重新连接")
        }
        return disposition
    }

    companion object {
        const val TIMEOUT_MS = 25_000L
        private val RECOVER_BACKOFF_MS = longArrayOf(15_000L, 30_000L, 60_000L)
        private const val IDLE = 0
        private const val WAITING = 1
        private const val CONNECTED = 2
        private const val FAILED = 3
    }
}
