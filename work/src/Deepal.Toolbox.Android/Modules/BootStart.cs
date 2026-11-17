using Android.Content;
using Android.OS;
using Android.Provider;

namespace Deepal.Toolbox.Android.Modules;

internal sealed record BootStartUiState(
    bool StartOnBoot,
    bool RestoreHostRunning,
    bool BackgroundRequested,
    bool LandscapeRequested,
    bool AutoScaleRequested,
    string? LastReport,
    string? LiveStatus);

internal static class BootStart
{
    private static readonly object PreferenceGate = new();
    private static BootStartPreference? preference;

    internal static bool StartOnBoot(Context context)
    {
        try { return Preference(context).Value; }
        catch { return false; }
    }

    internal static bool ShouldStartThisBoot(Context context)
    {
        if (!StartOnBoot(context)) return false;
        var bootCount = CurrentBootCount(context);
        try
        {
            if (bootCount >= 0 && Preferences(context).GetInt("stoppedBootCount", -1) == bootCount)
                return false;
            var stoppedElapsed = Preferences(context).GetLong("stoppedElapsedRealtime", 0);
            return stoppedElapsed <= 0 || SystemClock.ElapsedRealtime() < stoppedElapsed;
        }
        catch { return true; }
    }

    internal static bool SetStartOnBoot(Context context, bool enabled)
    {
        try
        {
            Preference(context).Save(enabled);
            if (!enabled)
            {
                RecordLiveStatus(context, "开机自启已关闭，本次自动恢复已停止。");
                BootRestoreService.RequestShutdown(context);
            }
            else RecordLiveStatus(context, "开机自启已开启，等待下次开机自动恢复。");
            DiagnosticBridge.Event("boot-start", enabled ? "enabled" : "disabled");
            return true;
        }
        catch
        {
            DiagnosticBridge.Event("boot-start", "setting_failed");
            return false;
        }
    }

    internal static BootStartUiState GetState(Context context)
        => new(StartOnBoot(context), BootRestoreService.Running, BackgroundProtection.IsEnabled(context),
            ForceLandscapeService.IsDesiredEnabled(context), AutoScaleRequested(context), LastReport(context), LiveStatus(context));

    internal static BootRestoreReport RestoreOnBoot(Context context)
    {
        DiagnosticBridge.Initialize(context);
        var appContext = context.ApplicationContext ?? context;
        var plan = new AndroidBootRestorePlan(appContext);
        var report = new BootRestoreCoordinator(plan, new AndroidBootRestoreExecutor(appContext)).Run();
        DiagnosticBridge.Event("boot-start", "run", Describe(report));
        return report;
    }

    internal static IReadOnlyList<BootFeature> RequestedFeatures(Context context)
    {
        var features = new List<BootFeature>(3);
        if (BackgroundProtection.IsEnabled(context)) features.Add(BootFeature.KeepBackground);
        if (ForceLandscapeService.IsDesiredEnabled(context)) features.Add(BootFeature.ForceLandscape);
        if (AutoScaleRequested(context)) features.Add(BootFeature.AutoScale);
        return features;
    }

    internal static bool AutoScaleRequested(Context context)
    {
        try
        {
            var preferences = context.GetSharedPreferences("shizuku-auto-scale-v1", FileCreationMode.Private)!;
            return BootAutoScalePreference.IsRequested(preferences.GetBoolean("enabled", false),
                preferences.GetString("rulesJson", null), preferences.GetString("packageName", null));
        }
        catch { return false; }
    }

    internal static void RecordReport(Context context, BootRestoreReport report)
    {
        try
        {
            Preferences(context).Edit()!.PutString("lastReport",
                DateTime.Now.ToString("yyyy-MM-dd HH:mm") + "\n" +
                string.Join("\n", report.Results.Select(Describe)))!.Apply();
        }
        catch (Exception) { }
    }

    internal static bool StopCurrentRestoreHost(Context context)
    {
        MarkCurrentBootSkipped(context);
        RecordLiveStatus(context, "本次开机自动恢复已手动停止。");
        try { return context.StopService(new Intent(context, typeof(BootRestoreService))); }
        catch { return false; }
    }

    internal static void MarkCurrentBootSkipped(Context context)
    {
        var bootCount = CurrentBootCount(context);
        try
        {
            var edit = Preferences(context).Edit()!;
            if (bootCount >= 0) edit.PutInt("stoppedBootCount", bootCount);
            else edit.PutLong("stoppedElapsedRealtime", SystemClock.ElapsedRealtime());
            edit.Apply();
        }
        catch (Exception) { }
    }

    internal static bool RecordLiveStatus(Context context, string status)
    {
        try { return Preferences(context).Edit()!.PutString("liveStatus", status)!.Commit(); }
        catch (Exception) { return false; }
    }

    private static string? LastReport(Context context)
    {
        try { return Preferences(context).GetString("lastReport", null); }
        catch { return null; }
    }

    private static string? LiveStatus(Context context)
    {
        try { return Preferences(context).GetString("liveStatus", null); }
        catch { return null; }
    }

    private static string Describe(BootRestoreReport report)
        => string.Join("; ", report.Results.Select(result =>
            result.Feature + "=" + result.Outcome + ":" + result.Detail));

    private static string Describe(BootFeatureResult result)
        => FeatureName(result.Feature) + "：" + OutcomeName(result.Outcome) + "。" + result.Detail;

    private static string FeatureName(BootFeature feature) => feature switch
    {
        BootFeature.KeepBackground => "保持后台",
        BootFeature.ForceLandscape => "强制锁定横屏",
        BootFeature.AutoScale => "应用自动缩放",
        _ => feature.ToString()
    };

    private static string OutcomeName(BootOutcome outcome) => outcome switch
    {
        BootOutcome.AlreadyRunning => "已在运行",
        BootOutcome.Requested => "已请求恢复",
        BootOutcome.Waiting => "等待中",
        BootOutcome.Blocked => "受系统限制",
        BootOutcome.Failed => "恢复失败",
        BootOutcome.Disabled => "未开启",
        _ => outcome.ToString()
    };

    private static ISharedPreferences Preferences(Context context)
        => context.GetSharedPreferences("boot-start", FileCreationMode.Private)!;

    private static int CurrentBootCount(Context context)
    {
        try
        {
            return context.ContentResolver is { } resolver
                ? Settings.Global.GetInt(resolver, Settings.Global.BootCount, -1)
                : -1;
        }
        catch { return -1; }
    }

    private static BootStartPreference Preference(Context context)
    {
        lock (PreferenceGate)
        {
            return preference ??= new(new AndroidBootStartPreferenceStore(Preferences(context)));
        }
    }

    private sealed class AndroidBootStartPreferenceStore(ISharedPreferences preferences) : IBootStartPreferenceStore
    {
        public bool Read() => preferences.GetBoolean("enabled", false);
        public bool Write(bool enabled) => preferences.Edit()!.PutBoolean("enabled", enabled)!.Commit();
    }

    private sealed class AndroidBootRestorePlan(Context context) : IBootRestorePlan
    {
        public bool StartOnBoot => BootStart.StartOnBoot(context);
        public IReadOnlyList<BootFeature> RequestedFeatures => BootStart.RequestedFeatures(context);
    }
}
