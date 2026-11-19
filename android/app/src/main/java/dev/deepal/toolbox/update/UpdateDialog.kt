package dev.deepal.toolbox.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.DecimalFormat
import kotlin.math.min

object UpdateDialog {
    fun show(
        activity: AppCompatActivity,
        release: ReleaseInfo,
        onDismiss: () -> Unit = {}
    ) {
        val context = activity
        var downloadJob: Job? = null
        var dialog: AlertDialog? = null

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = context.dp(24f)
            setPadding(padding, padding, padding, padding)
        }

        val titleView = MaterialTextView(context).apply {
            setTextAppearance(TextStyles.TitleLarge)
            text = "发现新版本 v${release.versionName}"
        }
        root.addView(titleView)

        val releaseSubtitle = MaterialTextView(context).apply {
            setTextAppearance(TextStyles.BodySmall)
            text = release.title.ifEmpty { "深蓝工具箱新版本发布" }
            alpha = 0.8f
        }
        root.addView(
            releaseSubtitle,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(4f)
            }
        )

        val scrollContainer = ScrollView(context).apply {
            isFillViewport = true
        }
        val bodyView = MaterialTextView(context).apply {
            setTextAppearance(TextStyles.BodyMedium)
            text = release.body.ifBlank { "暂无更新说明" }
            setTextIsSelectable(true)
        }
        scrollContainer.addView(bodyView)
        root.addView(
            scrollContainer,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(16f)
                bottomMargin = context.dp(16f)
                val dm = context.resources.displayMetrics
                val maxHeight = min(context.dp(240f), (dm.heightPixels * 0.45f).toInt())
                height = maxHeight
            }
        )

        // Progress section (hidden by default)
        val progressLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val progressBar = LinearProgressIndicator(context).apply {
            isIndeterminate = true
        }
        val progressText = MaterialTextView(context).apply {
            setTextAppearance(TextStyles.BodySmall)
            text = "准备连接下载节点…"
        }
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

        // Action Buttons
        val topButtonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
        }
        val ignoreButton = MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "不再显示"
            setOnClickListener {
                UpdatePreferences.setIgnoredVersion(context, release.versionName)
                Toast.makeText(context, "已忽略版本 v${release.versionName}", Toast.LENGTH_SHORT).show()
                dialog?.dismiss()
            }
        }
        val githubButton = MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "GitHub"
            setOnClickListener {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)))
                }
            }
        }
        topButtonRow.addView(ignoreButton)
        topButtonRow.addView(
            githubButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(8f)
            }
        )
        root.addView(topButtonRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val bottomButtonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val cancelButton = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "取消"
            setOnClickListener {
                downloadJob?.cancel()
                dialog?.dismiss()
            }
        }
        val updateButton = MaterialButton(context).apply {
            text = "更新"
        }

        updateButton.setOnClickListener {
            progressLayout.visibility = View.VISIBLE
            progressBar.isIndeterminate = true
            progressText.text = "正在选用最优代理下载…"
            updateButton.isEnabled = false
            ignoreButton.isEnabled = false
            githubButton.isEnabled = false

            downloadJob = activity.lifecycleScope.launch {
                val result = UpdateManager.downloadUpdate(context, release) { bytesRead, totalBytes, speedBps ->
                    activity.runOnUiThread {
                        if (totalBytes > 0) {
                            progressBar.isIndeterminate = false
                            val percent = ((bytesRead * 100) / totalBytes).toInt().coerceIn(0, 100)
                            progressBar.progress = percent
                            val speedStr = formatSpeed(speedBps)
                            val downloadedStr = formatSize(bytesRead)
                            val totalStr = formatSize(totalBytes)
                            progressText.text = "正在下载 $percent% · $speedStr ($downloadedStr / $totalStr)"
                        } else {
                            progressBar.isIndeterminate = true
                            val downloadedStr = formatSize(bytesRead)
                            val speedStr = formatSpeed(speedBps)
                            progressText.text = "正在下载 $downloadedStr · $speedStr"
                        }
                    }
                }

                result.fold(
                    onSuccess = { apkFile ->
                        progressText.text = "下载完成，正在调起安装器…"
                        val installResult = UpdateManager.installApk(context, apkFile)
                        installResult.onFailure { err ->
                            Toast.makeText(context, "调起安装器失败: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                        dialog?.dismiss()
                    },
                    onFailure = { error ->
                        progressBar.isIndeterminate = false
                        progressBar.progress = 0
                        progressText.text = "下载失败：${error.message ?: "网络异常"}"
                        updateButton.isEnabled = true
                        updateButton.text = "重试更新"
                        ignoreButton.isEnabled = true
                        githubButton.isEnabled = true
                    }
                )
            }
        }

        bottomButtonRow.addView(cancelButton)
        bottomButtonRow.addView(
            updateButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(12f)
            }
        )
        root.addView(
            bottomButtonRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(12f)
            }
        )

        val builtDialog = MaterialAlertDialogBuilder(context)
            .setView(root)
            .setOnDismissListener {
                downloadJob?.cancel()
                onDismiss()
            }
            .create()

        dialog = builtDialog
        builtDialog.show()

        // Fit dialog width to reasonable size for vehicle / landscape screens
        builtDialog.window?.let { window ->
            val dm = context.resources.displayMetrics
            val width = min(context.dp(560f), (dm.widthPixels * 0.9f).toInt())
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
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
