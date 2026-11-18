package dev.deepal.toolbox.tools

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
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.hud.HudLyricsService
import dev.deepal.toolbox.ui.ActionRow
import dev.deepal.toolbox.ui.SettingSwitch
import dev.deepal.toolbox.ui.ToolScaffold
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult

@Composable
fun HudLyricsTool() {
    val context = LocalContext.current
    var state by remember { mutableStateOf(HudGateway.state(context)) }

    fun refresh() { state = HudGateway.state(context) }

    ToolScaffold(
        title = "HUD 歌词桥",
        description = "读取标准媒体会话，并把当前、下一句、下下句歌词送到车机 HUD。",
        status = state.message
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("通知与媒体会话权限：${if (state.notificationAccess) "已允许" else "未允许"}")
                Text("活动媒体会话：${state.mediaSessions}")
                Text("车机私有 HUD 通道：${if (state.privateChannelAvailable) "已连接" else "未接入"}")
                if (!state.privateChannelAvailable) {
                    Text("当前原生版不会假装歌词已经显示到仪表；这是明确的能力边界。")
                }
            }
        }
        SettingSwitch("启用 HUD 歌词桥", state.enabled) { value ->
            val result = HudGateway.setEnabled(context, value)
            logResult("hud", "toggle", if (value) "启用 HUD 歌词桥" else "停用 HUD 歌词桥", result)
            val serviceResult = if (value) HudLyricsService.start(context) else HudLyricsService.stop(context)
            logAction("hud", "service", "${if (value) "启用" else "停用"} HUD 服务：结果=$serviceResult")
            refresh()
        }
        ActionRow(
            primaryLabel = "打开权限设置",
            onPrimary = {
                val result = HudGateway.openAccessSettings(context)
                logResult("hud", "settings", "打开通知访问权限设置", result)
                refresh()
            },
            secondaryLabel = "刷新状态",
            onSecondary = { refresh(); logAction("hud", "refresh", "用户刷新 HUD 状态") }
        )
    }
}
