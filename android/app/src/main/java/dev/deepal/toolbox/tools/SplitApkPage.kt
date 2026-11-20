package dev.deepal.toolbox.tools

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.apk.ApkModifier
import dev.deepal.toolbox.apk.ApkOptions
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.addPageHeader
import dev.deepal.toolbox.ui.addPanel
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.checkBox
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.input
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import dev.deepal.toolbox.ui.noticeCard
import dev.deepal.toolbox.ui.progress
import dev.deepal.toolbox.ui.queryDisplayName
import dev.deepal.toolbox.ui.scroll
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.updateBadge
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

class SplitApkPage(private val activity: MainActivity) : ToolPage {
    override var isBusy: Boolean = false
    private var disposed = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var runningJob: Job? = null
    private var inputUri: android.net.Uri? = null
    private var inputName = ""
    private var outputUri: android.net.Uri? = null
    private var enableSplit = true
    private var includeDpi = false
    private var dpiText = "0"
    private var fileText = "尚未选择文件"
    private var statusText = "原 APK 会保留。"
    private var choose: MaterialButton? = null
    private var build: MaterialButton? = null
    private var install: MaterialButton? = null
    private var cancel: MaterialButton? = null
    private var splitOption: MaterialCheckBox? = null
    private var dpiOption: MaterialCheckBox? = null
    private var dpiOptions: LinearLayout? = null
    private var dpiInputBox: TextInputLayout? = null
    private var dpiInput: TextInputEditText? = null
    private var selectionHint: MaterialTextView? = null
    private var fileInfo: MaterialTextView? = null
    private var status: MaterialTextView? = null
    private var statusChip: MaterialTextView? = null
    private var progress: LinearProgressIndicator? = null

    override lateinit var view: View

    init {
        refreshLayout()
    }

    override fun refreshLayout() {
        if (disposed) return
        val context = activity.uiContext
        val column = context.column()
        context.addPageHeader(column, "修改 APK", "选择完整 APK，勾选需要的修改项，再保存或直接跳转安装。")
        val panels = LinearLayout(context).apply {
            orientation = if (activity.wideLayout) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }

        val inputColumn = context.column(20)
        inputColumn.addView(context.text("安装包", TextStyles.TitleLarge))
        context.addSpace(inputColumn, 14)
        choose = context.button(if (inputUri == null) "选择 APK" else "更换 APK", style = ButtonStyle.TONAL) { chooseApk() }
        inputColumn.addView(choose, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(inputColumn, 12)
        fileInfo = context.text(fileText, TextStyles.BodyMedium, TextTone.SECONDARY).apply { setTextIsSelectable(true) }
        inputColumn.addView(fileInfo)
        val inputCard = context.card(inputColumn, CardStyle.FILLED)
        val inputPanel = context.column(0)
        inputPanel.addView(inputCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(inputPanel, 16)

        val modificationColumn = context.column(20)
        modificationColumn.addView(context.text("修改项目", TextStyles.TitleLarge))
        context.addSpace(modificationColumn, 8)
        splitOption = context.checkBox("分屏兼容", enableSplit) { value ->
            if (disposed || isBusy || enableSplit == value) return@checkBox
            enableSplit = value
            optionsChanged()
        }
        modificationColumn.addView(splitOption, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        dpiOption = context.checkBox("加入应用内 DPI 工具", includeDpi) { value ->
            if (disposed || isBusy || includeDpi == value) return@checkBox
            includeDpi = value
            optionsChanged()
        }
        modificationColumn.addView(dpiOption, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        dpiOptions = context.column(0)
        dpiOptions?.let { options ->
            context.addSpace(options, 8)
            dpiInput = context.input(
                options,
                "初始 DPI（0 跟随系统）",
                dpiText,
                android.text.InputType.TYPE_CLASS_NUMBER
            ) { value ->
                if (disposed || isBusy || dpiText == value) return@input
                dpiText = value
                optionsChanged()
            }
            dpiInputBox = dpiInput?.parent?.parent as? TextInputLayout ?: dpiInput?.parent as? TextInputLayout
            options.addView(
                context.text(
                    "填写 0（跟随系统）或 80–1280 的整数。安装后可在目标应用内随时调节，不影响系统 DPI。",
                    TextStyles.BodyMedium
                )
            )
        }
        modificationColumn.addView(dpiOptions!!, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(modificationColumn, 12)
        modificationColumn.addView(context.text("未勾选项目保持原样，原 APK 已有配置不会改动。", TextStyles.BodyMedium))
        selectionHint = context.text("请至少勾选一个修改项目。", TextStyles.BodyMedium, TextTone.ERROR).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        modificationColumn.addView(selectionHint)
        inputPanel.addView(context.card(modificationColumn, CardStyle.FILLED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val inputPanelParams = if (activity.wideLayout) {
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(16f)
            }
        } else {
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = context.dp(16f)
            }
        }
        panels.addView(inputPanel, inputPanelParams)

        val outputColumn = context.column(20)
        val outputHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        outputHeader.addView(
            context.text("修改与安装", TextStyles.TitleLarge),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        statusChip = context.statusBadge("待选择", BadgeTone.NEUTRAL)
        outputHeader.addView(statusChip)
        outputColumn.addView(outputHeader, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(outputColumn, 14)
        install = context.button("", style = ButtonStyle.FILLED) { buildAndInstall() }
        outputColumn.addView(install, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(outputColumn, 10)
        build = context.button("", style = ButtonStyle.TONAL) { buildAndSave() }
        outputColumn.addView(build, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(outputColumn, 16)
        status = context.text(statusText, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        outputColumn.addView(status)
        context.addSpace(outputColumn, 12)
        progress = context.progress(indeterminate = true)
        outputColumn.addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        cancel = context.button("取消操作", style = ButtonStyle.OUTLINED) { cancel() }.apply { visibility = View.GONE }
        context.addSpace(outputColumn, 12)
        outputColumn.addView(cancel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addPanel(panels, outputColumn, activity.wideLayout, false)
        column.addView(panels, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(column, 20)
        column.addView(
            context.noticeCard(
                "安装前须知",
                listOf(
                    "新包会重新签名；若设备上已安装不同签名的版本，需先备份数据并卸载旧版。",
                    "分屏兼容效果仍取决于车机系统策略及目标应用自身实现。"
                )
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        view = context.scroll(column)
        updateControls()
    }

    private fun chooseApk() {
        if (isBusy || disposed) return
        logAction("apk", "select", "打开 APK 选择器")
        activity.chooseApk { uri ->
            if (disposed || uri == null) {
                statusText = if (inputUri == null) "尚未选择文件。" else "已取消选择，可继续处理当前 APK。"
                updateControls()
                return@chooseApk
            }
            runOperation("读取 APK") {
                val inspection = withContext(Dispatchers.IO) { ApkModifier.inspect(activity, uri) }
                logResult("apk", "inspect", "读取安装包", inspection)
                val info = inspection.getOrThrow()
                inputUri = uri
                inputName = uri.queryDisplayName(activity)
                fileText = "$inputName\n${info.entries} 个条目 · 清单 ${info.manifestBytes} 字节"
                statusText = if (info.hasRuntimeDex) {
                    "这个 APK 已包含应用内 DPI 组件，可继续修改所选项目。"
                } else {
                    "准备好了，可以修改所选项目。"
                }
                outputUri = null
                uri
            }
        }
    }

    private fun buildAndSave() {
        val source = inputUri
        if (source == null || isBusy || disposed || !hasValidOptions()) return
        runOperation("修改并保存") {
            val result = ensureResult(source)
            statusText = "APK 已保存，也可继续安装。"
            activity.showMessage("修改后的 APK 已保存")
            result
        }
    }

    private fun buildAndInstall() {
        val source = inputUri
        if (source == null || isBusy || disposed || !hasValidOptions()) return
        runOperation("修改并安装") {
            val result = ensureResult(source)
            statusText = "修改后的 APK 已准备好。请在安装页确认安装目标。"
            val outputName = inputName.removeSuffix(".apk").removeSuffix(".APK") + "-修改.apk"
            activity.openInstallFromSplit(result, outputName)
            result
        }
    }

    private suspend fun ensureResult(source: android.net.Uri): android.net.Uri {
        if (!hasValidOptions()) throw IllegalArgumentException("请选择修改项目，并输入有效的初始 DPI。")
        outputUri?.let { return it }
        val name = inputName.removeSuffix(".apk").removeSuffix(".APK") + "-修改.apk"
        statusText = "正在处理并核对安装包…"
        updateControls()
        return suspendCancellableCoroutine { continuation ->
            activity.saveApk(name) { uri ->
                if (uri == null) {
                    continuation.cancel(CancellationException("已取消选择输出位置"))
                    return@saveApk
                }
                val dpi = if (includeDpi) dpiText.toIntOrNull() ?: 0 else null
                val options = ApkOptions(enableSplit = enableSplit, dpi = dpi)
                val modifyJob = scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        ApkModifier.modify(activity, source, uri, options)
                    }
                    logResult("apk", "modify", "制作修改版安装包", result)
                    if (!continuation.isActive) return@launch
                    if (result.isSuccess) {
                        outputUri = uri
                        continuation.resume(uri)
                    } else {
                        continuation.resumeWithException(result.exceptionOrNull() ?: IllegalStateException("制作失败"))
                    }
                }
                continuation.invokeOnCancellation {
                    modifyJob.cancel()
                }
            }
        }
    }

    private fun runOperation(name: String, block: suspend () -> android.net.Uri) {
        if (isBusy || disposed) return
        isBusy = true
        statusText = "$name 中…"
        updateControls()
        runningJob = scope.launch {
            try {
                block()
            } catch (error: Throwable) {
                if (error is CancellationException) {
                    statusText = if (outputUri == null) "已取消，当前 APK 可继续处理。" else "已取消本次操作，修改结果仍可保存或安装。"
                } else {
                    statusText = "操作未完成，请检查所选 APK 后重试。"
                    ToolboxDiagnostics.eventChain("apk", "operation", "$name 失败", error)
                    activity.showError(error.message ?: "操作未完成，请重试。")
                }
            } finally {
                isBusy = false
                updateControls()
            }
        }
    }

    private fun hasValidOptions(): Boolean =
        (enableSplit || includeDpi) && (!includeDpi || validDpi())

    private fun validDpi(): Boolean {
        val value = dpiText.toIntOrNull() ?: return false
        return value == 0 || value in 80..1280
    }

    private fun optionsChanged() {
        outputUri = null
        statusText = if (inputUri == null) "选择 APK 后即可修改。" else "修改项目已更新，可按当前选择修改 APK。"
        updateControls()
    }

    private fun updateControls() {
        if (disposed) return
        choose?.isEnabled = !isBusy
        splitOption?.isEnabled = !isBusy
        dpiOption?.isEnabled = !isBusy
        dpiInput?.isEnabled = !isBusy
        dpiInputBox?.isEnabled = !isBusy
        dpiOptions?.setVisibilityAnimated(includeDpi)
        dpiInputBox?.error = if (includeDpi && !validDpi()) "请输入 0 或 80–1280 的整数。" else null
        selectionHint?.setVisibilityAnimated(!(enableSplit || includeDpi))
        build?.isEnabled = !isBusy && inputUri != null && hasValidOptions()
        install?.isEnabled = !isBusy && inputUri != null && hasValidOptions()
        choose?.text = if (inputUri == null) "选择 APK" else "更换 APK"
        build?.text = if (outputUri == null) "修改并保存 APK" else "保存 APK"
        install?.text = if (outputUri == null) "修改并安装" else "安装此 APK"
        fileInfo?.setTextAnimated(fileText)
        status?.setTextAnimated(statusText)
        when {
            isBusy -> statusChip?.updateBadge("处理中", BadgeTone.ACTIVE)
            outputUri != null -> statusChip?.updateBadge("已生成", BadgeTone.SUCCESS)
            inputUri != null -> statusChip?.updateBadge("已就绪", BadgeTone.ACTIVE)
            else -> statusChip?.updateBadge("待选择", BadgeTone.NEUTRAL)
        }
        progress?.setVisibilityAnimated(isBusy)
        cancel?.setVisibilityAnimated(isBusy)
    }

    override fun cancel() {
        runningJob?.cancel(CancellationException("用户取消操作"))
        statusText = "正在取消…"
        updateControls()
    }

    override fun dispose() {
        disposed = true
        cancel()
        scope.cancel()
    }
}
