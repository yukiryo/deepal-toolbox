package dev.deepal.toolbox.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class HudLyricsBridgeTest {
    @Test
    fun cleansFileStyleTitleAndBuildsUsefulQueries() {
        val cleaned = LyricSearch.cleanTitle(
            "/music/03. 周杰伦 - 晴天 [24bit Hi-Res].flac"
        )
        assertEquals("周杰伦 - 晴天", cleaned)
        val queries = LyricSearch.queries(
            "/music/03. 周杰伦 - 晴天 [24bit Hi-Res].flac", "周杰伦"
        )
        assertTrue(contains(queries, "晴天", "周杰伦"))
        assertTrue(queries.isNotEmpty())
        assertEquals("晴天", queries[0].title)
        assertEquals("周杰伦", queries[0].artist)
    }

    @Test
    fun keepsOriginalMetadataInQueryPlan() {
        val queries = LyricSearch.queries("晴天 (Live)", "周杰伦/方文山")
        assertTrue(contains(queries, "晴天 (Live)", "周杰伦/方文山"))
        assertTrue(contains(queries, "晴天", "周杰伦"))
    }

    @Test
    fun acceptsClearTitleAndArtistMatch() {
        assertTrue(
            LyricSearch.plausibleMatch(
                "夜曲", "周杰伦", 226_000L, "夜曲", "周杰伦", 225_500L
            )
        )
    }

    @Test
    fun rejectsWrongVersionAndDuration() {
        assertFalse(
            LyricSearch.plausibleMatch(
                "晴天", "周杰伦", 269_000L, "晴天 (Live)", "周杰伦", 270_000L
            )
        )
        assertFalse(
            LyricSearch.plausibleMatch(
                "夜曲", "周杰伦", 226_000L, "夜曲", "周杰伦", 310_000L
            )
        )
        assertFalse(
            LyricSearch.plausibleMatch(
                "夜曲", "周杰伦", 226_000L, "夜曲", "其他歌手", 225_500L
            )
        )
    }

    @Test
    fun parsesNeteaseSearchAndLyrics() {
        val search = "{\"result\":{\"songs\":[{\"id\":123456,\"name\":\"夜曲\"," +
            "\"artists\":[{\"name\":\"周杰伦\"}],\"duration\":226000}]}}"
        val candidates = CatalogLyrics.parseNeteaseSearch(search)
        val best = LyricSearch.bestCandidate("夜曲", "周杰伦", 226_000L, candidates)
        assertNotNull(best)
        assertEquals("123456", best?.id)
        val lyric = "{\"code\":200,\"lrc\":{\"lyric\":\"[00:01.00]第一句\\n[00:03.00]第二句\"}}"
        val raw = CatalogLyrics.parseNeteaseLyric(lyric)
        assertNotNull(LrcLyrics.parse(raw))
    }

    @Test
    fun parsesQqSearchAndDecodesLyrics() {
        val search = "{\"data\":{\"song\":{\"list\":[{\"songmid\":\"mid123\"," +
            "\"songname\":\"夜曲\",\"interval\":226,\"singer\":[{\"name\":\"周杰伦\"}]}]}}}"
        val candidates = CatalogLyrics.parseQqSearch(search)
        val best = LyricSearch.bestCandidate("夜曲", "周杰伦", 226_000L, candidates)
        assertNotNull(best)
        assertEquals("mid123", best?.id)
        val lyric = "{\"lyric\":\"[00:01.00]第一句&#58;测试\\n[00:03.00]第二句\"}"
        val raw = CatalogLyrics.parseQqLyric(lyric)
        assertTrue(raw.contains("第一句:测试"))
        assertNotNull(LrcLyrics.parse(raw))
    }

    @Test
    fun parsesKugouSearchAndLyrics() {
        val search = "{\"data\":{\"lists\":[{\"FileHash\":\"hash123\"," +
            "\"SongName\":\"夜曲\",\"SingerName\":\"周杰伦\",\"Duration\":226}]}}"
        val candidates = CatalogLyrics.parseKugouSearch(search)
        val best = LyricSearch.bestCandidate("夜曲", "周杰伦", 226_000L, candidates)
        assertNotNull(best)
        assertEquals("hash123", best?.id)
        val encoded = Base64.getEncoder().encodeToString(
            "[00:01.00]第一句\n[00:03.00]第二句\n".toByteArray(StandardCharsets.UTF_8)
        )
        val lyric = "{\"status\":200,\"content\":\"$encoded\"}"
        val raw = CatalogLyrics.parseKugouLyric(lyric)
        assertNotNull(LrcLyrics.parse(raw))
    }

    @Test
    fun prioritizesDomesticProvidersBeforeLrclib() {
        assertEquals(
            listOf("netease", "qq", "kugou", "lrclib"),
            LyricProvider.providerOrder()
        )
    }

    @Test
    fun detectsPureMusicBoilerplateWithoutFalsePositives() {
        val qqPure = LrcLyrics.parse("[00:00:00]此歌曲为没有填词的纯音乐，请您欣赏")
        assertTrue(qqPure != null && qqPure.isPureMusicNotice())
        val neteasePure = LrcLyrics.parse(
            "[00:00.00]作曲 : Yiruma\n[00:01.00]纯音乐，请欣赏"
        )
        assertTrue(neteasePure != null && neteasePure.isPureMusicNotice())
        val normalSong = LrcLyrics.parse(
            "[00:01.00]故事的小黄花\n[00:05.00]从出生那年就飘着\n[00:10.00]童年的荡秋千\n" +
                "[00:15.00]随记忆一直晃到现在\n[00:20.00]这是一段纯音乐间奏后的词"
        )
        assertTrue(normalSong != null && !normalSong.isPureMusicNotice())
    }

    @Test
    fun hidesHudDuringSearchingAndEmptyWindows() {
        val lyricWindow = LrcLyrics.Window(0, "第一句", "第二句", "第三句", true)
        val emptyWindow = LrcLyrics.Window.empty()
        assertFalse(HudDisplaySettings.shouldDisplayOnHud("searching", null))
        assertFalse(HudDisplaySettings.shouldDisplayOnHud("searching", lyricWindow))
        assertTrue(HudDisplaySettings.shouldDisplayOnHud("ready", lyricWindow))
        assertFalse(HudDisplaySettings.shouldDisplayOnHud("ready", emptyWindow))
        assertFalse(HudDisplaySettings.shouldDisplayOnHud("instrumental", null))
        assertTrue(HudDisplaySettings.shouldDisplayOnHud("instrumental", lyricWindow))
        assertFalse(HudDisplaySettings.shouldDisplayOnHud("missing", null))
        assertFalse(HudDisplaySettings.shouldDisplayOnHud("waiting", null))
        assertFalse(HudDisplaySettings.shouldDisplayOnHud("bluetooth", null))
        assertFalse(HudDisplaySettings.shouldDisplayOnHud("native", null))
        assertEquals("searching", HudDisplaySettings.hideReason("searching"))
        assertEquals("pure_music_off", HudDisplaySettings.hideReason("instrumental"))
        assertEquals("unmatched_off", HudDisplaySettings.hideReason("missing"))
        assertEquals("bluetooth", HudDisplaySettings.hideReason("bluetooth"))
        assertEquals("native", HudDisplaySettings.hideReason("native"))
    }

    @Test
    fun propagatesRequestCancelToChildren() {
        val parent = RequestCancel()
        val child = parent.child()
        assertTrue(!parent.isCancelled() && !child.isCancelled())
        parent.cancel()
        assertTrue(parent.isCancelled() && child.isCancelled())
        var threw = false
        try {
            child.throwIfCancelled()
        } catch (_: RequestCancel.CancelledException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun swallowsDiagnosticsSinkFailures() {
        val captured = StringBuilder()
        try {
            HudDiagnostics.setSink(
                HudDiagnostics.Sink { stage, result, detail ->
                    captured.append(stage).append('|').append(result).append('|').append(detail)
                    throw RuntimeException("simulated sink error")
                }
            )
            HudDiagnostics.emit("match", "SUCCESS", "耗时=120ms")
            assertEquals("match|SUCCESS|耗时=120ms", captured.toString())
        } finally {
            HudDiagnostics.setSink(null)
        }
    }

    @Test
    fun parsesOffsetsAndMultipleTimestamps() {
        val lyrics = LrcLyrics.parse(
            "[offset:-100]\n[00:00.00]第一句\n[00:01.50][00:02.00]第二句\n"
        )
        assertNotNull(lyrics)
        val parsed = lyrics!!
        assertEquals("第一句", parsed.window(100).current)
        assertEquals("第二句", parsed.window(1600).current)
    }

    @Test
    fun returnsCurrentNextAndNext2() {
        val lyrics = LrcLyrics.parse(
            "[00:00.00]一\n[00:04.00]二\n[00:08.00]三\n[00:12.00]四\n"
        )
        assertNotNull(lyrics)
        val window = lyrics!!.window(4500)
        assertEquals("二", window.current)
        assertEquals("三", window.next)
        assertEquals("四", window.next2)
    }

    @Test
    fun handlesTimeBeforeFirstLine() {
        val lyrics = LrcLyrics.parse("[00:10.00]开始\n[00:20.00]继续\n")
        assertNotNull(lyrics)
        val window = lyrics!!.window(0)
        assertEquals("", window.current)
        assertEquals("开始", window.next)
        assertEquals("继续", window.next2)
    }

    @Test
    fun rejectsPlainTextLyrics() {
        assertNull(LrcLyrics.parse("没有时间轴的歌词"))
    }

    @Test
    fun trackKeyIgnoresPunctuationAndCase() {
        val first = HudTrack("pkg", "播放器", "Song - Live", "Singer", "Album", 200000L)
        val second = HudTrack("pkg", "播放器", "song live", "SINGER", "Album", 200000L)
        assertEquals(first.key(), second.key())
    }

    @Test
    fun lyricsCacheIsSharedAcrossPlayersForSameVersion() {
        val kugou = HudTrack(
            "com.kugou.android", "酷狗", "晴天", "周杰伦", "叶惠美", 269000L
        )
        val other = HudTrack(
            "com.example.player", "播放器", "晴天", "周杰伦", "叶惠美", 270000L
        )
        val live = HudTrack(
            "com.example.player", "播放器", "晴天", "周杰伦", "叶惠美", 360000L
        )
        assertEquals(kugou.lyricsKey(), other.lyricsKey())
        assertFalse(kugou.lyricsKey() == live.lyricsKey())
    }

    @Test
    fun mediaTextRemovesControlCharacters() {
        assertEquals("A B", HudTrack.clean("A\n\tB", 20))
    }

    @Test
    fun pureMusicDefaultText() {
        assertEquals(
            "纯音乐，请欣赏",
            HudDisplaySettings.text(
                HudDisplaySettings.MODE_DEFAULT,
                "",
                "晴天",
                HudDisplaySettings.DEFAULT_PURE_MUSIC
            )
        )
    }

    @Test
    fun unmatchedDefaultText() {
        assertEquals(
            "未匹配到歌词",
            HudDisplaySettings.text(
                "unknown",
                "",
                "晴天",
                HudDisplaySettings.DEFAULT_UNMATCHED
            )
        )
    }

    @Test
    fun songTitleOption() {
        assertEquals(
            "晴天",
            HudDisplaySettings.text(
                HudDisplaySettings.MODE_TITLE,
                "自定义",
                "晴天",
                HudDisplaySettings.DEFAULT_UNMATCHED
            )
        )
    }

    @Test
    fun blankTitleFallsBack() {
        assertEquals(
            "未匹配到歌词",
            HudDisplaySettings.text(
                HudDisplaySettings.MODE_TITLE,
                "",
                "",
                HudDisplaySettings.DEFAULT_UNMATCHED
            )
        )
    }

    @Test
    fun customTextIsCleanedAndLimited() {
        assertEquals("一起 听听音乐", HudDisplaySettings.cleanCustom(" 一起\n听听音乐 "))
        assertEquals(80, HudDisplaySettings.cleanCustom("长".repeat(100)).length)
    }

    @Test
    fun blankCustomFallsBack() {
        assertEquals(
            "纯音乐，请欣赏",
            HudDisplaySettings.text(
                HudDisplaySettings.MODE_CUSTOM,
                " \n ",
                "晴天",
                HudDisplaySettings.DEFAULT_PURE_MUSIC
            )
        )
    }

    @Test
    fun offOptionReturnsEmptyString() {
        assertEquals(
            "",
            HudDisplaySettings.text(
                HudDisplaySettings.MODE_OFF,
                "自定义",
                "晴天",
                HudDisplaySettings.DEFAULT_PURE_MUSIC
            )
        )
    }

    @Test
    fun modeNormalizationRecognizesOff() {
        assertEquals(
            HudDisplaySettings.MODE_OFF,
            HudDisplaySettings.normalizeMode("off")
        )
    }

    private fun contains(
        queries: List<LyricSearch.Query>,
        title: String,
        artist: String
    ): Boolean = queries.any { it.title == title && it.artist == artist }
}
