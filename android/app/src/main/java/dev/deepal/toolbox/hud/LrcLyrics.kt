package dev.deepal.toolbox.hud

import java.util.LinkedHashMap

internal class LrcLyrics private constructor(
    private val times: LongArray,
    private val texts: Array<String>,
    private val offsetMs: Long
) {
    internal class Window(
        val index: Int,
        val current: String,
        val next: String,
        val next2: String,
        val hasLyrics: Boolean
    ) {
        companion object {
            fun empty(): Window = Window(-2, "", "", "", false)
        }
    }

    fun window(positionMs: Long): Window {
        if (times.isEmpty()) return Window.empty()
        val target = (positionMs - offsetMs).coerceAtLeast(0L)
        var low = 0
        var high = times.size - 1
        var found = -1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (times[middle] <= target) {
                found = middle
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        return Window(
            found,
            if (found >= 0) texts[found] else "",
            if (found + 1 < texts.size) texts[found + 1] else "",
            if (found + 2 < texts.size) texts[found + 2] else "",
            true
        )
    }

    fun lineCount(): Int = texts.size

    fun isPureMusicNotice(): Boolean {
        if (texts.isEmpty() || texts.size > 4) return false
        var hasPureHint = false
        for (line in texts) {
            if (line.isEmpty()) continue
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.contains("纯音乐") || trimmed.contains("没有填词")) {
                hasPureHint = true
                continue
            }
            if (trimmed.startsWith("作词") || trimmed.startsWith("作曲")
                || trimmed.startsWith("编曲") || trimmed.startsWith("制作")
                || trimmed.startsWith("词：") || trimmed.startsWith("曲：")
                || trimmed.startsWith("词:") || trimmed.startsWith("曲:")
            ) {
                continue
            }
            return false
        }
        return hasPureHint
    }

    companion object {
        private val TAG = Regex("""\[([^\]]+)]""")
        private val TIME = Regex("""^(?:(\d{1,3}):)?(\d{1,2}):(\d{1,2})(?:\.(\d{1,3}))?${'$'}""")

        fun parse(raw: String?): LrcLyrics? {
            if (raw.isNullOrEmpty()) return null
            var offset = 0L
            val entries = LinkedHashMap<Long, String>()
            val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n")
            for (line in lines) {
                if (line.isEmpty()) continue
                val tags = TAG.findAll(line)
                val stamps = ArrayList<Long>()
                var textStart = 0
                for (match in tags) {
                    if (match.range.first != textStart) break
                    val tag = match.groupValues[1].trim()
                    val colon = tag.indexOf(':')
                    val key = if (colon >= 0) tag.substring(0, colon).trim().lowercase() else tag
                    val value = if (colon >= 0) tag.substring(colon + 1).trim() else ""
                    if (key == "offset") {
                        value.toLongOrNull()?.let { offset = it }
                    } else {
                        parseTime(tag)?.let { stamps.add(it) }
                    }
                    textStart = match.range.last + 1
                }
                if (stamps.isEmpty()) continue
                val text = HudTrack.clean(line.substring(minOf(textStart, line.length)), 500)
                for (stamp in stamps) entries[stamp] = text
            }
            if (entries.isEmpty()) return null
            val ordered = entries.entries.sortedBy { it.key }
            val times = LongArray(ordered.size)
            val texts = Array(ordered.size) { "" }
            for (index in ordered.indices) {
                times[index] = ordered[index].key
                texts[index] = ordered[index].value
            }
            return LrcLyrics(times, texts, offset)
        }

        fun parseTime(value: String?): Long? {
            return try {
                val matcher = TIME.matchEntire(value?.trim().orEmpty()) ?: return null
                val hoursText = matcher.groupValues[1]
                val hours = if (hoursText.isEmpty()) 0L else hoursText.toLong()
                val minutes = matcher.groupValues[2].toLong()
                val seconds = matcher.groupValues[3].toLong()
                val fractionText = matcher.groupValues[4]
                var millis = 0L
                if (fractionText.isNotEmpty()) {
                    millis = when (fractionText.length) {
                        1 -> fractionText.toLong() * 100L
                        2 -> fractionText.toLong() * 10L
                        else -> fractionText.substring(0, 3).toLong()
                    }
                }
                ((hours * 60L + minutes) * 60L + seconds) * 1000L + millis
            } catch (_: Throwable) {
                null
            }
        }
    }
}
