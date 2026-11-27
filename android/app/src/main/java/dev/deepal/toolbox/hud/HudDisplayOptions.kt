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

object HudLyricSources {
    const val SOURCE_AUTO = "auto"
    const val SOURCE_NETEASE = "netease"
    const val SOURCE_QQ = "qq"
    const val SOURCE_KUGOU = "kugou"
    const val SOURCE_LRCLIB = "lrclib"

    val ALL_OPTIONS = listOf(
        SOURCE_AUTO,
        SOURCE_NETEASE,
        SOURCE_QQ,
        SOURCE_KUGOU,
        SOURCE_LRCLIB
    )
    val PROVIDERS = listOf(
        SOURCE_NETEASE,
        SOURCE_QQ,
        SOURCE_KUGOU,
        SOURCE_LRCLIB
    )

    fun normalize(source: String?): String = when (source) {
        SOURCE_AUTO, SOURCE_NETEASE, SOURCE_QQ, SOURCE_KUGOU, SOURCE_LRCLIB -> source
        else -> SOURCE_AUTO
    }

    fun label(source: String?): String = when (source) {
        SOURCE_NETEASE -> "网易云音乐"
        SOURCE_QQ -> "QQ 音乐"
        SOURCE_KUGOU -> "酷狗音乐"
        SOURCE_LRCLIB -> "LRCLIB"
        else -> "自动选择"
    }

    fun optionIndex(source: String?): Int = ALL_OPTIONS.indexOf(normalize(source)).coerceAtLeast(0)

    fun formatOptionItems(latencies: Map<String, Long>): List<String> {
        val best = fastestProvider(latencies)
        return ALL_OPTIONS.map { option ->
            if (option == SOURCE_AUTO) {
                when {
                    best != null -> "自动选择（推荐） · 最快 ${best.second}ms"
                    latencies.isNotEmpty() -> "自动选择（推荐） · 超时"
                    else -> "自动选择（推荐）"
                }
            } else {
                val name = label(option)
                if (!latencies.containsKey(option)) {
                    name
                } else {
                    val ms = latencies[option] ?: -1L
                    if (ms > 0L) "$name · ${ms}ms" else "$name · 超时"
                }
            }
        }
    }

    fun formatHeaderSummary(selectedSource: String?, latencies: Map<String, Long>): String {
        val normalized = normalize(selectedSource)
        if (normalized == SOURCE_AUTO) {
            val best = fastestProvider(latencies)
            return when {
                best != null -> "当前来源：自动选择（${label(best.first)} · ${best.second}ms）"
                latencies.isNotEmpty() -> "当前来源：自动选择 · 超时"
                else -> "当前来源：自动选择（推荐）"
            }
        }
        val name = label(normalized)
        if (!latencies.containsKey(normalized)) {
            return "当前来源：$name"
        }
        val ms = latencies[normalized] ?: -1L
        return if (ms > 0L) "当前来源：$name · ${ms}ms" else "当前来源：$name · 超时"
    }

    fun formatSpeedStatus(latencies: Map<String, Long>, testing: Boolean = false): String {
        if (testing) return "正在并发测试各歌词源延迟…"
        if (latencies.isEmpty()) return "点击右侧测速查看各歌词源响应延迟"
        val best = fastestProvider(latencies)
        return if (best != null) {
            "最快来源：${label(best.first)}（${best.second}ms）"
        } else {
            "最近测速超时，匹配时将自动重试"
        }
    }

    private fun fastestProvider(latencies: Map<String, Long>): Pair<String, Long>? {
        var bestProvider: String? = null
        var bestMs = Long.MAX_VALUE
        for (provider in PROVIDERS) {
            val ms = latencies[provider] ?: continue
            if (ms > 0L && ms < bestMs) {
                bestProvider = provider
                bestMs = ms
            }
        }
        return bestProvider?.let { it to bestMs }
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
