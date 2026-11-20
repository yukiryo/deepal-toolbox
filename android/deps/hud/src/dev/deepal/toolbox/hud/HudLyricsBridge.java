package dev.deepal.toolbox.hud;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

import org.json.JSONObject;

public final class HudLyricsBridge {
    public interface DiagnosticsSink extends HudDiagnostics.Sink {
        @Override
        void onEvent(String stage, String result, String detail);
    }

    private HudLyricsBridge() {
    }

    public static void setDiagnosticsSink(DiagnosticsSink sink) {
        HudDiagnostics.setSink(sink);
    }

    public static String state(Context context) {
        return HudLyricsSettings.stateJson(context);
    }

    public static boolean enabled(Context context) {
        return HudLyricsSettings.enabled(context);
    }

    public static boolean hasAccess(Context context) {
        return HudLyricsSettings.notificationAccess(context);
    }

    public static String setEnabled(Context context, boolean enabled) {
        Context app = context.getApplicationContext();
        if (!HudLyricsSettings.writeEnabled(app, enabled)) {
            writeError(app, "设置未能保存，请重试。");
            return HudLyricsSettings.stateJson(app);
        }
        if (enabled) {
            if (HudLyricsSettings.notificationAccess(app)) {
                start(app);
            } else {
                HudLyricsSettings.writeStopped(app, "需要允许工具箱读取正在播放的音乐。");
            }
        } else {
            stop(app);
        }
        return HudLyricsSettings.stateJson(app);
    }

    public static String setPureMusicDisplay(Context context, String mode, String custom) {
        return setDisplay(context, true, mode, custom);
    }

    public static String setUnmatchedDisplay(Context context, String mode, String custom) {
        return setDisplay(context, false, mode, custom);
    }

    public static String ensure(Context context) {
        Context app = context.getApplicationContext();
        if (!HudLyricsSettings.enabled(app)) return HudLyricsSettings.stateJson(app);
        if (!HudLyricsSettings.notificationAccess(app)) {
            HudLyricsSettings.writeStopped(app, "需要允许工具箱读取正在播放的音乐。");
            return HudLyricsSettings.stateJson(app);
        }
        start(app);
        return HudLyricsSettings.stateJson(app);
    }

    public static boolean restore(Context context) {
        Context app = context.getApplicationContext();
        if (!HudLyricsSettings.enabled(app) || !HudLyricsSettings.notificationAccess(app)) {
            return false;
        }
        return start(app);
    }

    public static void openAccessSettings(Activity activity) {
        Intent detail = null;
        try {
            detail = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
            detail.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    HudLyricsSettings.listenerComponent(activity).flattenToString());
            activity.startActivity(detail);
            return;
        } catch (Throwable ignored) {
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (Throwable ignored) {
            try {
                activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Throwable ignoredAgain) {
            }
        }
    }

    private static boolean start(Context context) {
        try {
            Intent intent = new Intent(context, HudLyricsService.class);
            context.startForegroundService(intent);
            return true;
        } catch (Throwable error) {
            writeError(context, "HUD 歌词桥未能启动，请重新打开工具箱后再试。");
            return false;
        }
    }

    private static String setDisplay(Context context, boolean pureMusic,
                                     String mode, String custom) {
        Context app = context.getApplicationContext();
        if (!HudLyricsSettings.writeDisplay(app, pureMusic, mode, custom)) {
            writeError(app, "显示设置未能保存，请重试。");
        }
        return HudLyricsSettings.stateJson(app);
    }

    private static void stop(Context context) {
        try {
            context.stopService(new Intent(context, HudLyricsService.class));
        } catch (Throwable ignored) {
        }
        HudLyricsSettings.writeStopped(context, "");
    }

    private static void writeError(Context context, String message) {
        try {
            JSONObject runtime = HudLyricsSettings.runtime(context)
                    .put("running", false)
                    .put("phase", "failed")
                    .put("lastError", message);
            HudLyricsSettings.writeRuntime(context, runtime);
        } catch (Throwable ignored) {
        }
    }
}
