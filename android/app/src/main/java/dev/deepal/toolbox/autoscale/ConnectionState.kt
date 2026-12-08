package dev.deepal.toolbox.autoscale

/** Monotonic connection attempt state, shared by the worker and nonblocking UI snapshots. */
internal class ConnectionState(private val clock: Clock) {

    fun interface Clock {
        fun now(): Long
    }

    private var generation = 0L
    private var startedAt = 0L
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

    private fun expire() {
        if (phase == WAITING && clock.now() - startedAt >= TIMEOUT_MS) {
            phase = FAILED
            failure = "独立监测服务在 25 秒内未能连接，请检查本机 ADB 状态后点击“重新连接监测服务”。"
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
        failure = ""
        return true
    }

    @Synchronized
    fun fail(attempt: Long, message: String): Boolean {
        expire()
        if (attempt != generation || phase == IDLE || phase == FAILED) return false
        phase = FAILED
        failure = message
        return true
    }

    @Synchronized
    fun lost(attempt: Long, message: String): Boolean {
        expire()
        if (attempt != generation || phase == IDLE || phase == FAILED) return false
        if (phase == CONNECTED) {
            generation++
            phase = IDLE
        } else {
            phase = FAILED
        }
        failure = message
        return true
    }

    @Synchronized
    fun reset() {
        generation++
        phase = IDLE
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
    fun error(): String {
        expire()
        return failure
    }

    companion object {
        const val TIMEOUT_MS = 25_000L
        private const val IDLE = 0
        private const val WAITING = 1
        private const val CONNECTED = 2
        private const val FAILED = 3
    }
}
