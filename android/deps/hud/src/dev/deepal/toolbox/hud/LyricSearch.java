package dev.deepal.toolbox.hud;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LyricSearch {
    private static final Pattern AUDIO_EXTENSION = Pattern.compile(
            "(?i)\\.(?:mp3|flac|wav|aac|m4a|ogg|opus|wma|ape|alac|dsf|dff)$");
    private static final Pattern TRACK_PREFIX = Pattern.compile(
            "(?i)^\\s*(?:(?:cd|disc)\\s*\\d+\\s*[-_. ]+)?"
                    + "(?:track\\s*)?\\d{1,3}\\s*[-_.、． ]+\\s*");
    private static final Pattern VERSION_OR_QUALITY_TAG = Pattern.compile(
            "(?i)\\s*[\\[\\(（【][^\\]\\)）】]*(?:live|remix|dj|伴奏|纯音乐|原唱|翻唱|现场|"
                    + "升调|降调|ktv|demo|acoustic|instrumental|cover|片段|串烧|flac|mp3|wav|"
                    + "hi[ -]?res|lossless|\\d{2,3}\\s*k(?:bps)?|\\d{2}\\s*bit|remaster(?:ed)?)"
                    + "[^\\]\\)）】]*[\\]\\)）】]\\s*");
    private static final Pattern SPACED_SEPARATOR = Pattern.compile("\\s+[-–—－]\\s+");
    private static final Pattern ARTIST_SEPARATOR = Pattern.compile(
            "\\s*(?:、|,|，|;|；|\\+|&|\\bfeat\\.?\\b|\\bft\\.?\\b|(?<=\\p{IsHan})/(?=\\p{IsHan}))\\s*");
    private static final Pattern VERSION_NOISE = Pattern.compile(
            "(?i)(?:[\\[\\(（【]\\s*(?:live|remix|dj|伴奏|纯音乐|原唱|翻唱|现场|升调|降调|"
                    + "ktv|demo|acoustic|instrumental|cover|片段|串烧)[^\\]\\)）】]*[\\]\\)）】]"
                    + "|\\s[-–—]\\s*(?:live|remix|dj|伴奏|现场|instrumental|demo|cover)\\s*$)");

    private LyricSearch() {
    }

    static List<Query> queries(String title, String artist) {
        Map<String, Query> result = new LinkedHashMap<>();
        String originalTitle = safe(title);
        String originalArtist = safe(artist);
        if (originalTitle.isEmpty()) return new ArrayList<>();

        String cleaned = cleanTitle(originalTitle);
        String primaryArtist = primaryArtist(originalArtist);
        String[] split = splitArtistAndTitle(cleaned);
        boolean preferCleanedFirst = looksLikeFileOrQualityTagged(originalTitle)
                && !cleaned.isEmpty()
                && !cleaned.equals(originalTitle)
                && !hasVersionNoise(originalTitle);

        if (!preferCleanedFirst) {
            add(result, originalTitle, originalArtist);
            add(result, cleaned, primaryArtist);
        }
        if (split != null) {
            String left = split[0];
            String right = split[1];
            if (primaryArtist.isEmpty()) {
                add(result, right, left);
                add(result, left, right);
            } else if (sameText(left, originalArtist) || containsText(primaryArtist, left)) {
                add(result, right, primaryArtist);
            } else if (sameText(right, originalArtist) || containsText(primaryArtist, right)) {
                add(result, left, primaryArtist);
            } else {
                add(result, right, primaryArtist);
                add(result, left, primaryArtist);
            }
        }
        if (preferCleanedFirst) {
            add(result, cleaned, primaryArtist);
            add(result, originalTitle, originalArtist);
        }
        add(result, cleaned, "");
        return new ArrayList<>(result.values());
    }

    private static boolean looksLikeFileOrQualityTagged(String title) {
        if (title == null || title.isEmpty()) return false;
        return title.indexOf('/') >= 0
                || title.indexOf('\\') >= 0
                || AUDIO_EXTENSION.matcher(title).find()
                || TRACK_PREFIX.matcher(title).find()
                || VERSION_OR_QUALITY_TAG.matcher(title).find();
    }

    static String cleanTitle(String value) {
        String cleaned = safe(value);
        int slash = Math.max(cleaned.lastIndexOf('/'), cleaned.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < cleaned.length()) cleaned = cleaned.substring(slash + 1);
        cleaned = AUDIO_EXTENSION.matcher(cleaned).replaceFirst("");
        cleaned = TRACK_PREFIX.matcher(cleaned).replaceFirst("");
        cleaned = VERSION_OR_QUALITY_TAG.matcher(cleaned).replaceAll(" ");
        cleaned = cleaned.replaceAll("\\s+", " ");
        return trimSeparators(cleaned);
    }

    static String primaryArtist(String value) {
        String artist = safe(value);
        if (artist.isEmpty()) return "";
        String[] parts = ARTIST_SEPARATOR.split(artist);
        for (String part : parts) {
            String trimmed = trimSeparators(part);
            if (!trimmed.isEmpty()) return trimmed;
        }
        return artist;
    }

    static boolean hasVersionNoise(String value) {
        return value != null && VERSION_NOISE.matcher(value).find();
    }

    static boolean plausibleMatch(String wantedTitle, String wantedArtist, long wantedDurationMs,
                                  String candidateTitle, String candidateArtist,
                                  long candidateDurationMs) {
        if (!hasVersionNoise(wantedTitle) && hasVersionNoise(candidateTitle)) return false;
        String wanted = normalize(wantedTitle);
        String candidate = normalize(candidateTitle);
        if (wanted.isEmpty() || candidate.isEmpty()) return false;
        if (!wanted.equals(candidate) && !wanted.contains(candidate)
                && !candidate.contains(wanted)) return false;
        String wantedSinger = normalize(primaryArtist(wantedArtist));
        String candidateSinger = normalize(candidateArtist);
        if (!wantedSinger.isEmpty() && !candidateSinger.isEmpty()
                && !wantedSinger.contains(candidateSinger)
                && !candidateSinger.contains(wantedSinger)) return false;
        if (wantedDurationMs > 0L && candidateDurationMs > 0L
                && Math.abs(wantedDurationMs - candidateDurationMs) > 15_000L) return false;
        return score(wantedTitle, wantedArtist, wantedDurationMs,
                candidateTitle, candidateArtist, candidateDurationMs) >= 100;
    }

    static int score(String wantedTitle, String wantedArtist, long wantedDurationMs,
                     String candidateTitle, String candidateArtist, long candidateDurationMs) {
        String wanted = normalize(wantedTitle);
        String candidate = normalize(candidateTitle);
        if (wanted.isEmpty() || candidate.isEmpty()) return Integer.MIN_VALUE;
        int result = wanted.equals(candidate) ? 100
                : wanted.contains(candidate) || candidate.contains(wanted) ? 55 : -100;
        String wantedSinger = normalize(primaryArtist(wantedArtist));
        String candidateSinger = normalize(candidateArtist);
        if (!wantedSinger.isEmpty() && !candidateSinger.isEmpty()) {
            if (wantedSinger.equals(candidateSinger)) result += 60;
            else if (wantedSinger.contains(candidateSinger)
                    || candidateSinger.contains(wantedSinger)) result += 30;
            else result -= 80;
        }
        if (wantedDurationMs > 0L && candidateDurationMs > 0L) {
            long difference = Math.abs(wantedDurationMs - candidateDurationMs);
            if (difference <= 2_000L) result += 30;
            else if (difference <= 5_000L) result += 20;
            else if (difference <= 15_000L) result += 5;
            else result -= 60;
        }
        if (!hasVersionNoise(wantedTitle) && hasVersionNoise(candidateTitle)) result -= 80;
        return result;
    }

    static CatalogLyrics.Candidate bestCandidate(String title, String artist, long durationMs,
                                                 List<CatalogLyrics.Candidate> candidates) {
        CatalogLyrics.Candidate best = null;
        int bestScore = 99;
        if (candidates == null) return null;
        for (CatalogLyrics.Candidate candidate : candidates) {
            if (candidate == null || candidate.id.isEmpty()) continue;
            if (!plausibleMatch(title, artist, durationMs,
                    candidate.title, candidate.artist, candidate.durationMs)) continue;
            int candidateScore = score(title, artist, durationMs,
                    candidate.title, candidate.artist, candidate.durationMs) + candidate.rank;
            if (candidateScore > bestScore) {
                bestScore = candidateScore;
                best = candidate;
            }
        }
        return best;
    }

    static String normalize(String value) {
        if (value == null) return "";
        String lower = value.toLowerCase(Locale.ROOT);
        StringBuilder result = new StringBuilder(lower.length());
        for (int index = 0; index < lower.length(); ) {
            int codePoint = lower.codePointAt(index);
            if (Character.isLetterOrDigit(codePoint)) result.appendCodePoint(codePoint);
            index += Character.charCount(codePoint);
        }
        return result.toString();
    }

    private static void add(Map<String, Query> result, String title, String artist) {
        String cleanTitle = safe(title);
        String cleanArtist = safe(artist);
        if (cleanTitle.isEmpty()) return;
        String key = normalize(cleanTitle) + "|" + normalize(cleanArtist);
        if (!result.containsKey(key)) result.put(key, new Query(cleanTitle, cleanArtist));
    }

    private static String[] splitArtistAndTitle(String value) {
        Matcher matcher = SPACED_SEPARATOR.matcher(value);
        if (!matcher.find()) return null;
        String left = trimSeparators(value.substring(0, matcher.start()));
        String right = trimSeparators(value.substring(matcher.end()));
        return left.isEmpty() || right.isEmpty() ? null : new String[]{left, right};
    }

    private static boolean sameText(String left, String right) {
        String normalized = normalize(left);
        return !normalized.isEmpty() && normalized.equals(normalize(right));
    }

    private static boolean containsText(String value, String contained) {
        String normalized = normalize(value);
        String normalizedContained = normalize(contained);
        return !normalized.isEmpty() && !normalizedContained.isEmpty()
                && (normalized.contains(normalizedContained)
                || normalizedContained.contains(normalized));
    }

    private static String trimSeparators(String value) {
        return safe(value).replaceAll("^[\\s._–—－-]+|[\\s._–—－-]+$", "").trim();
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    static final class Query {
        final String title;
        final String artist;

        Query(String title, String artist) {
            this.title = safe(title);
            this.artist = safe(artist);
        }
    }
}
