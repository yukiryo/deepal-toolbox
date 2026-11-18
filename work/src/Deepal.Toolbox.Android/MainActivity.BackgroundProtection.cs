using Android.Content;
using Android.Content.PM;
using Android.OS;
using Android.Provider;
using Deepal.Toolbox.Android.Modules;
using Uri = Android.Net.Uri;

namespace Deepal.Toolbox.Android;

public sealed partial class MainActivity
{
    private const int BackgroundNotificationRequest = 6241;
    private BackgroundPermissionFlow? backgroundPermissionFlow;

    protected override void OnResume()
    {
        base.OnResume();
        try { BackgroundProtection.Controller(this).ReconcileTask(); }
        catch (Exception error) { DiagnosticBridge.Event("background", "task_visibility_failed", error.GetType().Name); }
        try { HudLyricsBridge.Ensure(this); }
        catch (Exception error) { DiagnosticBridge.Event("hud-lyrics", "resume_failed", error.GetType().Name); }
    }

    internal void RequestBackgroundPermissions()
    {
        backgroundPermissionFlow ??= new(new BackgroundPermissionPlatform(this));
        try { backgroundPermissionFlow.Request(); }
        catch (Exception error)
        {
            DiagnosticBridge.Event("background", "permission_request_failed", error.GetType().Name);
            ShowError("此设备未能打开后台权限页面，请在系统应用设置中允许工具箱后台运行。");
        }
    }

    internal void CancelBackgroundPermissionRequest() => backgroundPermissionFlow?.Cancel();

    public override void OnRequestPermissionsResult(int requestCode, string[] permissions, Permission[] grantResults)
    {
        base.OnRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != BackgroundNotificationRequest || IsFinishing || IsDestroyed) return;
        DiagnosticBridge.Event("background", "notification_permission_result",
            BackgroundProtection.NotificationsGranted(this) ? "granted" : "not_granted");
        try { backgroundPermissionFlow?.NotificationResult(); }
        catch (Exception error)
        {
            DiagnosticBridge.Event("background", "battery_request_failed", error.GetType().Name);
            ShowError("此设备未能打开电池设置，请在系统应用设置中允许工具箱后台运行。");
        }
    }

    internal void OpenBackgroundNotificationSettings()
    {
        try
        {
            StartActivity(new Intent(Settings.ActionAppNotificationSettings).PutExtra(Settings.ExtraAppPackage, PackageName));
        }
        catch (Exception) { OpenAppSettings(); }
    }

    internal void OpenAppSettings()
    {
        try { StartActivity(new Intent(Settings.ActionApplicationDetailsSettings, Uri.Parse("package:" + PackageName))); }
        catch (Exception) { ShowError("此设备没有可用的应用设置入口，请从系统设置中找到深蓝工具箱。"); }
    }

    private sealed class BackgroundPermissionPlatform(MainActivity activity) : IBackgroundPermissionPlatform
    {
        public bool NotificationGranted => !OperatingSystem.IsAndroidVersionAtLeast(33) ||
            activity.CheckSelfPermission(global::Android.Manifest.Permission.PostNotifications) == Permission.Granted;
        public bool BatteryExempt => BackgroundProtection.BatteryExempt(activity);

        public void RequestNotifications()
        {
            if (OperatingSystem.IsAndroidVersionAtLeast(33))
                activity.RequestPermissions([global::Android.Manifest.Permission.PostNotifications], BackgroundNotificationRequest);
        }

        public void RequestBatteryExemption()
        {
            DiagnosticBridge.Event("background", "battery_permission_requested");
            try
            {
                activity.StartActivity(new Intent(Settings.ActionRequestIgnoreBatteryOptimizations,
                    Uri.Parse("package:" + activity.PackageName)));
            }
            catch (Exception)
            {
                try { activity.StartActivity(new Intent(Settings.ActionIgnoreBatteryOptimizationSettings)); }
                catch (Exception) { activity.OpenAppSettings(); }
            }
        }
    }
}
