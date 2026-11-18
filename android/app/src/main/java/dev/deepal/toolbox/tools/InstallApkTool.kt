package dev.deepal.toolbox.tools

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.deepal.toolbox.adb.AdbGateway
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.shizuku.ShizukuGateway
import dev.deepal.toolbox.ui.ActionRow
import dev.deepal.toolbox.ui.SettingSwitch
import dev.deepal.toolbox.ui.ToolScaffold
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun InstallApkTool() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Uri?>(null) }
    var preferShizuku by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf(ApkInstaller.state(context).message) }
    var busy by remember { mutableStateOf(false) }

    val openApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selected = uri
        if (uri != null) {
            logAction("installer", "select", "已选择待安装 APK", DiagnosticResult.SUCCESS)
            status = "已选择安装包。请先核对来源，再开始安装。"
        } else {
            logAction("installer", "select", "用户取消选择安装包", DiagnosticResult.FAILURE)
        }
    }

    ToolScaffold(
        title = "安装 APK",
        description = "优先使用 Shizuku 本机安装；不可用时回退系统安装界面。远程 ADB 只显示静态状态，不连接真实局域网。",
        status = status,
        busy = busy
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val shizuku = ShizukuGateway.state(context)
                val adb = AdbGateway.state(context)
                Text("Shizuku：${shizuku.message}")
                Text("ADB 原生程序：${adb.message}")
                Text("远程发现：${AdbGateway.discoveryHint(context)}")
            }
        }
        SettingSwitch("优先 Shizuku 本机安装", preferShizuku) { value ->
            preferShizuku = value
            logAction("installer", "mode", "安装模式：${if (value) "Shizuku 优先" else "系统界面"}")
        }
        ActionRow(
            primaryLabel = "选择 APK",
            onPrimary = { openApk.launch(arrayOf("application/vnd.android.package-archive", "application/zip")) },
            secondaryLabel = "安装",
            onSecondary = {
                val apk = selected
                if (apk == null) {
                    status = "请先选择 APK。"
                    dev.deepal.toolbox.diagnostics.ToolboxDiagnostics.event("installer", "install", DiagnosticResult.FAILURE, "未选择安装包")
                    return@ActionRow
                }
                busy = true
                status = "正在准备安装…"
                scope.launch {
                    val result = withContext(Dispatchers.IO) { ApkInstaller.install(context, apk, preferShizuku) }
                    logResult("installer", "install", "启动安装", result)
                    busy = false
                    status = result.fold({ it }, { "安装失败：${it.message ?: it.javaClass.simpleName}" })
                }
            },
            primaryEnabled = !busy
        )
        ActionRow(
            primaryLabel = "申请 Shizuku 授权",
            onPrimary = {
                val result = ShizukuGateway.requestPermission(context)
                logResult("installer", "permission", "申请 Shizuku 授权", result)
                status = ApkInstaller.state(context).message
            }
        )
    }
}
