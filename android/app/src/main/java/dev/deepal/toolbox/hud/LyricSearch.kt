package dev.deepal.toolbox.hud

import java.util.LinkedHashMap
import java.util.Locale

internal object LyricSearch {
    private val AUDIO_EXTENSION = Regex(
        """(?i)\.(?:mp3|flac|wav|aac|m4a|ogg|opus|wma|ape|alac|dsf|dff)${'$'}"""
    )
    private val TRACK_PREFIX = Regex(
        """(?i)^\s*(?:(?:cd|disc)\s*\d+\s*[-_. ]+)?(?:track\s*)?\d{1,3}\s*[-_.、． ]+\s*"""
    )
    private val VERSION_OR_QUALITY_TAG = Regex(
        """(?i)\s*[\[\(（【][^\]\)）】]*(?:live|remix|dj|伴奏|纯音乐|原唱|翻唱|现场|升调|降调|""" +
            """ktv|demo|acoustic|instrumental|cover|片段|串烧|flac|mp3|wav|hi[ -]?res|lossless|""" +
            """\d{2,3}\s*k(?:bps)?|\d{2}\s*bit|remaster(?:ed)?)[^\]\)）】]*[\]\)）】]\s*"""
    )
    private val SPACED_SEPARATOR = Regex("""\s+[-–—－]\s+""")
    private val ARTIST_SEPARATOR = Regex(
        """\s*(?:、|,|，|;|；|\+|&|\bfeat\.?\b|\bft\.?\b|(?<=\p{IsHan})/(?=\p{IsHan}))\s*"""
    )
    private val VERSION_NOISE = Regex(
        """(?i)(?:[\[\(（【]\s*(?:live|remix|dj|伴奏|纯音乐|原唱|翻唱|现场|升调|降调|""" +
            """ktv|demo|acoustic|instrumental|cover|片段|串烧)[^\]\)）】]*[\]\)）】]""" +
            """|\s[-–—]\s*(?:live|remix|dj|伴奏|现场|instrumental|demo|cover)\s*${'$'})"""
    )
    private val WHITESPACE = Regex("""\s+""")
    private val TRIM_SEPARATOR = Regex("""^[\s._–—－-]+|[\s._–—－-]+${'$'}""")

    fun queries(title: String?, artist: String?): List<Query> {
        val result = LinkedHashMap<String, Query>()
        val originalTitle = safe(title)
        val originalArtist = safe(artist)
        if (originalTitle.isEmpty()) return ArrayList()

        val cleaned = cleanTitle(originalTitle)
        val primaryArtist = primaryArtist(originalArtist)
        val split = splitArtistAndTitle(cleaned)
        val preferCleanedFirst = looksLikeFileOrQualityTagged(originalTitle) &&
            cleaned.isNotEmpty() &&
            cleaned != originalTitle &&
            !hasVersionNoise(originalTitle)

        if (!preferCleanedFirst) {
            add(result, originalTitle, originalArtist)
            add(result, cleaned, primaryArtist)
        }
        if (split != null) {
            val left = split[0]
            val right = split[1]
            if (primaryArtist.isEmpty()) {
                add(result, right, left)
                add(result, left, right)
            } else if (sameText(left, originalArtist) || containsText(primaryArtist, left)) {
                add(result, right, primaryArtist)
            } else if (sameText(right, originalArtist) || containsText(primaryArtist, right)) {
                add(result, left, primaryArtist)
            } else {
                add(result, right, primaryArtist)
                add(result, left, primaryArtist)
            }
        }
        if (preferCleanedFirst) {
            add(result, cleaned, primaryArtist)
            add(result, originalTitle, originalArtist)
        }
        add(result, cleaned, "")
        return ArrayList(result.values)
    }

    private fun looksLikeFileOrQualityTagged(title: String?): Boolean {
        if (title.isNullOrEmpty()) return false
        return title.contains('/') ||
            title.contains('\\') ||
            AUDIO_EXTENSION.containsMatchIn(title) ||
            TRACK_PREFIX.containsMatchIn(title) ||
            VERSION_OR_QUALITY_TAG.containsMatchIn(title)
    }

    fun cleanTitle(value: String?): String {
        var cleaned = safe(value)
        val slash = maxOf(cleaned.lastIndexOf('/'), cleaned.lastIndexOf('\\'))
        if (slash >= 0 && slash + 1 < cleaned.length) cleaned = cleaned.substring(slash + 1)
        cleaned = AUDIO_EXTENSION.replaceFirst(cleaned, "")
        cleaned = TRACK_PREFIX.replaceFirst(cleaned, "")
        cleaned = VERSION_OR_QUALITY_TAG.replace(cleaned, " ")
        cleaned = WHITESPACE.replace(cleaned, " ")
        return trimSeparators(cleaned)
    }

    fun primaryArtist(value: String?): String {
        val artist = safe(value)
        if (artist.isEmpty()) return ""
        val parts = ARTIST_SEPARATOR.split(artist)
        for (part in parts) {
            val trimmed = trimSeparators(part)
            if (trimmed.isNotEmpty()) return trimmed
        }
        return artist
    }

    fun hasVersionNoise(value: String?): Boolean =
        value != null && VERSION_NOISE.containsMatchIn(value)

    fun plausibleMatch(
        wantedTitle: String?,
        wantedArtist: String?,
        wantedDurationMs: Long,
        candidateTitle: String?,
        candidateArtist: String?,
        candidateDurationMs: Long
    ): Boolean {
        if (!hasVersionNoise(wantedTitle) && hasVersionNoise(candidateTitle)) return false
        val wanted = normalize(wantedTitle)
        val candidate = normalize(candidateTitle)
        if (wanted.isEmpty() || candidate.isEmpty()) return false
        if (wanted != candidate && !wanted.contains(candidate) && !candidate.contains(wanted)) {
            return false
        }
        val wantedSinger = normalize(primaryArtist(wantedArtist))
        val candidateSinger = normalize(candidateArtist)
        if (wantedSinger.isNotEmpty() && candidateSinger.isNotEmpty() &&
            !wantedSinger.contains(candidateSinger) &&
            !candidateSinger.contains(wantedSinger)
        ) {
            return false
        }
        if (wantedDurationMs > 0L && candidateDurationMs > 0L &&
            Math.abs(wantedDurationMs - candidateDurationMs) > 15_000L
        ) {
            return false
        }
        return score(
            wantedTitle, wantedArtist, wantedDurationMs,
            candidateTitle, candidateArtist, candidateDurationMs
        ) >= 100
    }

    fun score(
        wantedTitle: String?,
        wantedArtist: String?,
        wantedDurationMs: Long,
        candidateTitle: String?,
        candidateArtist: String?,
        candidateDurationMs: Long
    ): Int {
        val wanted = normalize(wantedTitle)
        val candidate = normalize(candidateTitle)
        if (wanted.isEmpty() || candidate.isEmpty()) return Int.MIN_VALUE
        var result = if (wanted == candidate) 100
        else if (wanted.contains(candidate) || candidate.contains(wanted)) 55
        else -100
        val wantedSinger = normalize(primaryArtist(wantedArtist))
        val candidateSinger = normalize(candidateArtist)
        if (wantedSinger.isNotEmpty() && candidateSinger.isNotEmpty()) {
            result += if (wantedSinger == candidateSinger) 60
            else if (wantedSinger.contains(candidateSinger) ||
                candidateSinger.contains(wantedSinger)
            ) 30
            else -80
        }
        if (wantedDurationMs > 0L && candidateDurationMs > 0L) {
            val difference = Math.abs(wantedDurationMs - candidateDurationMs)
            result += when {
                difference <= 2_000L -> 30
                difference <= 5_000L -> 20
                difference <= 15_000L -> 5
                else -> -60
            }
        }
        if (!hasVersionNoise(wantedTitle) && hasVersionNoise(candidateTitle)) result -= 80
        return result
    }

    fun bestCandidate(
        title: String?,
        artist: String?,
        durationMs: Long,
        candidates: List<CatalogLyrics.Candidate>?
    ): CatalogLyrics.Candidate? {
        var best: CatalogLyrics.Candidate? = null
        var bestScore = 99
        if (candidates == null) return null
        for (candidate in candidates) {
            if (candidate.id.isEmpty()) continue
            if (!plausibleMatch(
                    title, artist, durationMs,
                    candidate.title, candidate.artist, candidate.durationMs
                )
            ) {
                continue
            }
            val candidateScore = score(
                title, artist, durationMs,
                candidate.title, candidate.artist, candidate.durationMs
            ) + candidate.rank
            if (candidateScore > bestScore) {
                bestScore = candidateScore
                best = candidate
            }
        }
        return best
    }

    fun normalize(value: String?): String {
        if (value == null) return ""
        val lower = value.lowercase(Locale.ROOT)
        val result = StringBuilder(lower.length)
        var index = 0
        while (index < lower.length) {
            val codePoint = lower.codePointAt(index)
            if (Character.isLetterOrDigit(codePoint)) result.appendCodePoint(codePoint)
            index += Character.charCount(codePoint)
        }
        return result.toString()
    }

    private fun add(result: MutableMap<String, Query>, title: String?, artist: String?) {
        val cleanTitle = safe(title)
        val cleanArtist = safe(artist)
        if (cleanTitle.isEmpty()) return
        val key = normalize(cleanTitle) + "|" + normalize(cleanArtist)
        if (!result.containsKey(key)) result[key] = Query(cleanTitle, cleanArtist)
    }

    private fun splitArtistAndTitle(value: String): Array<String>? {
        val matcher = SPACED_SEPARATOR.find(value) ?: return null
        val left = trimSeparators(value.substring(0, matcher.range.first))
        val right = trimSeparators(value.substring(matcher.range.last + 1))
        return if (left.isEmpty() || right.isEmpty()) null else arrayOf(left, right)
    }

    private fun sameText(left: String?, right: String?): Boolean {
        val normalized = normalize(left)
        return normalized.isNotEmpty() && normalized == normalize(right)
    }

    private fun containsText(value: String?, contained: String?): Boolean {
        val normalized = normalize(value)
        val normalizedContained = normalize(contained)
        return normalized.isNotEmpty() && normalizedContained.isNotEmpty() &&
            (normalized.contains(normalizedContained) || normalizedContained.contains(normalized))
    }

    private fun trimSeparators(value: String?): String =
        TRIM_SEPARATOR.replace(safe(value), "").trim()

    private fun safe(value: String?): String = value?.trim() ?: ""

    internal class Query(title: String?, artist: String?) {
        val title: String = LyricSearch.safe(title)
        val artist: String = LyricSearch.safe(artist)
    }
}
