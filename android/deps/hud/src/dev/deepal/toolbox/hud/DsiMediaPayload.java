package dev.deepal.toolbox.hud;

import org.json.JSONObject;

final class DsiMediaPayload {
    static final int SOURCE_TYPE_QQ_MUSIC_LYRIC = 35;

    private DsiMediaPayload() {
    }

    static String song(int sourceId, HudTrack track, LrcLyrics.Window window, int playStatus) {
        try {
            JSONObject lyric = new JSONObject()
                    .put("curLyric", window != null && window.hasLyrics ? window.current : "")
                    .put("lyricStatus", window != null && window.hasLyrics ? 1 : 0)
                    .put("next2Lyric", window != null && window.hasLyrics ? window.next2 : "")
                    .put("nextLyric", window != null && window.hasLyrics ? window.next : "")
                    .put("sourceID", sourceId);
            return new JSONObject()
                    .put("albumUri", "")
                    .put("lyricObj", lyric)
                    .put("playStatus", playStatus)
                    .put("programName", track.album)
                    .put("singerName", track.artist)
                    .put("songName", track.title)
                    .put("sourceID", sourceId)
                    .put("sourceType", SOURCE_TYPE_QQ_MUSIC_LYRIC)
                    .toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    static String clear() {
        try {
            return new JSONObject()
                    .put("playStatus", 0)
                    .put("singerName", "")
                    .put("songName", "")
                    .put("sourceID", 0)
                    .put("sourceType", 0)
                    .toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }
}
