using Android.App;
using Android.Content;
using Android.OS;

namespace Deepal.Toolbox.Android.Modules;

internal sealed record BackgroundProtectionState(bool Enabled, bool Running, bool? TaskHidden,
    bool BatteryExempt, bool NotificationsGranted, string? Error);

internal static class BackgroundProtection
{
    private static BackgroundProtectionController? controller;
    private static bool? taskHidden;
    private static string? startupError;

    internal static BackgroundProtectionController Controller(Context context)
        => controller ??= new(new AndroidBackgroundPlatform(context.ApplicationContext ?? context));

    internal static bool IsEnabled(Context context) => Controller(context).Enabled;

    internal static BackgroundProtectionState GetState(Context context)
    {
        var current = Controller(context);
        return new(current.Enabled, current.Running, taskHidden, BatteryExempt(context),
            NotificationsGranted(context), startupError ?? current.Error);
    }

    internal static bool SetEnabled(Context context, bool enabled)
    {
        startupError = null;
        var result = Controller(context).SetEnabled(enabled);
        DiagnosticBridge.Event("background", enabled ? "enable_requested" : "disable_requested", result ? "accepted" : "failed");
        return result;
    }

    internal static void EnsureStarted(Context context)
    {
        try
        {
            var current = Controller(context);
            if (current.Enabled && !current.Running) SetEnabled(context, true);
        }
        catch (Exception error) { StartupFailed(context, error); }
    }

    internal static void StartupFailed(Context context, Exception error)
    {
        DiagnosticBridge.Event("background", "startup_failed", error.GetType().Name);
        try { Controller(context).SetEnabled(false); }
        catch (Exception) { }
        startupError = "系统未允许保持后台运行，请重新开启并检查后台权限。";
    }

    internal static bool BatteryExempt(Context context)
        => (context.GetSystemService(Context.PowerService) as PowerManager)?.IsIgnoringBatteryOptimizations(context.PackageName!) == true;

    internal static bool NotificationsGranted(Context context)
        => (context.GetSystemService(Context.NotificationService) as NotificationManager)?.AreNotificationsEnabled() == true;

    private sealed class AndroidBackgroundPlatform(Context context) : IBackgroundProtectionPlatform
    {
        private readonly BackgroundProtectionPreference preference = new(new AndroidBackgroundPreferenceStore(
            context.GetSharedPreferences("background-protection", FileCreationMode.Private)!));
        public bool Enabled => preference.Value;
        public bool Running => BackgroundProtectionService.Running;

        public void SaveEnabled(bool enabled) => preference.Save(enabled);

        public void RequestStart()
        {
            var intent = new Intent(context, typeof(BackgroundProtectionService)).SetAction(BackgroundProtectionService.StartAction);
            if (context.StartForegroundService(intent) is null) throw new InvalidOperationException("后台服务不可用。");
        }

        public void RequestStop()
        {
            if (BackgroundProtectionService.Running) BootRestoreService.RequestTakeover(context);
            context.StopService(new Intent(context, typeof(BackgroundProtectionService)));
        }

        public void SetTaskHidden(bool hidden)
        {
            var manager = context.GetSystemService(Context.ActivityService) as ActivityManager
                ?? throw new InvalidOperationException("后台任务列表不可用。");
            var tasks = manager.AppTasks;
            taskHidden = null;
            Exception? failure = null;
            var updated = 0;
            if (tasks is not null)
                foreach (var task in tasks)
                {
                    try { task.SetExcludeFromRecents(hidden); updated++; }
                    catch (Exception error) { failure ??= error; }
                }
            if (failure is not null) throw new InvalidOperationException("后台卡片未能更新。", failure);
            if (updated > 0) taskHidden = hidden;
        }
    }

    private sealed class AndroidBackgroundPreferenceStore(ISharedPreferences preferences) : IBackgroundPreferenceStore
    {
        public bool Read() => preferences.GetBoolean("enabled", false);
        public bool Write(bool enabled) => preferences.Edit()!.PutBoolean("enabled", enabled)!.Commit();
    }
}
