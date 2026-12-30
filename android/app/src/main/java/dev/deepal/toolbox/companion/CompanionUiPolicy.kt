package dev.deepal.toolbox.companion

import dev.deepal.toolbox.adb.*
import dev.deepal.toolbox.ui.QuickCarInstallUiPolicy
import java.io.IOException
import java.net.Inet6Address
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.*

enum class CompanionDestination(val title: String) { CONNECTION("连接"), INSTALL("安装"), TOOLS("工具") }

data class CompanionNavState(
    val tab: CompanionDestination = CompanionDestination.CONNECTION,
    val showingMore: Boolean = false,
    val managingApps: Boolean = false
) {
    fun selectTab(target: CompanionDestination) = CompanionNavState(tab = target)
    fun openMore() = copy(showingMore = true, managingApps = false)
    fun openCarApps() = CompanionNavState(tab = CompanionDestination.TOOLS, showingMore = false, managingApps = true)
    fun returnToMore() = copy(showingMore = true, managingApps = false)
    fun back(): CompanionNavState? = when {
        showingMore -> copy(showingMore = false)
        managingApps -> copy(managingApps = false)
        tab != CompanionDestination.CONNECTION -> CompanionNavState(tab = CompanionDestination.CONNECTION)
        else -> null
    }
}

data class CompanionQuickInstallState(
    val visible: Boolean = false,
    val stage: QuickCarInstallStage? = null,
    val cancelling: Boolean = false,
    val reusedConnection: Boolean = false,
    val commandPending: Boolean = false
) {
    val busy: Boolean
        get() = visible && (cancelling || commandPending || stage == null ||
            QuickCarInstallUiPolicy.resolve(stage, reusedConnection).busy)
}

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

    fun showsStatusArea(destination: CompanionDestination, showingMore: Boolean, busy: Boolean): Boolean = when {
        showingMore -> busy
        destination == CompanionDestination.CONNECTION -> false
        else -> true
    }

    fun completedTaskMessage(showingMore: Boolean, wasBusy: Boolean, state: CompanionState): String? =
        state.message.takeIf { showingMore && wasBusy && !state.busy && it.isNotBlank() }

    fun showsNavigationCapsule(showingMore: Boolean, managingApps: Boolean, imeVisible: Boolean): Boolean =
        !showingMore && !managingApps && !imeVisible

    fun showsMoreAction(showingMore: Boolean, managingApps: Boolean): Boolean =
        !showingMore && !managingApps

    internal enum class Primary { SEARCH, RESCAN, CONNECT, CHOOSE, RETRY, INSTALL, CANCEL_SCAN, CANCEL, LEAVING }

    internal fun primary(state: CompanionState): Primary = when {
        state.action == CompanionAction.DISCONNECT -> Primary.LEAVING
        state.action == CompanionAction.SCAN && !state.session.connected -> Primary.CANCEL_SCAN
        entry(state) == Entry.WAIT -> Primary.CANCEL
        state.session.connected -> Primary.INSTALL
        state.session.phase == RemoteSessionPhase.ERROR && state.session.message.isNotBlank() ->
            if (state.session.endpoint != null) Primary.RETRY else Primary.RESCAN
        state.candidates.size > 1 -> Primary.CHOOSE
        state.candidates.size == 1 -> Primary.CONNECT
        state.connectionHint.isNotBlank() -> Primary.RESCAN
        else -> Primary.SEARCH
    }

    internal enum class Entry { WAIT, GUIDE, OPERATE }

    internal fun entry(state: CompanionState): Entry = when {
        state.busy || state.session.phase == RemoteSessionPhase.CONNECTING ||
            state.session.phase == RemoteSessionPhase.RECONNECTING -> Entry.WAIT
        state.session.connected -> Entry.OPERATE
        else -> Entry.GUIDE
    }

    internal fun sameTarget(state: CompanionState, target: AdbEndpoint?): Boolean =
        target != null && entry(state) == Entry.OPERATE && state.session.endpoint == target

    internal fun carAppRow(app: CarInstalledApp, names: Map<String, Int>): Pair<String, String> {
        val title = app.label.trim().ifEmpty { app.packageName }
        val hint = "点按启动 · 长按更多操作"
        val duplicate = title != app.packageName && (names[title] ?: 0) > 1
        return title to if (duplicate) app.packageName + "\n" + hint else hint
    }

    internal enum class ConnectionFailure(val reason: String, val message: String) {
        INVALID_PORT("invalid_port", "连接端口无效，请填写 1–65535 的端口。"),
        NETWORK_MISMATCH("network_mismatch", "无法确认车机所在网络，请只保留一个局域网，核对网卡标识或重新搜索。"),
        INTERRUPTED("connection_interrupted", "连接中断，请确认手机与车机仍在同一网络后重试。"),
        UNKNOWN("unknown", "连接失败，请检查地址、端口和网络后重试。")
    }

    private class ConnectionError(val failure: ConnectionFailure, cause: Throwable? = null) : Exception(cause)

    internal fun manualTarget(host: String, port: String) = AdbEndpoint(host.trim().removeSurrounding("[", "]"),
        port.trim().takeIf { text -> text.all { it in '0'..'9' } }?.toIntOrNull() ?: 0)

    internal fun validHost(target: AdbEndpoint): Boolean {
        val address = runCatching { AdbIpLiteralParser.parseNumeric(target.host) }.getOrNull() ?: return false
        val zone = target.host.substringAfter('%', "")
        return !address.isAnyLocalAddress && !address.isMulticastAddress &&
            ('%' !in target.host || address is Inet6Address && zone.isNotBlank() && '%' !in zone)
    }

    internal fun connect(installer: AdbInstaller, target: AdbEndpoint, scanned: Boolean, open: (AdbEndpoint) -> Unit) {
        if (target.port !in 1..65535) throw ConnectionError(ConnectionFailure.INVALID_PORT)
        val address = requireNotNull(AdbIpLiteralParser.parseNumeric(target.host))
        require(!address.isAnyLocalAddress && !address.isMulticastAddress)
        val zone = target.host.substringAfter('%', "")
        require('%' !in target.host || address is Inet6Address && zone.isNotBlank() && '%' !in zone)
        val selected = try {
            val networks = installer.connectedNetworks()
            val lan = requireNotNull(networks.singleOrNull { it.isCurrent })
            require(lan.id != 0L && (!scanned || target.networkId == lan.id))
            if (zone.isNotEmpty()) require(lan.interfaceIndex > 0 && (zone == lan.interfaceIndex.toString() || zone == lan.name))
            if (address is Inet6Address && address.isLinkLocalAddress) {
                require(scanned || zone.isNotEmpty() || networks.size == 1)
                require(lan.interfaceIndex > 0 && AdbNetworkPolicy.localBindAddress(lan, address)?.isLinkLocalAddress == true)
            }
            val endpoint = if (scanned) target else AdbNetworkPolicy.manualEndpoint(
                target.host.substringBefore('%'), target.port, target.kind, listOf(lan))
            endpoint.also { installer.selectManualCandidate(it, allConnectedNetworks = false) }
        } catch (error: IllegalArgumentException) {
            throw ConnectionError(ConnectionFailure.NETWORK_MISMATCH, error)
        }
        try {
            open(selected)
        } catch (error: Exception) {
            if (error is CancellationException || installer.endpointBelongsToSelectedNetwork(selected, false)) throw error
            throw ConnectionError(ConnectionFailure.NETWORK_MISMATCH, error)
        }
    }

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
            RemoteSessionPhase.ERROR -> if (snapshot.message.isBlank()) "未连接" else "连接异常"
        }
        val message = snapshot.message.ifBlank {
            when (snapshot.phase) {
                RemoteSessionPhase.DISCONNECTED -> "将手机与车机连接到同一网络，然后搜索或输入车机地址。应用重开后需要重新连接车机，可点击最近设备。"
                RemoteSessionPhase.CONNECTING -> "正在连接车机，请在车机上确认调试授权。"
                RemoteSessionPhase.CONNECTED -> "可以安装应用、传送文件和管理车机。"
                RemoteSessionPhase.RECONNECTING -> "正在重新连接最近使用的车机。"
                RemoteSessionPhase.ERROR -> "尚未连接车机，可重新搜索或选择设备连接。"
            }
        }
        val connecting = snapshot.phase in setOf(RemoteSessionPhase.CONNECTING, RemoteSessionPhase.RECONNECTING)
        return CompanionConnectionUi(title, message,
            canConnect = !snapshot.operationBusy && !connecting,
            canDisconnect = snapshot.phase != RemoteSessionPhase.DISCONNECTED || snapshot.operationBusy,
            canOperate = snapshot.connected && !snapshot.operationBusy)
    }

    internal fun sessionAfterUpdate(current: RemoteAdbSessionSnapshot, incoming: RemoteAdbSessionSnapshot) =
        if (current.phase == RemoteSessionPhase.ERROR && current.message.isBlank() && incoming.phase == current.phase &&
            current.endpoint == incoming.endpoint) incoming.copy(message = "") else incoming

    internal fun connectionFailure(error: Throwable): ConnectionFailure {
        val causes = generateSequence(error) { it.cause }.take(8).toList()
        causes.filterIsInstance<ConnectionError>().firstOrNull()?.let { return it.failure }
        return if (causes.any { it is IOException || it is TimeoutException }) ConnectionFailure.INTERRUPTED else ConnectionFailure.UNKNOWN
    }

    /** 安装失败时按已确认原因给出可操作提示；未识别的异常返回 null 由调用方回落通用提示。 */
    fun installFailureMessage(error: Throwable): String? {
        val causes = generateSequence(error) { it.cause }.take(8).toList()
        causes.filterIsInstance<LocalAdbPackageRejectedException>().firstOrNull()?.let { rejected ->
            LocalAdbPolicy.describePackageFailureForUser(rejected.failureCode)?.let { return "安装失败：$it" }
        }
        return when {
            causes.any { it is SocketTimeoutException || it is TimeoutException } ->
                "安装超时：车机长时间没有响应，请确认手机与车机仍在同一网络后重试。"
            causes.any { it is IOException } ->
                "安装中断：与车机的连接已断开，请检查网络后重新连接再试。"
            else -> null
        }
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

    /** Material 3 进度条右侧的百分比标签；不确定进度时返回空串。 */
    fun progressLabel(percent: Int?): String = percent?.let { "${it.coerceIn(0, 100)}%" }.orEmpty()

    /** 状态区文案：安装等耗时操作带明确百分比，让用户确认仍在推进而不是卡住。 */
    fun statusDetail(action: CompanionAction?, message: String, progress: Int?): String {
        val pct = progress?.coerceIn(0, 100) ?: return message
        val base = if (action == CompanionAction.INSTALL) "正在安装到车机…" else message
        return if (base.isBlank()) base else "$base $pct%"
    }

    fun shouldReuseConnectedSessionForQuickInstall(snapshot: RemoteAdbSessionSnapshot): Boolean =
        snapshot.connected && snapshot.endpoint != null && !snapshot.operationBusy

    fun canStartQuickInstall(state: CompanionState): Boolean =
        !state.busy && !state.quickInstall.busy

    fun canDismissQuickInstallSheet(quick: CompanionQuickInstallState): Boolean =
        !quick.busy

    fun quickInstallConnectionSummary(connected: Boolean, versionName: String): String =
        if (connected) "复用当前连接 · v$versionName"
        else "前往安装页 · v$versionName"

    fun quickInstallCardDescription(connected: Boolean, versionName: String): String =
        if (connected) "推送 v$versionName 并自动打开，保持连接。"
        else "自动搜连，推送 v$versionName 并自动打开。"

    fun quickInstallCardActionLabel(connected: Boolean): String =
        if (connected) "直推当前版本到车机" else "一键安装工具箱到车机"

    fun quickInstallSheetCloseLabel(succeeded: Boolean, reusedConnection: Boolean): String = when {
        succeeded && reusedConnection -> "完成并保持连接"
        succeeded -> "完成"
        else -> "关闭"
    }
}
