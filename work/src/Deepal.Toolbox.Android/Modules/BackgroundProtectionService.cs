using Android.App;
using Android.Content;
using Android.Content.PM;
using Android.OS;

namespace Deepal.Toolbox.Android.Modules;

[Service(Name = ComponentName, Exported = false, ForegroundServiceType = ForegroundService.TypeSpecialUse)]
public sealed class BackgroundProtectionService : Service
{
    public const string ComponentName = "dev.deepal.toolbox.BackgroundProtectionService";
    internal const string StartAction = "dev.deepal.toolbox.background.START";
    private const string StopAction = "dev.deepal.toolbox.background.STOP";
    private const string ChannelId = "background-protection";
    private const int NotificationId = 4201;
    internal static bool Running { get; private set; }

    public override StartCommandResult OnStartCommand(Intent? intent, StartCommandFlags flags, int startId)
    {
        var current = BackgroundProtection.Controller(this);
        if (intent?.Action == StopAction)
        {
            BackgroundProtection.SetEnabled(this, false);
            if (!current.Enabled) return Finish(startId);
        }
        if (!current.Enabled || (intent is not null && intent.Action != StartAction && intent.Action != StopAction))
            return Finish(startId);
        try
        {
            using var channel = new NotificationChannel(ChannelId, "保持后台", NotificationImportance.Low)
                { Description = "保持工具箱后台会话及关闭入口" };
            ((NotificationManager)GetSystemService(NotificationService)!).CreateNotificationChannel(channel);
            var notification = CreateNotification();
            if (OperatingSystem.IsAndroidVersionAtLeast(34)) StartForeground(NotificationId, notification, ForegroundService.TypeSpecialUse);
            else StartForeground(NotificationId, notification);
            Running = true;
            // A queued START cannot undo a later user stop. Only a live foreground
            // service may remove the task's card from Recents.
            if (!current.ServiceStarted()) return Finish(startId);
            DiagnosticBridge.Event("background", "foreground_started", intent is null ? "system_restart" : "user_session");
            return StartCommandResult.Sticky;
        }
        catch (Exception error)
        {
            Running = false;
            BackgroundProtection.StartupFailed(this, error);
            return Finish(startId);
        }
    }

    private Notification CreateNotification()
    {
        var open = new Intent(this, typeof(MainActivity)).AddFlags(ActivityFlags.SingleTop | ActivityFlags.ClearTop);
        var openPending = PendingIntent.GetActivity(this, NotificationId, open,
            PendingIntentFlags.Immutable | PendingIntentFlags.UpdateCurrent)!;
        var stopPending = PendingIntent.GetService(this, NotificationId + 1,
            new Intent(this, typeof(BackgroundProtectionService)).SetAction(StopAction),
            PendingIntentFlags.Immutable | PendingIntentFlags.UpdateCurrent)!;
        return new Notification.Builder(this, ChannelId).SetSmallIcon(Resource.Drawable.ic_background)
            .SetContentTitle("深蓝工具箱正在保持后台")!
            .SetContentText("保护工具箱正在运行的功能；点击打开")!
            .SetContentIntent(openPending)!.SetOngoing(true)!.SetCategory(Notification.CategoryService)!
            .AddAction(new Notification.Action.Builder(null, "关闭保持后台", stopPending).Build())!.Build();
    }

    private StartCommandResult Finish(int startId)
    {
        if (Running) BootRestoreService.RequestTakeover(this);
        Running = false;
        StopForeground(StopForegroundFlags.Remove);
        StopSelfResult(startId);
        return StartCommandResult.NotSticky;
    }

    public override void OnTaskRemoved(Intent? rootIntent)
    {
        DiagnosticBridge.Event("background", "task_removed");
        // The running service survives normal task removal. Do not launch a new
        // service from here or resurrect a session the user already stopped.
        base.OnTaskRemoved(rootIntent);
    }

    public override void OnDestroy()
    {
        if (Running) BootRestoreService.RequestTakeover(this);
        Running = false;
        try { BackgroundProtection.Controller(this).ServiceStopped(); }
        catch (Exception) { }
        DiagnosticBridge.Event("background", "foreground_stopped");
        base.OnDestroy();
    }

    public override IBinder? OnBind(Intent? intent) => null;
}
