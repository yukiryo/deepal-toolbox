package dev.deepal.toolbox.diagnostics;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class DiagnosticsTests {
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        if (scenario.equals("rotation")) {
            File root = testDirectory("rotation-");
            EventStore store = new EventStore(root);
            String detail = repeat("日志", 1800);
            for (int index = 0; index < 100; index++) store.append("autoscale", "event-" + index, detail);
            File[] files = root.listFiles();
            require(files != null && files.length == 2, "rotation must retain exactly two event files");
            for (File file : files) {
                require(file.length() <= 131072, "each event file must remain within 128 KiB");
                for (String entry : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8))
                    require(entry.getBytes(StandardCharsets.UTF_8).length + 1 <= 4096,
                        "every persisted entry including newline must fit 4 KiB");
            }
            String saved = store.readRecent(180000);
            require(saved.contains("event-99"), "rotation must retain newest event");
            require(!saved.contains("event-0 "), "rotation must discard oldest events");
            require(!saved.contains("\ufffd"), "UTF-8 truncation must not split code points");
        } else if (scenario.equals("restart")) {
            File root = testDirectory("restart-");
            new EventStore(root).append("installer", "connect-timeout", "permission=granted");
            String saved = new EventStore(root).readRecent(20000);
            require(saved.contains("connect-timeout"), "a new store instance must read previous process events");
            require(saved.contains("permission=granted"), "useful status must survive persistence");
        } else if (scenario.equals("filter")) {
            String fixture =
                line(5100, "ShizukuServiceStarter", "unable to start service com.other.bank/com.other.SecretService") +
                line(5100, "ShizukuServiceStarter", "java.lang.IllegalStateException: OTHER_BEFORE") +
                line(5100, "ShizukuServiceStarter", "\tat com.other.Secret.run(Secret.java:3)") +
                line(5100, "ShizukuServiceStarter", "unable to start service dev.deepal.toolbox/dev.deepal.toolbox.autoscale.AutoScaleUserService") +
                line(5100, "ShizukuServiceStarter", "java.lang.RuntimeException: Unable to make application") +
                line(8800, "AndroidRuntime", "Process: com.other.bank, PID: 8800") +
                line(8800, "AndroidRuntime", "java.lang.RuntimeException: OTHER_INTERLEAVED") +
                line(5100, "ShizukuServiceStarter", "Caused by: java.lang.NullPointerException: process name is null") +
                line(5100, "ShizukuServiceStarter", "\tat android.app.LoadedApk.makeApplicationInner(LoadedApk.java:1400)") +
                line(5100, "ShizukuServiceStarter", "unable to start service com.other.wallet/com.other.WalletService") +
                line(5100, "ShizukuServiceStarter", "java.lang.SecurityException: OTHER_AFTER") +
                line(5100, "ShizukuServiceStarter", "\tat com.other.Wallet.run(Wallet.java:9)") +
                line(7200, "AndroidRuntime", "FATAL EXCEPTION: main") +
                line(7200, "AndroidRuntime", "Process: dev.deepal.toolbox:installer, PID: 7200") +
                line(7200, "AndroidRuntime", "java.lang.IllegalArgumentException: install failed") +
                line(7200, "AndroidRuntime", "\tat dev.deepal.toolbox.installer.InstallerUserService.run(InstallerUserService.java:7)") +
                line(9100, "ShizukuServiceStarter", "starting service dev.deepal.toolbox/dev.deepal.toolbox.autoscale.AutoScaleUserService...") +
                line(9100, "ShizukuServiceStarter", "failed send binder to moe.shizuku.privileged.api in user 0") +
                line(9100, "ShizukuServiceStarter", "java.lang.SecurityException: STARTER_PROVIDER_FAILURE") +
                line(9100, "ShizukuServiceStarter", "\tat android.app.ActivityThread.acquireProvider(ActivityThread.java:91)") +
                line(9400, "UserServiceManager", "starting service dev.deepal.toolbox:autoscale") +
                line(9400, "UserServiceManager", "java.lang.IllegalStateException: OWN_MANAGER_FAILURE") +
                line(9400, "UserServiceManager", "global activity: OTHER_MANAGER_STATE") +
                line(9400, "UserServiceManager", "java.lang.IllegalStateException: OTHER_MANAGER_FAILURE");
            String filtered = LogcatFilter.filter(fixture, 65536);
            require(filtered.contains("NullPointerException"), "startup exception type must be retained");
            require(filtered.contains("Caused by:"), "startup exception chain must be retained");
            require(filtered.contains("makeApplicationInner"), "system frame explaining pre-constructor failure must survive");
            require(filtered.contains("IllegalArgumentException"), "own installer crash block must be retained");
            require(filtered.contains("STARTER_PROVIDER_FAILURE"), "a separately attributed own starter PID must retain provider-return failures");
            require(filtered.contains("OWN_MANAGER_FAILURE"), "package-scoped manager failure must survive");
            require(!filtered.contains("OTHER_"), "shared Manager PID and interleaved app blocks must not leak");
            require(!filtered.contains("com.other"), "other package context must be removed");
            require(LogcatFilter.filter(line(5100, "ShizukuServiceStarter", "service failed for notdev.deepal.toolbox"), 65536).isEmpty(),
                "package substring must not attribute another app to toolbox");
        } else if (scenario.equals("redaction")) {
            boolean basicMasked = !Redactor.clean("Authorization: Basic dXNlcjpwYXNz").contains("dXNlcjpwYXNz");
            boolean argumentMasked = !Redactor.clean("--token SpaceTokenSecret").contains("SpaceTokenSecret");
            if (!basicMasked) System.err.println("FAIL redaction-basic-authorization: credentials remain visible");
            if (!argumentMasked) System.err.println("FAIL redaction-space-token-argument: credentials remain visible");
            require(basicMasked && argumentMasked, "both Basic credentials and whitespace token argument must be redacted");
            String raw = "Caused by: java.lang.SecurityException: password=SecretPass token=SecretToken " +
                "Authorization: Bearer SecretBearer uri=content://private.provider/apk/12 " +
                "apk=/data/user/0/dev.deepal.toolbox/cache/private-target.apk " +
                "key=C:\\Users\\Yukiryo\\.android\\adbkey keystore=/storage/emulated/0/private.p12 " +
                repeat("ABcDeF0123456789", 20) + "\n\tat android.app.LoadedApk.makeApplicationInner(LoadedApk.java:9)";
            raw += "\n{\"password\":\"JsonSecret\", \"token\":\"JsonToken\"}" +
                "\n{\"password\":\"p a s s\", \"token\":\"Escaped\\\"TokenTail\"}" +
                "\n--token='FlagToken' adbkey=C:\\Users\\Snow Ling\\.android\\adbkey" +
                "\nprivate file C:\\Users\\Snow Ling\\private name.apk" +
                "\nprivate file /home/Snow Ling/private release.p12";
            String clean = Redactor.clean(raw);
            for (String secret : new String[]{"SecretPass", "SecretToken", "SecretBearer", "private.provider", "private-target.apk", "Yukiryo", "private.p12", "JsonSecret", "JsonToken", "p a s s", "TokenTail", "FlagToken", "Snow", "Ling", "private name.apk", "private release.p12", repeat("ABcDeF0123456789", 20)})
                require(!clean.contains(secret), "export must redact secret: " + secret.substring(0, Math.min(20, secret.length())));
            require(clean.contains("SecurityException") && clean.contains("Caused by:") && clean.contains("makeApplicationInner"),
                "redaction must preserve useful exception chain");
        } else if (scenario.startsWith("timeout-")) {
            final CountDownLatch release = new CountDownLatch(1);
            final AtomicInteger calls = new AtomicInteger();
            final String phase = scenario.substring(8);
            long start = System.nanoTime();
            BoundedCollector.Result result = BoundedCollector.run(control -> {
                calls.incrementAndGet();
                control.phase(phase);
                if (phase.equals("cleanup")) {
                    control.addCleanup(() -> awaitIgnoringInterrupt(release));
                    return "local metadata available";
                }
                if (phase.equals("read")) {
                    control.read(new java.io.InputStream() {
                        public int read() { awaitIgnoringInterrupt(release); return -1; }
                    }, 2000);
                    return "unreachable before timeout";
                }
                awaitIgnoringInterrupt(release);
                return "late remote response";
            }, 120);
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            require(result.timedOut, "blocking " + phase + " must report timeout");
            require(elapsed < 900, "blocking " + phase + " must not block caller: " + elapsed);
            require(result.text.contains(phase), "timeout report must identify blocked phase");
            BoundedCollector.Result next = BoundedCollector.run(control -> { calls.incrementAndGet(); return "unexpected"; }, 120);
            require(next.text.contains("busy"), "repeated export must not create more blocked workers");
            require(calls.get() == 1, "only one remote collection may remain in flight");
            release.countDown();
        } else if (scenario.equals("capture-limit")) {
            BoundedCollector.Result result = BoundedCollector.run(control -> {
                String value = control.read(new java.io.ByteArrayInputStream(repeat("x", 50000).getBytes(StandardCharsets.UTF_8)), 2048);
                return value;
            }, 1000);
            require(!result.timedOut && result.text.equals(repeat("x", 2048)), "remote input must return captured bytes up to byte limit");
        } else if (scenario.equals("capture-utf8")) {
            BoundedCollector.Result result = BoundedCollector.run(control ->
                control.read(new java.io.ByteArrayInputStream("中文".getBytes(StandardCharsets.UTF_8)), 4), 1000);
            require(!result.timedOut && result.text.equals("中"), "a byte cap must not export a broken partial UTF-8 character");
        } else if (scenario.equals("recent-exceptions")) {
            StringBuilder logs = new StringBuilder();
            for (int index = 0; index < 120; index++) {
                logs.append(line(5000, "UserServiceManager", "unable to start service dev.deepal.toolbox/dev.deepal.toolbox.autoscale.AutoScaleUserService"));
                logs.append(line(5000, "UserServiceManager", "java.lang.RuntimeException: ROOT_" + index + " " + repeat("x", 200)));
                logs.append(line(5000, "UserServiceManager", "Caused by: java.lang.NullPointerException: CAUSE_" + index));
            }
            String selected = LogcatFilter.filter(logs.toString(), 2048);
            require(selected.contains("ROOT_119") && selected.contains("CAUSE_119"), "size limit must prioritize the newest complete exception chain");
            require(selected.indexOf("ROOT_119") < selected.indexOf("ROOT_118"), "newest failure must be at the front for copy fallback");
        } else throw new IllegalArgumentException(scenario);
        System.out.println("PASS " + scenario);
    }

    private static String line(int pid, String tag, String message) {
        return "11-17 12:15:00.123  " + pid + "  " + pid + " E " + tag + ": " + message + "\n";
    }
    private static File testDirectory(String prefix) throws Exception {
        File root = new File(System.getProperty("toolbox.diagnostics.testRoot"));
        root.mkdirs();
        return Files.createTempDirectory(root.toPath(), prefix).toFile();
    }
    private static String repeat(String value, int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) text.append(value);
        return text.toString();
    }
    private static void awaitIgnoringInterrupt(CountDownLatch release) {
        while (release.getCount() != 0) {
            try { release.await(); } catch (InterruptedException ignored) { }
        }
    }
}
