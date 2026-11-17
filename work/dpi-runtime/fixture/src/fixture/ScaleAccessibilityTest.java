package fixture;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.SeekBar;

/** Owned instrumentation: executes the actual runtime's native accessibility actions. */
public final class ScaleAccessibilityTest extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }

    @Override public void onStart() {
        final Bundle result = new Bundle();
        final Throwable[] failure = new Throwable[1];
        try {
            final Activity owner = startActivitySync(new Intent(getTargetContext(), Main.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            runOnMainSync(new Runnable() {
                @Override public void run() {
                    Dialog dialog = null;
                    try {
                        Class<?> settings = Class.forName("dev.deepal.apk.dpi.v1.DpiSettings");
                        java.lang.reflect.Constructor<?> settingsCtor = settings.getDeclaredConstructor(int.class, int.class);
                        settingsCtor.setAccessible(true);
                        Object selected = settingsCtor.newInstance(320, 150);
                        Class<?> type = Class.forName("dev.deepal.apk.dpi.v1.MaterialDpiDialog");
                        Class<?> callback = Class.forName("dev.deepal.apk.dpi.v1.MaterialDpiDialog$OnApply");
                        java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor(
                                Activity.class, Context.class, settings, callback);
                        constructor.setAccessible(true);
                        dialog = (Dialog) constructor.newInstance(owner, owner, selected, null);
                        dialog.show();
                        SeekBar bar = find(dialog.getWindow().getDecorView());
                        check(bar != null, "No scale slider");
                        AccessibilityNodeInfo info = bar.createAccessibilityNodeInfo();
                        AccessibilityNodeInfo.RangeInfo range = info.getRangeInfo();
                        check(range != null && range.getMin() == 100 && range.getMax() == 200
                                && range.getCurrent() == 150, "Accessibility range must be 100..200 with current 150");
                        check(bar.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
                                && bar.getProgress() == 51, "Forward must increase scale by 1%, not 20%");
                        check(bar.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
                                && bar.getProgress() == 50, "Backward must decrease scale by 1%");
                        if (Build.VERSION.SDK_INT >= 24) {
                            Bundle args = new Bundle();
                            args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 175);
                            check(bar.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args)
                                    && bar.getProgress() == 75, "Direct accessibility value 175 must mean 175%");
                            args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 201);
                            check(!bar.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args)
                                    && bar.getProgress() == 75, "Out-of-range direct value must be rejected");
                        }
                        bar.setProgress(100);
                        check(!bar.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
                                && bar.getProgress() == 100, "Upper bound must stop at 200%");
                        bar.setProgress(0);
                        check(!bar.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
                                && bar.getProgress() == 0, "Lower bound must stop at 100%");
                        result.putString("result", "passed");
                        result.putString("checks", "range,forward,backward,direct-value,out-of-range,upper-bound,lower-bound");
                    } catch (Throwable problem) { failure[0] = problem; }
                    finally { if (dialog != null) dialog.dismiss(); }
                }
            });
            if (failure[0] != null) throw new AssertionError(failure[0]);
            finish(Activity.RESULT_OK, result);
        } catch (Throwable problem) {
            result.putString("result", "failed");
            result.putString("failure", problem.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static SeekBar find(View view) {
        if (view instanceof SeekBar) return (SeekBar) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                SeekBar found = find(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
