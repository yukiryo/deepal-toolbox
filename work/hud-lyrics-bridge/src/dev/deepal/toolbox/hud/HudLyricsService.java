package dev.deepal.toolbox.hud;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;

public final class HudLyricsService extends Service {
    static final String ACTION_STOP = "dev.deepal.toolbox.hud.action.STOP";
    private static final String CHANNEL_ID = "hud-lyrics-bridge";
    private static final int NOTIFICATION_ID = 73;
    private HudLyricEngine engine;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        try {
            startForeground(NOTIFICATION_ID, notification());
        } catch (Throwable ignored) {
        }
        engine = new HudLyricEngine(this, () -> {
            HudLyricsSettings.writeStopped(this, "媒体读取权限已关闭");
            stopSelf();
        });
        engine.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            HudLyricsSettings.writeEnabled(this, false);
            shutdown();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!HudLyricsSettings.enabled(this)) {
            shutdown();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!HudLyricsSettings.notificationAccess(this)) {
            HudLyricsSettings.writeStopped(this, "需要允许工具箱读取正在播放的音乐。");
            shutdown();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (engine == null) {
            engine = new HudLyricEngine(this, () -> {
                HudLyricsSettings.writeStopped(this, "媒体读取权限已关闭");
                stopSelf();
            });
            engine.start();
        }
        return START_STICKY;
    }

    private void shutdown() {
        if (engine != null) {
            engine.close();
            engine = null;
        }
    }

    @Override
    public void onDestroy() {
        shutdown();
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager manager =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "HUD 歌词桥", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("把正在播放的音乐歌词同步到车机 HUD");
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private Notification notification() {
        Intent stop = new Intent(this, HudLyricsService.class).setAction(ACTION_STOP);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent stopPending = PendingIntent.getService(this, 71, stop, pendingFlags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        int icon = getResources().getIdentifier(
                "ic_hud_lyrics", "drawable", getPackageName());
        if (icon == 0) icon = android.R.drawable.ic_media_play;
        builder.setSmallIcon(icon)
                .setContentTitle("HUD 歌词桥")
                .setContentText("正在同步正在播放的音乐歌词")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setShowWhen(false);
        if (Build.VERSION.SDK_INT >= 23) {
            builder.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                    "停止", stopPending).build());
        } else {
            builder.addAction(android.R.drawable.ic_media_pause, "停止", stopPending);
        }
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (open != null) {
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent openPending = PendingIntent.getActivity(
                    this, 72, open, pendingFlags);
            builder.setContentIntent(openPending);
        }
        return builder.build();
    }
}
