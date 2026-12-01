package dev.deepal.toolbox.mediacard

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import dev.deepal.toolbox.background.ServiceNotifications
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudLyricsSettings

class MediaCardService : Service() {
    private var publisher: MediaCardPublisher? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ServiceNotifications.ensureChannel(
            this,
            CHANNEL,
            "主页媒体卡片",
            "把正在播放的音乐信息显示到车机主页卡片"
        )
        try {
            ServiceNotifications.startForegroundSpecialUse(this, NOTIFICATION_ID, buildNotification())
        } catch (_: Throwable) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            MediaCardSettings.writeEnabled(this, false)
            shutdown()
            MediaCardSettings.markStopped(this)
            ToolboxDiagnostics.event(MODULE, "stop", DiagnosticResult.SUCCESS, "用户停止主页媒体卡片")
            stopSelf()
            return START_NOT_STICKY
        }
        // 桥回传的 Intent 不带 action，只带 control extra；优先按 extra 识别。
        val control = intent?.getStringExtra(EXTRA_CONTROL).orEmpty()
        if (control.isNotEmpty()) {
            ensurePublisher().handleControl(control)
            return START_STICKY
        }
        // 兼容旧版桥：action=ACTION_CONTROL + control extra 的调用方式。
        if (intent?.action == ACTION_CONTROL) {
            return START_STICKY
        }
        if (!MediaCardSettings.enabled(this)) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        val installed = MediaCardSettings.state(this).installedPackage
        if (installed.isBlank()) {
            MediaCardSettings.writeError(this, "尚未安装卡片来源，请先在「HUD 歌词桥」页安装。")
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!HudLyricsSettings.notificationAccess(this)) {
            MediaCardSettings.writeError(this, "需要允许媒体读取权限，才能读取正在播放的音乐。")
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RESTART) {
            shutdown()
        }
        ensurePublisher()
        ToolboxDiagnostics.event(
            MODULE,
            "service",
            DiagnosticResult.SUCCESS,
            "主页媒体卡片服务运行中；来源=$installed"
        )
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        shutdown()
        MediaCardBridge.stop(this)
        MediaCardSettings.markStopped(this)
        ToolboxDiagnostics.event(MODULE, "stop", DiagnosticResult.SUCCESS, "主页媒体卡片服务结束")
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensurePublisher(): MediaCardPublisher {
        val existing = publisher
        if (existing != null) return existing
        val created = MediaCardPublisher(this).also { it.start() }
        publisher = created
        return created
    }

    private fun shutdown() {
        publisher?.close()
        publisher = null
    }

    private fun buildNotification() = ServiceNotifications.build(
        context = this,
        channel = CHANNEL,
        title = "主页媒体卡片",
        text = "正在把正在播放的音乐信息写入车机主页卡片",
        stopAction = ACTION_STOP,
        target = MediaCardService::class.java,
        notificationId = NOTIFICATION_ID,
        stopLabel = "停止"
    )

    companion object {
        const val ACTION_START = "dev.deepal.toolbox.mediacard.START"
        const val ACTION_RESTART = "dev.deepal.toolbox.mediacard.RESTART"
        const val ACTION_STOP = "dev.deepal.toolbox.mediacard.STOP"
        const val ACTION_CONTROL = "dev.deepal.toolbox.mediacard.CONTROL"
        const val EXTRA_CONTROL = "control"

        private const val MODULE = "mediacard"
        private const val CHANNEL = "media-card-bridge"
        private const val NOTIFICATION_ID = 75

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context): Boolean = request(context, ACTION_START)

        fun restart(context: Context): Boolean = request(context, ACTION_RESTART)

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, MediaCardService::class.java))
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain(MODULE, "stop", "停止主页媒体卡片服务失败", error)
            }
        }

        private fun request(context: Context, action: String): Boolean = runCatching {
            val intent = Intent(context.applicationContext, MediaCardService::class.java)
                .setAction(action)
            context.applicationContext.startForegroundService(intent)
            true
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "service", "启动主页媒体卡片服务失败", error)
        }.getOrDefault(false)
    }
}
