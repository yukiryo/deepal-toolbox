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

    /**
     * 氛围灯等可按需开启麦克风的前台服务：
     * - 未请求麦克风时仅挂 SPECIAL_USE（开机自启完全安全）；
     * - 请求麦克风时尝试升级为 SPECIAL_USE | MICROPHONE，若遇 Android 14+ 后台启动限制抛 SecurityException，
     *   自动回退为 SPECIAL_USE 并返回 false，由调用方安全降级回系统混音，绝不阻断服务启动。
     */
    fun startForegroundSpecialUseOrMic(
        service: Service,
        notificationId: Int,
        notification: Notification,
        withMicrophone: Boolean
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            service.startForeground(notificationId, notification)
            return withMicrophone
        }
        if (!withMicrophone) {
            service.startForeground(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            return false
        }
        return try {
            service.startForeground(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
            true
        } catch (_: SecurityException) {
            service.startForeground(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            false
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
