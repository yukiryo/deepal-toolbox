package dev.deepal.toolbox.ambient

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

enum class AmbientAudioSourceMode(
    val id: Int,
    val shortLabel: String,
    val label: String,
    val description: String
) {
    SYSTEM_MIX(
        1,
        "系统混音",
        "系统混音（推荐 · 免打扰）",
        "直接读取车机播放音频，延迟低且支持开机自动无感恢复"
    ),
    CABIN_MIC(
        2,
        "车内麦克风",
        "车内麦克风（抗胎噪降噪）",
        "通过车内麦克风拾音并内置 100Hz 抗胎噪/风噪滤波，适合不走系统混音的蓝牙或外接音源"
    );

    companion object {
        fun fromId(id: Int): AmbientAudioSourceMode = entries.firstOrNull { it.id == id } ?: SYSTEM_MIX
    }
}

data class AmbientRhythmState(
    val enabled: Boolean = false,
    val styleId: Int = AmbientRhythmEngine.Style.STOCK_BALANCED.id,
    val brightnessModeId: Int = AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH.id,
    val colorTransitionId: Int = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW.id,
    val audioSourceModeId: Int = AmbientAudioSourceMode.SYSTEM_MIX.id,
    val takeOverQqMusic: Boolean = false,
    val lastOutcome: String = "",
    val lastSignalTag: String = "",
    val lastYieldReason: String = "",
    val lastError: String = "",
    val lastCarModel: String = "",
    val lastBright: Int = 0,
    val lastColor: Int = 0,
    val lastAlbumColorActive: Boolean = false,
    val lastHeartbeat: Long = 0L
) {
    val style: AmbientRhythmEngine.Style
        get() = AmbientRhythmEngine.Style.fromId(styleId)

    val brightnessMode: AmbientRhythmEngine.BrightnessMode
        get() = AmbientRhythmEngine.BrightnessMode.fromId(brightnessModeId)

    val colorTransitionMode: AmbientRhythmEngine.ColorTransitionMode
        get() = AmbientRhythmEngine.ColorTransitionMode.fromId(colorTransitionId)

    val audioSourceMode: AmbientAudioSourceMode
        get() = AmbientAudioSourceMode.fromId(audioSourceModeId)

    val running: Boolean
        get() = enabled && lastHeartbeat > 0L &&
            System.currentTimeMillis() - lastHeartbeat < AmbientRhythmSettings.RUNNING_WINDOW_MS
}

object AmbientRhythmSettings {
    const val PREFS = "ambient-rhythm-v1"
    const val MODULE = "ambient"

    const val OUTCOME_IDLE = "idle"
    const val OUTCOME_ACTIVE = "active"
    const val OUTCOME_FALLBACK = "fallback"
    const val OUTCOME_YIELD_QQ = "yield_qq"
    const val OUTCOME_YIELD_CALL = "yield_call"
    const val OUTCOME_PREVIEW = "preview"
    const val OUTCOME_CAR_LIGHT_OFF = "car_light_off"
    const val OUTCOME_STOPPED = "stopped"
    const val OUTCOME_ERROR = "error"

    internal const val RUNNING_WINDOW_MS = 5_000L

    private const val ENABLED = "enabled"
    private const val STYLE_ID = "styleId"
    private const val BRIGHTNESS_MODE_ID = "brightnessModeId"
    private const val COLOR_TRANSITION_ID = "colorTransitionId"
    private const val AUDIO_SOURCE_MODE_ID = "audioSourceModeId"
    private const val TAKE_OVER_QQ_MUSIC = "takeOverQqMusic"
    private const val LAST_OUTCOME = "lastOutcome"
    private const val LAST_SIGNAL_TAG = "lastSignalTag"
    private const val LAST_YIELD_REASON = "lastYieldReason"
    private const val LAST_ERROR = "lastError"
    private const val LAST_CAR_MODEL = "lastCarModel"
    private const val LAST_BRIGHT = "lastBright"
    private const val LAST_COLOR = "lastColor"
    private const val LAST_ALBUM_COLOR_ACTIVE = "lastAlbumColorActive"
    private const val LAST_HEARTBEAT = "lastHeartbeat"

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = preferences(context).getBoolean(ENABLED, false)

    fun hasRecordAudioPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun normalizeStyleId(id: Int): Int = AmbientRhythmEngine.Style.fromId(id).id

    fun normalizeBrightnessModeId(id: Int): Int = AmbientRhythmEngine.BrightnessMode.fromId(id).id

    fun normalizeColorTransitionId(id: Int): Int = AmbientRhythmEngine.ColorTransitionMode.fromId(id).id

    fun normalizeAudioSourceModeId(id: Int): Int = AmbientAudioSourceMode.fromId(id).id

    fun state(context: Context): AmbientRhythmState {
        val prefs = preferences(context)
        return AmbientRhythmState(
            enabled = prefs.getBoolean(ENABLED, false),
            styleId = normalizeStyleId(prefs.getInt(STYLE_ID, AmbientRhythmEngine.Style.STOCK_BALANCED.id)),
            brightnessModeId = normalizeBrightnessModeId(
                prefs.getInt(BRIGHTNESS_MODE_ID, AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH.id)
            ),
            colorTransitionId = normalizeColorTransitionId(
                prefs.getInt(COLOR_TRANSITION_ID, AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW.id)
            ),
            audioSourceModeId = normalizeAudioSourceModeId(
                prefs.getInt(AUDIO_SOURCE_MODE_ID, AmbientAudioSourceMode.SYSTEM_MIX.id)
            ),
            takeOverQqMusic = prefs.getBoolean(TAKE_OVER_QQ_MUSIC, false),
            lastOutcome = prefs.getString(LAST_OUTCOME, "").orEmpty(),
            lastSignalTag = prefs.getString(LAST_SIGNAL_TAG, "").orEmpty(),
            lastYieldReason = prefs.getString(LAST_YIELD_REASON, "").orEmpty(),
            lastError = prefs.getString(LAST_ERROR, "").orEmpty(),
            lastCarModel = prefs.getString(LAST_CAR_MODEL, "").orEmpty(),
            lastBright = prefs.getInt(LAST_BRIGHT, 0),
            lastColor = prefs.getInt(LAST_COLOR, 0),
            lastAlbumColorActive = prefs.getBoolean(LAST_ALBUM_COLOR_ACTIVE, false),
            lastHeartbeat = prefs.getLong(LAST_HEARTBEAT, 0L)
        )
    }

    fun writeEnabled(context: Context, enabled: Boolean): Boolean {
        val saved = preferences(context).edit().putBoolean(ENABLED, enabled).commit()
        ToolboxDiagnostics.event(
            MODULE,
            "toggle",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "氛围灯音乐律动启用=$enabled"
        )
        return saved
    }

    fun writeStyleId(context: Context, styleId: Int): Boolean {
        val normalized = normalizeStyleId(styleId)
        val saved = preferences(context).edit().putInt(STYLE_ID, normalized).commit()
        val label = AmbientRhythmEngine.Style.fromId(normalized).shortTitle
        ToolboxDiagnostics.event(
            MODULE,
            "style",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "律动风格=$label"
        )
        return saved
    }

    fun writeBrightnessModeId(context: Context, modeId: Int): Boolean {
        val normalized = normalizeBrightnessModeId(modeId)
        val saved = preferences(context).edit().putInt(BRIGHTNESS_MODE_ID, normalized).commit()
        val label = AmbientRhythmEngine.BrightnessMode.fromId(normalized).label
        ToolboxDiagnostics.event(
            MODULE,
            "brightness_mode",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "亮度方式=$label"
        )
        return saved
    }

    fun writeColorTransitionId(context: Context, modeId: Int): Boolean {
        val normalized = normalizeColorTransitionId(modeId)
        val saved = preferences(context).edit().putInt(COLOR_TRANSITION_ID, normalized).commit()
        val label = AmbientRhythmEngine.ColorTransitionMode.fromId(normalized).label
        ToolboxDiagnostics.event(
            MODULE,
            "color_transition",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "换色过渡=$label"
        )
        return saved
    }

    fun writeAudioSourceModeId(context: Context, modeId: Int): Boolean {
        val normalized = normalizeAudioSourceModeId(modeId)
        val saved = preferences(context).edit().putInt(AUDIO_SOURCE_MODE_ID, normalized).commit()
        val label = AmbientAudioSourceMode.fromId(normalized).shortLabel
        ToolboxDiagnostics.event(
            MODULE,
            "audio_source",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "采集音源=$label"
        )
        return saved
    }

    fun writeTakeOverQqMusic(context: Context, takeOver: Boolean): Boolean {
        val saved = preferences(context).edit().putBoolean(TAKE_OVER_QQ_MUSIC, takeOver).commit()
        ToolboxDiagnostics.event(
            MODULE,
            "qq_takeover",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "接管 QQ 音乐=$takeOver"
        )
        return saved
    }

    fun writeError(context: Context, message: String) {
        preferences(context).edit()
            .putString(LAST_OUTCOME, OUTCOME_ERROR)
            .putString(LAST_ERROR, message.take(240))
            .apply()
    }

    fun writeRuntime(
        context: Context,
        outcome: String,
        signalTag: String,
        yieldReason: String,
        error: String,
        carModel: String,
        bright: Int,
        color: Int,
        albumColorActive: Boolean = false
    ) {
        preferences(context).edit()
            .putString(LAST_OUTCOME, outcome)
            .putString(LAST_SIGNAL_TAG, signalTag.take(32))
            .putString(LAST_YIELD_REASON, yieldReason.take(96))
            .putString(LAST_ERROR, error.take(240))
            .putString(LAST_CAR_MODEL, carModel.take(32))
            .putInt(LAST_BRIGHT, bright)
            .putInt(LAST_COLOR, color)
            .putBoolean(LAST_ALBUM_COLOR_ACTIVE, albumColorActive)
            .putLong(LAST_HEARTBEAT, System.currentTimeMillis())
            .apply()
    }

    fun markStopped(context: Context, message: String = "") {
        preferences(context).edit()
            .putString(LAST_OUTCOME, OUTCOME_STOPPED)
            .putString(LAST_SIGNAL_TAG, "")
            .putString(LAST_YIELD_REASON, "")
            .putString(LAST_ERROR, message.take(240))
            .putBoolean(LAST_ALBUM_COLOR_ACTIVE, false)
            .putLong(LAST_HEARTBEAT, 0L)
            .apply()
    }
}
