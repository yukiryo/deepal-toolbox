package dev.deepal.toolbox.hud

import android.app.Activity
import android.content.Context
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.json.JSONObject

data class HudState(
    val enabled: Boolean,
    val notificationAccess: Boolean,
    val running: Boolean,
    val dsiConnected: Boolean,
    val focusGranted: Boolean,
    val packageName: String,
    val appLabel: String,
    val songTitle: String,
    val artist: String,
    val album: String,
    val lyricState: String,
    val currentLyric: String,
    val nextLyric: String,
    val next2Lyric: String,
    val lyricsMessage: String,
    val cached: Boolean,
    val lastError: String
)

object HudGateway {
    private const val MODULE = "hud-lyrics"
    private var lastSignature = ""

    fun state(context: Context): HudState = runCatching {
        parseState(HudLyricsBridge.state(context.applicationContext))
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "state", "读取 HUD 歌词桥状态失败", error)
    }.getOrElse {
        HudState(
            enabled = false,
            notificationAccess = false,
            running = false,
            dsiConnected = false,
            focusGranted = false,
            packageName = "",
            appLabel = "",
            songTitle = "",
            artist = "",
            album = "",
            lyricState = "waiting",
            currentLyric = "",
            nextLyric = "",
            next2Lyric = "",
            lyricsMessage = "",
            cached = false,
            lastError = "状态读取失败，请重试"
        )
    }.also(::logTransition)

    fun setEnabled(context: Context, enabled: Boolean): HudState = runCatching {
        parseState(HudLyricsBridge.setEnabled(context.applicationContext, enabled))
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "toggle", "切换 HUD 歌词桥失败", error)
    }.getOrElse {
        HudState(
            enabled = enabled,
            notificationAccess = false,
            running = false,
            dsiConnected = false,
            focusGranted = false,
            packageName = "",
            appLabel = "",
            songTitle = "",
            artist = "",
            album = "",
            lyricState = "waiting",
            currentLyric = "",
            nextLyric = "",
            next2Lyric = "",
            lyricsMessage = "",
            cached = false,
            lastError = "设置未能保存，请重试"
        )
    }.also {
        ToolboxDiagnostics.event(MODULE, "toggle", DiagnosticResult.SUCCESS, "启用=$enabled 状态=${it.lastError.ifBlank { "正常" }}")
        logTransition(it, force = true)
    }

    fun ensure(context: Context): HudState = runCatching {
        parseState(HudLyricsBridge.ensure(context.applicationContext))
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "ensure", "确保 HUD 歌词桥运行失败", error)
    }.getOrElse { state(context) }.also(::logTransition)

    fun restore(context: Context): Boolean = runCatching {
        HudLyricsBridge.restore(context.applicationContext)
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "restore", "开机恢复 HUD 歌词桥失败", error)
    }.getOrDefault(false).also { restored ->
        ToolboxDiagnostics.event(
            MODULE,
            "restore",
            if (restored) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            if (restored) "已请求恢复 HUD 歌词桥" else "未恢复：功能未启用或缺少媒体读取权限"
        )
    }

    fun openAccessSettings(activity: Activity): Result<Unit> = runCatching {
        HudLyricsBridge.openAccessSettings(activity)
        ToolboxDiagnostics.event(MODULE, "access_settings", DiagnosticResult.SUCCESS, "已打开通知使用权设置")
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "access_settings", "打开通知使用权设置失败", error)
    }

    private fun logTransition(state: HudState, force: Boolean = false) {
        val signature = buildString {
            append(state.enabled).append('|')
            append(state.notificationAccess).append('|')
            append(state.running).append('|')
            append(state.dsiConnected).append('|')
            append(state.focusGranted).append('|')
            append(state.lyricState).append('|')
            append(state.songTitle.isNotBlank()).append('|')
            append(state.lyricsMessage).append('|')
            append(state.lastError)
        }
        if (!force && signature == lastSignature) return
        lastSignature = signature
        ToolboxDiagnostics.event(
            MODULE,
            "state",
            if (state.lastError.isBlank()) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "启用=${state.enabled} 权限=${state.notificationAccess} 运行=${state.running} " +
                "仪表连接=${state.dsiConnected} 焦点=${state.focusGranted} " +
                "歌词状态=${state.lyricState} 已识别曲目=${state.songTitle.isNotBlank()} " +
                "歌词提示=${state.lyricsMessage.ifBlank { "无" }} " +
                "错误=${state.lastError.ifBlank { "无" }}"
        )
    }

    private fun parseState(raw: String): HudState {
        val json = JSONObject(raw)
        return HudState(
            enabled = json.optBoolean("enabled", false),
            notificationAccess = json.optBoolean("notificationAccess", false),
            running = json.optBoolean("running", false),
            dsiConnected = json.optBoolean("dsiConnected", false),
            focusGranted = json.optBoolean("focusGranted", false),
            packageName = json.optString("targetPackage"),
            appLabel = json.optString("appLabel"),
            songTitle = json.optString("songTitle"),
            artist = json.optString("artist"),
            album = json.optString("album"),
            lyricState = json.optString("lyricState", "waiting"),
            currentLyric = json.optString("currentLyric"),
            nextLyric = json.optString("nextLyric"),
            next2Lyric = json.optString("next2Lyric"),
            lyricsMessage = json.optString("lyricsMessage"),
            cached = json.optBoolean("cached", false),
            lastError = json.optString("lastError")
        )
    }
}
