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
    bool HudLyricsRequested,
    string? LastReport,
    string? LiveStatus,
    string? LastBootSignal);

internal static class BootStart
{
    private static readonly object PreferenceGate = new();
    private static readonly object DevicePreferenceGate = new();
    private static readonly object DesiredGate = new();
    private static BootStartPreference? preference;
    private static BootStartPreference? devicePreference;
    private static BootAutoScaleDesired? autoScaleDesired;

    internal static bool StartOnBoot(Context context)
    {
        try { return Preference(context).Value; }
        catch { return false; }
    }

    internal static bool StartOnBootForCurrentStorage(Context context)
    {
        try
        {
            return IsUserUnlocked(context) ? StartOnBoot(context) : DeviceStartOnBoot(context);
        }
        catch { return false; }
    }

    internal static bool ShouldStartThisBoot(Context context)
    {
        var unlocked = IsUserUnlocked(context);
        if (!(unlocked ? StartOnBoot(context) : DeviceStartOnBoot(context))) return false;
        var bootCount = CurrentBootCount(context);
        try
        {
            var preferences = unlocked ? Preferences(context) : DevicePreferences(context);
            if (bootCount >= 0)
                return preferences.GetInt("stoppedBootCount", -1) != bootCount;
            var stoppedElapsed = preferences.GetLong("stoppedElapsedRealtime", 0);
            return stoppedElapsed <= 0 || SystemClock.ElapsedRealtime() < stoppedElapsed;
        }
        catch { return true; }
    }

    internal static bool SetStartOnBoot(Context context, bool enabled)
    {
        var previous = StartOnBoot(context);
        var previousDevice = DeviceStartOnBoot(context);
        try
        {
            Preference(context).Save(enabled);
            DevicePreference(context).Save(enabled);
            if (!enabled)
            {
                RecordLiveStatus(context, "开机自启已关闭，本次自动恢复已停止。");
                BootRestoreService.RequestShutdown(context);
            }
            else
            {
                RecordLiveStatus(context, "开机自启已开启，等待下次开机自动恢复。");
            }
            DiagnosticBridge.Event("boot-start", enabled ? "enabled" : "disabled");
            return true;
        }
        catch
        {
            try { Preference(context).Save(previous); } catch { }
            try { DevicePreference(context).Save(previousDevice); } catch { }
            DiagnosticBridge.Event("boot-start", "setting_failed");
            return false;
        }
    }

    internal static BootStartUiState GetState(Context context)
        => new(StartOnBoot(context), BootRestoreService.Running, BackgroundProtection.IsEnabled(context),
            ForceLandscapeService.IsDesiredEnabled(context), AutoScaleRequested(context),
            HudLyricsRequested(context), LastReport(context), LiveStatus(context),
            LastBootSignal(context));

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
        var features = new List<BootFeature>(4);
        if (BackgroundProtection.IsEnabled(context)) features.Add(BootFeature.KeepBackground);
        if (ForceLandscapeService.IsDesiredEnabled(context)) features.Add(BootFeature.ForceLandscape);
        if (AutoScaleRequested(context)) features.Add(BootFeature.AutoScale);
        if (HudLyricsRequested(context)) features.Add(BootFeature.HudLyrics);
        return features;
    }

    internal static bool HudLyricsRequested(Context context)
    {
        try { return HudLyricsBridge.GetState(context).Enabled; }
        catch { return false; }
    }

    internal static bool AutoScaleRequested(Context context)
    {
        try
        {
            var preferences = context.GetSharedPreferences("shizuku-auto-scale-v1", FileCreationMode.Private)!;
            var fallback = BootAutoScalePreference.IsRequested(preferences.GetBoolean("enabled", false),
                preferences.GetString("rulesJson", null), preferences.GetString("packageName", null));
            var intent = Desired(context);
            var value = intent.Load(fallback);
            if (value && !intent.HasValue) intent.Save(true);
            return value;
        }
        catch { return false; }
    }

    internal static bool SetAutoScaleDesired(Context context, bool desired)
    {
        try
        {
            Desired(context).Save(desired);
            return true;
        }
        catch
        {
            DiagnosticBridge.Event("boot-start", "autoscale_desired_failed");
            return false;
        }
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
        var saved = MarkCurrentBootSkipped(context);
        RecordLiveStatus(context, "本次开机自动恢复已手动停止。");
        try
        {
            var stopped = context.StopService(new Intent(context, typeof(BootRestoreService)));
            return saved && stopped;
        }
        catch { return false; }
    }

    internal static bool MarkCurrentBootSkipped(Context context)
    {
        var bootCount = CurrentBootCount(context);
        var deviceSaved = false;
        try
        {
            var device = DevicePreferences(context).Edit()!;
            if (bootCount >= 0) device.PutInt("stoppedBootCount", bootCount);
            else device.PutLong("stoppedElapsedRealtime", SystemClock.ElapsedRealtime());
            deviceSaved = device.Commit();
        }
        catch (Exception) { }
        var credentialSaved = false;
        if (IsUserUnlocked(context))
        {
            try
            {
                var credential = Preferences(context).Edit()!;
                if (bootCount >= 0) credential.PutInt("stoppedBootCount", bootCount);
                else credential.PutLong("stoppedElapsedRealtime", SystemClock.ElapsedRealtime());
                credentialSaved = credential.Commit();
            }
            catch (Exception) { }
        }
        return deviceSaved;
    }

    internal static void RecordBootSignal(Context context, string action)
    {
        try
        {
            DevicePreferences(context).Edit()!
                .PutString("lastSignalAction", action)!
                .PutLong("lastSignalAt", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds())!
                .Commit();
        }
        catch (Exception) { }
    }

    internal static void RecordBootStage(Context context, string stage)
    {
        try
        {
            var preferences = DevicePreferences(context);
            if (preferences.GetString("lastStage", null) == stage) return;
            preferences.Edit()!
                .PutString("lastStage", stage)!
                .PutLong("lastStageAt", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds())!
                .Commit();
        }
        catch (Exception) { }
    }

    internal static void SyncBootMirror(Context context)
    {
        if (!IsUserUnlocked(context)) return;
        try { DevicePreference(context).Save(StartOnBoot(context)); }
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

    private static string? LastBootSignal(Context context)
    {
        try
        {
            var action = DevicePreferences(context).GetString("lastSignalAction", null);
            if (string.IsNullOrWhiteSpace(action)) return null;
            var timestamp = DevicePreferences(context).GetLong("lastSignalAt", 0);
            var time = timestamp > 0
                ? DateTimeOffset.FromUnixTimeMilliseconds(timestamp).ToLocalTime().ToString("MM-dd HH:mm:ss")
                : "";
            var stage = DevicePreferences(context).GetString("lastStage", null);
            return $"{time} {action} · {stage}".Trim(' ', '·');
        }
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
        BootFeature.HudLyrics => "HUD 歌词桥",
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

    private static ISharedPreferences DevicePreferences(Context context)
        => (context.CreateDeviceProtectedStorageContext() ?? context)
            .GetSharedPreferences("boot-start-device", FileCreationMode.Private)!;

    internal static bool IsUserUnlocked(Context context)
    {
        bool? unlocked = null;
        try
        {
            unlocked = (context.GetSystemService(Context.UserService) as UserManager)?.IsUserUnlocked;
        }
        catch (Exception) { }
        return BootSignalPolicy.IsConfirmedUnlocked(unlocked);
    }

    private static bool DeviceStartOnBoot(Context context)
    {
        try { return DevicePreference(context).Value; }
        catch { return false; }
    }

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

    private static BootStartPreference DevicePreference(Context context)
    {
        lock (DevicePreferenceGate)
        {
            return devicePreference ??= new(new AndroidDeviceBootStartPreferenceStore(DevicePreferences(context)));
        }
    }

    private static BootAutoScaleDesired Desired(Context context)
    {
        lock (DesiredGate)
        {
            return autoScaleDesired ??= new(new AndroidAutoScaleIntentStore(Preferences(context)));
        }
    }

    private sealed class AndroidBootStartPreferenceStore(ISharedPreferences preferences) : IBootStartPreferenceStore
    {
        public bool Read() => preferences.GetBoolean("enabled", false);
        public bool Write(bool enabled) => preferences.Edit()!.PutBoolean("enabled", enabled)!.Commit();
    }

    private sealed class AndroidDeviceBootStartPreferenceStore(ISharedPreferences preferences) : IBootStartPreferenceStore
    {
        public bool Read() => preferences.GetBoolean("enabled", false);
        public bool Write(bool enabled) => preferences.Edit()!.PutBoolean("enabled", enabled)!.Commit();
    }

    private sealed class AndroidAutoScaleIntentStore(ISharedPreferences preferences) : IUserIntentStore
    {
        private const string Key = "autoScaleDesired";
        public bool HasValue() => preferences.Contains(Key);
        public bool Read() => preferences.GetBoolean(Key, false);
        public bool Write(bool value) => preferences.Edit()!.PutBoolean(Key, value)!.Commit();
    }

    private sealed class AndroidBootRestorePlan(Context context) : IBootRestorePlan
    {
        public bool StartOnBoot => BootStart.StartOnBoot(context);
        public IReadOnlyList<BootFeature> RequestedFeatures => BootStart.RequestedFeatures(context);
    }
}
