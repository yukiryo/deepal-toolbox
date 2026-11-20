package dev.deepal.toolbox.hud

import dev.deepal.toolbox.diagnostics.DiagnosticResult

object HudDisplayOptions {
    const val MODE_DEFAULT = "default"
    const val MODE_TITLE = "title"
    const val MODE_CUSTOM = "custom"
    const val MODE_OFF = "off"
    const val PURE_MUSIC_DEFAULT = "纯音乐，请欣赏"
    const val UNMATCHED_DEFAULT = "未匹配到歌词"
    const val MAX_CUSTOM_LENGTH = 80

    fun mode(value: String?): String = when (value) {
        MODE_TITLE, MODE_CUSTOM, MODE_OFF -> value
        else -> MODE_DEFAULT
    }

    fun cleanCustom(value: String?): String {
        if (value.isNullOrEmpty()) return ""
        val result = StringBuilder(minOf(value.length, MAX_CUSTOM_LENGTH))
        var lastSpace = false
        for (character in value) {
            if (character.isISOControl() || character == '\uFFFD') {
                if (!lastSpace && result.isNotEmpty()) {
                    result.append(' ')
                    lastSpace = true
                }
                continue
            }
            if (character.isWhitespace()) {
                if (!lastSpace && result.isNotEmpty()) {
                    result.append(' ')
                    lastSpace = true
                }
                continue
            }
            if (result.length >= MAX_CUSTOM_LENGTH) break
            result.append(character)
            lastSpace = false
        }
        return result.toString().trim()
    }

    fun summary(mode: String?, custom: String?, defaultText: String): String =
        when (mode(mode)) {
            MODE_OFF -> "不显示"
            MODE_TITLE -> "歌名"
            MODE_CUSTOM -> cleanCustom(custom).ifBlank { defaultText }
            else -> defaultText
        }
}

object HudStatusPolicy {
    fun searchingDetail(): String = "匹配期间 HUD 暂不显示，匹配成功后立即同步。"

    fun searchingStatusText(): String = "正在快速匹配同步歌词，匹配完成前 HUD 暂不显示。"

    fun sourceChipLabel(cached: Boolean, matchSource: String, lyricsMessage: String): String = when {
        cached && matchSource == "memory-cache" -> "内存缓存"
        cached -> "本机缓存"
        lyricsMessage.isNotBlank() -> lyricsMessage
        else -> "在线匹配"
    }

    fun matchMetricsSuffix(cached: Boolean, matchSource: String, lyricsMessage: String, matchElapsedMs: Long): String = when {
        cached && matchSource == "memory-cache" -> "（内存缓存）"
        cached && matchElapsedMs > 0L -> "（本机缓存，${matchElapsedMs}ms）"
        cached -> "（本机缓存）"
        lyricsMessage.isNotBlank() && matchElapsedMs > 0L -> "（${lyricsMessage}，${matchElapsedMs}ms）"
        matchElapsedMs > 0L -> "（${matchElapsedMs}ms）"
        else -> ""
    }

    fun connectionText(
        enabled: Boolean,
        running: Boolean,
        lyricState: String,
        hudVisible: Boolean,
        dsiConnected: Boolean,
        focusGranted: Boolean
    ): String = when {
        !enabled -> "仪表通道：未启动"
        !running -> "仪表通道：等待启动"
        lyricState == "searching" -> "仪表通道：待命中（匹配期间 HUD 不显示）"
        lyricState == "waiting" -> "仪表通道：待命中（等待音乐播放）"
        lyricState == "native" -> "仪表通道：已避让（车机 QQ 音乐原生显示）"
        lyricState == "bluetooth" -> "仪表通道：已避让（蓝牙播放）"
        !hudVisible && (lyricState == "instrumental" || lyricState == "missing" || lyricState == "error") ->
            "仪表通道：已隐藏（当前设置为不显示）"
        !dsiConnected -> "仪表通道：正在连接"
        focusGranted -> "仪表通道：已连接并取得 HUD 焦点"
        else -> "仪表通道：已连接，等待 HUD 焦点"
    }

    fun mapDiagnosticResult(raw: String?): DiagnosticResult = when (raw) {
        "START" -> DiagnosticResult.START
        "FAILURE" -> DiagnosticResult.FAILURE
        else -> DiagnosticResult.SUCCESS
    }
}
