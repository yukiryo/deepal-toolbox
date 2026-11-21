package dev.deepal.toolbox.hud

import java.util.Locale

internal class HudTrack(
    pkg: String?,
    label: String?,
    song: String?,
    singer: String?,
    record: String?,
    lengthMs: Long
) {
    val packageName: String = clean(pkg, 255)
    val appLabel: String = clean(label, 80)
    val title: String = clean(song, 200)
    val artist: String = clean(singer, 200)
    val album: String = clean(record, 200)
    val durationMs: Long = lengthMs.coerceAtLeast(0L)

    fun key(): String = packageName + "\n" + normalize(title) + "\n" + normalize(artist)

    fun lyricsKey(): String {
        val seconds = durationMs / 1000L
        val bucket = if (seconds <= 0L) 0L else (seconds + 9L) / 10L
        return normalize(title) + "\n" + normalize(artist) + "\n" + bucket
    }

    fun isUsable(): Boolean = title.isNotEmpty()

    companion object {
        fun normalize(value: String?): String {
            if (value == null) return ""
            val lower = value.lowercase(Locale.ROOT)
            val result = StringBuilder(lower.length)
            for (character in lower) {
                if (Character.isLetterOrDigit(character)) result.append(character)
            }
            return result.toString()
        }

        fun clean(value: String?, maxLength: Int): String {
            if (value == null) return ""
            val result = StringBuilder(minOf(value.length, maxLength))
            var lastSpace = false
            var index = 0
            while (index < value.length && result.length < maxLength) {
                val character = value[index]
                if (Character.isISOControl(character) || character == '\uFFFD') {
                    if (!lastSpace && result.isNotEmpty()) {
                        result.append(' ')
                        lastSpace = true
                    }
                    index++
                    continue
                }
                if (Character.isWhitespace(character)) {
                    if (!lastSpace && result.isNotEmpty()) {
                        result.append(' ')
                        lastSpace = true
                    }
                    index++
                    continue
                }
                result.append(character)
                lastSpace = false
                index++
            }
            return result.toString().trim()
        }
    }
}
