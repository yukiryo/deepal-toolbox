package dev.deepal.toolbox.update

/**
 * 下载过程中判断节点是否过慢的阈值（下载开始出数据后计时，不算建连/TTFB）。
 * - 连续下载满 3 秒，平均速度低于 50 KB/s → 判过慢，切换到下一节点；
 * - 下载满 15 秒仍未达到 1 MB → 判过慢；
 * 已下完整个文件的节点不会触发。阈值集中在这里，实测后便于调整。
 */
object UpdateDownloadPolicy {
    const val SLOW_CHECK_MIN_ELAPSED_MS = 3_000L
    const val SLOW_MIN_BYTES_PER_SEC = 50L * 1024L
    const val STALL_CHECK_ELAPSED_MS = 15_000L
    const val STALL_MIN_BYTES = 1024L * 1024L

    fun isTooSlow(bytesRead: Long, elapsedMs: Long, totalBytes: Long): Boolean {
        if (bytesRead <= 0L || elapsedMs <= 0L) return false
        if (totalBytes > 0L && bytesRead >= totalBytes) return false
        if (elapsedMs >= SLOW_CHECK_MIN_ELAPSED_MS &&
            bytesRead * 1000L < SLOW_MIN_BYTES_PER_SEC * elapsedMs
        ) {
            return true
        }
        if (elapsedMs >= STALL_CHECK_ELAPSED_MS && bytesRead < STALL_MIN_BYTES) return true
        return false
    }

    fun averageBytesPerSecond(bytesRead: Long, elapsedMs: Long): Long =
        if (bytesRead <= 0L || elapsedMs <= 0L) 0L else bytesRead * 1000L / elapsedMs

    fun slowNodeStage(bytesRead: Long, elapsedMs: Long): String =
        "节点速度过慢（平均 ${SpeedTextPolicy.formatSpeed(averageBytesPerSecond(bytesRead, elapsedMs))}）"
}
