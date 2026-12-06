package dev.deepal.toolbox.hud

import android.app.Activity
import android.content.Context
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val lastError: String,
    val pureMusicDisplay: String = HudDisplayOptions.MODE_DEFAULT,
    val pureMusicCustom: String = "",
    val unmatchedDisplay: String = HudDisplayOptions.MODE_DEFAULT,
    val unmatchedCustom: String = "",
    val hudVisible: Boolean = false,
    val matchElapsedMs: Long = 0L,
    val matchSource: String = "",
    val matchSummary: String = "",
    val preferredSource: String = HudLyricSources.SOURCE_AUTO,
    val sourceLatencies: Map<String, Long> = emptyMap(),
    val showIcon: Boolean = true
)

object HudGateway {
    private const val MODULE = "hud-lyrics"
    private var lastSignature = ""
    @Volatile
    private var diagnosticsAttached = false

    fun attachDiagnostics() {
        if (diagnosticsAttached) return
        synchronized(this) {
            if (diagnosticsAttached) return
            runCatching {
                HudLyricsBridge.setDiagnosticsSink { stage, result, detail ->
                    ToolboxDiagnostics.event(
                        MODULE,
                        stage.orEmpty().ifBlank { "engine" },
                        HudStatusPolicy.mapDiagnosticResult(result),
                        detail.orEmpty().ifBlank { "无详情" }
                    )
                }
                diagnosticsAttached = true
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain(MODULE, "diagnostics_sink", "注册 HUD 诊断回调失败", error)
            }
        }
    }

    fun state(context: Context): HudState = runCatching {
        attachDiagnostics()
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
        attachDiagnostics()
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

    fun setPreferredSource(context: Context, source: String): HudState {
        val normalized = HudLyricSources.normalize(source)
        return runCatching {
            attachDiagnostics()
            parseState(HudLyricsBridge.setPreferredSource(context.applicationContext, normalized))
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "preferred_source", "保存歌词来源失败", error)
        }.getOrElse {
            state(context)
        }.also { next ->
            val saved = next.preferredSource == normalized
            ToolboxDiagnostics.event(
                MODULE,
                "preferred_source",
                if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                "偏好来源=$normalized 保存=$saved 启用=${next.enabled} 运行=${next.running}"
            )
            logTransition(next, force = true)
        }
    }

    fun setShowIcon(context: Context, showIcon: Boolean): HudState = runCatching {
        attachDiagnostics()
        parseState(HudLyricsBridge.setShowIcon(context.applicationContext, showIcon))
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "hud_icon", "保存 HUD 歌词前图标设置失败", error)
    }.getOrElse {
        state(context)
    }.also { next ->
        val saved = next.showIcon == showIcon
        ToolboxDiagnostics.event(
            MODULE,
            "hud_icon",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "显示图标=$showIcon 通道=${DsiMediaPayload.sourceType(showIcon)} 保存=$saved 启用=${next.enabled} 运行=${next.running}"
        )
        logTransition(next, force = true)
    }

    fun refresh(context: Context): HudState {
        attachDiagnostics()
        ToolboxDiagnostics.event(MODULE, "refresh", DiagnosticResult.START, "收到手动刷新 HUD 歌词请求")
        return runCatching {
            parseState(HudLyricsBridge.refresh(context.applicationContext))
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "refresh", "触发 HUD 歌词刷新失败", error)
        }.getOrElse {
            state(context)
        }.also { next ->
            ToolboxDiagnostics.event(
                MODULE,
                "refresh",
                if (next.lastError.isBlank()) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                "已触发刷新 启用=${next.enabled} 权限=${next.notificationAccess} 运行=${next.running} " +
                    "偏好来源=${next.preferredSource} 错误=${next.lastError.ifBlank { "无" }}"
            )
            logTransition(next, force = true)
        }
    }

    suspend fun testSourceLatencies(context: Context): Map<String, Long> {
        val app = context.applicationContext
        attachDiagnostics()
        ToolboxDiagnostics.event(MODULE, "speed_test", DiagnosticResult.START, "开始并发探测歌词源延迟")
        return withContext(Dispatchers.IO) {
            runCatching {
                val results = LyricProvider.probeLatencies()
                HudLyricsBridge.writeSourceLatencies(app, results)
                val available = results.values.count { it > 0L }
                val summary = HudLyricSources.PROVIDERS.joinToString(",") { provider ->
                    val ms = results[provider] ?: -1L
                    if (ms > 0L) "$provider:${ms}ms" else "$provider:超时"
                }
                ToolboxDiagnostics.event(
                    MODULE,
                    "speed_test",
                    if (available > 0) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                    "测速完成 可用=$available/${HudLyricSources.PROVIDERS.size} 明细=$summary"
                )
                results
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain(MODULE, "speed_test", "探测歌词源延迟失败", error)
            }.getOrElse {
                HudLyricsBridge.sourceLatencies(app)
            }
        }
    }

    fun setPureMusicDisplay(context: Context, mode: String, custom: String): HudState =
        setDisplay(context, true, mode, custom) {
            HudLyricsBridge.setPureMusicDisplay(context.applicationContext, mode, custom)
        }

    fun setUnmatchedDisplay(context: Context, mode: String, custom: String): HudState =
        setDisplay(context, false, mode, custom) {
            HudLyricsBridge.setUnmatchedDisplay(context.applicationContext, mode, custom)
        }

    fun ensure(context: Context): HudState = runCatching {
        attachDiagnostics()
        parseState(HudLyricsBridge.ensure(context.applicationContext))
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "ensure", "确保 HUD 歌词桥运行失败", error)
    }.getOrElse { state(context) }.also(::logTransition)

    fun restore(context: Context): Boolean = runCatching {
        attachDiagnostics()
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
            append(state.hudVisible).append('|')
            append(state.lyricState).append('|')
            append(state.songTitle.isNotBlank()).append('|')
            append(state.lyricsMessage).append('|')
            append(state.matchSource).append('|')
            append(state.preferredSource).append('|')
            append(state.pureMusicDisplay).append('|')
            append(state.pureMusicCustom.isNotBlank()).append('|')
            append(state.unmatchedDisplay).append('|')
            append(state.unmatchedCustom.isNotBlank()).append('|')
            append(state.showIcon).append('|')
            append(state.lastError)
        }
        if (!force && signature == lastSignature) return
        lastSignature = signature
        ToolboxDiagnostics.event(
            MODULE,
            "state",
            if (state.lastError.isBlank()) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "启用=${state.enabled} 权限=${state.notificationAccess} 运行=${state.running} " +
                "仪表连接=${state.dsiConnected} 焦点=${state.focusGranted} HUD显示=${state.hudVisible} " +
                "歌词状态=${state.lyricState} 已识别曲目=${state.songTitle.isNotBlank()} " +
                "偏好来源=${state.preferredSource} 匹配来源=${state.matchSource.ifBlank { "无" }} 耗时=${state.matchElapsedMs}ms " +
                "歌词前图标=${state.showIcon} " +
                "歌词提示=${state.lyricsMessage.ifBlank { "无" }} " +
                "纯音乐显示=${state.pureMusicDisplay}(自定义=${state.pureMusicCustom.isNotBlank()}) " +
                "未匹配显示=${state.unmatchedDisplay}(自定义=${state.unmatchedCustom.isNotBlank()}) " +
                "错误=${state.lastError.ifBlank { "无" }}"
        )
    }

    private fun setDisplay(
        context: Context,
        pureMusic: Boolean,
        mode: String,
        custom: String,
        write: () -> String
    ): HudState = runCatching {
        attachDiagnostics()
        parseState(write())
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "display", "保存歌词显示设置失败", error)
    }.getOrElse {
        state(context)
    }.also { next ->
        val requestedMode = HudDisplayOptions.mode(mode)
        val requestedCustom = HudDisplayOptions.cleanCustom(custom)
        val savedMode = if (pureMusic) next.pureMusicDisplay else next.unmatchedDisplay
        val savedCustom = if (pureMusic) next.pureMusicCustom else next.unmatchedCustom
        val saved = savedMode == requestedMode &&
            HudDisplayOptions.cleanCustom(savedCustom) == requestedCustom
        ToolboxDiagnostics.event(
            MODULE,
            if (pureMusic) "display_pure_music" else "display_unmatched",
            if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "显示模式=$requestedMode 自定义=${requestedCustom.isNotBlank()} 保存=$saved"
        )
        logTransition(next, force = true)
    }

    internal fun parseState(raw: String): HudState {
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
            lastError = json.optString("lastError"),
            pureMusicDisplay = HudDisplayOptions.mode(json.optString("pureMusicDisplay")),
            pureMusicCustom = json.optString("pureMusicCustom"),
            unmatchedDisplay = HudDisplayOptions.mode(json.optString("unmatchedDisplay")),
            unmatchedCustom = json.optString("unmatchedCustom"),
            hudVisible = json.optBoolean("hudVisible", false),
            matchElapsedMs = json.optLong("matchElapsedMs", 0L).coerceAtLeast(0L),
            matchSource = json.optString("matchSource"),
            matchSummary = json.optString("matchSummary"),
            preferredSource = HudLyricSources.normalize(json.optString("preferredSource")),
            sourceLatencies = HudLyricsSettings.parseSourceLatencies(json.optJSONObject("sourceLatencies")),
            showIcon = json.optBoolean("showIcon", true)
        )
    }
}
