package dev.deepal.toolbox.hud;

public final class LiveProviderSmoke {
    private LiveProviderSmoke() {
    }

    public static void main(String[] args) {
        String title = args.length > 0 ? args[0] : "苹果香";
        String artist = args.length > 1 ? args[1] : "狼戈";
        long durationMs = args.length > 2 ? Long.parseLong(args[2]) : 183_000L;
        HudTrack track = new HudTrack("com.example.player", "测试播放器",
                title, artist, "", durationMs);
        LyricProvider.FetchResult result = LyricProvider.fetch(track);
        System.out.println("state=" + result.state
                + " message=" + result.message
                + " source=" + result.source
                + " elapsedMs=" + result.elapsedMs
                + " summary=" + result.summary
                + " chars=" + result.raw.length());
        if (result.lyrics != null) {
            LrcLyrics.Window window = result.lyrics.window(durationMs / 3L);
            System.out.println("current=" + window.current);
        }
    }
}
