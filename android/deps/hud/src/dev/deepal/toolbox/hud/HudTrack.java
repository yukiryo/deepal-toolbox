package dev.deepal.toolbox.hud;

import java.util.Locale;

final class HudTrack {
    final String packageName;
    final String appLabel;
    final String title;
    final String artist;
    final String album;
    final long durationMs;

    HudTrack(String packageName, String appLabel, String title, String artist,
             String album, long durationMs) {
        this.packageName = clean(packageName, 255);
        this.appLabel = clean(appLabel, 80);
        this.title = clean(title, 200);
        this.artist = clean(artist, 200);
        this.album = clean(album, 200);
        this.durationMs = Math.max(0, durationMs);
    }

    String key() {
        return packageName + "\n" + normalize(title) + "\n" + normalize(artist);
    }

    String lyricsKey() {
        long seconds = durationMs / 1000L;
        long bucket = seconds <= 0L ? 0L : (seconds + 9L) / 10L;
        return normalize(title) + "\n" + normalize(artist) + "\n" + bucket;
    }

    boolean isUsable() {
        return title.length() > 0;
    }

    static String normalize(String value) {
        if (value == null) return "";
        String lower = value.toLowerCase(Locale.ROOT);
        StringBuilder result = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetterOrDigit(c)) result.append(c);
        }
        return result.toString();
    }

    static String clean(String value, int maxLength) {
        if (value == null) return "";
        StringBuilder result = new StringBuilder(Math.min(value.length(), maxLength));
        boolean lastSpace = false;
        for (int i = 0; i < value.length() && result.length() < maxLength; i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c) || c == '\uFFFD') {
                if (!lastSpace && result.length() > 0) {
                    result.append(' ');
                    lastSpace = true;
                }
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (!lastSpace && result.length() > 0) {
                    result.append(' ');
                    lastSpace = true;
                }
                continue;
            }
            result.append(c);
            lastSpace = false;
        }
        return result.toString().trim();
    }
}
