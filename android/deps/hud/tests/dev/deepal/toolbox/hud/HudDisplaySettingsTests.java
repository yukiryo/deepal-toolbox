package dev.deepal.toolbox.hud;

public final class HudDisplaySettingsTests {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        check("pure music default text", () ->
                expect("纯音乐，请欣赏".equals(HudDisplaySettings.text(
                        HudDisplaySettings.MODE_DEFAULT, "", "晴天",
                        HudDisplaySettings.DEFAULT_PURE_MUSIC)), "pure default mismatch"));
        check("unmatched default text", () ->
                expect("未匹配到歌词".equals(HudDisplaySettings.text(
                        "unknown", "", "晴天", HudDisplaySettings.DEFAULT_UNMATCHED)),
                        "unmatched default mismatch"));
        check("song title option", () ->
                expect("晴天".equals(HudDisplaySettings.text(
                        HudDisplaySettings.MODE_TITLE, "自定义", "晴天",
                        HudDisplaySettings.DEFAULT_UNMATCHED)), "title mismatch"));
        check("blank title falls back", () ->
                expect("未匹配到歌词".equals(HudDisplaySettings.text(
                        HudDisplaySettings.MODE_TITLE, "", "", HudDisplaySettings.DEFAULT_UNMATCHED)),
                        "blank title fallback mismatch"));
        check("custom text is cleaned and limited", () ->
                expect(HudDisplaySettings.cleanCustom(" 一起\n听听音乐 ").equals("一起 听听音乐")
                                && HudDisplaySettings.cleanCustom(repeat("长", 100)).length() == 80,
                        "custom cleaning mismatch"));
        check("blank custom falls back", () ->
                expect("纯音乐，请欣赏".equals(HudDisplaySettings.text(
                        HudDisplaySettings.MODE_CUSTOM, " \n ", "晴天",
                        HudDisplaySettings.DEFAULT_PURE_MUSIC)), "blank custom fallback mismatch"));
        check("off option returns empty string", () ->
                expect("".equals(HudDisplaySettings.text(
                        HudDisplaySettings.MODE_OFF, "自定义", "晴天",
                        HudDisplaySettings.DEFAULT_PURE_MUSIC)), "off mismatch"));
        check("mode normalization recognizes off", () ->
                expect(HudDisplaySettings.MODE_OFF.equals(HudDisplaySettings.normalizeMode("off")),
                        "normalize off mismatch"));
        System.out.println("HUD display host tests: " + passed + " passed, " + failed + " failed");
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

    private static String repeat(String value, int count) {
        StringBuilder result = new StringBuilder(value.length() * count);
        for (int i = 0; i < count; i++) result.append(value);
        return result.toString();
    }
}
