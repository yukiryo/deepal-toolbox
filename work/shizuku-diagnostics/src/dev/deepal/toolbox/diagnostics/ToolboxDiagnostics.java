package dev.deepal.toolbox.diagnostics;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;

/** Shared app-local diagnostics; exporting never binds a UserService or changes settings. */
@SuppressWarnings("deprecation")
public final class ToolboxDiagnostics {
    private static final int REPORT_BYTES = 192 * 1024;
    private static final int LOCAL_BYTES = 104 * 1024;
    private static final int LOGCAT_BYTES = 256 * 1024;
    private static final int FILTERED_BYTES = 64 * 1024;
    private static final long COLLECT_MILLISECONDS = 6000;
    private static final Object EXPORT_FILE_LOCK = new Object();
    private static final AtomicInteger DROPPED = new AtomicInteger();
    private static final ThreadPoolExecutor JOURNAL = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<Runnable>(64), runnable -> {
            Thread thread = new Thread(runnable, "toolbox-diagnostics-journal");
            thread.setDaemon(true);
            return thread;
        });
    private static volatile Context applicationContext;
    private static volatile EventStore store;

    // No shell, substitutions, user paths, PID-wide manager allowlist, or dynamic arguments.
    private static final String[] LOGCAT_COMMAND = {
        "/system/bin/logcat", "-d", "-v", "threadtime", "-t", "600", "-b", "main", "-b", "system",
        "ShizukuServiceStarter:V", "UserServiceStarter:V", "UserServiceManager:V",
        "ShizukuUserServiceManager:V", "AndroidRuntime:E", "*:S"
    };

    private ToolboxDiagnostics() { }

    public static synchronized void init(Context context) {
        try {
            if (context == null) return;
            if (applicationContext != null) return;
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            applicationContext = app;
            final Context owner = app;
            enqueue(() -> {
                File root = new File(owner.getFilesDir(), "toolbox-diagnostics");
                store = new EventStore(root);
                store.append("diagnostics", "initialized", "local bounded event journal");
            });
        } catch (Throwable ignored) {
            // Logging must never affect installation or scaling.
        }
    }

    public static void event(String component, String event, String detail) {
        try {
            final String fixedComponent = shortInput(component, 128);
            final String fixedEvent = shortInput(event, 128);
            final String fixedDetail = shortInput(detail, 32768);
            enqueue(() -> write(fixedComponent, fixedEvent, fixedDetail));
        } catch (Throwable ignored) { }
    }

    public static void error(String component, String event, Throwable failure) {
        try {
            if (failure == null) { event(component, event, "unknown error"); return; }
            final String fixedComponent = shortInput(component, 128);
            final String fixedEvent = shortInput(event, 128);
            enqueue(() -> write(fixedComponent, fixedEvent, exceptionChain(failure)));
        } catch (Throwable ignored) { }
    }

    private static String exceptionChain(Throwable failure) {
            StringBuilder text = new StringBuilder();
            List<Throwable> seen = new ArrayList<>();
            Throwable current = failure;
            for (int depth = 0; current != null && depth < 8 && !seen.contains(current); depth++) {
                seen.add(current);
                if (depth != 0) text.append("\nCaused by: ");
                text.append(Utf8.head(current.getClass().getName(), 128)).append(": ").append(Utf8.head(current.getMessage(), 128));
                StackTraceElement[] trace = current.getStackTrace();
                if (trace.length > 0) text.append("\n\tat ").append(Utf8.head(trace[0].toString(), 160));
                current = current.getCause();
            }
            if (current != null) text.append("\n[cause depth/cycle limit]");
            return text.toString();
    }

    private static void write(String component, String event, String detail) {
        EventStore active = store;
        if (active != null) active.append(component, event, detail);
    }

    private static boolean enqueue(Runnable action) {
        try {
            JOURNAL.execute(() -> { try { action.run(); } catch (Throwable ignored) { } });
            return true;
        } catch (RejectedExecutionException busy) {
            DROPPED.incrementAndGet();
            return false;
        }
    }

    private static String recentEvents() {
        FutureTask<String> read = new FutureTask<>(() -> {
            EventStore active = store;
            return active == null ? "" : active.readRecent(LOCAL_BYTES);
        });
        if (!enqueue(read)) return "本地事件队列繁忙；本次未等待写盘，不影响业务操作。\n";
        try { return read.get(200, TimeUnit.MILLISECONDS); }
        catch (Exception unavailable) {
            read.cancel(false);
            return "本地事件读取超时/不可用；写盘仍由唯一日志线程处理，不阻塞安装与缩放。\n";
        }
    }

    private static String shortInput(String value, int limit) {
        return value == null ? "" : value.length() <= limit ? value : value.substring(0, limit);
    }

    /** Returns a private-cache UTF-8 .txt path. Call from a background thread. */
    public static String export(Context context) {
        init(context);
        final Context app = applicationContext;
        if (app == null) throw new IllegalStateException("工具箱尚未初始化，无法创建诊断文件。");
        event("diagnostics", "export-requested", "explicit read-only export");
        BoundedCollector.Result collected = BoundedCollector.run(control -> collect(app, control), COLLECT_MILLISECONDS);
        StringBuilder report = new StringBuilder();
        report.append("深蓝工具箱诊断日志\n");
        report.append("导出时间 UTC: ").append(timestamp()).append('\n');
        report.append("设备: ").append(safe(Build.MANUFACTURER)).append(" / ").append(safe(Build.BRAND)).append(" / ")
            .append(safe(Build.MODEL)).append(" / ").append(safe(Build.DEVICE)).append('\n');
        report.append("Android: ").append(safe(Build.VERSION.RELEASE)).append(" (API ").append(Build.VERSION.SDK_INT)
            .append(")；安全补丁: ").append(safe(Build.VERSION.SECURITY_PATCH)).append('\n');
        report.append("仅包含本工具事件及可归属本工具的启动异常；默认遮盖凭据、URI与私有路径。\n\n");
        report.append("[应用、Shizuku概况与本工具启动异常]\n").append(collected.text);
        report.append("\n[最近本地事件：旧→新，限量保留]\n");
        String recent = recentEvents();
        if (DROPPED.get() > 0) report.append("日志队列繁忙时已丢弃任务数: ").append(DROPPED.get()).append("（队列固定64条）\n");
        report.append(recent.isEmpty() ? "没有可读取的本地事件；请先复现问题后再次导出。\n" : recent);
        String text = Utf8.head(report.toString(), REPORT_BYTES - 64);
        if (report.toString().getBytes(StandardCharsets.UTF_8).length > REPORT_BYTES - 64)
            text += "\n[报告已达到大小上限，末尾较旧/部分事件省略]\n";
        try {
            synchronized (EXPORT_FILE_LOCK) {
                File directory = new File(app.getCacheDir(), "toolbox-diagnostics");
                if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("cache directory unavailable");
                File file = new File(directory, "deepal-toolbox-diagnostics.txt");
                try (FileOutputStream output = new FileOutputStream(file, false)) {
                    output.write(Utf8.head(text, REPORT_BYTES).getBytes(StandardCharsets.UTF_8));
                }
                event("diagnostics", "export-created", "UTF-8 text; local cache");
                return file.getAbsolutePath();
            }
        } catch (IOException failure) {
            error("diagnostics", "export-write-failure", failure);
            throw new IllegalStateException("无法写入诊断文件：" + failure.getClass().getSimpleName());
        }
    }

    private static String collect(Context app, BoundedCollector.Control control) throws Exception {
        control.phase("app-version");
        control.note("工具箱: " + packageVersion(app, app.getPackageName()));
        control.check();
        control.note("Shizuku管理器: " + packageVersion(app, "moe.shizuku.privileged.api"));
        control.phase("runtime-permissions");
        try { control.note("显示在其他应用上层: " + (Settings.canDrawOverlays(app) ? "granted" : "denied")); }
        catch (Throwable failure) { control.note("悬浮窗权限读取不可用: " + failure.getClass().getSimpleName()); }
        control.check();
        if (Build.VERSION.SDK_INT >= 33)
            control.note("通知权限: " + permission(app, "android.permission.POST_NOTIFICATIONS"));
        control.note("本工具READ_LOGS权限: " + permission(app, "android.permission.READ_LOGS") + "（系统异常读取使用已授权Shizuku身份）");
        control.phase("shizuku-binder");
        IBinder binder = Shizuku.getBinder();
        if (binder == null || !binder.pingBinder()) {
            control.note("Shizuku: 未连接/主Binder不可用。\n[本工具系统启动异常]\n未读取系统日志；仍可查看下方本地事件。没有发起服务绑定或授权请求。");
            return control.notes();
        }
        control.phase("shizuku-version-permission");
        int api = Shizuku.getVersion();
        control.check();
        int patch = Shizuku.getServerPatchVersion();
        int permission = Shizuku.checkSelfPermission();
        control.note("Shizuku服务: API " + api + ", patch " + patch + "; permission=" +
            (permission == PackageManager.PERMISSION_GRANTED ? "granted" : "denied"));
        control.note("[本工具系统启动异常：最近异常块优先，块内保留原顺序]");
        if (permission != PackageManager.PERMISSION_GRANTED) {
            control.note("未授权：不读取系统日志；仍可查看下方本地事件。导出不会请求权限。");
            return control.notes();
        }
        if (api != 13) {
            control.note("API " + api + "：当前只读诊断接口仅对官方API 13启用；不假设未来/旧版接口可用。本地事件仍可导出。");
            return control.notes();
        }
        control.phase("logcat-process-open");
        IShizukuService service = IShizukuService.Stub.asInterface(binder);
        if (service == null) throw new IOException("Shizuku service interface unavailable");
        final IRemoteProcess process = service.newProcess(LOGCAT_COMMAND.clone(), null, null);
        if (process == null) throw new IOException("logcat process unavailable");
        control.addCleanup(process::destroy);
        control.phase("logcat-stdout-descriptor");
        ParcelFileDescriptor output = process.getInputStream();
        if (output == null) throw new IOException("logcat stdout unavailable");
        control.addCleanup(output::close);
        control.phase("logcat-stderr-descriptor");
        ParcelFileDescriptor error = process.getErrorStream();
        if (error == null) throw new IOException("logcat stderr unavailable");
        control.addCleanup(error::close);
        control.phase("logcat-stdin-descriptor");
        ParcelFileDescriptor input = process.getOutputStream();
        if (input != null) control.addCleanup(input::close);
        control.phase("logcat-stdout-stderr-read");
        InputStream stdout = new ParcelFileDescriptor.AutoCloseInputStream(output);
        InputStream stderr = new ParcelFileDescriptor.AutoCloseInputStream(error);
        Future<String> out = control.startRead(stdout, LOGCAT_BYTES);
        Future<String> err = control.startRead(stderr, 4096);
        String raw = control.awaitRead(out);
        String selected = LogcatFilter.filter(raw, FILTERED_BYTES);
        control.note(selected.isEmpty() ? "没有找到可明确归属本工具的启动异常。日志可能已滚动、系统拒绝读取，或尚未复现；不能据此判定没有错误。" : selected);
        if (raw.getBytes(StandardCharsets.UTF_8).length >= LOGCAT_BYTES - 4)
            control.note("logcat原始读取达到256KiB上限：只处理这600条返回记录中的已读前段，可能缺少更近的记录；请尽快复现后再次导出。");
        String errors = control.awaitRead(err);
        if (!errors.trim().isEmpty()) control.note("logcat读取提示: " + Redactor.clean(errors));
        control.note("只读logcat采集结束；未触发绑定、安装、缩放或设置修改。");
        return control.notes();
    }

    private static String packageVersion(Context context, String packageName) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(packageName, 0);
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            return safe(info.versionName) + " (code " + code + ")";
        } catch (Throwable failure) {
            return "版本不可读（未安装、包可见性限制或" + failure.getClass().getSimpleName() + "）";
        }
    }

    private static String permission(Context context, String permission) {
        try { return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED ? "granted" : "denied"; }
        catch (Throwable failure) { return "unavailable(" + failure.getClass().getSimpleName() + ")"; }
    }

    private static String safe(String value) { return Utf8.head(Redactor.clean(value), 512); }

    private static String timestamp() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }
}
