package dev.deepal.toolbox.hud

import org.json.JSONObject

internal object DsiMediaPayload {
    const val SOURCE_TYPE_QQ_MUSIC_LYRIC = 35
    const val SOURCE_TYPE_NO_ICON_LYRIC = 36

    fun sourceType(showIcon: Boolean): Int =
        if (showIcon) SOURCE_TYPE_QQ_MUSIC_LYRIC else SOURCE_TYPE_NO_ICON_LYRIC

    fun song(
        sourceId: Int,
        track: HudTrack,
        window: LrcLyrics.Window?,
        playStatus: Int,
        showIcon: Boolean = true
    ): String {
        return try {
            val hasLyrics = window != null && window.hasLyrics
            val current = if (hasLyrics) window!!.current else ""
            val next = if (hasLyrics) window!!.next else ""
            val next2 = if (hasLyrics) window!!.next2 else ""
            val lyric = JSONObject()
                .put("curLyric", current)
                .put("lyricStatus", if (hasLyrics) 1 else 0)
                .put("next2Lyric", next2)
                .put("nextLyric", next)
                .put("sourceID", sourceId)
            JSONObject()
                .put("albumUri", "")
                .put("lyricObj", lyric)
                .put("playStatus", playStatus)
                .put("programName", track.album)
                .put("singerName", track.artist)
                .put("songName", track.title)
                .put("sourceID", sourceId)
                .put("sourceType", sourceType(showIcon))
                .toString()
        } catch (_: Throwable) {
            "{}"
        }
    }

    fun clear(): String {
        return try {
            JSONObject()
                .put("playStatus", 0)
                .put("singerName", "")
                .put("songName", "")
                .put("sourceID", 0)
                .put("sourceType", 0)
                .toString()
        } catch (_: Throwable) {
            "{}"
        }
    }
}
