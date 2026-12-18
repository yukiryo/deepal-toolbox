package dev.deepal.toolbox.update

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.text.InputType
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.UPDATE_INSTALL_HANDOFF_GUIDANCE
import dev.deepal.toolbox.adb.AdbVerificationRejectedException
import dev.deepal.toolbox.adb.AdbVerificationRequiredException
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.installer.SystemInstallerUnavailableException
import dev.deepal.toolbox.installer.UpdateInstallPolicy
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.MarkdownRenderer
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.cappedScroll
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.cardColumn
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.input
import dev.deepal.toolbox.ui.markMotionRoot
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setTextImmediate
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DecimalFormat
import kotlin.math.min

object UpdateDialog {
    private var activeDialog: AlertDialog? = null

    fun show(
        activity: AppCompatActivity,
        release: ReleaseInfo,
        uiContext: Context = activity,
        onDismiss: () -> Unit = {}
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (activeDialog?.isShowing == true) return
        val context = uiContext
        var downloadJob: Job? = null
        var dialog: AlertDialog? = null
        var passwordDialog: AlertDialog? = null
        var downloadedApkFile: File? = null
        var installing = false

        val dm = context.resources.displayMetrics
        val density = if (dm.density > 0f) dm.density else 1f
        val viewportHeightDp = dm.heightPixels / density
        val maxDialogHeightDp = viewportHeightDp * 0.8f
        val root = CappedDialogLayout(context, maxDialogHeightDp).apply {
            orientation = LinearLayout.VERTICAL
            val padding = context.dp(24f)
            setPadding(padding, padding, padding, padding)
            markMotionRoot()
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            context.text("发现新版本", TextStyles.HeadlineSmall, TextTone.PRIMARY),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        headerRow.addView(
            context.statusBadge("v${BuildConfig.VERSION_NAME} → v${release.versionName}", BadgeTone.ACTIVE),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.addView(headerRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val sizeSuffix = if (release.assetSize > 0L) " · ${formatSize(release.assetSize)}" else ""
        val releaseSubtitle = context.text(
            "${release.title.ifEmpty { "深蓝L06工具箱新版本发布" }}$sizeSuffix",
            TextStyles.BodyMedium,
            TextTone.SECONDARY
        )
        root.addView(
            releaseSubtitle,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(6f)
            }
        )

        val cachedAdb = PrivilegeRuntime.cachedState(activity.applicationContext)
        val channelHint = context.text(
            UpdateInstallPolicy.dialogChannelHint(
                backend = cachedAdb.backend,
                ready = cachedAdb.ready,
                statusMessage = cachedAdb.message
            ),
            TextStyles.BodySmall,
            TextTone.SECONDARY
        )
        root.addView(
            channelHint,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(4f)
            }
        )

        val pad = context.dp(16f)
        val scrollbarInset = context.dp(6f)
        val bodyView = context.text(
            "暂无更新说明",
            TextStyles.BodyMedium,
            TextTone.PRIMARY
        ).apply {
            movementMethod = LinkMovementMethod.getInstance()
            linksClickable = true
            highlightColor = Color.TRANSPARENT
            setPaddingRelative(pad, 0, pad - scrollbarInset, 0)
        }
        val notesScroll = object : ScrollView(context) {
            fun awakenScrollIndicator() {
                awakenScrollBars()
            }
        }.apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
            clipToPadding = false
            setPaddingRelative(0, pad, scrollbarInset, pad)
            addView(
                bodyView,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            )
        }
        val notesCard = context.card(notesScroll, CardStyle.FILLED)
        notesScroll.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        root.addView(
            notesCard,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(16f)
                bottomMargin = context.dp(16f)
            }
        )
        root.scrollContent = notesCard

        val progressLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val progressBar = LinearProgressIndicator(context).apply {
            trackCornerRadius = context.dp(4f)
            isIndeterminate = true
        }
        val progressText = context.text("准备连接下载节点…", TextStyles.BodySmall, TextTone.SECONDARY)
        val rawBody = release.body.trim()
        if (rawBody.isNotEmpty()) {
            val renderedBody = runCatching {
                MarkdownRenderer.render(context, rawBody) { url ->
                    val parsed = Uri.parse(url)
                    val host = parsed.host.orEmpty().ifBlank { "unknown" }
                    runCatching {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, parsed))
                        ToolboxDiagnostics.event(
                            "update",
                            "open_release_link",
                            DiagnosticResult.SUCCESS,
                            "更新弹窗点击链接；目标域名=$host"
                        )
                    }.onFailure { err ->
                        ToolboxDiagnostics.eventChain(
                            "update",
                            "open_release_link",
                            "更新弹窗打开链接失败；目标域名=$host",
                            err
                        )
                        progressLayout.setVisibilityAnimated(true, root)
                        progressBar.visibility = View.GONE
                        progressText.setTextAnimated("此设备未安装可用浏览器")
                    }
                }
            }.onSuccess {
                ToolboxDiagnostics.event(
                    "update",
                    "render_release_notes",
                    DiagnosticResult.SUCCESS,
                    "更新说明 Markdown 渲染完成；长度=${rawBody.length}"
                )
            }.onFailure { err ->
                ToolboxDiagnostics.eventChain(
                    "update",
                    "render_release_notes",
                    "更新说明 Markdown 渲染失败，已回退纯文本",
                    err
                )
            }.getOrElse { rawBody }
            bodyView.text = renderedBody
        }
        val openInstallerButton = context.button("前往「安装 APK」页", style = ButtonStyle.TONAL) {
            val cachedFile = downloadedApkFile
            val main = activity as? MainActivity
            if (cachedFile != null && main != null) {
                dialog?.dismiss()
                val handoff = main.openInstallFromUpdate(cachedFile, release.versionName)
                handoff.onFailure {
                    main.showMessage(UPDATE_INSTALL_HANDOFF_GUIDANCE)
                }
            }
        }.apply {
            visibility = View.GONE
            minimumHeight = context.dp(48f)
        }
        progressLayout.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        progressLayout.addView(
            progressText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(8f)
            }
        )
        progressLayout.addView(
            openInstallerButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(10f)
            }
        )
        root.addView(
            progressLayout,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(16f)
            }
        )
        val updateProgressText = { message: String ->
            progressText.setTextAnimated(message)
        }

        val secondaryRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val ignoreButton = context.button("不再提示", style = ButtonStyle.TEXT) {
            UpdatePreferences.setIgnoredVersion(activity, release.versionName)
            ToolboxDiagnostics.event("update", "ignore", DiagnosticResult.SUCCESS, "用户忽略版本 v${release.versionName}")
            dialog?.dismiss()
            (activity as? MainActivity)?.showMessage("已忽略版本 v${release.versionName}")
        }.apply {
            minimumHeight = context.dp(48f)
            setPadding(context.dp(12f), 0, context.dp(12f), 0)
        }
        val githubButton = context.button("在 GitHub 查看", style = ButtonStyle.TEXT) {
            runCatching {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)))
            }.onFailure { err ->
                ToolboxDiagnostics.eventChain("update", "open_release_page", "打开 GitHub 发布页失败", err)
                progressLayout.setVisibilityAnimated(true, root)
                progressBar.visibility = View.GONE
                progressText.setTextAnimated("此设备未安装可用浏览器")
            }
        }.apply {
            minimumHeight = context.dp(48f)
            setPadding(context.dp(12f), 0, context.dp(12f), 0)
        }
        secondaryRow.addView(ignoreButton)
        secondaryRow.addView(
            githubButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(4f)
            }
        )
        root.addView(
            secondaryRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(8f)
            }
        )

        val primaryRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val cancelButton = context.button("稍后再说", style = ButtonStyle.OUTLINED) {
            if (installing) PrivilegeRuntime.cancelOperations()
            downloadJob?.cancel()
            dialog?.dismiss()
        }.apply { minimumHeight = context.dp(48f) }
        val updateButton = context.button("立即更新", style = ButtonStyle.FILLED) {}.apply {
            minimumHeight = context.dp(48f)
        }

        fun restoreRetryState(message: String, buttonText: String = "重试安装") {
            progressBar.isIndeterminate = false
            progressBar.setProgressCompat(0, true)
            updateProgressText(message)
            dialog?.setCanceledOnTouchOutside(true)
            updateButton.isEnabled = true
            updateButton.text = buttonText
            ignoreButton.isEnabled = true
            githubButton.isEnabled = true
            val refreshedCached = PrivilegeRuntime.cachedState(activity.applicationContext)
            channelHint.setTextAnimated(
                UpdateInstallPolicy.dialogChannelHint(
                    backend = refreshedCached.backend,
                    ready = refreshedCached.ready,
                    statusMessage = refreshedCached.message
                )
            )
            activity.lifecycleScope.launch(Dispatchers.IO) {
                val probed = runCatching { PrivilegeRuntime.state(activity.applicationContext) }.getOrNull() ?: return@launch
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed && dialog?.isShowing == true &&
                        PrivilegeRuntime.selected(activity) == probed.backend) {
                        channelHint.setTextAnimated(
                            UpdateInstallPolicy.dialogChannelHint(
                                backend = probed.backend,
                                ready = probed.ready,
                                statusMessage = probed.message
                            )
                        )
                    }
                }
            }
            if (activity is MainActivity) {
                openInstallerButton.setVisibilityAnimated(true, progressLayout)
            }
        }

        lateinit var startInstallFlow: (apkFile: File, adbVerification: CharArray?) -> Unit

        fun promptAdbPassword(apkFile: File, rejectedManualPassword: Boolean) {
            if (activity.isFinishing || activity.isDestroyed || dialog?.isShowing != true) return
            val builder = MaterialAlertDialogBuilder(context)
            val horizontalPad = resolveDialogPreferredPaddingPx(builder.context)
            val inputContainer = context.cardColumn().apply {
                setPaddingRelative(horizontalPad, context.dp(12f), horizontalPad, context.dp(4f))
            }
            val passwordInput = context.input(
                inputContainer,
                "本机 ADB 调试密码",
                "",
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            ) { }
            val inputLayout = passwordInput.parent?.parent as? TextInputLayout
            val promptView = context.cappedScroll(240f, inputContainer)
            val message = if (rejectedManualPassword) {
                "输入的调试密码未被车机接受，请重新输入；验证通过前不会上传安装包。"
            } else {
                "车机未接受默认调试密码，请输入本机 ADB 自定义调试密码；验证通过前不会上传安装包。"
            }
            val pwdDialog = builder
                .setTitle("需要本机 ADB 调试密码")
                .setMessage(message)
                .setView(promptView)
                .setCancelable(false)
                .setNegativeButton("取消", null)
                .setPositiveButton("继续", null)
                .create()
            passwordDialog = pwdDialog
            pwdDialog.setOnShowListener {
                pwdDialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                    passwordInput.text?.clear()
                    pwdDialog.dismiss()
                    if (passwordDialog === pwdDialog) passwordDialog = null
                    restoreRetryState("已取消调试密码验证，更新包尚未安装")
                }
                pwdDialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                    val raw = passwordInput.text?.toString().orEmpty()
                    if (raw.isEmpty()) {
                        inputLayout?.error = "请输入自定义调试密码"
                        return@setOnClickListener
                    }
                    inputLayout?.error = null
                    val entered = raw.toCharArray()
                    passwordInput.text?.clear()
                    pwdDialog.dismiss()
                    if (passwordDialog === pwdDialog) passwordDialog = null
                    startInstallFlow(apkFile, entered)
                }
            }
            pwdDialog.setOnDismissListener {
                passwordInput.text?.clear()
                if (passwordDialog === pwdDialog) passwordDialog = null
            }
            pwdDialog.show()
            (activity as? MainActivity)?.fitDialogWindow(pwdDialog)
            ToolboxDiagnostics.event(
                "update",
                "local_adb_password_dialog",
                DiagnosticResult.SUCCESS,
                "显示更新本机 ADB 调试密码弹窗；手输被拒=$rejectedManualPassword"
            )
        }

        suspend fun runInstall(apkFile: File, adbVerification: CharArray?) {
            installing = true
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = true
            try {
                val installerState = withContext(Dispatchers.IO) {
                    ApkInstaller.state(activity)
                }
                channelHint.setTextAnimated(
                    UpdateInstallPolicy.dialogChannelHint(
                        backend = installerState.backend,
                        ready = installerState.ready,
                        statusMessage = installerState.message
                    )
                )
                ToolboxDiagnostics.event(
                    "update",
                    "install_route",
                    DiagnosticResult.START,
                    UpdateInstallPolicy.formatRouteLogDetail(installerState.backend, installerState.ready, installerState.message)
                )
                if (adbVerification != null) {
                    updateProgressText("正在使用输入的调试密码连接本机 ADB…")
                } else {
                    updateProgressText(
                        if (installerState.ready) {
                            "下载完成，正在通过${installerState.backend.label}更新…"
                        } else {
                            "下载完成，正在尝试${installerState.backend.label}更新…"
                        }
                    )
                }

                val installResult = UpdateManager.installApk(
                    context = activity,
                    apkFile = apkFile,
                    adbVerification = adbVerification
                ) { stage ->
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed && dialog?.isShowing == true) {
                            progressText.setTextImmediate(stage)
                        }
                    }
                }
                installing = false
                installResult.fold(
                    onSuccess = { outcome ->
                        dialog?.dismiss()
                        (activity as? MainActivity)?.showMessage(
                            UpdateInstallPolicy.formatUpdateCompleteMessage(outcome)
                        )
                    },
                    onFailure = { error ->
                        val main = activity as? MainActivity
                        if (error is AdbVerificationRequiredException || error is AdbVerificationRejectedException) {
                            progressBar.isIndeterminate = false
                            progressBar.setProgressCompat(0, true)
                            updateProgressText("等待输入本机 ADB 自定义调试密码…")
                            promptAdbPassword(apkFile, error is AdbVerificationRejectedException)
                            return@fold
                        }
                        if (error is SystemInstallerUnavailableException && main != null) {
                            dialog?.dismiss()
                            val handoff = main.openInstallFromUpdate(apkFile, release.versionName)
                            if (handoff.isSuccess) {
                                main.showMessage("系统安装界面不可用，已将更新包载入「安装 APK」页")
                            } else {
                                main.showMessage(UPDATE_INSTALL_HANDOFF_GUIDANCE)
                            }
                            return@fold
                        }
                        restoreRetryState("安装未完成：${error.message ?: "未知错误"}")
                    }
                )
            } catch (cancelled: CancellationException) {
                val wasInstalling = installing
                installing = false
                if (wasInstalling) {
                    (activity as? MainActivity)?.showMessage("已取消等待；若安装已提交，系统可能仍在后台完成")
                }
                throw cancelled
            } catch (error: Throwable) {
                // 预检（ApkInstaller.state）与安装调用可能抛出未经 Result 包装的异常，
                // 例如执行方式初始化失败、恢复记录不可读、无线 ADB 探测失败。
                // 这里必须兜住，否则会变成未捕获协程异常直接把应用崩掉。
                installing = false
                ToolboxDiagnostics.event(
                    "update",
                    "install",
                    DiagnosticResult.FAILURE,
                    "stage=uncaught source=runInstall",
                    error
                )
                if (!activity.isFinishing && !activity.isDestroyed) {
                    restoreRetryState("安装未完成。可重试，或前往 GitHub 下载安装包手动安装。")
                }
            }
        }

        startInstallFlow = { apkFile, adbVerification ->
            openInstallerButton.visibility = View.GONE
            progressLayout.setVisibilityAnimated(true, root)
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = true
            updateButton.isEnabled = false
            ignoreButton.isEnabled = false
            githubButton.isEnabled = false
            dialog?.setCanceledOnTouchOutside(false)
            downloadJob = activity.lifecycleScope.launch {
                runInstall(apkFile, adbVerification)
            }
        }

        updateButton.setOnClickListener {
            openInstallerButton.visibility = View.GONE
            progressLayout.setVisibilityAnimated(true, root)
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = true
            updateButton.isEnabled = false
            ignoreButton.isEnabled = false
            githubButton.isEnabled = false
            dialog?.setCanceledOnTouchOutside(false)

            downloadJob = activity.lifecycleScope.launch {
                val apkFile = try {
                    val existing = downloadedApkFile?.takeIf { it.isFile && it.length() > 0L }
                    if (existing != null) {
                        existing
                    } else {
                        updateProgressText("正在按真实速度选择下载节点…")
                        val downloadResult = UpdateManager.downloadUpdate(activity, release) { bytesRead, totalBytes, speedBps ->
                            activity.runOnUiThread {
                                if (activity.isFinishing || activity.isDestroyed || dialog?.isShowing != true) return@runOnUiThread
                                if (totalBytes > 0) {
                                    progressBar.isIndeterminate = false
                                    val percent = ((bytesRead * 100) / totalBytes).toInt().coerceIn(0, 100)
                                    progressBar.setProgressCompat(percent, true)
                                    val speedStr = formatSpeed(speedBps)
                                    val downloadedStr = formatSize(bytesRead)
                                    val totalStr = formatSize(totalBytes)
                                    progressText.setTextImmediate("正在下载 $percent% · $speedStr ($downloadedStr / $totalStr)")
                                } else {
                                    progressBar.isIndeterminate = true
                                    val downloadedStr = formatSize(bytesRead)
                                    val speedStr = formatSpeed(speedBps)
                                    progressText.setTextImmediate("正在下载 $downloadedStr · $speedStr")
                                }
                            }
                        }
                        val downloaded = downloadResult.getOrElse { error ->
                            progressBar.isIndeterminate = false
                            progressBar.setProgressCompat(0, true)
                            updateProgressText("下载失败：${error.message ?: "网络异常"}")
                            dialog?.setCanceledOnTouchOutside(true)
                            updateButton.isEnabled = true
                            updateButton.text = "重试更新"
                            ignoreButton.isEnabled = true
                            githubButton.isEnabled = true
                            return@launch
                        }
                        downloadedApkFile = downloaded
                        downloaded
                    }
                } catch (_: CancellationException) {
                    return@launch
                }
                runInstall(apkFile, null)
            }
        }

        primaryRow.addView(cancelButton)
        primaryRow.addView(
            updateButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(10f)
            }
        )
        root.addView(
            primaryRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.fixedActionRows = listOf(secondaryRow, primaryRow)
        root.compactActionButtons = listOf(ignoreButton, githubButton, cancelButton, updateButton)

        val builtDialog = MaterialAlertDialogBuilder(context)
            .setView(root)
            .setOnDismissListener {
                if (activeDialog === dialog) activeDialog = null
                if (installing) PrivilegeRuntime.cancelOperations()
                passwordDialog?.dismiss()
                passwordDialog = null
                downloadJob?.cancel()
                onDismiss()
            }
            .create()

        dialog = builtDialog
        activeDialog = builtDialog
        builtDialog.show()

        val mainActivity = activity as? MainActivity
        if (mainActivity != null) {
            mainActivity.fitDialogWindow(builtDialog, maxWidthDp = 560f)
        } else {
            builtDialog.window?.let { window ->
                val width = min(context.dp(560f), (dm.widthPixels * 0.92f).toInt())
                window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        }
        notesScroll.post { notesScroll.awakenScrollIndicator() }
        ToolboxDiagnostics.event(
            "update",
            "dialog",
            DiagnosticResult.SUCCESS,
            "显示更新弹窗；目标=v${release.versionName}，窗口适配=${mainActivity != null}，日志框内滚动=true"
        )
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val df = DecimalFormat("#.##")
        return when {
            bytes >= 1024 * 1024 * 1024 -> "${df.format(bytes.toDouble() / (1024 * 1024 * 1024))} GB"
            bytes >= 1024 * 1024 -> "${df.format(bytes.toDouble() / (1024 * 1024))} MB"
            bytes >= 1024 -> "${df.format(bytes.toDouble() / 1024)} KB"
            else -> "$bytes B"
        }
    }

    private fun formatSpeed(bps: Long): String {
        if (bps <= 0) return "0 KB/s"
        val df = DecimalFormat("#.#")
        return when {
            bps >= 1024 * 1024 -> "${df.format(bps.toDouble() / (1024 * 1024))} MB/s"
            bps >= 1024 -> "${df.format(bps.toDouble() / 1024)} KB/s"
            else -> "$bps B/s"
        }
    }

    private fun resolveDialogPreferredPaddingPx(context: Context): Int {
        val tv = TypedValue()
        val resolved = if (context.theme.resolveAttribute(androidx.appcompat.R.attr.dialogPreferredPadding, tv, true)) {
            if (tv.resourceId != 0) {
                context.resources.getDimensionPixelSize(tv.resourceId)
            } else {
                TypedValue.complexToDimensionPixelSize(tv.data, context.resources.displayMetrics)
            }
        } else {
            0
        }
        return if (resolved > 0) resolved else context.dp(24f)
    }
}

private class CappedDialogLayout(
    context: Context,
    private val maxHeightDp: Float
) : LinearLayout(context) {
    var scrollContent: View? = null
    var fixedActionRows: List<View> = emptyList()
    var compactActionButtons: List<MaterialButton> = emptyList()
    private val buttonInsets = mutableMapOf<MaterialButton, Pair<Int, Int>>()
    private val buttonVerticalPadding = mutableMapOf<MaterialButton, Pair<Int, Int>>()
    private var compactMode = false
    private var lastWidthMeasureSpec = Int.MIN_VALUE
    private var lastHeightMeasureSpec = Int.MIN_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val contentParams = scrollContent?.layoutParams as? LayoutParams
        val specsChanged = widthMeasureSpec != lastWidthMeasureSpec || heightMeasureSpec != lastHeightMeasureSpec
        if (!compactMode || specsChanged) {
            restoreStandardLayout(contentParams)
            compactMode = false
        } else {
            contentParams?.apply {
                height = LayoutParams.WRAP_CONTENT
                weight = 0f
            }
        }
        lastWidthMeasureSpec = widthMeasureSpec
        lastHeightMeasureSpec = heightMeasureSpec
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)
        val heightCapPx = context.dp(maxHeightDp)
        val effectiveCap = when (heightMode) {
            MeasureSpec.AT_MOST, MeasureSpec.EXACTLY -> min(heightCapPx, heightSize)
            else -> heightCapPx
        }
        if (measuredHeight <= effectiveCap) {
            if (compactMode) {
                restoreStandardLayout(contentParams)
                compactMode = false
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            }
            if (measuredHeight <= effectiveCap) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }
        }

        val minimumScrollHeight = min(context.dp(48f), effectiveCap / 6)
        val contentHeight = scrollContent?.measuredHeight ?: 0
        val fixedHeight = measuredHeight - contentHeight
        val naturalScrollHeight = effectiveCap - fixedHeight
        if (!compactMode && naturalScrollHeight >= minimumScrollHeight) {
            contentParams?.height = naturalScrollHeight
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(effectiveCap, MeasureSpec.EXACTLY))
            return
        }

        if (!compactMode) {
            val compactPadding = min(context.dp(24f), (effectiveCap * 0.05f).toInt())
            setPadding(paddingLeft, compactPadding, paddingRight, compactPadding)
            val compactGap = min(context.dp(8f), (effectiveCap * 0.02f).toInt())
            contentParams?.topMargin = compactGap
            contentParams?.bottomMargin = compactGap
            (fixedActionRows.firstOrNull()?.layoutParams as? LayoutParams)?.bottomMargin = compactGap
            compactMode = true
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }

        val compactContentHeight = scrollContent?.measuredHeight ?: 0
        val actionRowsHeight = fixedActionRows.sumOf { it.measuredHeight }
        val nonActionFixedHeight = measuredHeight - compactContentHeight - actionRowsHeight
        val compactButtonHeight = ((effectiveCap - nonActionFixedHeight - minimumScrollHeight) / 2)
            .coerceIn(0, context.dp(48f))
        compactActionButtons.forEach { button ->
            if (button.minimumHeight != compactButtonHeight) button.minimumHeight = compactButtonHeight
            if (button.insetTop != 0) button.insetTop = 0
            if (button.insetBottom != 0) button.insetBottom = 0
            if (button.paddingTop != 0 || button.paddingBottom != 0) {
                button.setPadding(button.paddingLeft, 0, button.paddingRight, 0)
            }
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))

        val finalContentHeight = scrollContent?.measuredHeight ?: 0
        val finalFixedHeight = measuredHeight - finalContentHeight
        val scrollHeight = (effectiveCap - finalFixedHeight).coerceAtLeast(0)
        contentParams?.let { params ->
            params.height = scrollHeight
        }
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(effectiveCap, MeasureSpec.EXACTLY)
        )
    }

    private fun restoreStandardLayout(contentParams: LayoutParams?) {
        val standardPadding = context.dp(24f)
        if (paddingTop != standardPadding || paddingBottom != standardPadding) {
            setPadding(paddingLeft, standardPadding, paddingRight, standardPadding)
        }
        contentParams?.apply {
            height = LayoutParams.WRAP_CONTENT
            weight = 0f
            topMargin = context.dp(16f)
            bottomMargin = context.dp(16f)
        }
        (fixedActionRows.firstOrNull()?.layoutParams as? LayoutParams)?.bottomMargin = context.dp(8f)
        compactActionButtons.forEach { button ->
            if (button.minimumHeight != context.dp(48f)) button.minimumHeight = context.dp(48f)
            val insets = buttonInsets.getOrPut(button) { button.insetTop to button.insetBottom }
            if (button.insetTop != insets.first) button.insetTop = insets.first
            if (button.insetBottom != insets.second) button.insetBottom = insets.second
            val verticalPadding = buttonVerticalPadding.getOrPut(button) { button.paddingTop to button.paddingBottom }
            if (button.paddingTop != verticalPadding.first || button.paddingBottom != verticalPadding.second) {
                button.setPadding(button.paddingLeft, verticalPadding.first, button.paddingRight, verticalPadding.second)
            }
        }
    }
}
