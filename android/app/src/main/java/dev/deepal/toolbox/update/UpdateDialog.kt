package dev.deepal.toolbox.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.markMotionRoot
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setTextImmediate
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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

        val root = LinearLayout(context).apply {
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
            "${release.title.ifEmpty { "深蓝工具箱新版本发布" }}$sizeSuffix",
            TextStyles.BodyMedium,
            TextTone.SECONDARY
        )
        root.addView(
            releaseSubtitle,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(6f)
            }
        )

        val scrollContainer = ScrollView(context).apply {
            isFillViewport = true
            val pad = context.dp(16f)
            setPadding(pad, pad, pad, pad)
            clipToPadding = false
        }
        val bodyView = context.text(
            release.body.ifBlank { "暂无更新说明" },
            TextStyles.BodyMedium,
            TextTone.PRIMARY
        ).apply {
            setTextIsSelectable(true)
        }
        scrollContainer.addView(bodyView)
        val notesCard = context.card(scrollContainer, CardStyle.FILLED)
        val dm = context.resources.displayMetrics
        val maxHeight = min(context.dp(240f), (dm.heightPixels * 0.34f).toInt().coerceAtLeast(context.dp(88f)))
        root.addView(
            notesCard,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxHeight).apply {
                topMargin = context.dp(16f)
                bottomMargin = context.dp(16f)
            }
        )

        val progressLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val progressBar = LinearProgressIndicator(context).apply {
            trackCornerRadius = context.dp(4f)
            isIndeterminate = true
        }
        val progressText = context.text("准备连接下载节点…", TextStyles.BodySmall, TextTone.SECONDARY)
        progressLayout.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        progressLayout.addView(
            progressText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(8f)
            }
        )
        root.addView(
            progressLayout,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(16f)
            }
        )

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
            downloadJob?.cancel()
            dialog?.dismiss()
        }.apply { minimumHeight = context.dp(48f) }
        val updateButton = context.button("立即更新", style = ButtonStyle.FILLED) {}.apply {
            minimumHeight = context.dp(48f)
        }

        updateButton.setOnClickListener {
            progressLayout.setVisibilityAnimated(true, root)
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = true
            progressText.setTextAnimated("正在选用最优代理下载…")
            updateButton.isEnabled = false
            ignoreButton.isEnabled = false
            githubButton.isEnabled = false

            downloadJob = activity.lifecycleScope.launch {
                val result = try {
                    UpdateManager.downloadUpdate(activity, release) { bytesRead, totalBytes, speedBps ->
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
                } catch (_: CancellationException) {
                    return@launch
                }

                result.fold(
                    onSuccess = { apkFile ->
                        progressText.setTextAnimated("下载完成，正在调起安装器…")
                        val installResult = UpdateManager.installApk(activity, apkFile)
                        dialog?.dismiss()
                        installResult.onFailure { err ->
                            ToolboxDiagnostics.eventChain("update", "install", "调起安装器失败", err)
                            (activity as? MainActivity)?.showMessage("调起安装器失败：${err.message ?: "未知错误"}")
                        }
                    },
                    onFailure = { error ->
                        progressBar.isIndeterminate = false
                        progressBar.setProgressCompat(0, true)
                        progressText.setTextAnimated("下载失败：${error.message ?: "网络异常"}")
                        updateButton.isEnabled = true
                        updateButton.text = "重试更新"
                        ignoreButton.isEnabled = true
                        githubButton.isEnabled = true
                    }
                )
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

        val builtDialog = MaterialAlertDialogBuilder(context)
            .setView(root)
            .setOnDismissListener {
                if (activeDialog === dialog) activeDialog = null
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
        ToolboxDiagnostics.event(
            "update",
            "dialog",
            DiagnosticResult.SUCCESS,
            "显示更新弹窗；目标=v${release.versionName}，窗口适配=${mainActivity != null}"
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
}
