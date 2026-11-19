package dev.deepal.toolbox.hud;

public final class LiveCatalogSmoke {
    private LiveCatalogSmoke() {
    }

    public static void main(String[] args) {
        String title = args.length > 0 ? args[0] : "晴天";
        String artist = args.length > 1 ? args[1] : "周杰伦";
        long durationMs = args.length > 2 ? Long.parseLong(args[2]) : 269_000L;
        for (String provider : new String[]{"netease", "qq", "kugou"}) {
            CatalogLyrics.Hit hit = CatalogLyrics.load(provider, title, artist, durationMs);
            LrcLyrics lyrics = hit == null ? null : LrcLyrics.parse(hit.raw);
            System.out.println(provider + " ready=" + (lyrics != null)
                    + " message=" + (hit == null ? "" : hit.message)
                    + " chars=" + (hit == null || hit.raw == null ? 0 : hit.raw.length()));
        }
    }
}
