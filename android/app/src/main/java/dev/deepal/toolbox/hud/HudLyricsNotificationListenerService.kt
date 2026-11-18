package dev.deepal.toolbox.hud

import android.service.notification.NotificationListenerService
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

class HudLyricsNotificationListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        ToolboxDiagnostics.initialize(applicationContext)
        ToolboxDiagnostics.event(
            "hud-lyrics",
            "notification_access_connected",
            DiagnosticResult.SUCCESS,
            "通知监听已连接；仅用于读取标准媒体会话，不读取通知正文"
        )
    }

    override fun onListenerDisconnected() {
        ToolboxDiagnostics.event(
            "hud-lyrics",
            "notification_access_disconnected",
            DiagnosticResult.FAILURE,
            "通知监听已断开"
        )
        super.onListenerDisconnected()
    }
}
