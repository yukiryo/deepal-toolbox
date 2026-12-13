package dev.deepal.toolbox.companion

import dev.deepal.toolbox.adb.AdbEndpoint
import dev.deepal.toolbox.adb.CarInstalledApp
import dev.deepal.toolbox.adb.LocalInstalledApp
import dev.deepal.toolbox.adb.RecentAdbDevice
import dev.deepal.toolbox.adb.RemoteAdbSessionSnapshot
import dev.deepal.toolbox.adb.RemoteSessionPhase
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeoutException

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
    internal const val SCAN_SUCCESS = "搜索完成，点击设备连接"
    internal const val CONNECTION_PENDING = "正在连接车机…"
    internal const val CONNECTION_SUCCESS = "车机已连接"
    internal const val CONNECTION_HELP = "在车机开发者选项打开「无线调试」，确认手机与车机连同一 Wi-Fi，路由器未开启 AP 隔离（客户端隔离）。"
    internal const val SCAN_HELP = "$CONNECTION_HELP 也可手动输入车机 IP 直连。"

    internal enum class ConnectionFailure(val reason: String, val message: String) {
        INVALID_PORT("invalid_port", "连接端口无效，请填写 1–65535 的端口。"),
        NETWORK_MISMATCH("network_mismatch", "网络已变化或搜索结果已失效，请重新搜索后连接。"),
        INTERRUPTED("connection_interrupted", "连接中断，请确认手机与车机仍在同一网络后重试。"),
        UNKNOWN("unknown", "连接失败，请检查地址、端口和网络后重试。")
    }

    internal class ConnectionFailureException(
        val failure: ConnectionFailure,
        cause: Throwable? = null
    ) : Exception(cause)

    fun deviceShortSideDp(maxWidthPixels: Int, maxHeightPixels: Int, densityDpi: Int): Int =
        if (densityDpi > 0) (minOf(maxWidthPixels, maxHeightPixels).coerceAtLeast(0) * 160L / densityDpi).toInt() else 0

    fun useCompanion(widthDp: Int, heightDp: Int, deviceShortSideDp: Int, densityDpi: Int, isVehicle: Boolean): Boolean =
        !isVehicle && densityDpi in 1 until 960 && widthDp in 1 until 600 &&
            heightDp > widthDp && deviceShortSideDp in 1 until 600

    fun connection(snapshot: RemoteAdbSessionSnapshot): CompanionConnectionUi {
        val clearedFailure = snapshot.phase == RemoteSessionPhase.ERROR && snapshot.message.isBlank()
        val title = if (clearedFailure) "未连接" else when (snapshot.phase) {
            RemoteSessionPhase.DISCONNECTED -> "未连接"
            RemoteSessionPhase.CONNECTING -> "正在连接"
            RemoteSessionPhase.CONNECTED -> "已连接"
            RemoteSessionPhase.RECONNECTING -> "正在重连"
            RemoteSessionPhase.ERROR -> "连接异常"
        }
        val message = if (clearedFailure) "尚未连接车机，可重新搜索或选择设备连接。" else snapshot.message.ifBlank {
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

    internal fun beginScan(state: CompanionState): CompanionState = state.copy(
        session = if (state.session.phase == RemoteSessionPhase.ERROR) state.session.copy(message = "") else state.session,
        candidates = emptyList(),
        action = CompanionAction.SCAN,
        message = SCAN_PENDING,
        connectionHint = "",
        progress = null
    )

    internal fun completeScan(state: CompanionState, candidates: List<AdbEndpoint>): CompanionState = state.copy(
        candidates = candidates,
        message = if (candidates.isEmpty()) "没有发现车机。" else SCAN_SUCCESS,
        connectionHint = if (candidates.isEmpty()) SCAN_HELP else ""
    )

    internal fun connectionFailed(state: CompanionState, failure: ConnectionFailure, hint: String): CompanionState = state.copy(
        message = failure.message,
        connectionHint = hint
    )

    internal fun sessionAfterUpdate(
        current: RemoteAdbSessionSnapshot,
        incoming: RemoteAdbSessionSnapshot
    ): RemoteAdbSessionSnapshot = if (
        current.phase == RemoteSessionPhase.ERROR && current.message.isBlank() && incoming.phase == RemoteSessionPhase.ERROR
    ) current else incoming

    internal fun connectionFailure(error: Throwable): ConnectionFailure {
        val causes = generateSequence(error) { it.cause }.take(8).toList()
        causes.filterIsInstance<ConnectionFailureException>().firstOrNull()?.let { return it.failure }
        return if (causes.any { it is IOException || it is TimeoutException }) {
            ConnectionFailure.INTERRUPTED
        } else {
            ConnectionFailure.UNKNOWN
        }
    }

    internal fun diagnosticDetail(action: CompanionAction, failure: ConnectionFailure? = null, count: Int? = null): String =
        buildString {
            append("action=${action.name}")
            failure?.let { append(" reason=${it.reason}") }
            count?.let { append(" count=${it.coerceAtLeast(0)}") }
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
