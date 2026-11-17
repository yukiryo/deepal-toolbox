package dev.deepal.toolbox.diagnostics;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import moe.shizuku.server.IShizukuService;
import moe.shizuku.server.IRemoteProcess;
import rikka.shizuku.Shizuku;

public final class ApiTests {
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        File testRoot = new File(System.getProperty("toolbox.diagnostics.testRoot"));
        testRoot.mkdirs();
        final CountDownLatch releaseFiles = new CountDownLatch(1);
        File directory = Files.createTempDirectory(testRoot.toPath(), "export-").toFile();
        Context context = scenario.equals("event-stall") ? new Context(directory) {
            @Override public File getFilesDir() {
                while (releaseFiles.getCount() != 0) {
                    try { releaseFiles.await(); } catch (InterruptedException ignored) { }
                }
                return super.getFilesDir();
            }
        } : new Context(directory);
        AtomicInteger processes = new AtomicInteger();
        AtomicInteger destroys = new AtomicInteger();
        CountDownLatch releaseProcess = new CountDownLatch(1);
        CountDownLatch processDestroyed = new CountDownLatch(1);
        IShizukuService.Stub.service = (command, environment, remoteDirectory) -> {
            processes.incrementAndGet();
            String[] expectedCommand = {"/system/bin/logcat", "-d", "-v", "threadtime", "-t", "600", "-b", "main", "-b", "system",
                "ShizukuServiceStarter:V", "UserServiceStarter:V", "UserServiceManager:V", "ShizukuUserServiceManager:V", "AndroidRuntime:E", "*:S"};
            require(Arrays.equals(command, expectedCommand), "must use the fixed read-only threadtime logcat command only");
            require(environment == null && remoteDirectory == null, "must not use user-supplied environment or working directory");
            if (scenario.equals("revoked")) throw new SecurityException("permission revoked while exporting");
            if (scenario.equals("remote-timeout")) while (releaseProcess.getCount() != 0) {
                try { releaseProcess.await(); } catch (InterruptedException ignored) { }
            }
            String fixture = "11-17 12:15:00.123  6100  6100 W ShizukuServiceStarter: unable to start service dev.deepal.toolbox/dev.deepal.toolbox.autoscale.AutoScaleUserService\n" +
                "11-17 12:15:00.123  6100  6100 W ShizukuServiceStarter: Caused by: java.lang.NullPointerException: UsefulCause\n" +
                "11-17 12:15:00.123  6100  6100 W ShizukuServiceStarter: unable to start service com.other.bank/com.other.SecretService\n" +
                "11-17 12:15:00.123  6100  6100 W ShizukuServiceStarter: java.lang.RuntimeException: PRIVATE_OTHER_APP\n";
            if (scenario.equals("empty")) fixture = "";
            if (scenario.equals("limit")) {
                StringBuilder many = new StringBuilder();
                for (int index = 0; index < 180; index++) {
                    many.append("11-17 12:15:00.123  6100  6100 W ShizukuServiceStarter: unable to start service dev.deepal.toolbox/dev.deepal.toolbox.autoscale.AutoScaleUserService\n");
                    many.append("11-17 12:15:00.123  6100  6100 W ShizukuServiceStarter: Caused by: java.lang.NullPointerException: UsefulCause_").append(index).append(' ').append(repeat("detail ", 100)).append('\n');
                }
                fixture = many.toString();
            }
            final String log = fixture;
            return new IRemoteProcess() {
                public ParcelFileDescriptor getInputStream() { return descriptor(log); }
                public ParcelFileDescriptor getErrorStream() { return descriptor(""); }
                public ParcelFileDescriptor getOutputStream() { return descriptor(""); }
                public void destroy() { destroys.incrementAndGet(); processDestroyed.countDown(); }
            };
        };
        if (scenario.equals("event-stall")) {
            final Context stalled = context;
            CountDownLatch returned = new CountDownLatch(1);
            Thread caller = new Thread(() -> { ToolboxDiagnostics.init(stalled); returned.countDown(); });
            caller.setDaemon(true);
            caller.start();
            boolean fast = returned.await(250, TimeUnit.MILLISECONDS);
            if (!fast) releaseFiles.countDown();
            require(fast, "init must not wait for a stalled local journal directory");
            long eventStart = System.nanoTime();
            for (int index = 0; index < 1000; index++) ToolboxDiagnostics.event("autoscale", "overflow-" + index, "bounded queue");
            require(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - eventStart) < 500, "event must not block business timers while journal IO is stalled");
        }
        ToolboxDiagnostics.init(null);
        ToolboxDiagnostics.event(null, null, null);
        ToolboxDiagnostics.error(null, null, null);
        ToolboxDiagnostics.init(context);
        if (scenario.equals("limit")) {
            for (int batch = 0; batch < 6; batch++) {
                for (int index = 0; index < 10; index++) ToolboxDiagnostics.event("autoscale", "seed-" + batch + "-" + index, repeat("记录 ", 400));
                ToolboxDiagnostics.export(context);
            }
        }
        ToolboxDiagnostics.event("autoscale", "connect-timeout", "permission=granted password=PrivatePassword");
        ToolboxDiagnostics.error("installer", "install-failure", new IllegalStateException("outer", new NullPointerException("inner /data/user/0/private/file.apk")));
        if (scenario.equals("deep-cause")) {
            Throwable failure = new NullPointerException("DEEPEST_USEFUL_CAUSE");
            for (int index = 0; index < 6; index++) failure = new IllegalStateException(repeat("long wrapper message ", 100), failure);
            ToolboxDiagnostics.error("installer", "nested-install-failure", failure);
        }
        if (scenario.equals("granted") || scenario.equals("limit") || scenario.equals("remote-timeout") || scenario.equals("empty") || scenario.equals("revoked")) Shizuku.permission = 0;
        if (scenario.equals("missing")) Shizuku.binder = null;
        if (scenario.equals("future")) { Shizuku.version = 14; Shizuku.permission = 0; }
        long exportStart = System.nanoTime();
        String path = ToolboxDiagnostics.export(context);
        long exportMilliseconds = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - exportStart);
        File file = new File(path);
        require(file.isFile() && file.getName().endsWith(".txt"), "public export must return a real UTF-8 TXT file");
        require(file.getCanonicalPath().startsWith(context.getCacheDir().getCanonicalPath() + File.separator), "export must stay in app cache");
        require(file.length() <= 196608, "complete report must not exceed 192 KiB");
        String report = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        if (!scenario.equals("event-stall")) {
            require(report.contains("connect-timeout"), "public export must include local events without remote log access");
            require(report.contains("Caused by:") && report.contains("NullPointerException"), "local exception causes must survive");
        } else {
            require(report.contains("本地事件") && (report.contains("繁忙") || report.contains("超时")), "stalled local journal must produce a readable export explanation");
            releaseFiles.countDown();
        }
        require(report.contains("L06 host fixture") && report.contains("0.4.11") && report.contains("13.6.0"), "report must identify device and installed versions");
        require(!report.contains("PrivatePassword") && !report.contains("/data/user/0/private"), "public export must redact local secrets");
        require(!report.contains("PRIVATE_OTHER_APP") && !report.contains("com.other.bank"), "public export must exclude other applications");
        if (scenario.equals("deep-cause")) require(report.contains("DEEPEST_USEFUL_CAUSE"), "4 KiB entry cap must retain useful deepest cause through wrapper exceptions");
        if (scenario.equals("remote-timeout")) {
            require(exportMilliseconds >= 5500 && exportMilliseconds < 8500, "facade remote wait must respect the real six-second total deadline");
            require(report.contains("timeout: logcat-process-open"), "deadline must explain the blocked official AIDL call");
            long nextStart = System.nanoTime();
            String next = new String(Files.readAllBytes(new File(ToolboxDiagnostics.export(context)).toPath()), StandardCharsets.UTF_8);
            require(next.contains("busy") && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - nextStart) < 600, "next export must preserve local logs without making another blocked remote call");
            require(processes.get() == 1, "timeout must keep one active collection only");
            releaseProcess.countDown();
            require(processDestroyed.await(1500, TimeUnit.MILLISECONDS), "a process returned after the deadline must still be destroyed");
        } else if (scenario.equals("revoked")) {
            require(processes.get() == 1 && destroys.get() == 0 && report.contains("SecurityException"), "permission lost between check and launch must still export a readable failure");
        } else if (scenario.equals("granted") || scenario.equals("empty") || scenario.equals("limit")) {
            require(processes.get() == 1 && destroys.get() == 1, "authorized collection must close its only remote process");
            if (scenario.equals("empty")) require(report.contains("没有找到"), "zero attributable system events must be explained");
            else require(report.contains("UsefulCause"), "remote pre-constructor exception must be included");
            if (scenario.equals("limit")) {
                require(file.length() > 140 * 1024, "size-limit fixture must exercise a large real exported report");
                require(report.contains("UsefulCause_179"), "size-bound report must retain newest complete remote exception");
                require(report.indexOf("UsefulCause_179") < report.indexOf("[最近本地事件"), "system startup cause must precede local history for copy fallback");
            }
        } else {
            require(processes.get() == 0, "missing, denied and future APIs must not start any remote process");
            require(report.contains("未授权") || report.contains("未连接") || report.contains("API 14"), "unavailable logs must have a readable explanation");
        }
        System.out.println("PASS api-" + scenario + " bytes=" + file.length() + " elapsedMs=" + exportMilliseconds);
    }
    private static ParcelFileDescriptor descriptor(String text) {
        return new ParcelFileDescriptor(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }
    private static String repeat(String value, int count) {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < count; index++) text.append(value);
        return text.toString();
    }
}
