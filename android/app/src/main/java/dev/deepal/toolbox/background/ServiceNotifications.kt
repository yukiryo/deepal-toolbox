package dev.deepal.toolbox.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R

internal object ServiceNotifications {
    const val BACKGROUND_CHANNEL = "background-protection"
    const val BOOT_CHANNEL = "boot-start"
    const val HUD_CHANNEL = "hud-lyrics-bridge"
    const val AMBIENT_CHANNEL = "ambient-rhythm"
    const val ISLAND_CHANNEL = "scene-island-service"

    fun ensureChannel(context: Context, id: String, title: String, description: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(id) != null) return
        val channel = NotificationChannel(id, title, NotificationManager.IMPORTANCE_LOW).apply {
            this.description = description
        }
        manager.createNotificationChannel(channel)
    }

    fun startForegroundSpecialUse(service: Service, notificationId: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            service.startForeground(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            service.startForeground(notificationId, notification)
        }
    }

    fun build(
        context: Context,
        channel: String,
        title: String,
        text: String,
        stopAction: String,
        target: Class<*>,
        notificationId: Int,
        stopLabel: String = "停止",
        extraAction: Pair<String, PendingIntent>? = null
    ): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(
            context,
            notificationId,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            flags
        )
        val stop = PendingIntent.getService(
            context,
            notificationId + 1,
            Intent(context, target).setAction(stopAction),
            flags
        )
        val builder = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_toolbox)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, stopLabel, stop).build())
        extraAction?.let { (label, pending) ->
            builder.addAction(Notification.Action.Builder(null, label, pending).build())
        }
        return builder.build()
    }
}
