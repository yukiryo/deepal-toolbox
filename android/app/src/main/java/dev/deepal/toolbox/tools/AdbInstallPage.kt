package dev.deepal.toolbox.tools

import android.net.Uri
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textview.MaterialTextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import android.view.autofill.AutofillManager
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.adb.AdbDiscoveryProgress
import dev.deepal.toolbox.adb.AdbGateway
import dev.deepal.toolbox.adb.AdbEndpoint
import dev.deepal.toolbox.adb.AdbInstaller
import dev.deepal.toolbox.adb.AdbMode
import dev.deepal.toolbox.adb.AdbPairingEntryPolicy
import dev.deepal.toolbox.adb.AdbServiceKind
import dev.deepal.toolbox.adb.AdbUpdateCancellation
import dev.deepal.toolbox.adb.AdbUpdateCancellationPort
import dev.deepal.toolbox.adb.AdbVerificationRequiredException
import dev.deepal.toolbox.adb.AdbVerificationInputPolicy
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.shizuku.ShizukuGateway
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.addCardHeader
import dev.deepal.toolbox.ui.addCardInset
import dev.deepal.toolbox.ui.addListRow
import dev.deepal.toolbox.ui.addPaneCard
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.addSupportingNotice
import dev.deepal.toolbox.ui.addSupportingSection
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.cappedScroll
import dev.deepal.toolbox.ui.cardColumn
import dev.deepal.toolbox.ui.circularProgress
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.input
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.paneCardHost
import dev.deepal.toolbox.ui.progress
import dev.deepal.toolbox.ui.queryDisplayName
import dev.deepal.toolbox.ui.segmentedGroup
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.twoPanePageRoot
import dev.deepal.toolbox.ui.updateBadge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import rikka.shizuku.Shizuku

class AdbInstallPage(
    private val activity: MainActivity,
    initialApk: Uri? = null,
    initialName: String? = null,
    initialSourceLabel: String = "来自APK修改"
) : ToolPage {
    override var isBusy: Boolean = false
        private set
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val adbInstaller by lazy { AdbInstaller(activity) }
    private var installJob: Job? = null
    private var adbJob: Job? = null
    private var disposed = false
    private var selectedApk: Uri? = null
    private var localDestination = true
    private var modeCompatible = false
    private var allConnectedNetworks = false
    private var selectedEndpoint: AdbEndpoint? = null
    private var candidateEndpoints = emptyList<AdbEndpoint>()
    private var isSearching = false
    private var searchGeneration = 0L
    private var hasSearched = false
    private var searchPhaseLabel = "点击上方按钮，自动搜索同一 Wi-Fi / 热点下的车机与无线调试设备。"
    private var searchProgressPercent = 0
    private var searchHasDeterminateProgress = false
    private var subnetSummaryText = "正在检测当前网段…"
    private var statusText = "选择 APK，确认安装目标后开始安装。"
    private var fileText = "尚未选择 APK"
    private var host = ""
    private var connectionPort = "5555"
    private var pairingHost = ""
    private var pairingPort = ""
    private var shizukuChip: MaterialTextView? = null
    private var shizukuInfo: MaterialTextView? = null
    private var shizukuSection: LinearLayout? = null
    private var fileInfo: MaterialTextView? = null
    private var connectionInfo: MaterialTextView? = null
    private var status: MaterialTextView? = null
    private var resultsTitle: MaterialTextView? = null
    private var searchBadge: MaterialTextView? = null
    private var addressHint: MaterialTextView? = null
    private var choose: MaterialButton? = null
    private var install: MaterialButton? = null
    private var cancel: MaterialButton? = null
    private var authorizeShizuku: MaterialButton? = null
    private var searchButton: MaterialButton? = null
    private var searchSpinner: CircularProgressIndicator? = null
    private var searchStateText: MaterialTextView? = null
    private var searchProgressBar: LinearProgressIndicator? = null
    private var progress: LinearProgressIndicator? = null
    private var supportingInstallSection: LinearLayout? = null
    private var targetCard: MaterialCardView? = null
    private var networkSection: View? = null
    private var candidateRows: LinearLayout? = null
    private var subnetInfo: MaterialTextView? = null
    private var l06Options: LinearLayout? = null
    private var hostInput: TextInputEditText? = null
    private var connectionPortInput: TextInputEditText? = null
    private var pairingHostInput: TextInputEditText? = null
    private var pairingPortInput: TextInputEditText? = null
    private var allNetworksSwitch: MaterialSwitch? = null
    private var pairingDialog: AlertDialog? = null
    private var settingSelectedCandidate = false
    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        scope.launch {
            if (!disposed) updateControls()
        }
    }

    init {
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermissionListener) }
        if (initialApk != null) {
            selectedApk = initialApk
            fileText = "$initialSourceLabel\n${initialName ?: "安装包.apk"}"
            statusText = if (initialSourceLabel.startsWith("来自应用更新")) {
                "更新安装包已准备好。请确认 Shizuku 状态，再点击安装到本机。"
            } else {
                "修改后的 APK 已准备好。请确认安装目标，再点击安装。"
            }
        }
        refreshLayout()
        refreshSubnetSummary()
    }

    override fun refreshLayout() {
        if (disposed) return
        val context = activity.uiContext
        // 修正版 M3 两窗格：主窗格放安装目标、安装包与 ADB 参数，支持窗格固定 360dp 满高承接安装按钮、进度与说明。
        // 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            title = "安装 APK",
            subtitle = "使用 Shizuku 或系统安装界面安装到本机，或配置 ADB 参数安装到其他设备。",
            focusContent = { focus -> buildSettingsPane(focus) },
            supportingContent = { supporting -> buildStatusPane(supporting) }
        )
        renderCandidates()
        updateControls()
    }

    /** 主窗格：安装目标、选择安装包、连接设备与调试搜索结果 —— 每个分组一张卡片。 */
    private fun buildSettingsPane(focus: LinearLayout) {
        val context = activity.uiContext
        val destinationCard = context.addPaneCard(focus, "安装目标")
        val destGroup = context.segmentedGroup(
            listOf("本机（Shizuku）", "其他设备（ADB）"),
            if (localDestination) 0 else 1
        ) { index ->
            val nextLocal = index == 0
            if (nextLocal && isSearching) {
                stopDiscovery("已切换为本机安装，搜索已停止。")
            }
            localDestination = nextLocal
            logAction("installer", "target", "切换安装目标=${if (localDestination) "本机" else "ADB"}", DiagnosticResult.SUCCESS)
            statusText = if (localDestination) "安装目标：本机。选择 APK 后点击“安装到本机”。" else "安装目标：ADB 设备。请点击“搜索局域网设备”或手动填写设备地址。"
            if (!localDestination) refreshSubnetSummary()
            updateControls()
        }
        context.addCardInset(destinationCard, destGroup)
        shizukuChip = context.statusBadge("检查中", BadgeTone.NEUTRAL)
        context.addListRow(destinationCard, "本机安装（Shizuku）", trailing = shizukuChip)
        shizukuSection = context.cardColumn().apply {
            shizukuInfo = context.text("正在检查 Shizuku 权限…", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            context.addCardInset(this, shizukuInfo!!)
            authorizeShizuku = context.button("授权 Shizuku", style = ButtonStyle.TONAL) { authorizeShizuku() }
            context.addCardInset(this, authorizeShizuku!!)
        }
        context.addCardInset(destinationCard, shizukuSection!!)

        val packageCard = context.addPaneCard(focus, "选择安装包")
        choose = context.button("选择 APK", style = ButtonStyle.TONAL) { chooseApk() }
        context.addCardInset(packageCard, choose!!)
        fileInfo = context.text(fileText, TextStyles.BodyMedium, TextTone.SECONDARY).apply { setTextIsSelectable(true) }
        context.addCardInset(packageCard, fileInfo!!)
        val connectionCard = context.addPaneCard(focus, "连接设备")
        targetCard = connectionCard.paneCardHost()
        targetCard?.visibility = if (localDestination) View.GONE else View.VISIBLE
        val target = context.cardColumn()
        context.addCardInset(connectionCard, target)
        searchButton = context.button("搜索局域网设备", style = ButtonStyle.TONAL) { onSearchButtonClick() }.apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        context.addCardInset(target, searchButton!!)
        val searchStatusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchSpinner = context.circularProgress(20f, 2.5f)
        searchStatusRow.addView(
            searchSpinner!!,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(10f) }
        )
        searchStateText = context.text(searchPhaseLabel, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        // allow-two-column: 搜索动画图标与实时状态文案同行排布，不是双列面板
        searchStatusRow.addView(searchStateText!!, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        context.addCardInset(target, searchStatusRow)
        searchProgressBar = context.progress(indeterminate = false).apply {
            showAnimationBehavior = LinearProgressIndicator.SHOW_NONE
            hideAnimationBehavior = LinearProgressIndicator.HIDE_NONE
        }
        context.addCardInset(target, searchProgressBar!!)
        val fields = context.cardColumn()
        context.addCardInset(target, fields)
        allNetworksSwitch = context.materialSwitch("搜索所有已连接的 Wi-Fi / 以太网与热点", allConnectedNetworks) { enabled ->
            if (isSearching) stopDiscovery("搜索范围已变更，请重新搜索。")
            allConnectedNetworks = enabled
            selectedEndpoint = null
            candidateEndpoints = emptyList()
            hasSearched = false
            adbInstaller.select(null)
            logAction("adb", "search_scope", "mode=${if (enabled) "all_connected" else "current_network"} count=0")
            refreshSubnetSummary()
            renderCandidates()
            updateControls()
        }
        context.addCardInset(fields, allNetworksSwitch!!)
        hostInput = context.input(fields, "设备 IP（IPv4 / IPv6）", host, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) {
            host = it.trim()
            if (!settingSelectedCandidate) clearSelectedDevice()
        }
        connectionPortInput = context.input(fields, "连接端口", connectionPort, InputType.TYPE_CLASS_NUMBER) {
            connectionPort = it.trim()
            if (!settingSelectedCandidate) clearSelectedDevice()
        }
        addressHint = context.text("IPv6 本地地址请保留 % 后的网卡编号，例如 fe80::1%7。从列表选择会自动保留。", TextStyles.BodyMedium)
        context.addCardInset(fields, addressHint!!)
        val modeGroup = context.segmentedGroup(
            listOf("标准 ADB", "L06 兼容"),
            if (modeCompatible) 1 else 0
        ) { index ->
            val selectedMode = if (index == 1) AdbMode.L06_COMPATIBLE else AdbMode.STANDARD
            if (modeCompatible != (index == 1)) {
                if (isSearching) stopDiscovery("连接模式已变更。")
                modeCompatible = index == 1
                selectedEndpoint = null
                host = ""
                connectionPort = "5555"
                hostInput?.text?.clear()
                connectionPortInput?.setText(connectionPort)
                pairingHost = ""
                pairingPort = ""
                pairingHostInput?.text?.clear()
                pairingPortInput?.text?.clear()
                scope.launch {
                    withContext(IO) {
                        adbInstaller.select(null)
                        adbInstaller.switchMode(selectedMode)
                    }
                    connectionInfo?.text = "连接模式已切换，请重新选择设备并连接。"
                    statusText = "连接模式已切换，旧连接已断开。"
                    updateControls()
                }
            }
            l06Options?.visibility = if (modeCompatible) View.VISIBLE else View.GONE
            updateControls()
        }
        context.addCardInset(fields, modeGroup)
        l06Options = context.cardColumn().apply {
            visibility = if (modeCompatible) View.VISIBLE else View.GONE
            context.addCardInset(this, context.text("若已选中的单台设备要求额外验证，会按设备提示打开一次性输入窗口；留空将使用工具内置的 L06 默认值。", TextStyles.BodyMedium))
        }
        context.addCardInset(fields, l06Options!!)
        val connectionButtons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val connect = context.button("连接设备", style = ButtonStyle.TONAL) { connectSelectedDevice() }
        val disconnect = context.button("断开", style = ButtonStyle.OUTLINED) { disconnectDevice() }
        connectionButtons.addView(
            connect,
            // allow-two-column: 两个按钮平分宽度的按钮行，不是双列面板
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8f) }
        )
        connectionButtons.addView(disconnect, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addCardInset(fields, connectionButtons)
        connectionInfo = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply { setTextIsSelectable(true) }
        context.addCardInset(fields, connectionInfo!!)
        context.addCardInset(fields, context.text("首次无线配对", TextStyles.TitleMedium, TextTone.PRIMARY))
        context.addCardInset(
            fields,
            context.text(
                "标准 ADB 首次无线连接时，在设备上打开“使用配对码配对设备”。配对端口与连接端口不同。",
                TextStyles.BodyMedium
            )
        )
        pairingHostInput = context.input(fields, "配对设备 IP（IPv4 / IPv6）", pairingHost, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) {
            pairingHost = it.trim()
            if (!settingSelectedCandidate) clearSelectedDevice()
        }
        pairingPortInput = context.input(fields, "配对端口", pairingPort, InputType.TYPE_CLASS_NUMBER) {
            pairingPort = it.trim()
            if (!settingSelectedCandidate) clearSelectedDevice()
        }
        context.addCardInset(
            fields,
            context.button(AdbPairingEntryPolicy.BUTTON_LABEL, style = ButtonStyle.OUTLINED) { showPairingDialog() }
        )

        val netCard = context.addPaneCard(focus, null)
        networkSection = netCard.paneCardHost().apply {
            visibility = if (localDestination) View.GONE else View.VISIBLE
        }
        searchBadge = context.statusBadge("未搜索", BadgeTone.NEUTRAL)
        val resultsHeader = context.addCardHeader(netCard, "发现的设备（0）", searchBadge, titleAppearance = TextStyles.TitleMedium)
        resultsTitle = resultsHeader.getChildAt(0) as? MaterialTextView
        context.addCardInset(
            netCard,
            context.text("会自动扫描当前网段的 5555 端口（深蓝 L06 车机）与无线调试广播；发现后请手动选择设备再连接。", TextStyles.BodyMedium)
        )
        subnetInfo = context.text("当前网段：$subnetSummaryText", TextStyles.BodyMedium, TextTone.SECONDARY)
        context.addCardInset(netCard, subnetInfo!!)
        candidateRows = context.cardColumn()
        context.addCardInset(netCard, candidateRows!!)
    }

    /** 支持窗格：安装按钮、状态、进度、取消操作与说明（无嵌套卡片）。 */
    private fun buildStatusPane(supporting: LinearLayout) {
        val context = activity.uiContext
        val installSection = context.addSupportingSection(supporting, "安装 APK")
        supportingInstallSection = installSection
        context.addSpace(installSection, 12)
        install = context.button("安装到本机", style = ButtonStyle.FILLED) { installApk() }
        installSection.addView(
            install,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(installSection, 14)
        status = context.text(statusText, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        installSection.addView(status)
        context.addSpace(installSection, 12)
        progress = context.progress()
        installSection.addView(
            progress,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(installSection, 10)
        cancel = context.button("取消操作", style = ButtonStyle.OUTLINED) { cancel() }
        installSection.addView(
            cancel,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        context.addSupportingNotice(
            supporting,
            "安装提示",
            listOf(
                "取消会停止工具箱等待；设备若已开始安装，可能仍会继续。请在设备上确认最终结果。",
                "支持先在「修改 APK」页调整分屏或内嵌 DPI 后再直接跳转到本页安装。"
            )
        )
    }

    private fun chooseApk() {
        logAction("installer", "select", "打开 APK 选择器")
        activity.chooseApk { uri ->
            selectedApk = uri
            fileText = if (uri == null) "尚未选择 APK" else uri.queryDisplayName(activity)
            statusText = if (uri == null) "已取消选择，可继续处理当前 APK。" else "已选择安装包。请先核对来源，再开始安装。"
            updateControls()
        }
    }

    private fun authorizeShizuku() {
        val result = ShizukuGateway.requestPermission(activity)
        logResult("installer", "permission", "申请 Shizuku 授权", result)
        statusText = result.fold({ "请在 Shizuku 授权窗口中选择允许。" }, { "Shizuku 授权未完成，请重试。" })
        updateControls()
    }

    private fun installApk() {
        val apk = selectedApk
        if (apk == null) {
            statusText = "请先选择 APK。"
            updateControls()
            return
        }
        if (!localDestination) {
            installRemoteApk(apk)
            return
        }
        isBusy = true
        statusText = "正在准备安装…"
        updateControls()
        installJob = scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    ApkInstaller.installUri(activity, apk, preferShizuku = true) { stage ->
                        scope.launch {
                            if (!disposed) {
                                statusText = stage
                                status?.setTextAnimated(stage)
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                isBusy = false
                if (!disposed) updateControls()
                return@launch
            }
            logResult("installer", "install", "安装到本机", result)
            isBusy = false
            statusText = result.fold(
                onSuccess = { outcome -> outcome.message },
                onFailure = { error -> error.message ?: "安装未完成" }
            )
            updateControls()
        }
    }

    private fun refreshSubnetSummary() {
        val currentScope = allConnectedNetworks
        scope.launch {
            val summary = withContext(IO) {
                runCatching { adbInstaller.discoverableNetworkSummary(currentScope) }
                    .getOrDefault("当前没有可用局域网")
            }
            if (disposed || currentScope != allConnectedNetworks) return@launch
            subnetSummaryText = summary
            subnetInfo?.text = "当前网段：$subnetSummaryText"
        }
    }

    private fun onSearchButtonClick() {
        if (isSearching) {
            stopDiscovery("已停止搜索。")
            return
        }
        discoverWireless()
    }

    private fun stopDiscovery(reason: String) {
        searchGeneration++
        isSearching = false
        isBusy = false
        searchHasDeterminateProgress = false
        searchProgressPercent = 0
        searchPhaseLabel = reason
        statusText = reason
        adbJob?.cancel(CancellationException(reason))
        adbJob = null
        renderCandidates()
        updateControls()
    }

    private fun applySearchProgress(update: AdbDiscoveryProgress, partial: List<AdbEndpoint>) {
        subnetSummaryText = update.subnetSummary
        if (update.totalHosts > 0) {
            searchHasDeterminateProgress = true
            searchProgressPercent = ((update.scannedHosts * 100) / update.totalHosts).coerceIn(1, 100)
            searchPhaseLabel = buildString {
                append(update.phaseLabel)
                append("（${update.scannedHosts}/${update.totalHosts}）")
                if (partial.isNotEmpty()) append(" · 已发现 ${partial.size} 台")
            }
        } else {
            searchHasDeterminateProgress = false
            searchPhaseLabel = buildString {
                append(update.phaseLabel)
                if (partial.isNotEmpty()) append(" · 已发现 ${partial.size} 台")
            }
        }
        if (partial != candidateEndpoints) {
            candidateEndpoints = partial
            renderCandidates()
        }
        updateControls()
    }

    private fun discoverWireless() {
        if (localDestination || isBusy || disposed) return
        val generation = ++searchGeneration
        hasSearched = true
        isSearching = true
        isBusy = true
        candidateEndpoints = emptyList()
        selectedEndpoint = null
        adbInstaller.select(null)
        searchHasDeterminateProgress = false
        searchProgressPercent = 0
        searchPhaseLabel = "正在搜索当前网段与无线调试服务…"
        statusText = "正在搜索局域网设备与无线调试服务…"
        renderCandidates()
        updateControls()
        adbJob = scope.launch {
            try {
                val found = runInterruptible(IO) {
                    adbInstaller.discover(allConnectedNetworks) { progressUpdate, partialEndpoints ->
                        scope.launch {
                            if (disposed || generation != searchGeneration || !isSearching) return@launch
                            applySearchProgress(progressUpdate, partialEndpoints)
                        }
                    }
                }
                if (disposed || generation != searchGeneration) return@launch
                candidateEndpoints = found
                subnetSummaryText = withContext(IO) {
                    runCatching { adbInstaller.discoverableNetworkSummary(allConnectedNetworks) }
                        .getOrDefault(subnetSummaryText)
                }
                if (found.isEmpty()) {
                    searchPhaseLabel = "搜索完成，未发现可用设备。请核对下方排查建议或手动填写 IP。"
                    statusText = "未发现可用无线 ADB 设备，可手动填写设备 IP 和端口。"
                } else {
                    searchPhaseLabel = "搜索完成：发现 ${found.size} 台设备，请点击下方设备后再连接。"
                    statusText = "发现 ${found.size} 台设备，请选择自己的设备后再配对或连接。"
                }
                if (adbInstaller.discoverUsesCurrentNetworkFallback(allConnectedNetworks)) {
                    statusText += "（旧版 Android 的无线调试广播仅搜当前网络，局域网 5555 端口已覆盖全部已选网络）"
                }
                logAction("adb", "discovery", "mode=${if (allConnectedNetworks) "all_connected" else "current_network"} count=${found.size}")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (disposed || generation != searchGeneration) return@launch
                val reason = error.message?.takeIf { it.isNotBlank() } ?: "请检查网络权限与连接状态，或手动填写设备 IP。"
                searchPhaseLabel = "搜索未完成：$reason"
                statusText = "无线服务搜索未完成。$reason"
                logAction("adb", "discovery", "mode=${if (allConnectedNetworks) "all_connected" else "current_network"} count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
            } finally {
                if (generation == searchGeneration) {
                    isSearching = false
                    isBusy = false
                    searchHasDeterminateProgress = false
                    searchProgressPercent = 0
                    adbJob = null
                    if (!disposed) {
                        renderCandidates()
                        updateControls()
                    }
                }
            }
        }
    }

    private fun clearSelectedDevice() {
        if (selectedEndpoint == null) return
        selectedEndpoint = null
        adbInstaller.select(null)
        statusText = "地址或端口已更改，请重新搜索并选中设备后连接。"
    }

    private fun renderCandidates() {
        val rows = candidateRows ?: return
        rows.removeAllViews()
        if (candidateEndpoints.isEmpty()) {
            val emptyHint = when {
                isSearching -> "正在扫描当前网段的 5555 端口与无线调试广播，发现设备后将立即显示在这里…"
                hasSearched -> "未发现可用设备。请检查：\n1）车机或目标设备已开启无线 ADB（传统调试默认 5555 端口）；\n2）手机与车机在同一热点的同一网段；\n3）热点未开启「AP 隔离 / 设备隔离」。\n也可直接在上方手动输入设备 IP 与端口。"
                else -> "尚未搜索设备。点击上方「搜索局域网设备」将同时扫描当前网段 5555 端口（深蓝 L06 车机）与无线调试广播。"
            }
            rows.addView(activity.uiContext.text(emptyHint, TextStyles.BodyMedium))
            return
        }
        candidateEndpoints.forEach { endpoint ->
            val selected = selectedEndpoint == endpoint
            val label = buildString {
                append(if (selected) "已选中 · " else "")
                append(endpoint.name.ifBlank { "无线调试设备" })
                append("\n${endpoint.kind.label} · ${endpoint.address}")
            }
            val row = activity.uiContext.button(label, style = if (selected) ButtonStyle.TONAL else ButtonStyle.OUTLINED) {
                if (isSearching) stopDiscovery("已停止搜索并选中设备。")
                selectedEndpoint = endpoint
                host = endpoint.host
                connectionPort = endpoint.port.toString()
                settingSelectedCandidate = true
                try {
                    hostInput?.setText(host)
                    connectionPortInput?.setText(connectionPort)
                    if (endpoint.kind == AdbServiceKind.PAIRING) {
                        pairingHost = endpoint.host
                        pairingPort = endpoint.port.toString()
                        pairingHostInput?.setText(pairingHost)
                        pairingPortInput?.setText(pairingPort)
                    }
                } finally {
                    settingSelectedCandidate = false
                }
                scope.launch {
                    try {
                        withContext(IO) {
                            if (endpoint.networkId == 0L) {
                                adbInstaller.selectManualCandidate(endpoint, allConnectedNetworks)
                            } else {
                                adbInstaller.selectCandidate(
                                    endpoint,
                                    adbInstaller.connectedNetworks().firstOrNull { it.id == endpoint.networkId }
                                )
                            }
                        }
                        connectionInfo?.text = if (endpoint.kind == AdbServiceKind.LEGACY && !modeCompatible) {
                            "已选中 ${endpoint.address}（传统 ADB）。连接深蓝 L06 车机时，可切换到「L06 兼容」模式后点连接。"
                        } else {
                            "已选中 ${endpoint.kind.label} · ${endpoint.address}。继续前请确认这是自己的设备。"
                        }
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        selectedEndpoint = null
                        statusText = error.message ?: "所选设备不属于当前搜索范围。"
                    }
                    renderCandidates()
                    updateControls()
                }
            }
            rows.addView(row)
        }
    }

    private fun connectSelectedDevice() {
        selectedEndpoint?.let { endpoint ->
            if (!adbInstaller.endpointBelongsToSelectedNetwork(endpoint, allConnectedNetworks)) {
                statusText = "所选设备不属于当前搜索范围，请按已连接网络重新搜索。"
                updateControls()
                return
            }
        }
        if (selectedEndpoint?.kind == AdbServiceKind.PAIRING) {
            statusText = "配对端口只能用于配对，不能用于连接或安装。"
            updateControls()
            return
        }
        scope.launch { runAdbAction("连接设备") {
            val chosen = withContext(IO) {
                selectedEndpoint ?: adbInstaller.resolveManualEndpoint(
                    host, connectionPort, if (modeCompatible) AdbMode.L06_COMPATIBLE else AdbMode.STANDARD, allConnectedNetworks
                )
            }
            selectedEndpoint = chosen
            withContext(IO) { adbInstaller.connect(chosen, if (modeCompatible) AdbMode.L06_COMPATIBLE else AdbMode.STANDARD) }
            statusText = "已连接所选设备。设备完成主机授权后，选择 APK 并点击安装。"
        } }
    }

    private fun disconnectDevice() {
        scope.launch {
            withContext(IO) { adbInstaller.disconnect() }
            selectedEndpoint = null
            statusText = "已断开所选设备。"
            updateControls()
        }
    }

    private fun showPairingDialog() {
        if (modeCompatible) {
            statusText = "请切换到标准 ADB 模式后进行无线配对。"
            updateControls()
            return
        }
        val selected = selectedEndpoint
        if (selected?.kind != AdbServiceKind.PAIRING) {
            if (pairingHost.isBlank() || pairingPort.isBlank()) {
                statusText = "请先搜索并选择设备的无线配对服务，或填写设备 IP 与配对端口。"
                updateControls()
                return
            }
            scope.launch {
                val endpoint = try {
                    withContext(IO) {
                        adbInstaller.selectManualPairingEndpoint(pairingHost, pairingPort, allConnectedNetworks)
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    statusText = error.message ?: "请先选中配对设备。"
                    updateControls()
                    return@launch
                }
                selectedEndpoint = endpoint
                showPairingDialog()
            }
            return
        }
        val endpoint = selected
        if (!AdbPairingEntryPolicy.canOpen(
                if (modeCompatible) AdbMode.L06_COMPATIBLE else AdbMode.STANDARD,
                endpoint,
                endpoint,
                adbInstaller.connectedNetworks(),
                allConnectedNetworks
            )) {
            statusText = "请先搜索并选择无线调试配对服务。"
            updateControls()
            return
        }
        selectedEndpoint = endpoint
        val inputContainer = activity.uiContext.cardColumn()
        val input = activity.uiContext.input(inputContainer, "设备当前显示的 6 位配对码", "", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD) { }
        val boundedInput = activity.uiContext.cappedScroll(240f, inputContainer)
        pairingDialog = MaterialAlertDialogBuilder(activity.uiContext)
            .setTitle("配对所选设备")
            .setMessage("设备地址：${endpoint.address}\n配对端口：${endpoint.port}\n请确认这是自己的设备，再输入设备屏幕当前显示的配对码。")
            .setView(boundedInput)
            .setNegativeButton("取消", null)
            .setPositiveButton(AdbPairingEntryPolicy.CONFIRM_LABEL, null)
            .create()
        val dialog = pairingDialog ?: return
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                input.text?.clear()
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val code = input.text?.toString().orEmpty()
                input.text?.clear()
                if (!code.matches(Regex("\\d{6}"))) {
                    statusText = "请输入设备屏幕当前显示的 6 位配对码。"
                    updateControls()
                    return@setOnClickListener
                }
                dialog.dismiss()
                scope.launch { runAdbAction("无线配对") {
                    withContext(IO) { adbInstaller.pair(endpoint, code, allConnectedNetworks) }
                    candidateEndpoints = withContext(IO) { adbInstaller.discover(allConnectedNetworks) }
                    selectedEndpoint = null
                    adbInstaller.select(null)
                    statusText = "配对已完成。已重新搜索连接服务，请选择该设备公布的连接端口并连接。"
                } }
            }
        }
        dialog.show()
    }

    private fun installRemoteApk(uri: Uri) {
        val endpoint = selectedEndpoint ?: run {
            statusText = "请先选中自己的设备并完成设备端配对或主机授权。"
            updateControls()
            return
        }
        if (endpoint.kind == AdbServiceKind.PAIRING) {
            statusText = "当前选择的是配对端口，请重新搜索并选择连接端口。"
            updateControls()
            return
        }
        if (!adbInstaller.endpointBelongsToSelectedNetwork(endpoint, allConnectedNetworks)) {
            statusText = "所选设备不属于当前搜索范围，请重新搜索并选择。"
            updateControls()
            return
        }
        if (adbInstaller.currentEndpoint() != endpoint) {
            statusText = "请先连接已选设备，并在设备端确认主机授权。"
            updateControls()
            return
        }
        val selectedVerification: CharArray? = null
        isBusy = true
        statusText = "正在准备发往所选设备的安装包…"
        updateControls()
        installJob = scope.launch {
            var temporary: File? = null
            try {
                temporary = withContext(IO) { copyUriToPrivateFile(uri) }
                val output = withContext(IO) { adbInstaller.install(temporary, selectedVerification, true) { stage, _ ->
                    scope.launch {
                        if (!disposed) {
                            statusText = stage
                            status?.setTextAnimated(stage)
                        }
                    }
                } }
                statusText = if (output.lineSequence().any { it.trim() == "Success" }) "Success\n设备已确认安装完成。"
                    else "设备未返回 Success 标记。"
                logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=1")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (error is AdbVerificationRequiredException && modeCompatible) {
                    val inputContainer = activity.uiContext.cardColumn()
                    val input = activity.uiContext.input(inputContainer, "L06 设备调试密码", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) { }
                    input.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
                    input.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
                    input.setOnFocusChangeListener { view, hasFocus ->
                        if (hasFocus && Build.VERSION.SDK_INT >= 26) {
                            view.post { activity.getSystemService(AutofillManager::class.java)?.requestAutofill(view) }
                        }
                    }
                    val prompt = MaterialAlertDialogBuilder(activity.uiContext)
                    prompt.setTitle("设备要求当次验证")
                        .setMessage("请核对已选中的单台设备。留空将使用工具内置的 L06 默认值。只有密码提示出现时才会提交认证，shell 权限确认成功前不会上传 APK。")
                        .setView(activity.uiContext.cappedScroll(240f, inputContainer))
                        .setNegativeButton("取消", null)
                        .setPositiveButton("继续", null)
                    val verificationDialog = prompt.create()
                    verificationDialog.setOnShowListener {
                        verificationDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                            input.text?.clear()
                            statusText = "已取消当次验证，APK 未上传。"
                            updateControls()
                            verificationDialog.dismiss()
                        }
                        verificationDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                            val once = input.text?.toString().orEmpty().toCharArray()
                            input.text?.clear()
                            val candidate = AdbVerificationInputPolicy.candidate(once)
                            once.fill('\u0000')
                            if (candidate.isNotEmpty() && Build.VERSION.SDK_INT >= 26) {
                                val autofill = activity.getSystemService(AutofillManager::class.java)
                                autofill?.commit()
                            }
                            scope.launch { retryRemoteInstall(uri, endpoint, candidate, input) }
                            verificationDialog.dismiss()
                        }
                    }
                    verificationDialog.show()
                    return@launch
                }
                statusText = "远程安装未完成。请检查设备授权和网络后重试。"
                logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
                activity.showError("远程安装未完成，请检查设备授权、连接状态与网络后重试。")
            } finally {
                temporary?.delete()
                installJob = null
                if (!adbInstaller.isOperationInProgress()) {
                    isBusy = false
                    updateControls()
                }
            }
        }
    }

    private suspend fun retryRemoteInstall(uri: Uri, endpoint: AdbEndpoint, verification: CharArray?, input: TextInputEditText) {
        if (selectedEndpoint != endpoint || adbInstaller.currentEndpoint() != endpoint || disposed) {
            verification?.fill('\u0000')
            input.text?.clear()
            statusText = "所选设备或连接已改变，已取消安装且未上传 APK。"
            updateControls()
            return
        }
        if (adbInstaller.canReuseVerification(endpoint)) {
            statusText = "当前所选设备的验证仍在本次连接内有效，继续安装。"
            updateControls()
            input.text?.clear()
            runRemoteInstall(endpoint, uri, null)
            return
        }
        installJob = currentCoroutineContext()[Job]
        isBusy = true
        statusText = "正在按已选设备的当次验证继续安装…"
        updateControls()
        var temporary: File? = null
        try {
            temporary = withContext(IO) { copyUriToPrivateFile(uri) }
            val output = withContext(IO) { adbInstaller.install(temporary, verification, true) { _, _ -> } }
            statusText = if (output.lineSequence().any { it.trim() == "Success" }) "Success\n设备已确认安装完成。" else "设备未返回 Success 标记。"
            logAction("adb", "install", "mode=l06_compatible count=1")
            if (Build.VERSION.SDK_INT >= 26) activity.getSystemService(AutofillManager::class.java)?.commit()
            input.text?.clear()
        } catch (error: Exception) {
                if (error is CancellationException) throw error
            statusText = "当次验证安装未完成。请按设备提示重试。"
            logAction("adb", "install", "mode=l06_compatible count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
            activity.showError("当次验证安装未完成，请核对设备提示或重新连接后重试。")
        } finally {
            verification?.fill('\u0000')
            input.text?.clear()
            temporary?.delete()
            installJob = null
            if (!adbInstaller.isOperationInProgress()) {
                isBusy = false
                updateControls()
            }
        }
    }

    private suspend fun runRemoteInstall(endpoint: AdbEndpoint, uri: Uri, verification: CharArray?) {
        if (selectedEndpoint != endpoint || adbInstaller.currentEndpoint() != endpoint || disposed) {
            verification?.fill('\u0000')
            statusText = "所选设备或连接已改变，已取消安装且未上传 APK。"
            updateControls()
            return
        }
        installJob = currentCoroutineContext()[Job]
        isBusy = true
        updateControls()
        var temporary: File? = null
        try {
            temporary = withContext(IO) { copyUriToPrivateFile(uri) }
            val output = withContext(IO) { adbInstaller.install(temporary, verification, true) { _, _ -> } }
            statusText = if (output.lineSequence().any { it.trim() == "Success" }) "Success\n设备已确认安装完成。" else "设备未返回 Success 标记。"
            logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=1")
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            statusText = "当次验证安装未完成。请按设备提示重试。"
            logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
            activity.showError("当次验证安装未完成，请核对设备提示或重新连接后重试。")
        } finally {
            verification?.fill('\u0000')
            temporary?.delete()
            installJob = null
            if (!adbInstaller.isOperationInProgress()) {
                isBusy = false
                updateControls()
            }
        }
    }

    private fun copyUriToPrivateFile(uri: Uri): File {
        val output = File.createTempFile("adb-install-", ".apk", activity.cacheDir)
        try {
            val input = activity.contentResolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选 APK。")
            input.use { source -> FileOutputStream(output).use { destination -> source.copyTo(destination) } }
            return output
        } catch (error: Throwable) {
            output.delete()
            throw error
        }
    }

    private suspend fun runAdbAction(name: String, action: suspend () -> Unit) {
        if (isBusy || disposed) return
        adbJob = currentCoroutineContext()[Job]
        isBusy = true
        statusText = "${name}处理中…"
        updateControls()
        try {
            action()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            statusText = "${name}未完成。"
            logAction("adb", name, "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
            activity.showError("${name}失败，请检查设备连接与网络状态后重试。")
        } finally {
            adbJob = null
            isBusy = false
            renderCandidates()
            updateControls()
        }
    }

    private fun updateControls() {
        if (disposed) return
        val shizuku = ShizukuGateway.state(activity)
        val installerState = ApkInstaller.state(activity)
        val adb = AdbGateway.state(activity)
        if (localDestination) {
            when {
                !shizuku.installed -> shizukuChip?.updateBadge("未安装", BadgeTone.NEUTRAL)
                !shizuku.running -> shizukuChip?.updateBadge("未启动", BadgeTone.WARNING)
                !shizuku.granted -> shizukuChip?.updateBadge("未授权", BadgeTone.WARNING)
                else -> shizukuChip?.updateBadge("已就绪", BadgeTone.SUCCESS)
            }
        } else {
            shizukuChip?.updateBadge("ADB 远程", BadgeTone.ACTIVE)
        }
        shizukuSection?.setVisibilityAnimated(localDestination)
        shizukuInfo?.text = when {
            !shizuku.installed -> "未检测到 Shizuku。可安装并启动它，或继续使用 ADB。"
            !shizuku.running -> "Shizuku 服务未启动。启动后返回本页即可重新检查。"
            !shizuku.granted -> "Shizuku 未授权。授权后可直接安装到本机，也可继续使用 ADB。"
            else -> installerState.message
        }
        authorizeShizuku?.setVisibilityAnimated(!shizuku.granted)
        authorizeShizuku?.text = if (shizuku.running) "授权 Shizuku" else "检查 Shizuku"
        targetCard?.setVisibilityAnimated(!localDestination)
        networkSection?.setVisibilityAnimated(!localDestination)
        l06Options?.setVisibilityAnimated(!localDestination && modeCompatible)
        choose?.text = if (selectedApk == null) "选择 APK" else "更换 APK"
        fileInfo?.setTextAnimated(fileText)
        val connectedEndpoint = adbInstaller.currentEndpoint()
        connectionInfo?.text = when {
            connectedEndpoint != null -> "已连接所选设备：${connectedEndpoint.address} · ${if (adbInstaller.currentMode() == AdbMode.STANDARD) "标准 ADB" else "L06 兼容"}"
            selectedEndpoint != null -> "已选中：${selectedEndpoint?.kind?.label} · ${selectedEndpoint?.address}"
            else -> adb.message
        }
        status?.setTextAnimated(statusText)
        install?.text = if (localDestination) "安装到本机" else "安装到已选设备"
        install?.isEnabled = !isBusy && selectedApk != null &&
            (localDestination || selectedEndpoint != null && connectedEndpoint == selectedEndpoint)
        val nextSearchLabel = if (isSearching) "停止搜索" else "搜索局域网设备"
        if (searchButton?.text?.toString() != nextSearchLabel) {
            searchButton?.text = nextSearchLabel
            searchButton?.requestLayout()
        }
        searchButton?.isEnabled = isSearching || !isBusy
        searchSpinner?.visibility = if (isSearching) View.VISIBLE else View.GONE
        searchStateText?.text = searchPhaseLabel
        if (isSearching) {
            if (searchProgressBar?.visibility != View.VISIBLE) {
                searchProgressBar?.visibility = View.VISIBLE
            }
            val pct = if (searchHasDeterminateProgress) searchProgressPercent else 0
            searchProgressBar?.setProgressCompat(pct, pct > 0)
        } else {
            searchProgressBar?.visibility = View.GONE
            searchProgressBar?.progress = 0
        }
        when {
            isSearching -> searchBadge?.updateBadge("搜索中", BadgeTone.ACTIVE)
            candidateEndpoints.isNotEmpty() -> searchBadge?.updateBadge("已发现 ${candidateEndpoints.size} 台", BadgeTone.SUCCESS)
            hasSearched -> searchBadge?.updateBadge("未发现", BadgeTone.WARNING)
            else -> searchBadge?.updateBadge("未搜索", BadgeTone.NEUTRAL)
        }
        resultsTitle?.text = "发现的设备（${candidateEndpoints.size}）"
        subnetInfo?.text = "当前网段：$subnetSummaryText"
        subnetInfo?.visibility = if (localDestination) View.GONE else View.VISIBLE
        progress?.setVisibilityAnimated(isBusy, supportingInstallSection)
        cancel?.setVisibilityAnimated(isBusy, supportingInstallSection)
    }

    override fun cancel() {
        if (isSearching) {
            stopDiscovery("操作已取消")
            return
        }
        val cancelRemoteAdbOperation = !localDestination &&
            (installJob?.isActive == true || adbJob?.isActive == true)
        if (cancelRemoteAdbOperation) {
            isBusy = true
            statusText = "正在关闭 ADB 连接并等待操作停止…"
            updateControls()
            val installToCancel = installJob
            val adbToCancel = adbJob
            AdbUpdateCancellation.cancel(
                AdbUpdateCancellationPort { adbInstaller.cancelOperationAndAwait() }
            ) {
                activity.runOnUiThread {
                    if (!disposed) {
                        installToCancel?.cancel(CancellationException("用户取消操作"))
                        adbToCancel?.cancel(CancellationException("用户取消操作"))
                        installJob = null
                        adbJob = null
                        isBusy = false
                        statusText = "操作已取消"
                        updateControls()
                    }
                }
            }
            return
        }
        installJob?.cancel(CancellationException("用户取消操作"))
        adbJob?.cancel(CancellationException("用户取消无线搜索"))
        isBusy = false
        statusText = "操作已取消"
        updateControls()
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener) }
        cancel()
        pairingDialog?.dismiss()
        runCatching { adbInstaller.close() }
        scope.cancel()
    }
}
