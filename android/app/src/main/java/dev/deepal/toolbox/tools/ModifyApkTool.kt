package dev.deepal.toolbox.tools

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.deepal.toolbox.apk.ApkModifier
import dev.deepal.toolbox.apk.ApkOptions
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.ActionRow
import dev.deepal.toolbox.ui.SettingSwitch
import dev.deepal.toolbox.ui.ToolScaffold
import dev.deepal.toolbox.ui.diagnosticMessage
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import kotlinx.coroutines.launch

@Composable
fun ModifyApkTool() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf<Uri?>(null) }
    var enableSplit by remember { mutableStateOf(true) }
    var dpiEnabled by remember { mutableStateOf(false) }
    var dpiText by remember { mutableStateOf("0") }
    var status by remember { mutableStateOf("请选择要修改的 APK。原 APK 不会被覆盖。") }
    var busy by remember { mutableStateOf(false) }
    var pendingOutput by remember { mutableStateOf<Uri?>(null) }

    val openApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        input = uri
        if (uri != null) {
            logAction("apk", "select", "已选择待修改安装包", DiagnosticResult.SUCCESS)
            val inspection = ApkModifier.inspect(context, uri)
            logResult("apk", "inspect", "读取安装包", inspection)
            status = inspection.fold(
                onSuccess = { info -> "已读取：${info.entries} 个条目，清单 ${info.manifestBytes} 字节。" },
                onFailure = { error -> "读取失败：${error.message}" }
            )
        }
    }
    val createOutput = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        pendingOutput = uri
        val source = input
        if (uri == null) {
            status = "已取消保存。"
            logAction("apk", "output", "用户取消选择输出位置", DiagnosticResult.FAILURE)
            return@rememberLauncherForActivityResult
        }
        if (source == null) {
            status = "请先选择 APK。"
            return@rememberLauncherForActivityResult
        }
        val dpi = if (dpiEnabled) dpiText.toIntOrNull() ?: 0 else null
        val options = ApkOptions(enableSplit = enableSplit, dpi = dpi)
        busy = true
        status = "正在处理并核对安装包…"
        scope.launch {
            val result = ApkModifier.modify(context, source, uri, options)
            logResult("apk", "modify", "制作修改版安装包", result)
            busy = false
            status = diagnosticMessage(result, "制作完成")
        }
    }

    ToolScaffold(
        title = "修改 APK",
        description = "分屏兼容与应用内 DPI 是目标 APK 内的独立能力，不是工具箱界面缩放，也不是修改系统 DPI。",
        status = status,
        busy = busy
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingSwitch("加入 L06 分屏兼容", enableSplit) { value ->
                    enableSplit = value
                    logAction("apk", "option", "分屏兼容=$value")
                }
                SettingSwitch("加入应用内 DPI 工具", dpiEnabled) { value ->
                    dpiEnabled = value
                    logAction("apk", "option", "应用内DPI=$value")
                }
                if (dpiEnabled) {
                    OutlinedTextField(
                        value = dpiText,
                        onValueChange = { dpiText = it.filter(Char::isDigit).take(4) },
                        label = { Text("初始 DPI，0 表示跟随系统，允许 80–1280") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        ActionRow(
            primaryLabel = "选择 APK",
            onPrimary = {
                logAction("apk", "select", "打开安装包选择器")
                openApk.launch(arrayOf("application/vnd.android.package-archive", "application/zip"))
            },
            secondaryLabel = "制作并保存",
            onSecondary = {
                val source = input
                if (source == null) {
                    status = "请先选择 APK。"
                    ToolboxDiagnostics.event("apk", "output", DiagnosticResult.FAILURE, "未选择输入安装包")
                    return@ActionRow
                }
                val dpi = if (dpiEnabled) dpiText.toIntOrNull() ?: 0 else null
                if (!enableSplit && dpi == null) {
                    status = "请至少选择一项修改。"
                    ToolboxDiagnostics.event("apk", "option", DiagnosticResult.FAILURE, "未选择任何修改项")
                    return@ActionRow
                }
                logAction("apk", "output", "打开成品保存器")
                createOutput.launch("深蓝工具箱-修改版.apk")
            },
            primaryEnabled = !busy
        )
        Text("制作结果必须重新签名；未配置签名工具时会明确失败，不生成未签名成品。", color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
