package dev.deepal.toolbox.hud

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSessionManager
import android.provider.Settings
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

data class HudState(
    val notificationAccess: Boolean,
    val enabled: Boolean,
    val mediaSessions: Int,
    val privateChannelAvailable: Boolean,
    val message: String
)

object HudGateway {
    private const val PREFS = "hud-lyrics-v1"

    fun state(context: Context): HudState {
        ToolboxDiagnostics.initialize(context.applicationContext)
        val enabled = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false)
        val component = ComponentName(context, "dev.deepal.toolbox.hud.HudLyricsNotificationListenerService")
        val allowed = runCatching {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            !flat.isNullOrBlank() && flat.split(':').any { value ->
                ComponentName.unflattenFromString(value)?.packageName == component.packageName
            }
        }.getOrDefault(false)
        val sessions = runCatching {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            manager.getActiveSessions(component).size
        }.getOrElse { error ->
            ToolboxDiagnostics.event("hud", "media_sessions", DiagnosticResult.FAILURE, "读取媒体会话失败：${error.javaClass.simpleName}")
            0
        }
        val message = when {
            !allowed -> "需要开启通知与媒体会话访问权限"
            !enabled -> "HUD 歌词桥已停用"
            sessions == 0 -> "未发现正在播放的媒体会话"
            else -> "已读取媒体会话；车机私有 HUD 通道尚未接入"
        }
        val state = HudState(allowed, enabled, sessions, false, message)
        ToolboxDiagnostics.event(
            "hud", "state", DiagnosticResult.SUCCESS,
            "权限=$allowed 启用=$enabled 媒体会话=$sessions 私有通道=未接入"
        )
        ToolboxDiagnostics.event(
            "hud", "capability", DiagnosticResult.FAILURE,
            "Kotlin 原生版未连接 TINNOVE/InCall DSI 私有通道；不会假装已把歌词送到车机 HUD"
        )
        return state
    }

    fun setEnabled(context: Context, enabled: Boolean): Result<Unit> = runCatching {
        val current = state(context)
        if (enabled && !current.notificationAccess) {
            throw IllegalStateException("请先开启通知与媒体会话访问权限")
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", enabled).apply()
        ToolboxDiagnostics.event("hud", "enabled", DiagnosticResult.SUCCESS, "启用=$enabled；私有 HUD 通道仍未接入")
    }.onFailure { error -> ToolboxDiagnostics.eventChain("hud", "enabled", "切换 HUD 歌词桥失败", error) }

    fun openAccessSettings(context: Context): Result<Unit> = runCatching {
        val intent = android.content.Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        ToolboxDiagnostics.event("hud", "access_settings", DiagnosticResult.SUCCESS, "已打开通知访问权限设置")
    }.onFailure { error -> ToolboxDiagnostics.eventChain("hud", "access_settings", "打开权限设置失败", error) }
}
