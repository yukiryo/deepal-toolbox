package dev.deepal.toolbox.hud;

public final class LrcAndTrackTests {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        check("parses offsets and multiple timestamps", () -> {
            LrcLyrics lyrics = LrcLyrics.parse(
                    "[offset:-100]\n[00:00.00]第一句\n[00:01.50][00:02.00]第二句\n");
            expect(lyrics != null, "lyrics missing");
            LrcLyrics.Window atZero = lyrics.window(100);
            expect("第一句".equals(atZero.current), "offset/current mismatch");
            LrcLyrics.Window atOne = lyrics.window(1600);
            expect("第二句".equals(atOne.current), "fractional time mismatch");
        });
        check("returns current, next and next2", () -> {
            LrcLyrics lyrics = LrcLyrics.parse(
                    "[00:00.00]一\n[00:04.00]二\n[00:08.00]三\n[00:12.00]四\n");
            LrcLyrics.Window window = lyrics.window(4500);
            expect("二".equals(window.current), "current mismatch");
            expect("三".equals(window.next), "next mismatch");
            expect("四".equals(window.next2), "next2 mismatch");
        });
        check("handles time before first line", () -> {
            LrcLyrics lyrics = LrcLyrics.parse("[00:10.00]开始\n[00:20.00]继续\n");
            LrcLyrics.Window window = lyrics.window(0);
            expect("".equals(window.current), "early current must be empty");
            expect("开始".equals(window.next), "early next mismatch");
            expect("继续".equals(window.next2), "early next2 mismatch");
        });
        check("rejects plain text", () -> expect(LrcLyrics.parse("没有时间轴的歌词") == null,
                "plain text accepted as synced lyrics"));
        check("track key ignores punctuation and case", () -> {
            HudTrack first = new HudTrack("pkg", "播放器", "Song - Live", "Singer",
                    "Album", 200000);
            HudTrack second = new HudTrack("pkg", "播放器", "song live", "SINGER",
                    "Album", 200000);
            expect(first.key().equals(second.key()), "normalized track key mismatch");
        });
        check("lyrics cache is shared across players for the same version", () -> {
            HudTrack kugou = new HudTrack("com.kugou.android", "酷狗", "晴天",
                    "周杰伦", "叶惠美", 269000);
            HudTrack other = new HudTrack("com.example.player", "播放器", "晴天",
                    "周杰伦", "叶惠美", 270000);
            HudTrack live = new HudTrack("com.example.player", "播放器", "晴天",
                    "周杰伦", "叶惠美", 360000);
            expect(kugou.lyricsKey().equals(other.lyricsKey()),
                    "same song version did not share lyrics cache");
            expect(!kugou.lyricsKey().equals(live.lyricsKey()),
                    "different-duration version shared lyrics cache");
        });
        check("media text removes control characters", () ->
                expect("A B".equals(HudTrack.clean("A\n\tB", 20)), "control chars retained"));
        System.out.println("HUD lyric host tests: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void check(String name, Runnable test) {
        try {
            test.run();
            passed++;
            System.out.println("PASS " + name);
        } catch (Throwable error) {
            failed++;
            System.out.println("FAIL " + name + ": " + error.getMessage());
        }
    }

    private static void expect(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
