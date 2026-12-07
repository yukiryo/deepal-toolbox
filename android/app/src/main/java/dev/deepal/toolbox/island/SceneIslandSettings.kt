package dev.deepal.toolbox.island

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudLyricsBridge
import java.util.Locale

enum class SceneIslandDisplayMode(
    val id: String,
    val label: String,
    val description: String
) {
    TITLE("title", "显示歌名", "切歌时弹出一次，体验最接近原厂（推荐）"),
    LYRICS("lyrics", "实时歌词", "同步刷新歌词；受车机系统限制每换一句会播弹跳动效");

    companion object {
        fun fromId(id: String?): SceneIslandDisplayMode {
            val normalized = id?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.id == normalized } ?: TITLE
        }
    }
}

data class SceneIslandState(
    val enabled: Boolean = false,
    val displayModeId: String = SceneIslandDisplayMode.TITLE.id,
    val lastOutcome: String = "",
    val lastPackage: String = "",
    val lastAppLabel: String = "",
    val lastTitle: String = "",
    val lastDisplayText: String = "",
    val lastIconKey: String = "",
    val lastYieldReason: String = "",
    val lastError: String = "",
    val lastHeartbeat: Long = 0L
) {
    val displayMode: SceneIslandDisplayMode
        get() = SceneIslandDisplayMode.fromId(displayModeId)

    val running: Boolean
        get() = enabled && lastHeartbeat > 0L &&
            System.currentTimeMillis() - lastHeartbeat < SceneIslandSettings.RUNNING_WINDOW_MS
}

object SceneIslandSettings {
    const val PREFS = "scene-island-v1"
    const val MODULE = "island"

    const val OUTCOME_IDLE = "idle"
    const val OUTCOME_SHOWING_TITLE = "showing_title"
    const val OUTCOME_SHOWING_LYRIC = "showing_lyric"
    const val OUTCOME_SEARCHING = "searching"
    const val OUTCOME_YIELD_NATIVE = "yield_native"
    const val OUTCOME_YIELD_CALL = "yield_call"
    const val OUTCOME_PAUSED = "paused"
    const val OUTCOME_NO_ACCESS = "no_access"
    const val OUTCOME_NO_NOTIFY = "no_notify"
    const val OUTCOME_STOPPED = "stopped"
    const val OUTCOME_ERROR = "error"

    internal const val RUNNING_WINDOW_MS = 5_000L

    private const val ENABLED = "enabled"
    private const val DISPLAY_MODE_ID = "displayModeId"
    private const val LAST_OUTCOME = "lastOutcome"
    private const val LAST_PACKAGE = "lastPackage"
    private const val LAST_APP_LABEL = "lastAppLabel"
    private const val LAST_TITLE = "lastTitle"
    private const val LAST_DISPLAY_TEXT = "lastDisplayText"
    private const val LAST_ICON_KEY = "lastIconKey"
    private const val LAST_YIELD_REASON = "lastYieldReason"
    private const val LAST_ERROR = "lastError"
    private const val LAST_HEARTBEAT = "lastHeartbeat"

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = preferences(context).getBoolean(ENABLED, false)

    fun displayMode(context: Context): SceneIslandDisplayMode =
        SceneIslandDisplayMode.fromId(preferences(context).getString(DISPLAY_MODE_ID, SceneIslandDisplayMode.TITLE.id))

    fun hasNotificationAccess(context: Context): Boolean =
        HudLyricsBridge.hasAccess(context)

    fun hasRuntimeNotificationPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun areSystemNotificationsEnabled(context: Context): Boolean = runCatching {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }.getOrDefault(false)

    fun hasPostNotificationsPermission(context: Context): Boolean =
        hasRuntimeNotificationPermission(context) && areSystemNotificationsEnabled(context)

    fun state(context: Context): SceneIslandState {
        val prefs = preferences(context)
        return SceneIslandState(
            enabled = prefs.getBoolean(ENABLED, false),
            displayModeId = SceneIslandDisplayMode.fromId(
                prefs.getString(DISPLAY_MODE_ID, SceneIslandDisplayMode.TITLE.id)
            ).id,
            lastOutcome = prefs.getString(LAST_OUTCOME, "").orEmpty(),
            lastPackage = prefs.getString(LAST_PACKAGE, "").orEmpty(),
            lastAppLabel = prefs.getString(LAST_APP_LABEL, "").orEmpty(),
            lastTitle = prefs.getString(LAST_TITLE, "").orEmpty(),
            lastDisplayText = prefs.getString(LAST_DISPLAY_TEXT, "").orEmpty(),
            lastIconKey = prefs.getString(LAST_ICON_KEY, "").orEmpty(),
            lastYieldReason = prefs.getString(LAST_YIELD_REASON, "").orEmpty(),
            lastError = prefs.getString(LAST_ERROR, "").orEmpty(),
            lastHeartbeat = prefs.getLong(LAST_HEARTBEAT, 0L)
        )
    }

    fun writeEnabled(context: Context, enabled: Boolean): Boolean {
        val saved = preferences(context).edit().putBoolean(ENABLED, enabled).commit()
        ToolboxDiagnostics.event(
            MODULE,
            "toggle",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "桌面灵动岛启用=$enabled"
        )
        return saved
    }

    fun writeDisplayMode(context: Context, mode: SceneIslandDisplayMode): Boolean {
        val saved = preferences(context).edit().putString(DISPLAY_MODE_ID, mode.id).commit()
        ToolboxDiagnostics.event(
            MODULE,
            "display_mode",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "灵动岛显示模式=${mode.id}(${mode.label})"
        )
        return saved
    }

    fun writeRuntime(
        context: Context,
        outcome: String,
        packageName: String,
        appLabel: String,
        title: String,
        displayText: String,
        iconKey: String,
        yieldReason: String,
        error: String
    ) {
        preferences(context).edit()
            .putString(LAST_OUTCOME, outcome)
            .putString(LAST_PACKAGE, packageName.take(128))
            .putString(LAST_APP_LABEL, appLabel.take(64))
            .putString(LAST_TITLE, title.take(120))
            .putString(LAST_DISPLAY_TEXT, displayText.take(160))
            .putString(LAST_ICON_KEY, iconKey.take(32))
            .putString(LAST_YIELD_REASON, yieldReason.take(96))
            .putString(LAST_ERROR, error.take(240))
            .putLong(LAST_HEARTBEAT, System.currentTimeMillis())
            .apply()
    }

    fun writeError(context: Context, message: String) {
        ToolboxDiagnostics.event(MODULE, "error", DiagnosticResult.FAILURE, message.take(240))
        preferences(context).edit()
            .putString(LAST_OUTCOME, OUTCOME_ERROR)
            .putString(LAST_ERROR, message.take(240))
            .apply()
    }

    fun markStopped(context: Context, outcome: String = OUTCOME_STOPPED, message: String = "") {
        preferences(context).edit()
            .putString(LAST_OUTCOME, outcome)
            .putString(LAST_DISPLAY_TEXT, "")
            .putString(LAST_YIELD_REASON, "")
            .putString(LAST_ERROR, message.take(240))
            .putLong(LAST_HEARTBEAT, 0L)
            .apply()
    }
}
