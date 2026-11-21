package dev.deepal.toolbox.hud

internal object HudDisplaySettings {
    const val MODE_DEFAULT = "default"
    const val MODE_TITLE = "title"
    const val MODE_CUSTOM = "custom"
    const val MODE_OFF = "off"
    const val DEFAULT_PURE_MUSIC = "纯音乐，请欣赏"
    const val DEFAULT_UNMATCHED = "未匹配到歌词"
    const val MAX_CUSTOM_LENGTH = 80

    fun normalizeMode(mode: String?): String = when (mode) {
        MODE_TITLE -> MODE_TITLE
        MODE_CUSTOM -> MODE_CUSTOM
        MODE_OFF -> MODE_OFF
        else -> MODE_DEFAULT
    }

    fun cleanCustom(custom: String?): String = HudTrack.clean(custom, MAX_CUSTOM_LENGTH)

    fun text(mode: String?, custom: String?, title: String?, defaultText: String): String {
        val normalized = normalizeMode(mode)
        if (normalized == MODE_OFF) return ""
        if (normalized == MODE_TITLE) {
            return if (title.isNullOrEmpty()) defaultText else title
        }
        if (normalized == MODE_CUSTOM) {
            val cleaned = cleanCustom(custom)
            return if (cleaned.isEmpty()) defaultText else cleaned
        }
        return defaultText
    }

    fun shouldDisplayOnHud(lyricState: String?, window: LrcLyrics.Window?): Boolean {
        if (lyricState == "searching") return false
        return window != null && window.hasLyrics
    }

    fun hideReason(lyricState: String?): String = when (lyricState) {
        "searching" -> "searching"
        "instrumental" -> "pure_music_off"
        "missing", "error" -> "unmatched_off"
        "bluetooth" -> "bluetooth"
        "native" -> "native"
        else -> "idle"
    }
}
