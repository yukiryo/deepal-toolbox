package dev.deepal.toolbox.hud

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import dev.deepal.toolbox.background.ServiceNotifications
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences

class HudLyricsService : Service() {
    data class State(
        val running: Boolean = false,
        val notificationAccess: Boolean = false,
        val mediaSessionCount: Int = 0,
        val playing: Boolean = false,
        val trackPresent: Boolean = false,
        val privateChannelAvailable: Boolean = false,
        val message: String = "未启动"
    )

    companion object {
        const val ACTION_START = "dev.deepal.toolbox.hud.START"
        const val ACTION_STOP = "dev.deepal.toolbox.hud.STOP"
        private const val NOTIFICATION_ID = 4401
        private const val POLL_MS = 2_000L

        @Volatile
        var state: State = State()
            private set

        fun start(context: Context): Boolean = runCatching {
            ToolboxPreferences.setHudLyricsEnabled(context, true)
            val intent = Intent(context, HudLyricsService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
            ToolboxDiagnostics.event("hud-lyrics", "start_requested", DiagnosticResult.START, "用户开启 HUD 歌词桥")
            true
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("hud-lyrics", "start_requested", "启动 HUD 歌词桥失败", error)
        }.getOrDefault(false)

        fun stop(context: Context): Boolean = runCatching {
            ToolboxPreferences.setHudLyricsEnabled(context, false)
            context.startService(Intent(context, HudLyricsService::class.java).setAction(ACTION_STOP))
            ToolboxDiagnostics.event("hud-lyrics", "stop_requested", DiagnosticResult.START, "用户停止 HUD 歌词桥")
            true
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("hud-lyrics", "stop_requested", "停止 HUD 歌词桥失败", error)
        }.getOrDefault(false)

        fun hasNotificationAccess(context: Context): Boolean = runCatching {
            val component = ComponentName(context, HudLyricsNotificationListenerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val manager = context.getSystemService(android.app.NotificationManager::class.java)
                manager?.isNotificationListenerAccessGranted(component) == true
            } else {
                val enabled = android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                enabled.contains(component.flattenToString())
            }
        }.getOrDefault(false)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var poll: Runnable? = null
    private var controllers: List<MediaController> = emptyList()
    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            ToolboxDiagnostics.event(
                "hud-lyrics",
                "media_metadata_changed",
                DiagnosticResult.SUCCESS,
                "媒体元数据已更新；标题与歌词内容不进入日志"
            )
            publish()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            ToolboxDiagnostics.event(
                "hud-lyrics",
                "media_playback_changed",
                DiagnosticResult.SUCCESS,
                "媒体播放状态已更新"
            )
            publish()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finish(startId)
            return START_NOT_STICKY
        }
        return try {
            ServiceNotifications.ensureChannel(
                this,
                ServiceNotifications.HUD_CHANNEL,
                "HUD 歌词桥",
                "读取媒体会话状态并准备车机 HUD 显示"
            )
            val notification = ServiceNotifications.build(
                context = this,
                channel = ServiceNotifications.HUD_CHANNEL,
                title = "HUD 歌词桥运行中",
                text = "正在读取媒体会话状态；车机私有通道需实车验证",
                stopAction = ACTION_STOP,
                target = HudLyricsService::class.java,
                notificationId = NOTIFICATION_ID
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            state = state.copy(running = true, message = "正在读取媒体会话")
            ToolboxDiagnostics.event("hud-lyrics", "foreground_started", DiagnosticResult.SUCCESS, "前台服务已启动")
            poll?.let(handler::removeCallbacks)
            poll = Runnable { refresh(startId) }.also { handler.post(it) }
            START_STICKY
        } catch (error: Throwable) {
            state = state.copy(running = false, message = "启动失败")
            ToolboxDiagnostics.eventChain("hud-lyrics", "foreground_started", "HUD 前台服务启动失败", error)
            finish(startId)
            START_NOT_STICKY
        }
    }

    private fun refresh(startId: Int) {
        try {
            val access = hasNotificationAccess(this)
            if (!access) {
                unregisterControllers()
                state = State(
                    running = true,
                    notificationAccess = false,
                    message = "需要通知访问权限以读取媒体会话"
                )
                ToolboxDiagnostics.event("hud-lyrics", "permission_state", DiagnosticResult.FAILURE, "通知监听权限未授予")
            } else {
                val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                val component = ComponentName(this, HudLyricsNotificationListenerService::class.java)
                val found = runCatching { manager.getActiveSessions(component) }
                    .onFailure { error ->
                        ToolboxDiagnostics.eventChain("hud-lyrics", "media_sessions", "读取活动媒体会话失败", error)
                    }
                    .getOrDefault(emptyList())
                unregisterControllers()
                controllers = found
                controllers.forEach { it.registerCallback(callback, handler) }
                publish()
                ToolboxDiagnostics.event(
                    "hud-lyrics",
                    "private_channel",
                    DiagnosticResult.FAILURE,
                    "Kotlin 原生版尚未连接车机 InCall DSI 私有通道；当前仅完成标准媒体会话读取"
                )
            }
            poll?.let { handler.postDelayed(it, POLL_MS) }
        } catch (error: Throwable) {
            ToolboxDiagnostics.eventChain("hud-lyrics", "refresh", "HUD 状态刷新异常", error)
            poll?.let { handler.postDelayed(it, POLL_MS) }
        }
    }

    private fun publish() {
        val playing = controllers.any { controller ->
            controller.playbackState?.state == PlaybackState.STATE_PLAYING
        }
        val trackPresent = controllers.any { controller ->
            controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.isNotBlank() == true
        }
        state = State(
            running = true,
            notificationAccess = hasNotificationAccess(this),
            mediaSessionCount = controllers.size,
            playing = playing,
            trackPresent = trackPresent,
            privateChannelAvailable = false,
            message = "标准媒体会话已读取；车机私有 HUD 通道未连接"
        )
        ToolboxDiagnostics.event(
            "hud-lyrics",
            "state",
            DiagnosticResult.SUCCESS,
            "会话数=${controllers.size}；播放=$playing；有曲目=$trackPresent；私有通道=未连接"
        )
    }

    private fun unregisterControllers() {
        controllers.forEach { controller ->
            runCatching { controller.unregisterCallback(callback) }
        }
        controllers = emptyList()
    }

    override fun onDestroy() {
        poll?.let(handler::removeCallbacks)
        unregisterControllers()
        state = State(message = "已停止")
        stopForeground(STOP_FOREGROUND_REMOVE)
        ToolboxDiagnostics.event("hud-lyrics", "foreground_stopped", DiagnosticResult.SUCCESS, "HUD 服务结束")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun finish(startId: Int) {
        unregisterControllers()
        state = State(message = "已停止")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }
}
