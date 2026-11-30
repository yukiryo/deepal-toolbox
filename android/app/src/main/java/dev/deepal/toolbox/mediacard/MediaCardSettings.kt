package dev.deepal.toolbox.mediacard

import android.content.Context
import android.content.SharedPreferences
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

data class MediaCardState(
    val enabled: Boolean = false,
    val slotPackage: String = "",
    val jumpTargetPackage: String = MediaCardSettings.DEFAULT_JUMP_TARGET,
    val installedPackage: String = "",
    val installedVersion: String = "",
    val lastPublishAt: Long = 0L,
    val lastError: String = "",
    val lastTitle: String = "",
    val lastOutcome: String = "",
    val lastYieldReason: String = "",
    val lastHeartbeat: Long = 0L
) {
    val running: Boolean
        get() = enabled && installedPackage.isNotBlank() &&
            lastHeartbeat > 0L &&
            System.currentTimeMillis() - lastHeartbeat < MediaCardSettings.RUNNING_WINDOW_MS
}

object MediaCardSettings {
    const val PREFS = "mediacard-v1"
    const val DEFAULT_JUMP_TARGET = "com.kugou.android.auto"

    const val OUTCOME_IDLE = "idle"
    const val OUTCOME_PLAYING = "playing"
    const val OUTCOME_PAUSED = "paused"
    const val OUTCOME_YIELDED = "yielded"
    const val OUTCOME_STOPPED = "stopped"
    const val OUTCOME_ERROR = "error"

    internal const val RUNNING_WINDOW_MS = 5_000L

    private const val ENABLED = "enabled"
    private const val SLOT_PACKAGE = "slotPackage"
    private const val JUMP_TARGET = "jumpTargetPackage"
    private const val INSTALLED_PACKAGE = "installedPackage"
    private const val INSTALLED_VERSION = "installedVersion"
    private const val LAST_PUBLISH_AT = "lastPublishAt"
    private const val LAST_ERROR = "lastError"
    private const val LAST_TITLE = "lastTitle"
    private const val LAST_OUTCOME = "lastOutcome"
    private const val LAST_YIELD_REASON = "lastYieldReason"
    private const val LAST_HEARTBEAT = "lastHeartbeat"

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = preferences(context).getBoolean(ENABLED, false)

    fun state(context: Context): MediaCardState {
        val prefs = preferences(context)
        return MediaCardState(
            enabled = prefs.getBoolean(ENABLED, false),
            slotPackage = prefs.getString(SLOT_PACKAGE, "").orEmpty(),
            jumpTargetPackage = prefs.getString(JUMP_TARGET, DEFAULT_JUMP_TARGET)
                .orEmpty()
                .ifBlank { DEFAULT_JUMP_TARGET },
            installedPackage = prefs.getString(INSTALLED_PACKAGE, "").orEmpty(),
            installedVersion = prefs.getString(INSTALLED_VERSION, "").orEmpty(),
            lastPublishAt = prefs.getLong(LAST_PUBLISH_AT, 0L),
            lastError = prefs.getString(LAST_ERROR, "").orEmpty(),
            lastTitle = prefs.getString(LAST_TITLE, "").orEmpty(),
            lastOutcome = prefs.getString(LAST_OUTCOME, "").orEmpty(),
            lastYieldReason = prefs.getString(LAST_YIELD_REASON, "").orEmpty(),
            lastHeartbeat = prefs.getLong(LAST_HEARTBEAT, 0L)
        )
    }

    fun writeEnabled(context: Context, enabled: Boolean): Boolean {
        val saved = preferences(context).edit().putBoolean(ENABLED, enabled).commit()
        ToolboxDiagnostics.event(
            MODULE,
            "toggle",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "主页媒体卡片启用=$enabled"
        )
        return saved
    }

    fun writeSlot(context: Context, packageName: String?): Boolean {
        val target = packageName?.trim().orEmpty()
        return preferences(context).edit().putString(SLOT_PACKAGE, target).commit()
    }

    fun writeJumpTarget(context: Context, packageName: String?): Boolean {
        val target = packageName?.trim().orEmpty().ifBlank { DEFAULT_JUMP_TARGET }
        val saved = preferences(context).edit().putString(JUMP_TARGET, target).commit()
        ToolboxDiagnostics.event(
            MODULE,
            "jump_target",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "点卡片跳转=$target"
        )
        return saved
    }

    fun writeInstalled(context: Context, packageName: String, versionName: String): Boolean {
        val saved = preferences(context).edit()
            .putString(SLOT_PACKAGE, packageName)
            .putString(INSTALLED_PACKAGE, packageName)
            .putString(INSTALLED_VERSION, versionName)
            .putString(LAST_ERROR, "")
            .commit()
        ToolboxDiagnostics.event(
            MODULE,
            "installed",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "卡片来源=$packageName 版本=${versionName.ifBlank { "未知" }}"
        )
        return saved
    }

    /** 旧桥已卸载但新桥尚未装好时调用：不保留“设置了但没装”的假象。 */
    fun clearInstalled(context: Context): Boolean =
        preferences(context).edit()
            .putString(INSTALLED_PACKAGE, "")
            .putString(INSTALLED_VERSION, "")
            .commit()

    fun writeError(context: Context, message: String) {
        preferences(context).edit()
            .putString(LAST_ERROR, message.take(240))
            .apply()
    }

    /**
     * 运行期状态：服务活着就刷新 heartbeat；只有真正发出去时才更新 lastPublishAt。
     */
    fun writeRuntime(
        context: Context,
        outcome: String,
        title: String,
        yieldReason: String,
        error: String,
        published: Boolean,
        publishAt: Long = System.currentTimeMillis()
    ) {
        val editor = preferences(context).edit()
            .putString(LAST_OUTCOME, outcome)
            .putString(LAST_TITLE, title.take(120))
            .putString(LAST_YIELD_REASON, yieldReason.take(120))
            .putString(LAST_ERROR, error.take(240))
            .putLong(LAST_HEARTBEAT, System.currentTimeMillis())
        if (published) editor.putLong(LAST_PUBLISH_AT, publishAt)
        editor.apply()
    }

    fun markStopped(context: Context, message: String = "") {
        preferences(context).edit()
            .putString(LAST_OUTCOME, OUTCOME_STOPPED)
            .putString(LAST_TITLE, "")
            .putString(LAST_YIELD_REASON, "")
            .putString(LAST_ERROR, message.take(240))
            .putLong(LAST_HEARTBEAT, 0L)
            .apply()
    }

    fun installedVersion(context: Context, packageName: String): String? = runCatching {
        context.packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
    }.getOrNull()

    private const val MODULE = "mediacard"
}
