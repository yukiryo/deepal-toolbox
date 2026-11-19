package dev.deepal.toolbox.hud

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
