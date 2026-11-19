package dev.deepal.toolbox.hud;

import android.service.notification.NotificationListenerService;

/**
 * Exists only to grant this app access to active MediaSession metadata.
 * No notification content is read, copied, logged or persisted.
 */
public final class HudLyricsNotificationListenerService extends NotificationListenerService {
}
