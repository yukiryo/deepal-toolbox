package dev.deepal.toolbox.hud;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONObject;

final class HudLyricsSettings {
    static final String PREFS = "hud-lyrics-v1";
    static final String LISTENER_CLASS =
            "dev.deepal.toolbox.hud.HudLyricsNotificationListenerService";
    private static final String PURE_MUSIC_DISPLAY = "pureMusicDisplay";
    private static final String PURE_MUSIC_CUSTOM = "pureMusicCustom";
    private static final String UNMATCHED_DISPLAY = "unmatchedDisplay";
    private static final String UNMATCHED_CUSTOM = "unmatchedCustom";

    private HudLyricsSettings() {
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) {
        return preferences(context).getBoolean("enabled", false);
    }

    static boolean writeEnabled(Context context, boolean enabled) {
        return preferences(context).edit().putBoolean("enabled", enabled).commit();
    }

    static String pureMusicDisplay(Context context) {
        return HudDisplaySettings.normalizeMode(
                preferences(context).getString(PURE_MUSIC_DISPLAY, HudDisplaySettings.MODE_DEFAULT));
    }

    static String pureMusicCustom(Context context) {
        return HudDisplaySettings.cleanCustom(
                preferences(context).getString(PURE_MUSIC_CUSTOM, ""));
    }

    static String unmatchedDisplay(Context context) {
        return HudDisplaySettings.normalizeMode(
                preferences(context).getString(UNMATCHED_DISPLAY, HudDisplaySettings.MODE_DEFAULT));
    }

    static String unmatchedCustom(Context context) {
        return HudDisplaySettings.cleanCustom(
                preferences(context).getString(UNMATCHED_CUSTOM, ""));
    }

    static boolean writeDisplay(Context context, boolean pureMusic, String mode, String custom) {
        String normalized = HudDisplaySettings.normalizeMode(mode);
        String cleaned = HudDisplaySettings.cleanCustom(custom);
        SharedPreferences.Editor editor = preferences(context).edit();
        if (pureMusic) {
            editor.putString(PURE_MUSIC_DISPLAY, normalized)
                    .putString(PURE_MUSIC_CUSTOM, cleaned);
        } else {
            editor.putString(UNMATCHED_DISPLAY, normalized)
                    .putString(UNMATCHED_CUSTOM, cleaned);
        }
        return editor.commit();
    }

    static String pureMusicText(Context context, String title) {
        return HudDisplaySettings.text(
                pureMusicDisplay(context),
                pureMusicCustom(context),
                title,
                HudDisplaySettings.DEFAULT_PURE_MUSIC);
    }

    static String unmatchedText(Context context, String title) {
        return HudDisplaySettings.text(
                unmatchedDisplay(context),
                unmatchedCustom(context),
                title,
                HudDisplaySettings.DEFAULT_UNMATCHED);
    }

    static boolean notificationAccess(Context context) {
        ComponentName component = listenerComponent(context);
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                NotificationManager manager =
                        (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
                return manager != null
                        && manager.isNotificationListenerAccessGranted(component);
            }
            String enabled = Settings.Secure.getString(
                    context.getContentResolver(), "enabled_notification_listeners");
            return enabled != null && enabled.contains(component.flattenToString());
        } catch (Throwable ignored) {
            return false;
        }
    }

    static ComponentName listenerComponent(Context context) {
        return new ComponentName(context.getPackageName(), LISTENER_CLASS);
    }

    static void writeRuntime(Context context, JSONObject runtime) {
        try {
            runtime.put("heartbeat", System.currentTimeMillis());
            preferences(context).edit()
                    .putString("runtime", runtime.toString())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    static void writeStopped(Context context, String message) {
        try {
            JSONObject runtime = new JSONObject()
                    .put("running", false)
                    .put("phase", "stopped")
                    .put("dsiConnected", false)
                    .put("focusGranted", false)
                    .put("lyricState", "waiting")
                    .put("lastError", message == null ? "" : message);
            writeRuntime(context, runtime);
        } catch (Throwable ignored) {
        }
    }

    static JSONObject runtime(Context context) {
        try {
            String json = preferences(context).getString("runtime", "{}");
            return new JSONObject(json == null ? "{}" : json);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    static String stateJson(Context context) {
        try {
            boolean enabled = enabled(context);
            boolean access = notificationAccess(context);
            JSONObject runtime = runtime(context);
            long heartbeat = runtime.optLong("heartbeat", 0);
            boolean running = enabled && access
                    && runtime.optBoolean("running", false)
                    && System.currentTimeMillis() - heartbeat < 6500;
            JSONObject state = new JSONObject()
                    .put("enabled", enabled)
                    .put("notificationAccess", access)
                    .put("running", running)
                    .put("dsiConnected", running && runtime.optBoolean("dsiConnected", false))
                    .put("focusGranted", running && runtime.optBoolean("focusGranted", false))
                    .put("targetPackage", running ? runtime.optString("targetPackage", "") : "")
                    .put("appLabel", running ? runtime.optString("appLabel", "") : "")
                    .put("songTitle", running ? runtime.optString("songTitle", "") : "")
                    .put("artist", running ? runtime.optString("artist", "") : "")
                    .put("album", running ? runtime.optString("album", "") : "")
                    .put("lyricState", running ? runtime.optString("lyricState", "waiting") : "waiting")
                    .put("currentLyric", running ? runtime.optString("currentLyric", "") : "")
                    .put("nextLyric", running ? runtime.optString("nextLyric", "") : "")
                    .put("next2Lyric", running ? runtime.optString("next2Lyric", "") : "")
                    .put("lyricsMessage", running ? runtime.optString("lyricsMessage", "") : "")
                    .put("cached", running && runtime.optBoolean("cached", false))
                    .put("hudVisible", running && runtime.optBoolean("hudVisible", false))
                    .put("matchElapsedMs", running ? runtime.optLong("matchElapsedMs", 0L) : 0L)
                    .put("matchSource", running ? runtime.optString("matchSource", "") : "")
                    .put("matchSummary", running ? runtime.optString("matchSummary", "") : "")
                    .put("lastError", runtime.optString("lastError", ""))
                    .put("pureMusicDisplay", pureMusicDisplay(context))
                    .put("pureMusicCustom", pureMusicCustom(context))
                    .put("unmatchedDisplay", unmatchedDisplay(context))
                    .put("unmatchedCustom", unmatchedCustom(context))
                    .put("updatedAt", heartbeat);
            if (!access) {
                state.put("lastError", "需要允许工具箱读取正在播放的音乐。");
            } else if (!enabled) {
                state.put("lastError", "");
            }
            return state.toString();
        } catch (Throwable ignored) {
            return "{\"enabled\":false,\"notificationAccess\":false,\"running\":false,"
                    + "\"dsiConnected\":false,\"focusGranted\":false,"
                    + "\"lyricState\":\"waiting\",\"lastError\":\"状态读取失败，请重试\"}";
        }
    }
}
