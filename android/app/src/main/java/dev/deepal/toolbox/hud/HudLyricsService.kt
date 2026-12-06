package dev.deepal.toolbox.hud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder

class HudLyricsService : Service() {
    private var engine: HudLyricEngine? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        try {
            startForeground(NOTIFICATION_ID, buildNotification())
        } catch (_: Throwable) {
        }
        ensureEngine()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && ACTION_STOP == intent.action) {
            HudLyricsSettings.writeEnabled(this, false)
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!HudLyricsSettings.enabled(this)) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!HudLyricsSettings.notificationAccess(this)) {
            HudLyricsSettings.writeStopped(this, "需要允许工具箱读取正在播放的音乐。")
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        val active = ensureEngine()
        when (intent?.action) {
            ACTION_REFRESH -> active.refreshNow()
            ACTION_SOURCE_CHANGED -> {
                val source = intent.getStringExtra(EXTRA_SOURCE)
                    ?: HudLyricsSettings.preferredSource(this)
                active.onPreferredSourceChanged(source)
            }
            ACTION_ICON_CHANGED -> {
                val showIcon = if (intent.hasExtra(EXTRA_SHOW_ICON)) {
                    intent.getBooleanExtra(EXTRA_SHOW_ICON, true)
                } else {
                    HudLyricsSettings.showIcon(this)
                }
                active.onShowIconChanged(showIcon)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        shutdown()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureEngine(): HudLyricEngine {
        val existing = engine
        if (existing != null) {
            activeEngine = existing
            return existing
        }
        val created = HudLyricEngine(this, Runnable {
            HudLyricsSettings.writeStopped(this, "媒体读取权限已关闭")
            stopSelf()
        }).also { it.start() }
        engine = created
        activeEngine = created
        return created
    }

    private fun shutdown() {
        val current = engine
        if (current != null) {
            if (activeEngine === current) activeEngine = null
            current.close()
            engine = null
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "HUD 歌词桥",
            NotificationManager.IMPORTANCE_LOW
        )
        channel.description = "把正在播放的音乐歌词同步到车机 HUD"
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stop = Intent(this, HudLyricsService::class.java).setAction(ACTION_STOP)
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val stopPending = PendingIntent.getService(this, 71, stop, pendingFlags)
        val builder = Notification.Builder(this, CHANNEL_ID)
        var icon = resources.getIdentifier("ic_hud_lyrics", "drawable", packageName)
        if (icon == 0) icon = android.R.drawable.ic_media_play
        builder.setSmallIcon(icon)
            .setContentTitle("HUD 歌词桥")
            .setContentText("正在同步正在播放的音乐歌词")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setShowWhen(false)
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                "停止",
                stopPending
            ).build()
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)
        if (open != null) {
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val openPending = PendingIntent.getActivity(this, 72, open, pendingFlags)
            builder.setContentIntent(openPending)
        }
        return builder.build()
    }

    companion object {
        const val ACTION_STOP = "dev.deepal.toolbox.hud.action.STOP"
        const val ACTION_REFRESH = "dev.deepal.toolbox.hud.action.REFRESH"
        const val ACTION_SOURCE_CHANGED = "dev.deepal.toolbox.hud.action.SOURCE_CHANGED"
        const val ACTION_ICON_CHANGED = "dev.deepal.toolbox.hud.action.ICON_CHANGED"
        const val EXTRA_SOURCE = "dev.deepal.toolbox.hud.extra.SOURCE"
        const val EXTRA_SHOW_ICON = "dev.deepal.toolbox.hud.extra.SHOW_ICON"
        private const val CHANNEL_ID = "hud-lyrics-bridge"
        private const val NOTIFICATION_ID = 73

        @Volatile
        private var activeEngine: HudLyricEngine? = null

        internal fun notifyRefresh(): Boolean {
            val current = activeEngine ?: return false
            current.refreshNow()
            return true
        }

        internal fun notifySourceChanged(source: String): Boolean {
            val current = activeEngine ?: return false
            current.onPreferredSourceChanged(source)
            return true
        }

        internal fun notifyShowIconChanged(showIcon: Boolean): Boolean {
            val current = activeEngine ?: return false
            current.onShowIconChanged(showIcon)
            return true
        }
    }
}
