package dev.deepal.apk.dpi.v1;

import java.io.BufferedReader;
import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;

/** JVM behavioral checks for the settings used by the real Android runtime. */
public final class DpiSettingsTest {
    interface Check { void run() throws Exception; }
    private static int passed, failed;

    public static void main(String[] args) throws Exception {
        test("100% preserves an explicit DPI", () -> equal(320, density(settings(320, 100), 240)));
        test("150% scales the whole logical page", () -> equal(480, density(settings(320, 150), 240)));
        test("200% doubles the chosen baseline", () -> equal(640, density(settings(320, 200), 240)));
        test("maximum DPI still permits 200%", () -> equal(2560, density(settings(1280, 200), 240)));
        test("minimum DPI still permits scaling", () -> equal(160, density(settings(80, 200), 240)));
        test("fractional density rounds to nearest integer", () -> equal(323, density(settings(320, 101), 240)));
        test("system baseline is read on every application", () -> {
            Object value = settings(0, 150);
            equal(360, density(value, 240));
            equal(480, density(value, 320));
        });
        test("reapplying a setting does not multiply it again", () -> {
            Object value = settings(320, 150);
            equal(480, density(value, 240));
            equal(480, density(value, 480));
            equal(320, density(settings(320, 100), 480));
        });
        test("only unscaled system mode leaves contexts untouched", () -> {
            equal(true, followsSystem(settings(0, 100)));
            equal(false, followsSystem(settings(0, 101)));
            equal(false, followsSystem(settings(320, 100)));
        });
        test("fresh system mode preserves the target custom context", () ->
                equal(240, desired(settings(0, 100), 320, 240, false)));
        test("explicit sizing still replaces an equally numbered system baseline", () -> {
            equal(320, desired(settings(320, 100), 320, 240, false));
            equal(320, desired(settings(160, 200), 320, 240, false));
        });
        test("restoring system mode removes a previous override", () ->
                equal(320, desired(settings(0, 100), 320, 480, true)));
        test("legacy saved DPI gains 100% without losing its value", () -> {
            Object old = parse("deepal-dpi-v1\n480\n");
            equal(settings(480, 100), old);
            equal(480, density(old, 240));
        });
        test("legacy follow-system setting remains follow-system", () -> equal(true,
                followsSystem(parse("deepal-dpi-v1\n0\n"))));
        test("both settings survive serialization", () -> {
            Object value = settings(0, 175);
            String saved = (String) value.getClass().getDeclaredMethod("encode").invoke(value);
            equal(value, parse(saved));
            equal(420, density(parse(saved), 240));
        });
        test("scale changes participate in settings equality", () -> {
            equal(settings(320, 150), settings(320, 150));
            equal(false, settings(320, 100).equals(settings(320, 150)));
            equal(false, settings(320, 150).equals(null));
            equal(settings(320, 150).hashCode(), settings(320, 150).hashCode());
        });
        test("invalid baselines are rejected", () -> {
            for (int dpi : new int[] { -1, 1, 79, 1281, Integer.MAX_VALUE }) reject(() -> settings(dpi, 100));
        });
        test("out-of-range percentages are rejected", () -> {
            for (int percent : new int[] { -1, 0, 99, 201, Integer.MAX_VALUE }) reject(() -> settings(320, percent));
        });
        test("corrupt saved settings cannot partially apply", () -> {
            for (String file : new String[] { "other\n320\n150\n", "deepal-dpi-v1\n79\n150\n",
                    "deepal-dpi-v1\n320\n201\n", "deepal-dpi-v1\n320\n\n", "deepal-dpi-v1\n" })
                reject(() -> parse(file));
        });
        System.out.println("Settings: " + passed + "/" + (passed + failed) + " passed");
        if (failed != 0) System.exit(1);
    }

    private static Object settings(int dpi, int percent) throws Exception {
        return Class.forName("dev.deepal.apk.dpi.v1.DpiSettings")
                .getDeclaredConstructor(int.class, int.class).newInstance(dpi, percent);
    }
    private static int density(Object value, int system) throws Exception {
        return (Integer) value.getClass().getDeclaredMethod("effectiveDensity", int.class).invoke(value, system);
    }
    private static boolean followsSystem(Object value) throws Exception {
        return (Boolean) value.getClass().getDeclaredMethod("followsSystem").invoke(value);
    }
    private static int desired(Object value, int system, int current, boolean overridden) throws Exception {
        return (Integer) value.getClass().getDeclaredMethod("desiredDensity", int.class, int.class, boolean.class)
                .invoke(value, system, current, overridden);
    }
    private static Object parse(String text) throws Exception {
        return Class.forName("dev.deepal.apk.dpi.v1.DpiSettings").getDeclaredMethod("read", BufferedReader.class)
                .invoke(null, new BufferedReader(new StringReader(text)));
    }
    private static void equal(Object expected, Object actual) {
        if (expected == null ? actual != null : !expected.equals(actual))
            throw new AssertionError("expected " + expected + ", got " + actual);
    }
    private static void reject(Check body) throws Exception {
        try { body.run(); }
        catch (InvocationTargetException expected) {
            Throwable cause = expected.getCause();
            if (cause instanceof IllegalArgumentException || cause instanceof java.io.IOException) return;
            throw expected;
        }
        throw new AssertionError("invalid settings were accepted");
    }
    private static void test(String name, Check body) {
        try { body.run(); passed++; System.out.println("PASS " + name); }
        catch (Throwable failure) {
            failed++;
            Throwable cause = failure instanceof InvocationTargetException ? failure.getCause() : failure;
            System.out.println("FAIL " + name + ": " + cause);
        }
    }
}
