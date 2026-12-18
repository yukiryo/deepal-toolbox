package dev.deepal.toolbox.tools

import android.content.Context
import android.net.Uri
import android.os.Looper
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
import dev.deepal.toolbox.apk.ApkUserMessageException
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkFileNamingPolicy
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.addCardInset
import dev.deepal.toolbox.ui.addListRow
import dev.deepal.toolbox.ui.addPaneCard
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.addSupportingNotice
import dev.deepal.toolbox.ui.addSupportingSection
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.cardColumn
import dev.deepal.toolbox.ui.checkBox
import dev.deepal.toolbox.ui.input
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.progress
import dev.deepal.toolbox.ui.queryDisplayName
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal class ApkModifyFailedException(val causeError: Throwable) : Exception(causeError.message, causeError)

private val outputCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * 统一管理输出目标创建、修改制作与所有权交接：
 * 在保存回调延迟返回、制作中途失败或 IO 刚写完但主线程交接前取消时，均确保清理未提交的输出目标。
 */
internal suspend fun <T> executeSaveAndModify(
    pickSaveTarget: (onPicked: (T?) -> Unit) -> Unit,
    runModify: suspend (T) -> Result<String>,
    deleteTarget: (T) -> Unit,
    onCommitted: (T) -> Unit
): T {
    val target = suspendCancellableCoroutine<T> { continuation ->
        pickSaveTarget { picked ->
            if (picked == null) {
                if (continuation.isActive) {
                    continuation.cancel(CancellationException("已取消选择输出位置"))
                }
                return@pickSaveTarget
            }
            if (!continuation.isActive) {
                runCatching { deleteTarget(picked) }
                return@pickSaveTarget
            }
            continuation.resume(picked) { _, _, _ ->
                runCatching { deleteTarget(picked) }
            }
        }
    }
    var committed = false
    try {
        val result = runModify(target)
        currentCoroutineContext().ensureActive()
        if (result.isSuccess) {
            onCommitted(target)
            committed = true
            return target
        }
        val root = result.exceptionOrNull() ?: IllegalStateException("制作失败")
        throw ApkModifyFailedException(root)
    } finally {
        if (!committed) {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { deleteTarget(target) }
            }
        }
    }
}

private fun deleteOutputUri(appContext: Context, uri: Uri) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
        outputCleanupScope.launch {
            runCatching { appContext.contentResolver.delete(uri, null, null) }
        }
    } else {
        runCatching { appContext.contentResolver.delete(uri, null, null) }
    }
}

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
        // 修正版 M3 两窗格：主窗格放安装包与修改项目，支持窗格固定 360dp 满高承接修改操作与须知。
        // 出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            title = "修改 APK",
            subtitle = "选择完整 APK，勾选需要的修改项，再保存或直接跳转安装。",
            focusContent = { focus -> buildSettingsPane(focus) },
            supportingContent = { supporting -> buildStatusPane(supporting) }
        )
        updateControls()
    }

    /** 主窗格：安装包与修改项目 —— 每个分组一张卡片，卡内按 M3 列表行拆开。 */
    private fun buildSettingsPane(focus: LinearLayout) {
        val context = activity.uiContext
        val packageCard = context.addPaneCard(focus, "安装包")
        choose = context.button(if (inputUri == null) "选择 APK" else "更换 APK", style = ButtonStyle.TONAL) { chooseApk() }
        context.addCardInset(packageCard, choose!!)
        fileInfo = context.text(fileText, TextStyles.BodyMedium, TextTone.SECONDARY).apply { setTextIsSelectable(true) }
        context.addCardInset(packageCard, fileInfo!!)

        val optionsCard = context.addPaneCard(focus, "修改项目")
        splitOption = context.checkBox("", enableSplit) { value ->
            if (disposed || isBusy || enableSplit == value) return@checkBox
            enableSplit = value
            optionsChanged()
        }
        context.addListRow(optionsCard, "分屏兼容", "放宽最小宽度限制，提升分屏与悬浮窗兼容性。", trailing = splitOption)
        dpiOption = context.checkBox("", includeDpi) { value ->
            if (disposed || isBusy || includeDpi == value) return@checkBox
            includeDpi = value
            optionsChanged()
        }
        context.addListRow(optionsCard, "加入应用内 DPI 工具", "在目标应用内提供 DPI 调节，不改系统 DPI。", trailing = dpiOption)
        dpiOptions = context.cardColumn().apply {
            dpiInput = context.input(
                this,
                "初始 DPI（0 跟随系统）",
                dpiText,
                android.text.InputType.TYPE_CLASS_NUMBER
            ) { value ->
                if (disposed || isBusy || dpiText == value) return@input
                dpiText = value
                optionsChanged()
            }
            dpiInputBox = dpiInput?.parent?.parent as? TextInputLayout ?: dpiInput?.parent as? TextInputLayout
            addView(
                context.text(
                    "填写 0（跟随系统）或 80–1280 的整数。安装后可在目标应用内随时调节，不影响系统 DPI。",
                    TextStyles.BodyMedium
                )
            )
        }
        context.addCardInset(optionsCard, dpiOptions!!)
        context.addCardInset(
            optionsCard,
            context.text("未勾选项目保持原样，原 APK 已有配置不会改动。", TextStyles.BodyMedium)
        )
        selectionHint = context.text("请至少勾选一个修改项目。", TextStyles.BodyMedium, TextTone.ERROR).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        context.addCardInset(optionsCard, selectionHint!!)
    }

    /** 支持窗格：修改与安装控制 + 安装前须知（无嵌套卡片）。 */
    private fun buildStatusPane(supporting: LinearLayout) {
        val context = activity.uiContext
        statusChip = context.statusBadge("待选择", BadgeTone.NEUTRAL)
        val outputSection = context.addSupportingSection(supporting, "修改与安装", statusChip)
        context.addSpace(outputSection, 14)
        install = context.button("", style = ButtonStyle.FILLED) { buildAndInstall() }
        outputSection.addView(
            install,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(outputSection, 10)
        build = context.button("", style = ButtonStyle.TONAL) { buildAndSave() }
        outputSection.addView(
            build,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(outputSection, 14)
        status = context.text(statusText, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        outputSection.addView(status)
        context.addSpace(outputSection, 12)
        progress = context.progress(indeterminate = true)
        outputSection.addView(
            progress,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        cancel = context.button("取消操作", style = ButtonStyle.OUTLINED) { cancel() }.apply { visibility = View.GONE }
        context.addSpace(outputSection, 12)
        outputSection.addView(
            cancel,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSupportingNotice(
            supporting,
            "安装前须知",
            listOf(
                "新包会重新签名；若设备上已安装不同签名的版本，需先备份数据并卸载旧版。",
                "分屏兼容效果仍取决于车机系统策略及目标应用自身实现。"
            )
        )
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
                val info = inspection.getOrElse { error -> throw ApkModifyFailedException(error) }
                inputUri = uri
                inputName = ApkFileNamingPolicy.displayNameForUi(uri.queryDisplayName(activity, fallback = ""))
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
            val outputName = ApkFileNamingPolicy.modifiedOutputName(inputName)
            // 安装包此时已改好，跳转失败不应让整个操作失败；给出可见提示即可。
            activity.openInstallFromSplit(result, outputName).onFailure { error ->
                activity.showMessage(error.message ?: "无法打开安装页，请在「安装 APK」页手动选择安装包。")
            }
            result
        }
    }

    private suspend fun ensureResult(source: Uri): Uri {
        if (!hasValidOptions()) throw ApkUserMessageException("invalid_options", "请选择修改项目，并输入有效的初始 DPI。")
        outputUri?.let { return it }
        val name = ApkFileNamingPolicy.modifiedOutputName(inputName)
        statusText = "正在处理并核对安装包…"
        updateControls()
        val dpi = if (includeDpi) dpiText.toIntOrNull() ?: 0 else null
        val options = ApkOptions(enableSplit = enableSplit, dpi = dpi)
        val appContext = activity.applicationContext
        return executeSaveAndModify(
            pickSaveTarget = { onPicked -> activity.saveApk(name, onPicked) },
            runModify = { target -> ApkModifier.modify(activity, source, target, options) },
            deleteTarget = { target -> deleteOutputUri(appContext, target) },
            onCommitted = { target -> outputUri = target }
        )
    }

    private fun runOperation(name: String, block: suspend () -> Uri) {
        if (isBusy || disposed) return
        isBusy = true
        statusText = "$name 中…"
        updateControls()
        runningJob = scope.launch {
            try {
                block()
            } catch (error: Throwable) {
                when (error) {
                    is CancellationException -> {
                        statusText = if (outputUri == null) "已取消，当前 APK 可继续处理。" else "已取消本次操作，修改结果仍可保存或安装。"
                    }
                    is ApkModifyFailedException -> {
                        statusText = "操作未完成，请检查所选 APK 后重试。"
                        activity.showError(ApkModifier.userFacingMessage(error.causeError))
                    }
                    is ApkUserMessageException -> {
                        statusText = "操作未完成，请检查所选 APK 后重试。"
                        ToolboxDiagnostics.event("apk", "operation", DiagnosticResult.FAILURE, "$name 失败 reason=${error.reasonCode}", error)
                        activity.showError(ApkModifier.userFacingMessage(error))
                    }
                    else -> {
                        statusText = "操作未完成，请检查所选 APK 后重试。"
                        ToolboxDiagnostics.eventChain("apk", "operation", "$name 失败", error)
                        activity.showError(ApkModifier.userFacingMessage(error))
                    }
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
