package dev.deepal.toolbox.autoscale;

/** Platform-independent safety and layout policy. */
public final class ScalePolicy {
    private ScalePolicy() {}
    public static int[] layout(int baseDensity, int percent, int baseWidthDp, int baseHeightDp,int baseSmallestDp) {
        if (percent < 25 || percent > 200 || baseDensity < 80 || baseDensity > 2560
                || baseWidthDp <= 0 || baseHeightDp <= 0 || baseSmallestDp <= 0) throw new IllegalArgumentException("Invalid scale/layout");
        int d = Math.round(baseDensity * percent / 100f);
        if (d < 72 || d > 2560) throw new IllegalArgumentException("Result density must be 72..2560");
        // full.screen*Dp already excludes stable system-bar insets; appBounds need not do so.
        int w = Math.max(1, (int)Math.floor(baseWidthDp * (double)baseDensity / d));
        int h = Math.max(1, (int)Math.floor(baseHeightDp * (double)baseDensity / d));
        int smallest = Math.max(1,(int)Math.floor(baseSmallestDp * (double)baseDensity / d));
        return new int[]{d,w,h,smallest};
    }
    public static boolean owns(int[] actual, int[] written) {
        return actual != null && actual.length == 4 && java.util.Arrays.equals(actual,written);
    }
    public static boolean authorized(int code,int caller,int owner,int serviceUid) {
        return caller==owner || (code==16777115 && (caller==serviceUid || caller==0));
    }
}
