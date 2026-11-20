package dev.deepal.toolbox.hud;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

public final class LyricCatalogTests {
    private static int passed;

    private LyricCatalogTests() {
    }

    public static void main(String[] args) throws Exception {
        cleansFileStyleTitleAndBuildsUsefulQueries();
        keepsOriginalMetadataInQueryPlan();
        acceptsClearTitleAndArtistMatch();
        rejectsWrongVersionAndDuration();
        parsesNeteaseSearchAndLyrics();
        parsesQqSearchAndDecodesLyrics();
        parsesKugouSearchAndLyrics();
        prioritizesDomesticProvidersBeforeLrclib();
        detectsPureMusicBoilerplateWithoutFalsePositives();
        hidesHudDuringSearchingAndEmptyWindows();
        propagatesRequestCancelToChildren();
        swallowsDiagnosticsSinkFailures();
        System.out.println("HUD lyric catalog tests passed: " + passed);
    }

    private static void cleansFileStyleTitleAndBuildsUsefulQueries() {
        String cleaned = LyricSearch.cleanTitle("/music/03. 周杰伦 - 晴天 [24bit Hi-Res].flac");
        check("周杰伦 - 晴天".equals(cleaned), "embedded track number and quality tag were not removed");
        List<LyricSearch.Query> queries = LyricSearch.queries(
                "/music/03. 周杰伦 - 晴天 [24bit Hi-Res].flac", "周杰伦");
        check(contains(queries, "晴天", "周杰伦"), "split title/artist fallback missing");
        check(!queries.isEmpty() && "晴天".equals(queries.get(0).title)
                        && "周杰伦".equals(queries.get(0).artist),
                "clean split query was not prioritized first for file-style title");
    }

    private static void keepsOriginalMetadataInQueryPlan() {
        List<LyricSearch.Query> queries = LyricSearch.queries("晴天 (Live)", "周杰伦/方文山");
        check(contains(queries, "晴天 (Live)", "周杰伦/方文山"), "original metadata query missing");
        check(contains(queries, "晴天", "周杰伦"), "cleaned title and primary artist query missing");
    }

    private static void acceptsClearTitleAndArtistMatch() {
        check(LyricSearch.plausibleMatch("夜曲", "周杰伦", 226_000L,
                        "夜曲", "周杰伦", 225_500L),
                "clear title and artist match was rejected");
    }

    private static void rejectsWrongVersionAndDuration() {
        check(!LyricSearch.plausibleMatch("晴天", "周杰伦", 269_000L,
                        "晴天 (Live)", "周杰伦", 270_000L),
                "live version was accepted for the studio track");
        check(!LyricSearch.plausibleMatch("夜曲", "周杰伦", 226_000L,
                        "夜曲", "周杰伦", 310_000L),
                "duration mismatch was accepted");
        check(!LyricSearch.plausibleMatch("夜曲", "周杰伦", 226_000L,
                        "夜曲", "其他歌手", 225_500L),
                "wrong artist was accepted");
    }

    private static void parsesNeteaseSearchAndLyrics() throws Exception {
        String search = "{\"result\":{\"songs\":[{\"id\":123456,\"name\":\"夜曲\","
                + "\"artists\":[{\"name\":\"周杰伦\"}],\"duration\":226000}]}}";
        List<CatalogLyrics.Candidate> candidates = CatalogLyrics.parseNeteaseSearch(search);
        CatalogLyrics.Candidate best = LyricSearch.bestCandidate(
                "夜曲", "周杰伦", 226_000L, candidates);
        check(best != null && "123456".equals(best.id), "NetEase candidate was not selected");

        String lyric = "{\"code\":200,\"lrc\":{\"lyric\":\"[00:01.00]第一句\\n[00:03.00]第二句\"}}";
        String raw = CatalogLyrics.parseNeteaseLyric(lyric);
        check(raw != null && LrcLyrics.parse(raw) != null, "NetEase lyric was not parsed");
    }

    private static void parsesQqSearchAndDecodesLyrics() throws Exception {
        String search = "{\"data\":{\"song\":{\"list\":[{\"songmid\":\"mid123\","
                + "\"songname\":\"夜曲\",\"interval\":226,\"singer\":[{\"name\":\"周杰伦\"}]}]}}}";
        List<CatalogLyrics.Candidate> candidates = CatalogLyrics.parseQqSearch(search);
        CatalogLyrics.Candidate best = LyricSearch.bestCandidate(
                "夜曲", "周杰伦", 226_000L, candidates);
        check(best != null && "mid123".equals(best.id), "QQ Music candidate was not selected");

        String lyric = "{\"lyric\":\"[00:01.00]第一句&#58;测试\\n[00:03.00]第二句\"}";
        String raw = CatalogLyrics.parseQqLyric(lyric);
        check(raw != null && raw.contains("第一句:测试"), "QQ Music entities were not decoded");
        check(LrcLyrics.parse(raw) != null, "QQ Music lyric was not parseable");
    }

    private static void parsesKugouSearchAndLyrics() throws Exception {
        String search = "{\"data\":{\"lists\":[{\"FileHash\":\"hash123\","
                + "\"SongName\":\"夜曲\",\"SingerName\":\"周杰伦\",\"Duration\":226}]}}";
        List<CatalogLyrics.Candidate> candidates = CatalogLyrics.parseKugouSearch(search);
        CatalogLyrics.Candidate best = LyricSearch.bestCandidate(
                "夜曲", "周杰伦", 226_000L, candidates);
        check(best != null && "hash123".equals(best.id), "Kugou candidate was not selected");

        String encoded = Base64.getEncoder().encodeToString(
                "[00:01.00]第一句\n[00:03.00]第二句\n".getBytes(StandardCharsets.UTF_8));
        String lyric = "{\"status\":200,\"content\":\"" + encoded + "\"}";
        String raw = CatalogLyrics.parseKugouLyric(lyric);
        check(raw != null && LrcLyrics.parse(raw) != null, "Kugou base64 lyric was not parsed");
    }

    private static void prioritizesDomesticProvidersBeforeLrclib() {
        check(Arrays.asList("netease", "qq", "kugou", "lrclib")
                        .equals(LyricProvider.providerOrder()),
                "LRCLIB is not the final fallback");
    }

    private static void detectsPureMusicBoilerplateWithoutFalsePositives() {
        LrcLyrics qqPure = LrcLyrics.parse("[00:00:00]此歌曲为没有填词的纯音乐，请您欣赏");
        check(qqPure != null && qqPure.isPureMusicNotice(),
                "QQ pure-music notice was not detected");
        LrcLyrics neteasePure = LrcLyrics.parse(
                "[00:00.00]作曲 : Yiruma\n[00:01.00]纯音乐，请欣赏");
        check(neteasePure != null && neteasePure.isPureMusicNotice(),
                "NetEase pure-music notice was not detected");
        LrcLyrics normalSong = LrcLyrics.parse(
                "[00:01.00]故事的小黄花\n[00:05.00]从出生那年就飘着\n[00:10.00]童年的荡秋千\n"
                        + "[00:15.00]随记忆一直晃到现在\n[00:20.00]这是一段纯音乐间奏后的词");
        check(normalSong != null && !normalSong.isPureMusicNotice(),
                "real song was misclassified as pure music");
    }

    private static void hidesHudDuringSearchingAndEmptyWindows() {
        LrcLyrics.Window lyricWindow = new LrcLyrics.Window(0, "第一句", "第二句", "第三句", true);
        LrcLyrics.Window emptyWindow = LrcLyrics.Window.empty();
        check(!HudDisplaySettings.shouldDisplayOnHud("searching", null),
                "HUD should be hidden while searching with null window");
        check(!HudDisplaySettings.shouldDisplayOnHud("searching", lyricWindow),
                "HUD must stay hidden during searching even if a stale window exists");
        check(HudDisplaySettings.shouldDisplayOnHud("ready", lyricWindow),
                "HUD should display when ready with valid lyrics");
        check(!HudDisplaySettings.shouldDisplayOnHud("ready", emptyWindow),
                "HUD should not display empty window");
        check(!HudDisplaySettings.shouldDisplayOnHud("instrumental", null),
                "HUD should stay hidden for instrumental MODE_OFF");
        check(HudDisplaySettings.shouldDisplayOnHud("instrumental", lyricWindow),
                "HUD should display configured instrumental replacement text");
        check(!HudDisplaySettings.shouldDisplayOnHud("missing", null),
                "HUD should stay hidden for unmatched MODE_OFF");
        check(!HudDisplaySettings.shouldDisplayOnHud("waiting", null),
                "HUD should stay hidden while waiting");
        check(!HudDisplaySettings.shouldDisplayOnHud("bluetooth", null),
                "HUD should stay hidden during bluetooth avoidance");
        check(!HudDisplaySettings.shouldDisplayOnHud("native", null),
                "HUD should stay hidden during native QQ music avoidance");
        check("searching".equals(HudDisplaySettings.hideReason("searching")),
                "searching hide reason mismatch");
        check("pure_music_off".equals(HudDisplaySettings.hideReason("instrumental")),
                "pure music hide reason mismatch");
        check("unmatched_off".equals(HudDisplaySettings.hideReason("missing")),
                "unmatched hide reason mismatch");
        check("bluetooth".equals(HudDisplaySettings.hideReason("bluetooth")),
                "bluetooth hide reason mismatch");
        check("native".equals(HudDisplaySettings.hideReason("native")),
                "native hide reason mismatch");
    }

    private static void propagatesRequestCancelToChildren() {
        RequestCancel parent = new RequestCancel();
        RequestCancel child = parent.child();
        check(!parent.isCancelled() && !child.isCancelled(), "fresh cancel should be active");
        parent.cancel();
        check(parent.isCancelled() && child.isCancelled(), "child cancel did not propagate");
        boolean threw = false;
        try {
            child.throwIfCancelled();
        } catch (RequestCancel.CancelledException expected) {
            threw = true;
        }
        check(threw, "throwIfCancelled did not throw");
    }

    private static void swallowsDiagnosticsSinkFailures() {
        final StringBuilder captured = new StringBuilder();
        try {
            HudDiagnostics.setSink((stage, result, detail) -> {
                captured.append(stage).append('|').append(result).append('|').append(detail);
                throw new RuntimeException("simulated sink error");
            });
            HudDiagnostics.emit("match", "SUCCESS", "耗时=120ms");
            check("match|SUCCESS|耗时=120ms".equals(captured.toString()),
                    "diagnostics sink did not receive event");
        } finally {
            HudDiagnostics.setSink(null);
        }
    }

    private static boolean contains(List<LyricSearch.Query> queries, String title, String artist) {
        for (LyricSearch.Query query : queries) {
            if (title.equals(query.title) && artist.equals(query.artist)) return true;
        }
        return false;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }
}
