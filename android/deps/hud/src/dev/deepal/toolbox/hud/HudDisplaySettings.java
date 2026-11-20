package dev.deepal.toolbox.hud;

final class HudDisplaySettings {
    static final String MODE_DEFAULT = "default";
    static final String MODE_TITLE = "title";
    static final String MODE_CUSTOM = "custom";
    static final String MODE_OFF = "off";
    static final String DEFAULT_PURE_MUSIC = "纯音乐，请欣赏";
    static final String DEFAULT_UNMATCHED = "未匹配到歌词";
    static final int MAX_CUSTOM_LENGTH = 80;

    private HudDisplaySettings() {
    }

    static String normalizeMode(String mode) {
        if (MODE_TITLE.equals(mode) || MODE_CUSTOM.equals(mode) || MODE_OFF.equals(mode)) return mode;
        return MODE_DEFAULT;
    }

    static String cleanCustom(String custom) {
        return HudTrack.clean(custom, MAX_CUSTOM_LENGTH);
    }

    static String text(String mode, String custom, String title, String defaultText) {
        String normalized = normalizeMode(mode);
        if (MODE_OFF.equals(normalized)) {
            return "";
        }
        if (MODE_TITLE.equals(normalized)) {
            return title == null || title.length() == 0 ? defaultText : title;
        }
        if (MODE_CUSTOM.equals(normalized)) {
            String cleaned = cleanCustom(custom);
            return cleaned.length() == 0 ? defaultText : cleaned;
        }
        return defaultText;
    }

    static boolean shouldDisplayOnHud(String lyricState, LrcLyrics.Window window) {
        if ("searching".equals(lyricState)) return false;
        return window != null && window.hasLyrics;
    }

    static String hideReason(String lyricState) {
        if ("searching".equals(lyricState)) return "searching";
        if ("instrumental".equals(lyricState)) return "pure_music_off";
        if ("missing".equals(lyricState) || "error".equals(lyricState)) return "unmatched_off";
        if ("bluetooth".equals(lyricState)) return "bluetooth";
        if ("native".equals(lyricState)) return "native";
        return "idle";
    }
}
