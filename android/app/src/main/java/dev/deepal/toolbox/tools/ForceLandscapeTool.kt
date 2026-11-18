package dev.deepal.toolbox.tools

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.landscape.ForceLandscapeService
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.ui.ActionRow
import dev.deepal.toolbox.ui.SettingSwitch
import dev.deepal.toolbox.ui.ToolScaffold
import dev.deepal.toolbox.ui.logAction

@Composable
fun ForceLandscapeTool() {
    val context = LocalContext.current
    val prefs = remember { ToolboxPreferences.landscape(context) }
    var enabled by remember { mutableStateOf(prefs.getBoolean("desiredEnabled", false)) }
    var scope by remember { mutableStateOf(prefs.getInt("scope", 0)) }
    var selectedPackage by remember { mutableStateOf(prefs.getString("package", null).orEmpty()) }
    var selectedLabel by remember { mutableStateOf(prefs.getString("label", null).orEmpty()) }
    var appPicker by remember { mutableStateOf(false) }
    val apps = remember { ForceLandscapeService.launchableApps(context) }
    val overlayGranted = remember { Settings.canDrawOverlays(context) }
    val usageGranted = remember { hasUsageAccess(context) }

    fun status(): String = when {
        !overlayGranted -> "需要悬浮窗权限"
        !usageGranted && scope == 1 -> "指定应用模式需要使用情况访问权限"
        !enabled -> "已停用"
        else -> "已保存启用意图；前台监测由独立服务执行"
    }

    ToolScaffold(
        title = "强制锁定横屏",
        description = "使用悬浮方向覆盖窗口，不写系统旋转设置，不依赖 Shizuku 或 Root。",
        status = status()
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("权限：悬浮窗=${if (overlayGranted) "已允许" else "未允许"}；使用情况=${if (usageGranted) "已允许" else "未允许"}")
                SettingSwitch("全局横屏", scope == 0) { value ->
                    scope = if (value) 0 else 1
                    prefs.edit().putInt("scope", scope).apply()
                    logAction("landscape", "scope", "范围=$scope")
                }
                if (scope == 1) {
                    OutlinedButton(onClick = { appPicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(selectedLabel.ifBlank { "选择应用" })
                    }
                    DropdownMenu(expanded = appPicker, onDismissRequest = { appPicker = false }) {
                        apps.take(80).forEach { app ->
                            DropdownMenuItem(text = { Text(app.second) }, onClick = {
                                appPicker = false
                                selectedPackage = app.first
                                selectedLabel = app.second
                                prefs.edit().putString("package", app.first).putString("label", app.second).apply()
                                logAction("landscape", "select_app", "已选择指定应用：${app.second}")
                            })
                        }
                    }
                }
            }
        }
        SettingSwitch("启用横屏监测", enabled) { value ->
            if (value && !overlayGranted) {
                ToolboxDiagnostics.event("landscape", "permission", DiagnosticResult.FAILURE, "缺少悬浮窗权限")
            } else if (value && scope == 1 && (selectedPackage.isBlank() || !usageGranted)) {
                ToolboxDiagnostics.event("landscape", "permission", DiagnosticResult.FAILURE, "指定应用或使用情况权限未就绪")
            } else {
                enabled = value
                ToolboxPreferences.setLandscapeEnabled(context, value)
                prefs.edit().putInt("scope", scope).putString("package", selectedPackage).putString("label", selectedLabel).apply()
                val started = if (value) {
                    ForceLandscapeService.start(context, scope, selectedPackage.takeIf { scope == 1 }, selectedLabel.takeIf { scope == 1 })
                } else {
                    ForceLandscapeService.stop(context)
                }
                logAction(
                    "landscape", "service",
                    if (value) "启用横屏监测服务：结果=$started" else "停用横屏监测服务：结果=$started",
                    if (started) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE
                )
            }
        }
        ActionRow(
            primaryLabel = "打开悬浮窗设置",
            onPrimary = {
                logAction("landscape", "settings", "打开悬浮窗设置")
                context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            secondaryLabel = "打开使用情况设置",
            onSecondary = {
                logAction("landscape", "settings", "打开使用情况访问设置")
                context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        )
    }
}

private fun hasUsageAccess(context: Context): Boolean = runCatching {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
        appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
    } else {
        @Suppress("DEPRECATION")
        appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
    }
    mode == AppOpsManager.MODE_ALLOWED
}.getOrDefault(false)
