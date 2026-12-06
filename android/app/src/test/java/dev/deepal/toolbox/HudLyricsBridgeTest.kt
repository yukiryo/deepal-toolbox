package dev.deepal.toolbox.hud

import org.json.JSONObject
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
    fun providerStagesRespectPreferredSourceAndFallbackOrder() {
        assertEquals(
            listOf(listOf("netease", "qq", "kugou"), listOf("lrclib")),
            LyricProvider.providerStages(HudLyricSources.SOURCE_AUTO)
        )
        assertEquals(
            listOf(listOf("netease", "qq", "kugou"), listOf("lrclib")),
            LyricProvider.providerStages("unexpected")
        )
        assertEquals(
            listOf(listOf("netease"), listOf("qq", "kugou"), listOf("lrclib")),
            LyricProvider.providerStages(HudLyricSources.SOURCE_NETEASE)
        )
        assertEquals(
            listOf(listOf("qq"), listOf("netease", "kugou"), listOf("lrclib")),
            LyricProvider.providerStages(HudLyricSources.SOURCE_QQ)
        )
        assertEquals(
            listOf(listOf("kugou"), listOf("netease", "qq"), listOf("lrclib")),
            LyricProvider.providerStages(HudLyricSources.SOURCE_KUGOU)
        )
        assertEquals(
            listOf(listOf("lrclib"), listOf("netease", "qq", "kugou")),
            LyricProvider.providerStages(HudLyricSources.SOURCE_LRCLIB)
        )
    }

    @Test
    fun cacheKeyIsolatesSpecificSourceFromAutoCache() {
        val track = HudTrack("com.example.music", "音乐", "晴天", "周杰伦", "叶惠美", 269000L)
        val baseKey = track.lyricsKey()
        assertEquals(baseKey, LyricProvider.cacheKey(track, HudLyricSources.SOURCE_AUTO))
        assertEquals(baseKey, LyricProvider.cacheKey(track, null))
        assertEquals(baseKey, LyricProvider.cacheKey(track, "invalid"))
        assertEquals("$baseKey\nsrc=netease", LyricProvider.cacheKey(track, HudLyricSources.SOURCE_NETEASE))
        assertEquals("$baseKey\nsrc=qq", LyricProvider.cacheKey(track, HudLyricSources.SOURCE_QQ))
        assertEquals("$baseKey\nsrc=kugou", LyricProvider.cacheKey(track, HudLyricSources.SOURCE_KUGOU))
        assertEquals("$baseKey\nsrc=lrclib", LyricProvider.cacheKey(track, HudLyricSources.SOURCE_LRCLIB))
        assertFalse(
            LyricProvider.cacheKey(track, HudLyricSources.SOURCE_NETEASE) ==
                LyricProvider.cacheKey(track, HudLyricSources.SOURCE_QQ)
        )
    }

    @Test
    fun probeSpecsExposeAllFourLightweightEndpoints() {
        val netease = LyricProvider.probeSpec(HudLyricSources.SOURCE_NETEASE)
        assertNotNull(netease)
        assertEquals("https://music.163.com/api/song/lyric?id=186016&lv=1", netease?.url)
        assertEquals("https://music.163.com/", netease?.referer)
        assertEquals("os=pc", netease?.cookie)

        val qq = LyricProvider.probeSpec(HudLyricSources.SOURCE_QQ)
        assertNotNull(qq)
        assertEquals(
            "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?p=1&n=1&w=%E6%99%B4%E5%A4%A9&format=json",
            qq?.url
        )
        assertEquals("https://y.qq.com/", qq?.referer)

        val kugou = LyricProvider.probeSpec(HudLyricSources.SOURCE_KUGOU)
        assertNotNull(kugou)
        assertEquals(
            "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=%E6%99%B4%E5%A4%A9&duration=269000",
            kugou?.url
        )
        assertEquals("https://www.kugou.com/", kugou?.referer)

        val lrclib = LyricProvider.probeSpec(HudLyricSources.SOURCE_LRCLIB)
        assertNotNull(lrclib)
        assertEquals(
            "https://lrclib.net/api/get?track_name=Yesterday&artist_name=The%20Beatles",
            lrclib?.url
        )
        assertNull(LyricProvider.probeSpec("auto"))
    }

    @Test
    fun dsiMediaPayloadSwitchesChannelByShowIconSetting() {
        assertEquals(35, DsiMediaPayload.sourceType(true))
        assertEquals(36, DsiMediaPayload.sourceType(false))

        val track = HudTrack("com.example.music", "音乐", "晴天", "周杰伦", "叶惠美", 269000L)
        val window = LrcLyrics.Window(0, "第一句", "第二句", "第三句", true)

        val defaultPayload = JSONObject(DsiMediaPayload.song(100001, track, window, 2))
        assertEquals(35, defaultPayload.getInt("sourceType"))

        val iconOnPayload = JSONObject(
            DsiMediaPayload.song(100002, track, window, 2, showIcon = true)
        )
        assertEquals(35, iconOnPayload.getInt("sourceType"))

        val iconOffPayload = JSONObject(
            DsiMediaPayload.song(100003, track, window, 2, showIcon = false)
        )
        assertEquals(36, iconOffPayload.getInt("sourceType"))

        val clearPayload = JSONObject(DsiMediaPayload.clear())
        assertEquals(0, clearPayload.getInt("sourceType"))
    }

    @Test
    fun refreshFallbackPreservesExistingLyricsOnlyOnError() {
        assertTrue(HudLyricEngine.shouldPreserveFallbackLyrics("error", hasFallbackLyrics = true))
        assertFalse(HudLyricEngine.shouldPreserveFallbackLyrics("error", hasFallbackLyrics = false))
        assertFalse(HudLyricEngine.shouldPreserveFallbackLyrics("ready", hasFallbackLyrics = true))
        assertFalse(HudLyricEngine.shouldPreserveFallbackLyrics("missing", hasFallbackLyrics = true))
        assertFalse(HudLyricEngine.shouldPreserveFallbackLyrics("instrumental", hasFallbackLyrics = true))
        assertFalse(HudLyricEngine.shouldPreserveFallbackLyrics("cancelled", hasFallbackLyrics = true))
    }

    @Test
    fun sourceLatenciesEncodeAndParseFilterInvalidKeysAndClampNonPositive() {
        val encoded = HudLyricsSettings.encodeSourceLatencies(
            mapOf(
                "netease" to 75L,
                "qq" to 0L,
                "kugou" to -5L,
                "lrclib" to 320L,
                "unknown" to 10L
            )
        )
        val parsed = HudLyricsSettings.parseSourceLatencies(encoded)
        assertEquals(
            mapOf(
                "netease" to 75L,
                "qq" to -1L,
                "kugou" to -1L,
                "lrclib" to 320L
            ),
            parsed
        )
        assertTrue(HudLyricsSettings.parseSourceLatencies(null).isEmpty())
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
