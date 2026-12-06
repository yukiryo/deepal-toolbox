package dev.deepal.toolbox.hud

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import org.json.JSONObject

internal object HudLyricsSettings {
    const val PREFS = "hud-lyrics-v1"
    const val LISTENER_CLASS = "dev.deepal.toolbox.hud.HudLyricsNotificationListenerService"
    private const val PURE_MUSIC_DISPLAY = "pureMusicDisplay"
    private const val PURE_MUSIC_CUSTOM = "pureMusicCustom"
    private const val UNMATCHED_DISPLAY = "unmatchedDisplay"
    private const val UNMATCHED_CUSTOM = "unmatchedCustom"
    private const val PREFERRED_SOURCE = "preferredSource"
    private const val SOURCE_LATENCIES = "sourceLatencies"
    private const val SHOW_ICON = "showIcon"

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean =
        preferences(context).getBoolean("enabled", false)

    fun writeEnabled(context: Context, enabled: Boolean): Boolean =
        preferences(context).edit().putBoolean("enabled", enabled).commit()

    fun showIcon(context: Context): Boolean =
        preferences(context).getBoolean(SHOW_ICON, true)

    fun writeShowIcon(context: Context, showIcon: Boolean): Boolean =
        preferences(context).edit().putBoolean(SHOW_ICON, showIcon).commit()

    fun preferredSource(context: Context): String = HudLyricSources.normalize(
        preferences(context).getString(PREFERRED_SOURCE, HudLyricSources.SOURCE_AUTO)
    )

    fun writePreferredSource(context: Context, source: String?): Boolean =
        preferences(context).edit()
            .putString(PREFERRED_SOURCE, HudLyricSources.normalize(source))
            .commit()

    fun sourceLatencies(context: Context): Map<String, Long> {
        return try {
            val raw = preferences(context).getString(SOURCE_LATENCIES, "{}")
            val json = JSONObject(if (raw.isNullOrEmpty()) "{}" else raw)
            parseSourceLatencies(json)
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun writeSourceLatencies(context: Context, latencies: Map<String, Long>) {
        try {
            preferences(context).edit()
                .putString(SOURCE_LATENCIES, encodeSourceLatencies(latencies).toString())
                .apply()
        } catch (_: Throwable) {
        }
    }

    internal fun parseSourceLatencies(json: JSONObject?): Map<String, Long> {
        if (json == null) return emptyMap()
        val result = LinkedHashMap<String, Long>()
        for (provider in HudLyricSources.PROVIDERS) {
            if (!json.has(provider) || json.isNull(provider)) continue
            val raw = json.optLong(provider, Long.MIN_VALUE)
            if (raw == Long.MIN_VALUE) continue
            result[provider] = if (raw > 0L) raw else -1L
        }
        return result
    }

    internal fun encodeSourceLatencies(latencies: Map<String, Long>): JSONObject {
        val json = JSONObject()
        for (provider in HudLyricSources.PROVIDERS) {
            val value = latencies[provider] ?: continue
            json.put(provider, if (value > 0L) value else -1L)
        }
        return json
    }

    fun pureMusicDisplay(context: Context): String = HudDisplaySettings.normalizeMode(
        preferences(context).getString(PURE_MUSIC_DISPLAY, HudDisplaySettings.MODE_DEFAULT)
    )

    fun pureMusicCustom(context: Context): String = HudDisplaySettings.cleanCustom(
        preferences(context).getString(PURE_MUSIC_CUSTOM, "")
    )

    fun unmatchedDisplay(context: Context): String = HudDisplaySettings.normalizeMode(
        preferences(context).getString(UNMATCHED_DISPLAY, HudDisplaySettings.MODE_DEFAULT)
    )

    fun unmatchedCustom(context: Context): String = HudDisplaySettings.cleanCustom(
        preferences(context).getString(UNMATCHED_CUSTOM, "")
    )

    fun writeDisplay(
        context: Context,
        pureMusic: Boolean,
        mode: String?,
        custom: String?
    ): Boolean {
        val normalized = HudDisplaySettings.normalizeMode(mode)
        val cleaned = HudDisplaySettings.cleanCustom(custom)
        val editor = preferences(context).edit()
        if (pureMusic) {
            editor.putString(PURE_MUSIC_DISPLAY, normalized)
                .putString(PURE_MUSIC_CUSTOM, cleaned)
        } else {
            editor.putString(UNMATCHED_DISPLAY, normalized)
                .putString(UNMATCHED_CUSTOM, cleaned)
        }
        return editor.commit()
    }

    fun pureMusicText(context: Context, title: String?): String = HudDisplaySettings.text(
        pureMusicDisplay(context),
        pureMusicCustom(context),
        title,
        HudDisplaySettings.DEFAULT_PURE_MUSIC
    )

    fun unmatchedText(context: Context, title: String?): String = HudDisplaySettings.text(
        unmatchedDisplay(context),
        unmatchedCustom(context),
        title,
        HudDisplaySettings.DEFAULT_UNMATCHED
    )

    fun notificationAccess(context: Context): Boolean {
        val component = listenerComponent(context)
        return try {
            if (Build.VERSION.SDK_INT >= 27) {
                val manager =
                    context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                manager != null && manager.isNotificationListenerAccessGranted(component)
            } else {
                val enabled = Settings.Secure.getString(
                    context.contentResolver, "enabled_notification_listeners"
                )
                enabled != null && enabled.contains(component.flattenToString())
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun listenerComponent(context: Context): ComponentName =
        ComponentName(context.packageName, LISTENER_CLASS)

    fun writeRuntime(context: Context, runtime: JSONObject) {
        try {
            runtime.put("heartbeat", System.currentTimeMillis())
            preferences(context).edit()
                .putString("runtime", runtime.toString())
                .apply()
        } catch (_: Throwable) {
        }
    }

    fun writeStopped(context: Context, message: String?) {
        try {
            val runtime = JSONObject()
                .put("running", false)
                .put("phase", "stopped")
                .put("dsiConnected", false)
                .put("focusGranted", false)
                .put("lyricState", "waiting")
                .put("lastError", message ?: "")
            writeRuntime(context, runtime)
        } catch (_: Throwable) {
        }
    }

    fun runtime(context: Context): JSONObject {
        return try {
            val json = preferences(context).getString("runtime", "{}")
            JSONObject(if (json.isNullOrEmpty()) "{}" else json)
        } catch (_: Throwable) {
            JSONObject()
        }
    }

    fun stateJson(context: Context): String {
        return try {
            val enabled = enabled(context)
            val access = notificationAccess(context)
            val runtime = runtime(context)
            val heartbeat = runtime.optLong("heartbeat", 0L)
            val running = enabled && access &&
                runtime.optBoolean("running", false) &&
                System.currentTimeMillis() - heartbeat < 6500
            val state = JSONObject()
                .put("enabled", enabled)
                .put("notificationAccess", access)
                .put("running", running)
                .put("dsiConnected", running && runtime.optBoolean("dsiConnected", false))
                .put("focusGranted", running && runtime.optBoolean("focusGranted", false))
                .put("targetPackage", if (running) runtime.optString("targetPackage", "") else "")
                .put("appLabel", if (running) runtime.optString("appLabel", "") else "")
                .put("songTitle", if (running) runtime.optString("songTitle", "") else "")
                .put("artist", if (running) runtime.optString("artist", "") else "")
                .put("album", if (running) runtime.optString("album", "") else "")
                .put(
                    "lyricState",
                    if (running) runtime.optString("lyricState", "waiting") else "waiting"
                )
                .put("currentLyric", if (running) runtime.optString("currentLyric", "") else "")
                .put("nextLyric", if (running) runtime.optString("nextLyric", "") else "")
                .put("next2Lyric", if (running) runtime.optString("next2Lyric", "") else "")
                .put("lyricsMessage", if (running) runtime.optString("lyricsMessage", "") else "")
                .put("cached", running && runtime.optBoolean("cached", false))
                .put("hudVisible", running && runtime.optBoolean("hudVisible", false))
                .put(
                    "matchElapsedMs",
                    if (running) runtime.optLong("matchElapsedMs", 0L) else 0L
                )
                .put("matchSource", if (running) runtime.optString("matchSource", "") else "")
                .put("matchSummary", if (running) runtime.optString("matchSummary", "") else "")
                .put("lastError", runtime.optString("lastError", ""))
                .put("pureMusicDisplay", pureMusicDisplay(context))
                .put("pureMusicCustom", pureMusicCustom(context))
                .put("unmatchedDisplay", unmatchedDisplay(context))
                .put("unmatchedCustom", unmatchedCustom(context))
                .put("preferredSource", preferredSource(context))
                .put("sourceLatencies", encodeSourceLatencies(sourceLatencies(context)))
                .put("showIcon", showIcon(context))
                .put("updatedAt", heartbeat)
            if (!access) {
                state.put("lastError", "需要允许工具箱读取正在播放的音乐。")
            } else if (!enabled) {
                state.put("lastError", "")
            }
            state.toString()
        } catch (_: Throwable) {
            "{\"enabled\":false,\"notificationAccess\":false,\"running\":false," +
                "\"dsiConnected\":false,\"focusGranted\":false," +
                "\"lyricState\":\"waiting\",\"lastError\":\"状态读取失败，请重试\"}"
        }
    }
}
