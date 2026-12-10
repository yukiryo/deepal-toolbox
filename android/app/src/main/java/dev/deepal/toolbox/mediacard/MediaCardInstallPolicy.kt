package dev.deepal.toolbox.mediacard

import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import kotlinx.coroutines.CancellationException

/**
 * 媒体卡片安装/卸载结果的纯判定：宿主 JVM 直接单测，不碰 Android 包管理器。
 */
object MediaCardInstallPolicy {
    internal suspend fun <T> withOperation(
        acquire: () -> PrivilegeOperationGate.Lease,
        block: suspend (PrivilegeOperationGate.Lease) -> T
    ): Result<T> = try {
        acquire().use { Result.success(block(it)) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }

    /** 将共享操作门禁的拒绝转成业务 API 约定的失败 Result。 */
    fun <T> captureAcquisition(acquire: () -> T): Result<T> = runCatching(acquire)

    /**
     * 是否已经装着这个包：PackageManager 能看见就算装着；看不见时再问本机 ADB 的 `pm path`。
     * 只看 PackageManager 会把“装好了但被包可见性挡住”的槽位误判成可用。
     */
    fun isInstalled(packageVisible: () -> Boolean, shellInstalled: () -> Boolean?): Boolean {
        if (packageVisible()) return true
        return shellInstalled() == true
    }

    /** 本机 ADB 回调已确认完成时不用再等系统；只有未确认时才需要轮询等待安装结果。 */
    fun needsInstallWait(confirmedInstalled: Boolean): Boolean = !confirmedInstalled

    /** 最终是否装好：本机 ADB 已确认完成，或轮询确认到包已存在。不依赖 PackageManager 能否查到包信息。 */
    fun installReached(confirmedInstalled: Boolean, waited: Boolean): Boolean =
        confirmedInstalled || waited

    /** PackageManager 查不到、但 shell 能看到：这次判定是被包可见性挡住的。 */
    fun visibilityBlocked(packageVisible: Boolean, shellInstalled: Boolean?): Boolean =
        !packageVisible && shellInstalled == true

    fun shellLabel(shellInstalled: Boolean?): String = when (shellInstalled) {
        true -> "存在"
        false -> "不存在"
        null -> "不可用"
    }
}
