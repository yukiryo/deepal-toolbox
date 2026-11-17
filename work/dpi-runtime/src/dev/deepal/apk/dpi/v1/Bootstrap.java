package dev.deepal.apk.dpi.v1;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.ComponentCallbacks;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.ArrayList;
import java.util.WeakHashMap;

/**
 * Standalone, resource-free DPI component injected as an additional DEX.
 * This file is original project code. No AndroidX, native library or permission is required.
 * Entry points deliberately catch failures so an optional component cannot stop app startup.
 */
public class Bootstrap extends ContentProvider {
    public static final String INITIAL_DPI = "dev.deepal.apk.dpi.INITIAL_DPI";
    public static final String VERSION = "dev.deepal.apk.dpi.RUNTIME_VERSION";
    public static final int RUNTIME_VERSION = 1;
    private static final String TAG = "DeepalDpi";
    private static Engine installed;
    private static boolean hasAppliedOverride;

    // Android identifies providers by ComponentName, so each process needs a distinct class.
    public static final class P0 extends Bootstrap {}
    public static final class P1 extends Bootstrap {}
    public static final class P2 extends Bootstrap {}
    public static final class P3 extends Bootstrap {}
    public static final class P4 extends Bootstrap {}
    public static final class P5 extends Bootstrap {}
    public static final class P6 extends Bootstrap {}
    public static final class P7 extends Bootstrap {}
    public static final class P8 extends Bootstrap {}
    public static final class P9 extends Bootstrap {}
    public static final class P10 extends Bootstrap {}
    public static final class P11 extends Bootstrap {}
    public static final class P12 extends Bootstrap {}
    public static final class P13 extends Bootstrap {}
    public static final class P14 extends Bootstrap {}
    public static final class P15 extends Bootstrap {}

    @Override public boolean onCreate() {
        try {
            Context context = getContext();
            Context application = context == null ? null : context.getApplicationContext();
            if (application instanceof Application && installed == null) {
                Engine candidate = new Engine((Application) application);
                candidate.start();
                installed = candidate;
            }
        } catch (Throwable failure) { report(failure); }
        return true;
    }

    // Private bootstrap providers expose no data or command interface.
    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String s, String[] a) { return 0; }

    private static boolean valid(int value) { return value == 0 || value >= 80 && value <= 1280; }

    private static void report(Throwable failure) {
        try { Log.w(TAG, "Optional DPI component: " + failure.getClass().getSimpleName()); }
        catch (Throwable ignored) { }
    }

    private static final class Engine implements Application.ActivityLifecycleCallbacks,
            ComponentCallbacks {
        final Application application;
        final Handler handler = new Handler(Looper.getMainLooper());
        final WeakHashMap<Activity, Screen> screens = new WeakHashMap<Activity, Screen>();
        final Store store;
        DpiSettings selected;

        Engine(Application app) {
            application = app;
            selected = new DpiSettings(initial(app), 200);
            store = new Store(app);
        }

        void start() {
            selected = store.read(selected);
            apply(application, selected);
            application.registerActivityLifecycleCallbacks(this);
            application.registerComponentCallbacks(this);
        }

        private static int initial(Application app) {
            try {
                ApplicationInfo info = app.getPackageManager().getApplicationInfo(
                        app.getPackageName(), PackageManager.GET_META_DATA);
                int value = info.metaData == null ? 0 : info.metaData.getInt(INITIAL_DPI, 0);
                return valid(value) ? value : 0;
            } catch (Throwable failure) { report(failure); return 0; }
        }

        private Screen screen(final Activity activity) {
            Screen state = screens.get(activity);
            if (state == null) {
                state = new Screen(effectiveDensity(activity, selected));
                screens.put(activity, state);
                final Screen registered = state;
                state.configurationCallbacks = new ComponentCallbacks() {
                    @Override public void onConfigurationChanged(Configuration configuration) {
                        try { afterConfiguration(activity, registered); }
                        catch (Throwable failure) { report(failure); }
                    }
                    @Override public void onLowMemory() { }
                };
                // On modern Android this also covers Activity-only window/bounds changes.
                // Older releases/targets route these callbacks through Application instead.
                try { activity.registerComponentCallbacks(state.configurationCallbacks); }
                catch (Throwable failure) { state.configurationCallbacks = null; report(failure); }
            }
            return state;
        }

        private void beforeViews(Activity activity) {
            selected = store.read(selected);
            apply(application, selected);
            apply(activity, selected);
            screen(activity).createdFor = effectiveDensity(activity, selected);
        }

        // API 29+ invokes this before Activity.onCreate. attachBaseContext is already complete.
        // On 21-28 onActivityCreated is the earliest supported public lifecycle hook.
        @Override public void onActivityPreCreated(Activity activity, Bundle state) {
            try { beforeViews(activity); } catch (Throwable failure) { report(failure); }
        }

        @Override public void onActivityCreated(Activity activity, Bundle state) {
            try { beforeViews(activity); } catch (Throwable failure) { report(failure); }
        }

        @Override public void onActivityStarted(Activity activity) {
            try { apply(activity, selected); } catch (Throwable failure) { report(failure); }
        }

        @Override public void onActivityResumed(final Activity activity) {
            try {
                selected = store.read(selected);
                apply(application, selected);
                final Screen state = screen(activity);
                int wanted = effectiveDensity(activity, selected);
                if (state.createdFor != wanted && state.recreatedFor != wanted) {
                    recreate(activity, state, selected);
                    return;
                }
                apply(activity, selected);
                attach(activity, state);
            } catch (Throwable failure) { report(failure); }
        }

        @Override public void onActivityPaused(Activity activity) { }
        @Override public void onActivityStopped(Activity activity) { }
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }

        @Override public void onActivityDestroyed(Activity activity) {
            try {
                Screen state = screens.remove(activity);
                if (state != null) {
                    if (state.configurationCallbacks != null) {
                        try { activity.unregisterComponentCallbacks(state.configurationCallbacks); }
                        catch (Throwable failure) { report(failure); }
                    }
                    if (state.dialog != null) state.dialog.dismiss();
                    if (state.entry != null && state.entry.getParent() instanceof ViewGroup)
                        ((ViewGroup) state.entry.getParent()).removeView(state.entry);
                }
            } catch (Throwable failure) { report(failure); }
        }

        @Override public void onConfigurationChanged(Configuration configuration) {
            try {
                // Capture the old instances now. A framework-created replacement must not be
                // recreated just because it happens to exist when a posted callback runs.
                for (Activity activity : new ArrayList<Activity>(screens.keySet())) {
                    Screen state = activity == null ? null : screens.get(activity);
                    if (state != null) afterConfiguration(activity, state);
                }
                handler.post(new Runnable() {
                    @Override public void run() {
                        try {
                            selected = store.read(selected);
                            apply(application, selected);
                        } catch (Throwable failure) { report(failure); }
                    }
                });
            } catch (Throwable failure) { report(failure); }
        }

        @Override public void onLowMemory() { }

        private void afterConfiguration(final Activity activity, final Screen state) {
            if (state.configurationPending) return;
            state.configurationPending = true;
            handler.post(new Runnable() {
                @Override public void run() {
                    state.configurationPending = false;
                    try {
                        if (screens.get(activity) != state || activity.isFinishing()
                                || activity.isDestroyed() || activity.isChangingConfigurations()) return;
                        selected = store.read(selected);
                        apply(application, selected);
                        apply(activity, selected);
                        if (state.entry != null) position(activity, state);
                        // The target may already have inflated Views using the system DPI in
                        // its own onConfigurationChanged. Updating Resources alone cannot fix
                        // those pixel sizes. Recreate this surviving old instance once.
                        // Follow-system mode needs no extra recreation.
                        if (!selected.followsSystem()) requestRecreate(activity, state, selected);
                    } catch (Throwable failure) { report(failure); }
                }
            });
        }

        private void recreate(final Activity activity, final Screen state, final DpiSettings value) {
            int wanted = effectiveDensity(activity, value);
            if (state.recreatedFor == wanted) return;
            state.recreatedFor = wanted;
            requestRecreate(activity, state, value);
        }

        private void requestRecreate(final Activity activity, final Screen state, final DpiSettings value) {
            if (state.recreatePending) return;
            state.recreatePending = true;
            handler.post(new Runnable() {
                @Override public void run() {
                    try {
                        if (screens.get(activity) == state && !activity.isFinishing()
                                && !activity.isDestroyed() && !activity.isChangingConfigurations()) {
                            // Keep pending set until destruction: rapid duplicate notifications
                            // must not queue multiple recreations of this same old Activity.
                            activity.recreate();
                        } else { state.recreatePending = false; }
                    } catch (Throwable failure) {
                        state.recreatePending = false;
                        report(failure);
                        try { apply(activity, value); attach(activity, state); }
                        catch (Throwable ignored) { }
                    }
                }
            });
        }

        private void attach(final Activity activity, final Screen state) {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            Window window = activity.getWindow();
            if (window == null || !(window.getDecorView() instanceof FrameLayout)) return;
            final FrameLayout decor = (FrameLayout) window.getDecorView();
            if (state.entry != null && state.entry.getParent() == decor) {
                state.entry.bringToFront();
                position(activity, state);
                return;
            }
            if (state.entry != null && state.entry.getParent() instanceof ViewGroup)
                ((ViewGroup) state.entry.getParent()).removeView(state.entry);

            final Context ui = controlsContext(activity);
            final TextView entry = MaterialDpiDialog.entry(ui);
            state.entry = entry;
            entry.setTag("dev.deepal.apk.dpi.v1.entry");
            // Only this 48dp touch target handles touches; there is no full-screen overlay.
            decor.addView(entry, new FrameLayout.LayoutParams(dp(ui, 64), dp(ui, 48),
                    Gravity.TOP | Gravity.LEFT));
            entry.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    try { showDialog(activity, state); } catch (Throwable failure) { report(failure); }
                }
            });
            entry.setOnTouchListener(new View.OnTouchListener() {
                float startX, startY, viewX, viewY;
                boolean moved;
                final int slop = ViewConfiguration.get(ui).getScaledTouchSlop();
                @Override public boolean onTouch(View view, MotionEvent event) {
                    try {
                        switch (event.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN:
                                startX = event.getRawX(); startY = event.getRawY();
                                viewX = view.getX(); viewY = view.getY(); moved = false;
                                view.setPressed(true); return true;
                            case MotionEvent.ACTION_MOVE:
                                float dx = event.getRawX() - startX;
                                float dy = event.getRawY() - startY;
                                if (dx * dx + dy * dy > slop * slop) moved = true;
                                if (moved) {
                                    Rect range = range(decor, view);
                                    float x = clamp(viewX + dx, range.left, range.right);
                                    float y = clamp(viewY + dy, range.top, range.bottom);
                                    view.setX(x); view.setY(y);
                                    state.x = fraction(x, range.left, range.right);
                                    state.y = fraction(y, range.top, range.bottom);
                                }
                                return true;
                            case MotionEvent.ACTION_UP:
                                view.setPressed(false);
                                if (!moved) view.performClick();
                                return true;
                            case MotionEvent.ACTION_CANCEL:
                                view.setPressed(false); return true;
                            default: return true;
                        }
                    } catch (Throwable failure) { report(failure); return true; }
                }
            });
            decor.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View view, int l, int t, int r, int b,
                        int oldL, int oldT, int oldR, int oldB) {
                    try { position(activity, state); } catch (Throwable failure) { report(failure); }
                }
            });
            entry.post(new Runnable() {
                @Override public void run() {
                    try { position(activity, state); } catch (Throwable failure) { report(failure); }
                }
            });
        }

        private static Rect range(FrameLayout decor, View entry) {
            Rect visible = new Rect();
            decor.getWindowVisibleDisplayFrame(visible);
            int[] location = new int[2];
            decor.getLocationOnScreen(location);
            int margin = dp(entry.getContext(), 8);
            int left = Math.max(margin, visible.left - location[0] + margin);
            int top = Math.max(margin, visible.top - location[1] + margin);
            int right = Math.min(decor.getWidth(), visible.right - location[0])
                    - entry.getWidth() - margin;
            int bottom = Math.min(decor.getHeight(), visible.bottom - location[1])
                    - entry.getHeight() - margin;
            return new Rect(left, top, Math.max(left, right), Math.max(top, bottom));
        }

        private static void position(Activity activity, Screen state) {
            View entry = state.entry;
            if (entry == null || !(entry.getParent() instanceof FrameLayout)) return;
            MaterialDpiDialog.refreshEntry(entry, activity);
            FrameLayout decor = (FrameLayout) entry.getParent();
            if (entry.getWidth() == 0 || decor.getWidth() == 0) return;
            Rect range = range(decor, entry);
            entry.setX(range.left + (range.right - range.left) * state.x);
            entry.setY(range.top + (range.bottom - range.top) * state.y);
        }

        private void showDialog(final Activity activity, final Screen state) {
            if (activity.isFinishing() || activity.isDestroyed() || state.dialog != null) return;
            selected = store.read(selected);
            final Dialog dialog = new MaterialDpiDialog(activity, controlsContext(activity), selected,
                    new MaterialDpiDialog.OnApply() {
                        @Override public void apply(Dialog current, DpiSettings value) {
                            try { save(activity, state, current, value); }
                            catch (Throwable failure) { report(failure); }
                        }
                    });
            state.dialog = dialog;
            dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override public void onDismiss(DialogInterface ignored) { state.dialog = null; }
            });
            dialog.show();
        }

        private void save(Activity activity, Screen state, Dialog dialog, DpiSettings value) {
            if (!store.write(value)) {
                Toast.makeText(controlsContext(activity), "未能保存显示设置，请稍后再试", Toast.LENGTH_SHORT).show();
                return;
            }
            selected = value;
            dialog.dismiss();
            apply(application, value);
            if (state.createdFor != effectiveDensity(activity, value)) recreate(activity, state, value);
        }
    }

    private static final class Screen {
        int createdFor;
        int recreatedFor = -1;
        boolean recreatePending;
        boolean configurationPending;
        float x = 1f, y = 0.18f;
        TextView entry;
        Dialog dialog;
        ComponentCallbacks configurationCallbacks;
        Screen(int value) { createdFor = value; }
    }

    private static float clamp(float value, float low, float high) {
        return Math.max(low, Math.min(high, value));
    }

    private static float fraction(float value, int low, int high) {
        return high <= low ? 0f : clamp((value - low) / (high - low), 0f, 1f);
    }

    private static int dp(Context context, int value) {
        return Math.max(1, Math.round(value * context.getResources().getDisplayMetrics().density));
    }

    /** Reads the actual display baseline without changing global/system Resources. */
    private static int displayDensity(Context context) {
        try {
            WindowManager manager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (manager != null) {
                Display display = manager.getDefaultDisplay();
                DisplayMetrics real = new DisplayMetrics();
                display.getRealMetrics(real);
                if (real.densityDpi > 0) return real.densityDpi;
            }
        } catch (Throwable ignored) { }
        int system = Resources.getSystem().getDisplayMetrics().densityDpi;
        return system > 0 ? system : DisplayMetrics.DENSITY_DEFAULT;
    }

    private static int effectiveDensity(Context context, DpiSettings selection) {
        return selection.desiredDensity(displayDensity(context),
                context.getResources().getDisplayMetrics().densityDpi, hasAppliedOverride);
    }

    /** Applies logical DPI and matching dp qualifiers to the target context's Resources only. */
    @SuppressWarnings("deprecation")
    private static void apply(Context context, DpiSettings selection) {
        try {
            // A fresh process in follow-system mode leaves the target's own context setup intact.
            // After an override has been applied, existing/cached contexts also need restoring.
            if (selection.followsSystem() && !hasAppliedOverride) return;
            Resources resources = context.getResources();
            if (resources == Resources.getSystem()) return;
            int wanted = effectiveDensity(context, selection);
            Configuration current = resources.getConfiguration();
            DisplayMetrics original = resources.getDisplayMetrics();
            int before = current.densityDpi > 0 ? current.densityDpi : original.densityDpi;
            if (wanted <= 0 || before <= 0) return;
            if (before == wanted && original.densityDpi == wanted
                    && Math.abs(original.density - wanted / 160f) < 0.0001f) return;
            Configuration next = new Configuration(current);
            float ratio = before / (float) wanted;
            next.densityDpi = wanted;
            if (current.screenWidthDp > 0)
                next.screenWidthDp = Math.max(1, Math.round(current.screenWidthDp * ratio));
            if (current.screenHeightDp > 0)
                next.screenHeightDp = Math.max(1, Math.round(current.screenHeightDp * ratio));
            if (current.smallestScreenWidthDp > 0)
                next.smallestScreenWidthDp = Math.max(1, Math.round(current.smallestScreenWidthDp * ratio));
            DisplayMetrics metrics = new DisplayMetrics();
            metrics.setTo(original);
            metrics.densityDpi = wanted;
            metrics.density = wanted / 160f;
            metrics.scaledDensity = metrics.density * current.fontScale;
            // The Configuration copy preserves locale, fontScale, uiMode, orientation and input flags.
            resources.updateConfiguration(next, metrics);
            if (!selection.followsSystem()) hasAppliedOverride = true;
        } catch (Throwable failure) { report(failure); }
    }

    /** Keeps the controls usable even when the target app is set to an extreme DPI. */
    private static Context controlsContext(Activity activity) {
        DisplayMetrics display = activity.getResources().getDisplayMetrics();
        View decor = activity.getWindow().getDecorView();
        int width = decor.getWidth() > 0 ? decor.getWidth() : display.widthPixels;
        int height = decor.getHeight() > 0 ? decor.getHeight() : display.heightPixels;
        int density = Math.max(160, Math.min(320, Math.round(Math.min(width, height) * 160f / 600f)));
        ContextThemeWrapper wrapper = new ContextThemeWrapper(activity,
                android.R.style.Theme_Material_Light_Dialog_Alert);
        Configuration override = new Configuration();
        override.densityDpi = density;
        override.screenWidthDp = Math.max(1, Math.round(width * 160f / density));
        override.screenHeightDp = Math.max(1, Math.round(height * 160f / density));
        override.smallestScreenWidthDp = Math.min(override.screenWidthDp, override.screenHeightDp);
        wrapper.applyOverrideConfiguration(override);
        return wrapper;
    }

    /** Cross-process private config: an OS file lock plus AtomicFile, never SharedPreferences caches. */
    private static final class Store {
        final File directory;
        final AtomicFile config;
        final File lockFile;
        Store(Context context) {
            directory = new File(context.getNoBackupFilesDir(), "deepal-dpi-v1");
            config = new AtomicFile(new File(directory, "config"));
            lockFile = new File(directory, "config.lock");
        }

        DpiSettings read(DpiSettings fallback) {
            RandomAccessFile guard = null;
            FileLock lock = null;
            BufferedReader reader = null;
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) return fallback;
                guard = new RandomAccessFile(lockFile, "rw");
                lock = guard.getChannel().tryLock();
                if (lock == null) return fallback;
                reader = new BufferedReader(new InputStreamReader(config.openRead(), "UTF-8"));
                return DpiSettings.read(reader);
            } catch (Throwable ignored) { return fallback; }
            finally {
                try { if (reader != null) reader.close(); } catch (Throwable ignored) { }
                try { if (lock != null) lock.release(); } catch (Throwable ignored) { }
                try { if (guard != null) guard.close(); } catch (Throwable ignored) { }
            }
        }

        boolean write(DpiSettings value) {
            RandomAccessFile guard = null;
            FileLock lock = null;
            FileOutputStream stream = null;
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) return false;
                guard = new RandomAccessFile(lockFile, "rw");
                lock = guard.getChannel().tryLock();
                if (lock == null) return false;
                stream = config.startWrite();
                stream.write(value.encode().getBytes("UTF-8"));
                config.finishWrite(stream);
                stream = null;
                return true;
            } catch (Throwable failure) {
                try { if (stream != null) config.failWrite(stream); } catch (Throwable ignored) { }
                report(failure);
                return false;
            } finally {
                try { if (lock != null) lock.release(); } catch (Throwable ignored) { }
                try { if (guard != null) guard.close(); } catch (Throwable ignored) { }
            }
        }
    }
}
