package dev.deepal.toolbox.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.deepal.toolbox.MainActivity

internal object ServiceNotifications {
    const val BACKGROUND_CHANNEL = "background-protection"
    const val BOOT_CHANNEL = "boot-start"
    const val LANDSCAPE_CHANNEL = "force-landscape"
    const val HUD_CHANNEL = "hud-lyrics-bridge"

    fun ensureChannel(context: Context, id: String, title: String, description: String) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(id) != null) return
        val channel = NotificationChannel(id, title, NotificationManager.IMPORTANCE_LOW).apply {
            this.description = description
        }
        manager.createNotificationChannel(channel)
    }

    fun build(
        context: Context,
        channel: String,
        title: String,
        text: String,
        stopAction: String,
        target: Class<*>,
        notificationId: Int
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
        val builder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            Notification.Builder(context, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
    }
}
