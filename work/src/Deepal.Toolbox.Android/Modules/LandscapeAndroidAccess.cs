using Android.App;
using Android.App.Usage;
using Android.Content;
using Android.Content.PM;
using Android.OS;
using Android.Runtime;

namespace Deepal.Toolbox.Android.Modules;

// Uses public activity lifecycle events, not private task APIs or other modules.
internal sealed class LandscapeAndroidAccess(Context context, long startedAt)
{
    private LandscapeForegroundTracker tracker = new(startedAt);
    private readonly LandscapeQueryWindow queryWindow = new(startedAt);

    public static bool UsageGranted(Context context)
    {
        try
        {
            var appOps = (AppOpsManager?)context.GetSystemService(Context.AppOpsService);
            return appOps?.CheckOpNoThrow("android:get_usage_stats", global::Android.OS.Process.MyUid(), context.PackageName!) == AppOpsManagerMode.Allowed;
        }
        catch { return false; }
    }

    public static bool ScreenUsable(Context context)
    {
        var power = (PowerManager?)context.GetSystemService(Context.PowerService);
        var keyguard = (KeyguardManager?)context.GetSystemService(Context.KeyguardService);
        var users = (UserManager?)context.GetSystemService(Context.UserService);
        return power?.IsInteractive == true && keyguard?.IsKeyguardLocked == false && users?.IsUserUnlocked == true;
    }

    public string? Foreground(long now, out bool querySucceeded)
    {
        querySucceeded = false;
        try
        {
            var range = queryWindow.Next(now);
            if (range.Reset) tracker = new LandscapeForegroundTracker(range.Begin - 1);
            var usage = (UsageStatsManager?)context.GetSystemService(Context.UsageStatsService);
            using var events = usage?.QueryEvents(range.Begin, range.End);
            if (events is null) { tracker.Forget(); return null; }
            using var next = new UsageEvents.Event();
            var batch = new List<LandscapeActivityEvent>();
            var read = 0;
            while (events.HasNextEvent)
            {
                if (++read > 4096) { tracker.Forget(); return null; }
                if (!events.GetNextEvent(next)) break;
                var kind = (int)next.EventType;
                if (kind is 1 or 2 or 23 && !string.IsNullOrWhiteSpace(next.PackageName))
                    batch.Add(new(next.TimeStamp, kind, next.PackageName!, next.ClassName));
            }
            tracker.Observe(batch, now);
            querySucceeded = true;
            return tracker.Foreground(now);
        }
        catch { tracker.Forget(); return null; }
    }

    public void Forget() => tracker.Forget();

    public static bool IsLaunchable(Context context, string? package)
    {
        if (string.IsNullOrWhiteSpace(package) || package.Length > 255 || package == context.PackageName) return false;
        try
        {
            var pm = context.PackageManager!;
            return pm.GetApplicationInfo(package, (PackageInfoFlags)0)?.Enabled == true && pm.GetLaunchIntentForPackage(package) is not null;
        }
        catch { return false; }
    }

    public static IReadOnlyList<LandscapeApp> Apps(Context context)
    {
        var pm = context.PackageManager!;
        using var intent = new Intent(Intent.ActionMain).AddCategory(Intent.CategoryLauncher);
        var found = new Dictionary<string, LandscapeApp>(StringComparer.Ordinal);
        foreach (var info in pm.QueryIntentActivities(intent, (PackageInfoFlags)0) ?? [])
        {
            var activity = info.ActivityInfo;
            var package = activity?.PackageName;
            if (package is null || package == context.PackageName || activity?.Enabled != true || activity.ApplicationInfo?.Enabled != true) continue;
            var label = info.LoadLabel(pm)?.ToString();
            found.TryAdd(package, new(package, string.IsNullOrWhiteSpace(label) ? package : label));
        }
        return found.Values.OrderBy(app => app.Label, StringComparer.CurrentCulture).ToArray();
    }
}
