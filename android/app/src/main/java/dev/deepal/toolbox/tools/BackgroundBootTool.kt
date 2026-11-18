package dev.deepal.toolbox.tools

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.deepal.toolbox.background.BackgroundProtectionService
import dev.deepal.toolbox.background.BootRestoreService
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.ui.ActionRow
import dev.deepal.toolbox.ui.SettingSwitch
import dev.deepal.toolbox.ui.ToolScaffold
import dev.deepal.toolbox.ui.logAction

@Composable
fun BackgroundBootTool() {
    val context = LocalContext.current
    val backgroundPrefs = remember { ToolboxPreferences.background(context) }
    val bootPrefs = remember { ToolboxPreferences.boot(context) }
    var backgroundEnabled by remember { mutableStateOf(backgroundPrefs.getBoolean("enabled", false)) }
    var bootEnabled by remember { mutableStateOf(bootPrefs.getBoolean("enabled", false)) }
    var status by remember { mutableStateOf(refreshStatus(context)) }

    fun refresh() { status = refreshStatus(context) }

    ToolScaffold(
        title = "后台与开机",
        description = "保持后台并隐藏后台卡片；开机后按用户上次意图恢复已开启功能，等待已经启动的 Shizuku。",
        status = status
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("电池优化：${if (isIgnoringBatteryOptimizations(context)) "已忽略" else "未忽略"}")
                Text("说明：不能对抗系统强制停止、任务管理器停止或厂商深度清理。")
                Text("恢复范围：保持后台、强制锁定横屏、应用自动缩放、HUD 歌词桥。")
            }
        }
        SettingSwitch("保持后台", backgroundEnabled) { value ->
            backgroundEnabled = value
            val saved = ToolboxPreferences.setBackgroundEnabled(context, value)
            if (!saved) {
                ToolboxDiagnostics.event("background", "save", DiagnosticResult.FAILURE, "保持后台偏好写入失败")
                return@SettingSwitch
            }
            if (value) BackgroundProtectionService.start(context) else BackgroundProtectionService.stop(context)
            logAction("background", "toggle", "保持后台=$value", DiagnosticResult.SUCCESS)
            refresh()
        }
        SettingSwitch("开机自动恢复", bootEnabled) { value ->
            bootEnabled = value
            val saved = ToolboxPreferences.setBootStartEnabled(context, value)
            if (!saved) {
                ToolboxDiagnostics.event("boot", "save", DiagnosticResult.FAILURE, "开机恢复偏好写入失败")
                return@SettingSwitch
            }
            logAction("boot", "toggle", "开机自动恢复=$value", DiagnosticResult.SUCCESS)
            refresh()
        }
        ActionRow(
            primaryLabel = "电池优化设置",
            onPrimary = {
                logAction("background", "settings", "打开电池优化设置")
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { error -> ToolboxDiagnostics.eventChain("background", "settings", "打开电池优化设置失败", error) }
            },
            secondaryLabel = "停止本次开机等待",
            onSecondary = {
                BootRestoreService.stop(context)
                logAction("boot", "stop", "用户停止本次开机等待", DiagnosticResult.SUCCESS)
                refresh()
            }
        )
        ActionRow(primaryLabel = "刷新恢复状态", onPrimary = { refresh(); logAction("boot", "refresh", "用户刷新恢复状态") })
    }
}

private fun refreshStatus(context: Context): String {
    val snapshot = ToolboxPreferences.readLegacySnapshot(context)
    return buildString {
        append("最近启动信号：${snapshot.bootLastSignal ?: "无"}；")
        append("恢复阶段：${snapshot.bootLastStage ?: "无"}；")
        append("实时状态：${snapshot.bootLiveStatus ?: "无"}；")
        append("本次开机可启动：${ToolboxPreferences.shouldStartThisBoot(context)}")
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean = runCatching {
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    power.isIgnoringBatteryOptimizations(context.packageName)
}.getOrDefault(false)
