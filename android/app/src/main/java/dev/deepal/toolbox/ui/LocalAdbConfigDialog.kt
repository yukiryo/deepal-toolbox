package dev.deepal.toolbox.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.adb.LocalAdbPolicy
import dev.deepal.toolbox.adb.LocalAdbRuntime
import dev.deepal.toolbox.adb.LocalAdbSettings
import dev.deepal.toolbox.adb.LocalAdbStatus
import dev.deepal.toolbox.adb.LocalAdbTransportKind
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * 全局共用的「本机 ADB 与无线调试」配置弹窗：
 * 1. 默认优先连接本机直连端口（深蓝 L06 默认 5555，支持自定义）；
 * 2. 直连不可用时，可选扫描、配对并连接系统「无线调试」（_adb-tls-pairing/_adb-tls-connect）。
 */
object LocalAdbConfigDialog {
    private const val MODULE = "local_adb"
    private const val DIALOG_MAX_WIDTH_DP = 560f
    private var activeDialog: AlertDialog? = null
    private var activeJob: Job? = null

    fun dismissIfShowing() {
        activeJob?.cancel()
        activeJob = null
        val dialog = activeDialog
        activeDialog = null
        if (dialog != null && dialog.isShowing) {
            runCatching { dialog.dismiss() }
        }
    }

    fun show(
        activity: MainActivity,
        uiContext: Context = activity.uiContext,
        onStatusChanged: (LocalAdbStatus) -> Unit = {}
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (activeDialog?.isShowing == true) return

        val app = activity.applicationContext
        val context = uiContext
        val dm = context.resources.displayMetrics
        val density = if (dm.density > 0f) dm.density else 1f
        val maxScrollHeightPx = ((dm.heightPixels / density) * 0.62f * density).toInt().coerceAtLeast(context.dp(220f))

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(24f)
            setPadding(pad, pad, pad, pad)
            markMotionRoot()
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            context.text("本机 ADB 与无线调试", TextStyles.HeadlineSmall, TextTone.PRIMARY),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val statusBadge = context.statusBadge("检测中", BadgeTone.NEUTRAL)
        headerRow.addView(
            statusBadge,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(10f)
            }
        )
        root.addView(
            headerRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val statusSummary = context.text(
            "正在检查本机 ADB 连接状态…",
            TextStyles.BodyMedium,
            TextTone.SECONDARY
        ).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(
            statusSummary,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(6f)
            }
        )

        val progressBar = context.progress(indeterminate = true).apply {
            visibility = View.GONE
        }
        root.addView(
            progressBar,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(10f)
            }
        )

        val bodyColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 区块 1：直连端口（默认 L06 5555）
        val directInner = context.cardColumn().apply {
            val p = context.dp(14f)
            setPadding(p, context.dp(12f), p, context.dp(12f))
        }
        directInner.addView(context.text("直连模式（默认 5555，L06 车机推荐）", TextStyles.TitleSmall, TextTone.PRIMARY))
        context.addSpace(directInner, 4)
        directInner.addView(
            context.text(
                "所有需要高权限的工具都会优先连接这个本机端口；留空则恢复默认 5555。",
                TextStyles.BodySmall,
                TextTone.SECONDARY
            )
        )
        val initialPort = LocalAdbSettings.getPort(app).toString()
        val directPortInput = context.input(
            directInner,
            "本机直连端口（默认 5555）",
            initialPort,
            InputType.TYPE_CLASS_NUMBER
        ) {}
        val directSaveButton = context.button("保存端口并检测", style = ButtonStyle.TONAL) {}
        directInner.addView(
            directSaveButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(4f)
            }
        )
        bodyColumn.addView(
            context.card(directInner, CardStyle.OUTLINED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(bodyColumn, 12)

        // 区块 2：本机无线调试备选（可选）
        val wirelessInner = context.cardColumn().apply {
            val p = context.dp(14f)
            setPadding(p, context.dp(12f), p, context.dp(12f))
        }
        wirelessInner.addView(context.text("无线调试备选（5555 不可用时使用）", TextStyles.TitleSmall, TextTone.PRIMARY))
        context.addSpace(wirelessInner, 4)
        wirelessInner.addView(
            context.text(
                "若设备未开放 5555，可在系统「开发者选项 → 无线调试」开启开关；配对成功后即可作为备选通道。",
                TextStyles.BodySmall,
                TextTone.SECONDARY
            )
        )
        context.addSpace(wirelessInner, 8)

        val quickRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val devSettingsButton = context.button("开发者选项", style = ButtonStyle.OUTLINED) {
            openDeveloperOptions(activity)
        }
        val scanWirelessButton = context.button("扫描本机端口", style = ButtonStyle.TONAL) {}
        quickRow.addView(
            devSettingsButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8f)
            }
        )
        quickRow.addView(
            scanWirelessButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        wirelessInner.addView(
            quickRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        context.addSpace(wirelessInner, 8)
        val scanResultHint = context.text(
            "首次使用先点「扫描本机端口」或手动填入设备「使用配对码配对设备」中的端口与配对码。",
            TextStyles.BodySmall,
            TextTone.SECONDARY
        )
        wirelessInner.addView(scanResultHint)

        val pairPortInput = context.input(
            wirelessInner,
            "无线配对端口（如 37123）",
            "",
            InputType.TYPE_CLASS_NUMBER
        ) {}
        val pairCodeInput = context.input(
            wirelessInner,
            "6 位数字配对码",
            "",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        ) {}.apply {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val pairButton = context.button("配对本机无线调试", style = ButtonStyle.TONAL) {}
        wirelessInner.addView(
            pairButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(2f)
            }
        )

        context.addDivider(wirelessInner, verticalMarginDp = 10)
        val savedConnectPort = LocalAdbSettings.getWirelessConnectPort(app).takeIf { it > 0 }?.toString().orEmpty()
        val connectPortInput = context.input(
            wirelessInner,
            "无线连接端口（无线调试主页面显示的端口）",
            savedConnectPort,
            InputType.TYPE_CLASS_NUMBER
        ) {}
        val connectWirelessButton = context.button("连接无线调试", style = ButtonStyle.FILLED) {}
        wirelessInner.addView(
            connectWirelessButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(2f)
            }
        )

        bodyColumn.addView(
            context.card(wirelessInner, CardStyle.OUTLINED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val bodyScroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cappedSpec = MeasureSpec.makeMeasureSpec(maxScrollHeightPx, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, cappedSpec)
            }
        }.apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            addView(
                bodyColumn,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            )
        }
        root.addView(
            bodyScroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(14f)
                bottomMargin = context.dp(14f)
            }
        )

        val footerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val recheckButton = context.button("重新检测", style = ButtonStyle.OUTLINED) {}
        val closeButton = context.button("关闭", style = ButtonStyle.TEXT) {}
        footerRow.addView(recheckButton)
        footerRow.addView(
            closeButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(8f)
            }
        )
        root.addView(
            footerRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        var dialogRef: AlertDialog? = null
        var busy = false

        fun setBusy(nextBusy: Boolean) {
            busy = nextBusy
            progressBar.visibility = if (nextBusy) View.VISIBLE else View.GONE
            directSaveButton.isEnabled = !nextBusy
            scanWirelessButton.isEnabled = !nextBusy
            pairButton.isEnabled = !nextBusy
            connectWirelessButton.isEnabled = !nextBusy
            recheckButton.isEnabled = !nextBusy
            devSettingsButton.isEnabled = !nextBusy
        }

        fun renderStatus(status: LocalAdbStatus) {
            val (label, tone) = when {
                status.ready && status.transport == LocalAdbTransportKind.DIRECT_5555 ->
                    "直连已就绪" to BadgeTone.SUCCESS
                status.ready && status.transport == LocalAdbTransportKind.WIRELESS_DEBUG ->
                    "无线已就绪" to BadgeTone.SUCCESS
                else ->
                    "未就绪" to BadgeTone.WARNING
            }
            statusBadge.updateBadge(label, tone)
            statusSummary.setTextAnimated(status.message)
            onStatusChanged(status)
        }

        fun runTask(taskName: String, action: suspend () -> Unit) {
            if (busy || dialogRef?.isShowing != true) return
            setBusy(true)
            activeJob = activity.lifecycleScope.launch {
                try {
                    action()
                } catch (_: CancellationException) {
                } catch (error: Throwable) {
                    val msg = error.message?.takeIf { it.isNotBlank() } ?: "${taskName}失败"
                    statusSummary.setTextAnimated(msg)
                    statusBadge.updateBadge("未完成", BadgeTone.WARNING)
                } finally {
                    if (dialogRef?.isShowing == true) {
                        setBusy(false)
                    }
                }
            }
        }

        fun probeNow(forceWirelessDiscovery: Boolean) {
            runTask("检测本机 ADB") {
                statusBadge.updateBadge("检测中", BadgeTone.ACTIVE)
                val status = withContext(Dispatchers.IO) {
                    LocalAdbRuntime.probe(app, forceWirelessDiscovery = forceWirelessDiscovery)
                }
                if (dialogRef?.isShowing == true) renderStatus(status)
            }
        }

        directSaveButton.setOnClickListener {
            val portLayout = directPortInput.parent?.parent as? TextInputLayout
            val raw = directPortInput.text?.toString().orEmpty()
            val normalized = LocalAdbPolicy.normalizePort(raw)
            if (normalized == null) {
                portLayout?.error = "端口应在 1–65535 之间"
                return@setOnClickListener
            }
            portLayout?.error = null
            directPortInput.setText(normalized.toString())
            LocalAdbSettings.setPort(app, normalized)
            LocalAdbRuntime.invalidateWirelessCache()
            ToolboxDiagnostics.event(MODULE, "config_port", DiagnosticResult.SUCCESS, "修改全局本机 ADB 直连端口=$normalized")
            probeNow(forceWirelessDiscovery = false)
        }

        scanWirelessButton.setOnClickListener {
            runTask("扫描本机无线调试") {
                statusBadge.updateBadge("扫描中", BadgeTone.ACTIVE)
                scanResultHint.setTextAnimated("正在扫描本机无线调试端口（约 2.5 秒）…")
                val found = withContext(Dispatchers.IO) {
                    LocalAdbRuntime.discoverLocalWirelessServices(app, timeoutMs = 2_600L)
                }
                if (dialogRef?.isShowing != true) return@runTask
                val firstPair = found.pairingEndpoints.firstOrNull()
                val firstConnect = found.connectEndpoints.firstOrNull()
                if (firstPair != null) {
                    pairPortInput.setText(firstPair.port.toString())
                }
                if (firstConnect != null) {
                    connectPortInput.setText(firstConnect.port.toString())
                }
                scanResultHint.setTextAnimated(
                    when {
                        firstPair != null && firstConnect != null ->
                            "已发现配对端口 ${firstPair.port} 与连接端口 ${firstConnect.port}，可直接配对或连接。"
                        firstPair != null ->
                            "已发现配对端口 ${firstPair.port}，请输入 6 位配对码后点击「配对本机无线调试」。"
                        firstConnect != null ->
                            "已发现连接端口 ${firstConnect.port}。若已配对可直接连接；首次使用请先点系统的「使用配对码配对设备」。"
                        else ->
                            "未扫描到本机无线调试端口。请确认已在系统「开发者选项 → 无线调试」打开开关后重试。"
                    }
                )
                statusBadge.updateBadge(
                    if (firstConnect != null || firstPair != null) "已扫描" else "未发现",
                    if (firstConnect != null || firstPair != null) BadgeTone.ACTIVE else BadgeTone.WARNING
                )
            }
        }

        pairButton.setOnClickListener {
            val portLayout = pairPortInput.parent?.parent as? TextInputLayout
            val codeLayout = pairCodeInput.parent?.parent as? TextInputLayout
            val port = pairPortInput.text?.toString()?.trim()?.toIntOrNull()
            if (port == null || port !in 1..65535) {
                portLayout?.error = "请填写 1–65535 的配对端口"
                return@setOnClickListener
            }
            portLayout?.error = null
            val rawCode = pairCodeInput.text?.toString()?.trim().orEmpty()
            if (!rawCode.matches(Regex("\\d{6}"))) {
                codeLayout?.error = "请输入 6 位数字配对码"
                return@setOnClickListener
            }
            codeLayout?.error = null
            val codeChars = rawCode.toCharArray()
            pairCodeInput.text?.clear()
            runTask("配对本机无线调试") {
                try {
                    statusBadge.updateBadge("配对中", BadgeTone.ACTIVE)
                    val pairResult = withContext(Dispatchers.IO) {
                        LocalAdbRuntime.pairLocalWireless(app, port, codeChars)
                    }
                    if (dialogRef?.isShowing != true) return@runTask
                    pairResult.fold(
                        onSuccess = { msg ->
                            scanResultHint.setTextAnimated(msg)
                            val updatedPort = LocalAdbSettings.getWirelessConnectPort(app)
                            if (updatedPort > 0) connectPortInput.setText(updatedPort.toString())
                            val status = withContext(Dispatchers.IO) {
                                LocalAdbRuntime.probe(app, forceWirelessDiscovery = false)
                            }
                            if (dialogRef?.isShowing == true) renderStatus(status)
                        },
                        onFailure = { error ->
                            val msg = error.message ?: "无线配对失败"
                            scanResultHint.setTextAnimated(msg)
                            statusBadge.updateBadge("配对失败", BadgeTone.WARNING)
                        }
                    )
                } finally {
                    codeChars.fill('\u0000')
                }
            }
        }

        connectWirelessButton.setOnClickListener {
            val portLayout = connectPortInput.parent?.parent as? TextInputLayout
            val port = connectPortInput.text?.toString()?.trim()?.toIntOrNull()
            if (port == null || port !in 1..65535) {
                portLayout?.error = "请填写无线调试界面显示的连接端口"
                return@setOnClickListener
            }
            portLayout?.error = null
            runTask("连接本机无线调试") {
                statusBadge.updateBadge("连接中", BadgeTone.ACTIVE)
                val res = withContext(Dispatchers.IO) {
                    LocalAdbRuntime.connectLocalWireless(app, port)
                }
                if (dialogRef?.isShowing != true) return@runTask
                res.fold(
                    onSuccess = { status ->
                        scanResultHint.setTextAnimated("已连上本机无线调试端口 $port。")
                        renderStatus(status)
                    },
                    onFailure = { error ->
                        val msg = error.message ?: "连接本机无线调试失败"
                        scanResultHint.setTextAnimated(msg)
                        statusBadge.updateBadge("连接失败", BadgeTone.WARNING)
                    }
                )
            }
        }

        recheckButton.setOnClickListener {
            probeNow(forceWirelessDiscovery = true)
        }
        closeButton.setOnClickListener {
            activeJob?.cancel()
            dialogRef?.dismiss()
        }

        val built = MaterialAlertDialogBuilder(context)
            .setView(root)
            .setOnDismissListener {
                activeJob?.cancel()
                activeJob = null
                pairCodeInput.text?.clear()
                if (activeDialog === dialogRef) activeDialog = null
            }
            .create()
        dialogRef = built
        activeDialog = built
        built.show()
        activity.fitDialogWindow(built, maxWidthDp = DIALOG_MAX_WIDTH_DP)

        ToolboxDiagnostics.event(MODULE, "config_dialog", DiagnosticResult.SUCCESS, "打开本机 ADB 与无线调试配置弹窗")
        probeNow(forceWirelessDiscovery = false)
    }

    private fun openDeveloperOptions(activity: MainActivity) {
        runCatching {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            ToolboxDiagnostics.event(MODULE, "open_dev_settings", DiagnosticResult.SUCCESS, "打开开发者选项")
        }.recoverCatching {
            activity.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            ToolboxDiagnostics.event(MODULE, "open_dev_settings", DiagnosticResult.SUCCESS, "回退打开系统设置")
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "open_dev_settings", "打开系统设置失败", error)
            activity.showError("无法直接打开系统设置，请手动前往系统「设置 → 开发者选项」。")
        }
    }
}
