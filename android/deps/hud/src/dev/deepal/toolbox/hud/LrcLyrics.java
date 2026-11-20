package dev.deepal.toolbox.hud;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LrcLyrics {
    static final class Window {
        final int index;
        final String current;
        final String next;
        final String next2;
        final boolean hasLyrics;

        Window(int index, String current, String next, String next2, boolean hasLyrics) {
            this.index = index;
            this.current = current;
            this.next = next;
            this.next2 = next2;
            this.hasLyrics = hasLyrics;
        }

        static Window empty() {
            return new Window(-2, "", "", "", false);
        }
    }

    private static final Pattern TAG = Pattern.compile("\\[([^\\]]+)]");
    private static final Pattern TIME = Pattern.compile(
            "^(?:(\\d{1,3}):)?(\\d{1,2}):(\\d{1,2})(?:\\.(\\d{1,3}))?$");

    private final long[] times;
    private final String[] texts;
    private final long offsetMs;

    private LrcLyrics(long[] times, String[] texts, long offsetMs) {
        this.times = times;
        this.texts = texts;
        this.offsetMs = offsetMs;
    }

    static LrcLyrics parse(String raw) {
        if (raw == null || raw.length() == 0) return null;
        long offset = 0L;
        Map<Long, String> entries = new LinkedHashMap<>();
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (String line : lines) {
            if (line == null || line.length() == 0) continue;
            Matcher tags = TAG.matcher(line);
            List<Long> stamps = new ArrayList<>();
            int textStart = 0;
            while (tags.find() && tags.start() == textStart) {
                String tag = tags.group(1).trim();
                int colon = tag.indexOf(':');
                String key = colon >= 0 ? tag.substring(0, colon).trim().toLowerCase() : tag;
                String value = colon >= 0 ? tag.substring(colon + 1).trim() : "";
                if ("offset".equals(key)) {
                    try {
                        offset = Long.parseLong(value);
                    } catch (NumberFormatException ignored) {
                    }
                } else {
                    Long stamp = parseTime(tag);
                    if (stamp != null) stamps.add(stamp);
                }
                textStart = tags.end();
            }
            if (stamps.isEmpty()) continue;
            String text = HudTrack.clean(line.substring(Math.min(textStart, line.length())), 500);
            for (Long stamp : stamps) entries.put(stamp, text);
        }
        if (entries.isEmpty()) return null;
        List<Map.Entry<Long, String>> ordered = new ArrayList<>(entries.entrySet());
        Collections.sort(ordered, new Comparator<Map.Entry<Long, String>>() {
            @Override
            public int compare(Map.Entry<Long, String> first, Map.Entry<Long, String> second) {
                return Long.compare(first.getKey(), second.getKey());
            }
        });
        long[] times = new long[ordered.size()];
        String[] texts = new String[ordered.size()];
        for (int i = 0; i < ordered.size(); i++) {
            times[i] = ordered.get(i).getKey();
            texts[i] = ordered.get(i).getValue();
        }
        return new LrcLyrics(times, texts, offset);
    }

    Window window(long positionMs) {
        if (times.length == 0) return Window.empty();
        long target = Math.max(0L, positionMs - offsetMs);
        int low = 0;
        int high = times.length - 1;
        int found = -1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            if (times[middle] <= target) {
                found = middle;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return new Window(
                found,
                found >= 0 ? texts[found] : "",
                found + 1 < texts.length ? texts[found + 1] : "",
                found + 2 < texts.length ? texts[found + 2] : "",
                true);
    }

    int lineCount() {
        return texts.length;
    }

    boolean isPureMusicNotice() {
        if (texts.length == 0 || texts.length > 4) return false;
        boolean hasPureHint = false;
        for (String line : texts) {
            if (line == null || line.isEmpty()) continue;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.contains("纯音乐") || trimmed.contains("没有填词")) {
                hasPureHint = true;
                continue;
            }
            if (trimmed.startsWith("作词") || trimmed.startsWith("作曲")
                    || trimmed.startsWith("编曲") || trimmed.startsWith("制作")
                    || trimmed.startsWith("词：") || trimmed.startsWith("曲：")
                    || trimmed.startsWith("词:") || trimmed.startsWith("曲:")) {
                continue;
            }
            return false;
        }
        return hasPureHint;
    }

    static Long parseTime(String value) {
        try {
            Matcher matcher = TIME.matcher(value.trim());
            if (!matcher.matches()) return null;
            String hoursText = matcher.group(1);
            long hours = hoursText == null ? 0L : Long.parseLong(hoursText);
            long minutes = Long.parseLong(matcher.group(2));
            long seconds = Long.parseLong(matcher.group(3));
            String fractionText = matcher.group(4);
            long millis = 0L;
            if (fractionText != null) {
                if (fractionText.length() == 1) millis = Long.parseLong(fractionText) * 100L;
                else if (fractionText.length() == 2) millis = Long.parseLong(fractionText) * 10L;
                else millis = Long.parseLong(fractionText.substring(0, 3));
            }
            return ((hours * 60L + minutes) * 60L + seconds) * 1000L + millis;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
