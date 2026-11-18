package dev.deepal.toolbox.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Adb
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector

enum class ToolId(val label: String, val description: String, val icon: ImageVector) {
    MODIFY_APK("修改 APK", "为应用加入分屏兼容或应用内 DPI 工具", Icons.Filled.Build),
    AUTO_SCALE("应用自动缩放", "为多个应用分别设置缩放比例，打开时自动生效", Icons.Filled.FormatSize),
    FORCE_LANDSCAPE("强制锁定横屏", "开启后持续保持横屏，可随时停止", Icons.Filled.AspectRatio),
    HUD_LYRICS("HUD 歌词桥", "把正在播放的音乐同步歌词送到车机 HUD", Icons.Filled.MusicNote),
    INSTALL_APK("安装 APK", "Shizuku 本机安装，或通过 ADB 安装到其他设备", Icons.Filled.Adb),
    BACKGROUND_BOOT("后台与开机", "保持后台，并在开机或快速唤醒后恢复已开启功能", Icons.Filled.Settings);

    val module: String get() = name.lowercase()
}

val toolIds: List<ToolId> = ToolId.entries.toList()
