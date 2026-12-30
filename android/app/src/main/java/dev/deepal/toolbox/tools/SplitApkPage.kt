package dev.deepal.toolbox.tools

import android.content.Context
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Looper
import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.apk.ApkModifier
import dev.deepal.toolbox.apk.ApkOptions
import dev.deepal.toolbox.apk.ApkUserMessageException
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkFileNamingPolicy
import dev.deepal.toolbox.ui.*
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

/** 展示名保留编号后缀。先取文件名再截取两端，避免把路径拼入末尾或被 120 字符上限截掉后缀。 */
internal fun apkNameForRow(raw: String): String {
    val name = raw.substringAfterLast('/').substringAfterLast('\\').filterNot { it.isISOControl() }.trim()
    val compact = if (name.length <= 120) name else {
        val head = name.take(60).dropLastWhile { it.isHighSurrogate() }
        val tail = name.takeLast(59).dropWhile { it.isLowSurrogate() }
        "$head…$tail"
    }
    return ApkFileNamingPolicy.displayNameForUi(compact)
}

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
    private var displayName = ""
    private var fileDetails = ""
    private var statusText = ""
    private var choose: View? = null
    private var fileStats: MaterialTextView? = null
    private var build: MaterialButton? = null
    private var goToInstall: MaterialButton? = null
    private var install: MaterialButton? = null
    private var cancel: MaterialButton? = null
    private var splitOption: View? = null
    private var dpiOption: View? = null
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
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            groupedActions = true,
            focusContent = ::buildSettingsPane,
            supportingContent = ::buildStatusPane
        )
        updateControls()
    }

    private fun buildSettingsPane(focus: LinearLayout) {
        val context = activity.uiContext
        val group = context.toolGroup(focus)
        fileInfo = context.caption("", 16f, context.colorOf(R.color.tool_ink), true).apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        fileStats = context.caption(fileDetails, 14f, context.colorOf(R.color.tool_muted)).apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        choose = context.addToolRow(group, fileInfo!!, fileStats, Glyph.FILE, action = ::chooseApk)
        splitOption = context.addToolSwitch(group, "分屏兼容", enableSplit, glyph = Glyph.WIDE) { value ->
            if (disposed || isBusy || enableSplit == value) return@addToolSwitch
            enableSplit = value
            optionsChanged()
        }
        dpiOption = context.addToolSwitch(group, "加入应用内 DPI 工具", includeDpi,
            detail = "初始值 0 跟随系统", last = true, glyph = Glyph.SCALE) { value ->
            if (disposed || isBusy || includeDpi == value) return@addToolSwitch
            includeDpi = value
            optionsChanged()
        }
        val options = context.cardColumn().apply {
            val pad = context.toolPx(16f)
            setPadding(pad, pad, pad, pad)
            background = context.face(context.colorOf(R.color.tool_panel), 32f)
        }
        dpiOptions = options.apply {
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
                context.caption(
                    "填写 0（跟随系统）或 80–1280 的整数。安装后可在目标应用内随时调节，不影响系统 DPI。",
                    14f, context.colorOf(R.color.tool_muted)
                )
            )
        }
        focus.addView(options)
        selectionHint = errorBanner(context).apply { text = "请至少开启一个修改项目。" }
        focus.addView(selectionHint)
    }

    private fun buildStatusPane(supporting: LinearLayout) {
        val context = activity.uiContext
        supporting.addView(
            context.toolNotice("原件保留。新包会重新签名，覆盖前请核对签名并备份。"),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        val actionCard = context.cardColumn().apply {
            background = context.face(context.colorOf(R.color.tool_panel), 32f)
            val pad = context.toolPx(16f)
            setPadding(pad, pad, pad, pad)
        }
        fun <T : View> add(item: T, fullWidth: Boolean = true): T {
            val width = if (fullWidth) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.WRAP_CONTENT
            actionCard.addView(item, LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (actionCard.childCount > 0) topMargin = context.toolPx(10f)
            })
            return item
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            addView(
                context.caption("输出与安装", 16f, context.colorOf(R.color.tool_ink), true),
                // allow-two-column: 操作卡标题与状态胶囊横排
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            statusChip = context.statusBadge("待选择", BadgeTone.NEUTRAL)
            addView(statusChip)
        }
        add(header)
        status = add(context.caption(statusText, 14f, context.colorOf(R.color.tool_muted)).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        build = add(context.toolButton("修改并保存", Glyph.EDIT, ButtonStyle.FILLED, ::buildAndSave))
        goToInstall = add(context.toolButton("前往安装页", Glyph.INSTALL, ButtonStyle.TONAL) {
            if (!disposed && !isBusy) activity.openInstallPage()
        })
        install = add(context.toolButton("修改并安装", Glyph.INSTALL, ButtonStyle.TEXT, ::buildAndInstall))
        progress = add(context.progress(indeterminate = true))
        cancel = add(context.toolButton("取消操作", Glyph.DISMISS, ButtonStyle.OUTLINED, ::cancel))
        supporting.addView(
            actionCard,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.toolPx(12f)
            }
        )
    }

    private fun chooseApk() {
        if (isBusy || disposed) return
        logAction("apk", "select", "打开 APK 选择器")
        activity.chooseApk { uri ->
            if (disposed) return@chooseApk
            if (uri == null) {
                logAction("apk", "select", "reason=no_result retained=${inputUri != null}", DiagnosticResult.SUCCESS)
                statusText = if (inputUri == null) "尚未选择文件。" else "已取消选择，可继续处理当前 APK。"
                updateControls()
                return@chooseApk
            }
            runOperation("读取 APK") {
                val (inspection, rawName) = withContext(Dispatchers.IO) {
                    ApkModifier.inspect(activity, uri) to uri.queryDisplayName(activity, fallback = "")
                }
                val info = inspection.getOrElse { error -> throw ApkModifyFailedException(error) }
                inputUri = uri
                inputName = ApkFileNamingPolicy.displayNameForUi(rawName)
                displayName = apkNameForRow(rawName)
                fileDetails = "${info.entries} 个条目 · 清单 ${info.manifestBytes} 字节"
                logAction("apk", "select", "kind=${ApkFileNamingPolicy.kindLabel(rawName)}", DiagnosticResult.SUCCESS)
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
            val outputName = withContext(Dispatchers.IO) {
                ApkFileNamingPolicy.displayNameForUi(result.queryDisplayName(activity, fallback = ""), fallback = "")
            }
            logAction("apk", "result_name", "available=${outputName.isNotEmpty()}",
                if (outputName.isEmpty()) DiagnosticResult.FAILURE else DiagnosticResult.SUCCESS)
            // 安装包此时已改好，跳转失败不应让整个操作失败；给出可见提示即可。
            activity.openInstallFromSplit(result, outputName.ifEmpty { "已生成的安装包" }).onFailure { error ->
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
        logAction("apk", "operation", "action=$name reuse=${outputUri != null}")
        statusText = "$name 中…"
        updateControls()
        runningJob = scope.launch {
            try {
                block()
                logAction("apk", "operation", "action=$name generated=${outputUri != null}", DiagnosticResult.SUCCESS)
            } catch (error: Throwable) {
                when (error) {
                    is CancellationException -> {
                        logAction("apk", "operation", "action=$name reason=cancelled", DiagnosticResult.FAILURE)
                        statusText = if (outputUri == null) "已取消，当前 APK 可继续处理。" else "已取消本次操作，修改结果仍可保存或安装。"
                    }
                    is ApkModifyFailedException -> {
                        logAction("apk", "operation", "action=$name reason=${error.causeError.javaClass.simpleName}", DiagnosticResult.FAILURE)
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
        logAction("apk", "options", "split=$enableSplit dpi=$includeDpi valid=${hasValidOptions()} invalidated=${outputUri != null}",
            DiagnosticResult.SUCCESS)
        outputUri = null
        statusText = if (inputUri == null) "选择 APK 后即可修改。" else "修改项目已更新，可按当前选择修改 APK。"
        updateControls()
    }

    private fun updateControls() {
        if (disposed) return
        choose?.setToolAvailable(!isBusy)
        splitOption?.setToolAvailable(!isBusy)
        dpiOption?.setToolAvailable(!isBusy)
        dpiInput?.isEnabled = !isBusy
        dpiInputBox?.isEnabled = !isBusy
        dpiOptions?.setVisibilityAnimated(includeDpi)
        dpiInputBox?.error = if (includeDpi && !validDpi()) "请输入 0 或 80–1280 的整数。" else null
        selectionHint?.setVisibilityAnimated(!(enableSplit || includeDpi))
        build?.isEnabled = !isBusy && inputUri != null && hasValidOptions()
        goToInstall?.isEnabled = !isBusy
        install?.setVisibilityAnimated(inputUri != null)
        install?.isEnabled = !isBusy && inputUri != null && hasValidOptions()
        fileInfo?.setTextAnimated(if (inputUri == null) "选择完整 APK" else "更换 APK · $displayName")
        fileStats?.setVisibilityAnimated(inputUri != null)
        build?.text = if (outputUri == null) "修改并保存" else "保存 APK"
        install?.text = if (outputUri == null) "修改并安装" else "安装此 APK"
        fileStats?.setTextAnimated(fileDetails)
        status?.setTextAnimated(statusText)
        status?.setVisibilityAnimated(statusText.isNotEmpty())
        statusChip?.setVisibilityAnimated(inputUri != null || isBusy)
        statusChip?.apply {
            val (label, fill, ink) = when {
                isBusy -> Triple("处理中", R.color.tool_container, R.color.tool_on_container)
                outputUri != null -> Triple("已生成", R.color.tool_primary, R.color.tool_on_primary)
                inputUri != null -> Triple("已就绪", R.color.tool_container, R.color.tool_on_container)
                else -> Triple("待选择", R.color.tool_high, R.color.tool_muted)
            }
            backgroundTintList = ColorStateList.valueOf(context.colorOf(fill))
            setTextColor(context.colorOf(ink))
            setTextAnimated(label)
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
