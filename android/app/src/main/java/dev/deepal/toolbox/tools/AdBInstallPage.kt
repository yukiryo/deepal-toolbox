package dev.deepal.toolbox.tools

import android.content.Context
import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.adb.AdbGateway
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.shizuku.ShizukuGateway
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.addPanel
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.checkBox
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.diagnosticMessage
import dev.deepal.toolbox.ui.input
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import dev.deepal.toolbox.ui.progress
import dev.deepal.toolbox.ui.radioButton
import dev.deepal.toolbox.ui.radioGroup
import dev.deepal.toolbox.ui.scroll
import dev.deepal.toolbox.ui.spinner
import dev.deepal.toolbox.ui.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AdBInstallPage(
    private val activity: MainActivity,
    initialApk: Uri? = null,
    initialName: String? = null
) : ToolPage {
    override var isBusy: Boolean = false
        private set
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var installJob: Job? = null
    private var disposed = false
    private var selectedApk: Uri? = null
    private var localDestination = true
    private var modeCompatible = false
    private var showNetworkResults = false
    private var statusText = "选择 APK，确认安装目标后开始安装。"
    private var fileText = "尚未选择 APK"
    private var host = ""
    private var connectionPort = "5555"
    private var pairingHost = ""
    private var pairingPort = ""
    private var passwordVisible = false
    private var applyFlag = true
    private var shizukuInfo: MaterialTextView? = null
    private var fileInfo: MaterialTextView? = null
    private var connectionInfo: MaterialTextView? = null
    private var status: MaterialTextView? = null
    private var resultsTitle: MaterialTextView? = null
    private var addressHint: MaterialTextView? = null
    private var choose: MaterialButton? = null
    private var install: MaterialButton? = null
    private var cancel: MaterialButton? = null
    private var authorizeShizuku: MaterialButton? = null
    private var progress: LinearProgressIndicator? = null
    private var targetCard: MaterialCardView? = null
    private var networkSection: LinearLayout? = null
    private var wirelessRows: LinearLayout? = null
    private var networkRows: LinearLayout? = null
    private var subnetPicker: android.widget.Spinner? = null
    private var l06Options: LinearLayout? = null
    private var hostInput: TextInputEditText? = null
    private var connectionPortInput: TextInputEditText? = null
    private var pairingHostInput: TextInputEditText? = null
    private var pairingPortInput: TextInputEditText? = null
    private var passwordInput: TextInputEditText? = null
    private var flag: MaterialCheckBox? = null
    private var destinationPicker: android.widget.RadioGroup? = null
    private var localRadio: MaterialRadioButton? = null
    private var adbRadio: MaterialRadioButton? = null
    private var modePicker: android.widget.RadioGroup? = null

    init {
        if (initialApk != null) {
            selectedApk = initialApk
            fileText = "来自APK修改\n${initialName ?: "修改版.apk"}"
            statusText = "修改后的 APK 已准备好。请确认安装目标，再点击安装。"
        }
        refreshLayout()
    }

    override fun refreshLayout() {
        if (disposed) return
        val context = activity.uiContext
        val column = context.column()
        column.addView(context.text("安装 APK", TextStyles.HeadlineMedium))
        context.addSpace(column, 8)
        column.addView(context.text("使用 Shizuku 安装到本机，或通过 ADB 安装到其他设备。", TextStyles.BodyLarge))
        context.addSpace(column, 20)

        val destinationContent = context.column(20)
        destinationContent.addView(context.text("安装到", TextStyles.TitleLarge))
        destinationPicker = context.radioGroup(activity.wideLayout)
        localRadio = context.radioButton("本机（Shizuku）")
        adbRadio = context.radioButton("其他设备（ADB）")
        destinationPicker?.addView(localRadio)
        destinationPicker?.addView(adbRadio)
        destinationPicker?.check(if (localDestination) localRadio!!.id else adbRadio!!.id)
        destinationPicker?.setOnCheckedChangeListener { _, checkedId ->
            localDestination = checkedId == localRadio!!.id
            statusText = if (localDestination) "安装目标：本机。选择 APK 后点击“安装到本机”。" else "安装目标：ADB 设备。请确认设备地址和连接端口。"
            updateControls()
        }
        destinationContent.addView(destinationPicker)
        shizukuInfo = context.text("正在检查 Shizuku 权限…", TextStyles.BodyLarge).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        destinationContent.addView(shizukuInfo)
        context.addSpace(destinationContent, 8)
        authorizeShizuku = context.button("授权 Shizuku", outlined = true) { authorizeShizuku() }
        destinationContent.addView(authorizeShizuku, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        column.addView(context.card(destinationContent), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(column, 20)

        val panels = LinearLayout(context).apply { orientation = if (activity.wideLayout) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        val target = context.column(20)
        target.addView(context.text("连接设备", TextStyles.TitleLarge))
        context.addSpace(target, 12)
        val searchButtons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val discover = context.button("无线调试", outlined = true) { showMissingAdb("无线调试搜索") }
        val scan = context.button("局域网设备", outlined = true) { showMissingAdb("局域网设备搜索") }
        searchButtons.addView(discover, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8f) })
        searchButtons.addView(scan, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        target.addView(searchButtons)
        context.addSpace(target, 12)
        hostInput = context.input(target, "设备 IP（IPv4 / IPv6）", host, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) { host = it.trim() }
        connectionPortInput = context.input(target, "连接端口", connectionPort, InputType.TYPE_CLASS_NUMBER) { connectionPort = it.trim() }
        addressHint = context.text("IPv6 本地地址请保留 % 后的网卡编号，例如 fe80::1%7。从列表选择会自动保留。", TextStyles.BodyMedium)
        target.addView(addressHint)
        modePicker = context.radioGroup(activity.wideLayout)
        val standard = context.radioButton("标准 ADB")
        val compatible = context.radioButton("L06 兼容")
        modePicker?.addView(standard)
        modePicker?.addView(compatible)
        modePicker?.check(standard.id)
        modePicker?.setOnCheckedChangeListener { _, checkedId -> modeCompatible = checkedId == compatible.id; updateControls() }
        target.addView(modePicker)
        val connectionButtons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val connect = context.button("连接设备") { showMissingAdb("连接设备") }
        val disconnect = context.button("断开", outlined = true) { showMissingAdb("断开连接") }
        connectionButtons.addView(connect, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8f) })
        connectionButtons.addView(disconnect, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        target.addView(connectionButtons)
        context.addSpace(target, 12)
        connectionInfo = context.text("", TextStyles.BodyLarge).apply { setTextIsSelectable(true) }
        target.addView(connectionInfo)
        context.addSpace(target, 20)
        target.addView(context.text("首次无线配对", TextStyles.TitleMedium))
        context.addSpace(target, 6)
        target.addView(context.text("标准 ADB 首次无线连接时，在设备上打开“使用配对码配对设备”。配对端口与连接端口不同。", TextStyles.BodyMedium))
        context.addSpace(target, 8)
        pairingHostInput = context.input(target, "配对设备 IP（IPv4 / IPv6）", pairingHost, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) { pairingHost = it.trim() }
        pairingPortInput = context.input(target, "配对端口", pairingPort, InputType.TYPE_CLASS_NUMBER) { pairingPort = it.trim() }
        target.addView(context.button("输入配对码", outlined = true) { showMissingAdb("无线配对") }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        targetCard = context.addPanel(panels, target, activity.wideLayout, true)

        val packageColumn = context.column(20)
        packageColumn.addView(context.text("安装 APK", TextStyles.TitleLarge))
        context.addSpace(packageColumn, 12)
        choose = context.button("选择 APK", outlined = true) { chooseApk() }
        packageColumn.addView(choose, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(packageColumn, 12)
        fileInfo = context.text(fileText, TextStyles.BodyLarge).apply { setTextIsSelectable(true) }
        packageColumn.addView(fileInfo)
        l06Options = context.column(0)
        l06Options?.let { options ->
            context.addSpace(options, 12)
            passwordInput = context.input(options, "L06 密码（可选，仅本次使用）", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) { }
            flag = context.checkBox("写入 L06 安装标记", applyFlag) { applyFlag = it }
            options.addView(flag)
            options.addView(context.text("启用后会先执行 setprop vecentek.model 1，再安装应用。标准 ADB 不使用此标记。", TextStyles.BodyMedium))
        }
        packageColumn.addView(l06Options)
        context.addSpace(packageColumn, 16)
        install = context.button("安装到本机") { installApk() }
        packageColumn.addView(install, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(packageColumn, 14)
        status = context.text(statusText, TextStyles.BodyLarge).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        packageColumn.addView(status)
        context.addSpace(packageColumn, 12)
        progress = context.progress()
        packageColumn.addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(packageColumn, 10)
        cancel = context.button("取消操作", outlined = true) { cancel() }
        packageColumn.addView(cancel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(packageColumn, 8)
        packageColumn.addView(context.text("取消会停止工具箱等待；设备若已开始安装，可能仍会继续。请在设备上确认最终结果。", TextStyles.BodyMedium))
        context.addPanel(panels, packageColumn, activity.wideLayout, false)
        column.addView(panels, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        networkSection = context.column(0)
        networkSection?.let { section ->
            context.addSpace(section, 24)
            resultsTitle = context.text("无线调试服务（0）", TextStyles.TitleLarge)
            section.addView(resultsTitle)
            context.addSpace(section, 8)
            section.addView(context.text("搜索结果需要手动选择。在线不等于已开启 ADB；未发现调试服务也可能是网络阻止了自动发现。", TextStyles.BodyMedium))
            subnetPicker = context.spinner()
            subnetPicker?.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, arrayOf("当前没有可用局域网"))
            section.addView(subnetPicker, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            wirelessRows = context.column(0)
            networkRows = context.column(0)
            wirelessRows?.addView(context.text("尚无调试服务。点击“无线调试”开始搜索。", TextStyles.BodyLarge))
            networkRows?.addView(context.text("尚无在线设备。请选择当前网段，再搜索局域网设备。", TextStyles.BodyLarge))
            section.addView(wirelessRows, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            section.addView(networkRows, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        column.addView(networkSection, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        view = context.scroll(column)
        updateControls()
    }

    private fun chooseApk() {
        logAction("installer", "select", "打开 APK 选择器")
        activity.chooseApk { uri ->
            selectedApk = uri
            fileText = if (uri == null) "尚未选择 APK" else displayName(uri)
            statusText = if (uri == null) "已取消选择，可继续处理当前 APK。" else "已选择安装包。请先核对来源，再开始安装。"
            updateControls()
        }
    }

    private fun displayName(uri: Uri): String = runCatching {
        activity.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "安装包.apk"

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
            showMissingAdb("远程安装")
            return
        }
        isBusy = true
        statusText = "正在准备安装…"
        updateControls()
        installJob = scope.launch {
            val result = withContext(Dispatchers.IO) { ApkInstaller.install(activity, apk, preferShizuku = true) }
            logResult("installer", "install", "安装到本机", result)
            isBusy = false
            statusText = diagnosticMessage(result, "安装流程已启动")
            updateControls()
        }
    }

    private fun showMissingAdb(action: String) {
        logAction("adb", "capability", "$action：当前原生版尚未接入远程 ADB 能力", DiagnosticResult.FAILURE)
        statusText = "$action 尚未接入；请使用本机安装或系统安装界面。"
        updateControls()
    }

    private fun updateControls() {
        if (disposed) return
        val shizuku = ShizukuGateway.state(activity)
        val adb = AdbGateway.state(activity)
        shizukuInfo?.text = when {
            !shizuku.installed -> "未检测到 Shizuku。可安装并启动它，或继续使用 ADB。"
            !shizuku.running -> "Shizuku 服务未启动。启动后返回本页即可重新检查。"
            !shizuku.granted -> "Shizuku 未授权。授权后可直接安装到本机，也可继续使用 ADB。"
            else -> shizuku.message
        }
        authorizeShizuku?.text = if (shizuku.running) "授权 Shizuku" else "检查 Shizuku"
        targetCard?.visibility = if (localDestination) View.GONE else View.VISIBLE
        networkSection?.visibility = if (localDestination) View.GONE else View.VISIBLE
        l06Options?.visibility = if (!localDestination && modeCompatible) View.VISIBLE else View.GONE
        choose?.text = if (selectedApk == null) "选择 APK" else "更换 APK"
        fileInfo?.text = fileText
        connectionInfo?.text = adb.message
        status?.text = statusText
        install?.text = if (localDestination) "安装到本机" else "连接并安装"
        install?.isEnabled = !isBusy && selectedApk != null
        progress?.visibility = if (isBusy) View.VISIBLE else View.GONE
        cancel?.visibility = if (isBusy) View.VISIBLE else View.GONE
        resultsTitle?.text = if (showNetworkResults) "局域网设备（0）" else "无线调试服务（0）"
        subnetPicker?.visibility = if (showNetworkResults) View.VISIBLE else View.GONE
        wirelessRows?.visibility = if (showNetworkResults) View.GONE else View.VISIBLE
        networkRows?.visibility = if (showNetworkResults) View.VISIBLE else View.GONE
    }

    override fun cancel() {
        installJob?.cancel(CancellationException("用户取消操作"))
        isBusy = false
        statusText = "正在取消等待…设备端已开始的安装可能继续。"
        updateControls()
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        cancel()
        scope.cancel()
    }

    private companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
