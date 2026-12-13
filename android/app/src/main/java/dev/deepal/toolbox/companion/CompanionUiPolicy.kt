package dev.deepal.toolbox.companion

import dev.deepal.toolbox.adb.CarInstalledApp
import dev.deepal.toolbox.adb.LocalInstalledApp
import dev.deepal.toolbox.adb.RecentAdbDevice
import dev.deepal.toolbox.adb.RemoteAdbSessionSnapshot
import dev.deepal.toolbox.adb.RemoteSessionPhase
import java.util.Locale

enum class CompanionDestination(val title: String) { CONNECTION("连接"), INSTALL("安装"), MORE("更多") }

data class CompanionConnectionUi(
    val title: String,
    val message: String,
    val canConnect: Boolean,
    val canDisconnect: Boolean,
    val canOperate: Boolean
)

/** 使用系统原始窗口参数，在创建任一界面前决定形态；不受工具箱界面缩放影响。 */
object CompanionUiPolicy {
    internal const val SCAN_PENDING = "正在搜索当前网络…"

    fun deviceShortSideDp(maxWidthPixels: Int, maxHeightPixels: Int, densityDpi: Int): Int =
        if (densityDpi > 0) (minOf(maxWidthPixels, maxHeightPixels).coerceAtLeast(0) * 160L / densityDpi).toInt() else 0

    fun useCompanion(widthDp: Int, heightDp: Int, deviceShortSideDp: Int, densityDpi: Int, isVehicle: Boolean): Boolean =
        !isVehicle && densityDpi in 1 until 960 && widthDp in 1 until 600 &&
            heightDp > widthDp && deviceShortSideDp in 1 until 600

    fun connection(snapshot: RemoteAdbSessionSnapshot): CompanionConnectionUi {
        val title = when (snapshot.phase) {
            RemoteSessionPhase.DISCONNECTED -> "未连接"
            RemoteSessionPhase.CONNECTING -> "正在连接"
            RemoteSessionPhase.CONNECTED -> "已连接"
            RemoteSessionPhase.RECONNECTING -> "正在重连"
            RemoteSessionPhase.ERROR -> "连接异常"
        }
        val message = snapshot.message.ifBlank {
            when (snapshot.phase) {
                RemoteSessionPhase.DISCONNECTED -> "将手机与车机连接到同一网络，然后搜索或输入车机地址。应用重开后需要重新连接车机，可点击最近设备。"
                RemoteSessionPhase.CONNECTING -> "正在连接车机，请在车机上确认调试授权。"
                RemoteSessionPhase.CONNECTED -> "可以安装应用、传送文件和管理车机。"
                RemoteSessionPhase.RECONNECTING -> "正在重新连接最近使用的车机。"
                RemoteSessionPhase.ERROR -> "请检查网络和车机调试授权后重试。"
            }
        }
        val connecting = snapshot.phase in setOf(RemoteSessionPhase.CONNECTING, RemoteSessionPhase.RECONNECTING)
        return CompanionConnectionUi(title, message,
            canConnect = !snapshot.operationBusy && !connecting,
            canDisconnect = snapshot.phase != RemoteSessionPhase.DISCONNECTED || snapshot.operationBusy,
            canOperate = snapshot.connected && !snapshot.operationBusy)
    }

    fun localApps(apps: List<LocalInstalledApp>, query: String, includeSystem: Boolean): List<LocalInstalledApp> {
        val key = query.trim()
        return apps.asSequence().filter { includeSystem || !it.isSystem }
            .filter { key.isEmpty() || it.name.contains(key, true) || it.packageName.contains(key, true) }
            .distinctBy { it.packageName }
            .sortedWith(compareBy<LocalInstalledApp> { it.name.lowercase(Locale.ROOT) }.thenBy { it.packageName })
            .toList()
    }

    fun carApps(apps: List<CarInstalledApp>, query: String): List<CarInstalledApp> {
        val key = query.trim()
        return apps.asSequence()
            .filter { key.isEmpty() || it.packageName.contains(key, true) || it.label.contains(key, true) }
            .distinctBy { it.packageName }
            .sortedBy { it.packageName }.toList()
    }

    fun recentDevices(devices: List<RecentAdbDevice>): List<RecentAdbDevice> = devices
        .sortedByDescending { it.lastConnectedAt }.distinctBy { it.key }.take(6)

    internal fun scanProgressMessage(scannedHosts: Int, totalHosts: Int, foundCount: Int): String = when {
        foundCount > 0 -> "正在搜索… 已发现 $foundCount 台"
        totalHosts > 0 -> "正在搜索… 已扫描 ${scannedHosts.coerceIn(0, totalHosts)}/$totalHosts"
        else -> SCAN_PENDING
    }

    fun progress(sent: Long, total: Long?): Int? = total?.takeIf { it > 0L }
        ?.let { (sent.coerceAtLeast(0).toDouble() / it * 100).toInt().coerceIn(0, 100) }
}
