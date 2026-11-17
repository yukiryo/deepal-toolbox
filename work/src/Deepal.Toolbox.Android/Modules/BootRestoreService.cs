using Android.App;
using Android.Content;
using Android.Content.PM;
using Android.OS;

namespace Deepal.Toolbox.Android.Modules;

[Service(Name = ComponentName, Exported = false, ForegroundServiceType = ForegroundService.TypeSpecialUse)]
public sealed class BootRestoreService : Service
{
    public const string ComponentName = "dev.deepal.toolbox.BootRestoreService";
    internal const string StartAction = "dev.deepal.toolbox.boot.START";
    internal const string TakeoverAction = "dev.deepal.toolbox.boot.TAKEOVER";
    private const string StopAction = "dev.deepal.toolbox.boot.STOP";
    private const string ChannelId = "boot-start";
    private const int NotificationId = 4301;
    private Handler? handler;
    private Java.Lang.Runnable? tick;
    private bool restored;
    private int takeoverGraceTicks;
    private int retryAttempt;
    private long nextRetryAt;
    private string lastNotificationText = "";
    private string lastLiveStatus = "";
    private static readonly int[] RetryDelaysMilliseconds = [5000, 10000, 20000, 40000, 60000];
    internal static bool Running { get; private set; }

    internal static bool RequestTakeover(Context context)
    {
        if (Running || !BootStart.ShouldStartThisBoot(context) || !BootStart.AutoScaleRequested(context)) return false;
        try
        {
            var request = new Intent(context, typeof(BootRestoreService)).SetAction(TakeoverAction);
            if (context.StartForegroundService(request) is null) return false;
            DiagnosticBridge.Event("boot-start", "takeover_requested");
            return true;
        }
        catch (Exception error)
        {
            DiagnosticBridge.Event("boot-start", "takeover_failed", error.GetType().Name);
            return false;
        }
    }

    internal static void RequestShutdown(Context context)
    {
        try { context.StopService(new Intent(context, typeof(BootRestoreService))); }
        catch (Exception) { }
    }

    public override StartCommandResult OnStartCommand(Intent? intent, StartCommandFlags flags, int startId)
    {
        if (intent?.Action == StopAction)
        {
            BootStart.MarkCurrentBootSkipped(this);
            BootStart.RecordLiveStatus(this, "本次开机自动恢复已手动停止。");
            return Finish(startId);
        }
        if (!BootStart.ShouldStartThisBoot(this)) return Finish(startId);
        var takeover = intent?.Action == TakeoverAction;
        if (intent?.Action != StartAction && !takeover) return Finish(startId);
        try
        {
            CreateChannel();
            if (OperatingSystem.IsAndroidVersionAtLeast(34))
                StartForeground(NotificationId, CreateNotification("正在恢复已开启的功能。"), ForegroundService.TypeSpecialUse);
            else
                StartForeground(NotificationId, CreateNotification("正在恢复已开启的功能。"));
            Running = true;
            handler ??= new Handler(Looper.MainLooper!);
            tick ??= new Java.Lang.Runnable(Tick);
            if (!restored)
            {
                restored = true;
                if (takeover)
                {
                    takeoverGraceTicks = 5;
                    try { AutoScaleBridge.GetState(this); }
                    catch (Exception error) { DiagnosticBridge.Event("boot-start", "takeover_init_failed", error.GetType().Name); }
                }
                else BootStart.RestoreOnBoot(this);
            }
            Schedule();
            return StartCommandResult.NotSticky;
        }
        catch (Exception error)
        {
            DiagnosticBridge.Event("boot-start", "foreground_failed", error.GetType().Name);
            return Finish(startId);
        }
    }

    private void Tick()
    {
        try
        {
            if (!BootStart.StartOnBoot(this))
            {
                BootStart.RecordLiveStatus(this, "开机自启已关闭，本次自动恢复已停止。");
                Finish();
                return;
            }
            var autoScale = AutoScaleBridge.GetState(this);
            if (!autoScale.Enabled)
            {
                BootStart.RecordLiveStatus(this, "自动缩放已关闭，本次自动连接已停止。");
                Finish();
                return;
            }
            if (!autoScale.Supported)
            {
                BootStart.RecordLiveStatus(this, "当前系统或 Shizuku 版本不支持自动缩放，已停止开机等待。");
                Finish();
                return;
            }
            var backgroundRunning = BackgroundProtection.GetState(this).Running;
            var landscape = ForceLandscapeService.GetState(this);
            var otherHostRunning = backgroundRunning || landscape.Enabled || landscape.Active;
            if (otherHostRunning)
            {
                if (takeoverGraceTicks > 0)
                {
                    takeoverGraceTicks--;
                    Schedule();
                    return;
                }
                BootStart.RecordLiveStatus(this, "保持后台或横屏服务正在承载自动缩放连接。");
                Finish();
                return;
            }
            if (!autoScale.ShizukuRunning || !autoScale.PermissionGranted)
            {
                retryAttempt = 0;
                nextRetryAt = 0;
            }
            var now = SystemClock.ElapsedRealtime();
            var terminalError = autoScale.ShizukuRunning && autoScale.PermissionGranted
                && !autoScale.Connected && !string.IsNullOrWhiteSpace(autoScale.Error);
            if (terminalError && retryAttempt < RetryDelaysMilliseconds.Length)
            {
                if (nextRetryAt == 0) nextRetryAt = now + RetryDelaysMilliseconds[retryAttempt];
                else if (now >= nextRetryAt)
                {
                    AutoScaleBridge.RetryConnection(this);
                    retryAttempt++;
                    nextRetryAt = 0;
                    DiagnosticBridge.Event("boot-start", "autoscale_retry", retryAttempt.ToString());
                }
            }
            if (autoScale.Connected)
            {
                retryAttempt = 0;
                nextRetryAt = 0;
            }
            var runtimeDetail = Shorten(string.IsNullOrWhiteSpace(autoScale.Error) ? autoScale.Status : autoScale.Error);
            var text = !autoScale.ShizukuInstalled ? "等待安装 Shizuku。"
                : !autoScale.ShizukuRunning ? "等待 Shizuku 启动，随后自动重连。"
                : !autoScale.PermissionGranted ? "等待重新授权 Shizuku。"
                : !autoScale.Connected && !string.IsNullOrWhiteSpace(autoScale.Error)
                    ? retryAttempt < RetryDelaysMilliseconds.Length
                        ? "自动重连失败，正在按退避间隔重试。" + runtimeDetail
                        : "自动重连已暂停，请打开工具箱检查 Shizuku。" + runtimeDetail
                : !autoScale.Connected ? "正在自动重连 Shizuku。"
                : string.IsNullOrWhiteSpace(autoScale.Error) ? "自动缩放已在后台保持 Shizuku 连接。"
                : "Shizuku 已连接；自动缩放提示：" + runtimeDetail;
            Publish(text);
            Schedule();
        }
        catch (Exception error)
        {
            DiagnosticBridge.Event("boot-start", "host_tick_failed", error.GetType().Name);
            Schedule();
        }
    }

    private void Schedule()
    {
        if (handler is null || tick is null) return;
        handler.RemoveCallbacks(tick);
        handler.PostDelayed(tick, 2000);
    }

    private void Publish(string text)
    {
        if (text != lastNotificationText)
        {
            var manager = (NotificationManager)GetSystemService(NotificationService)!;
            manager.Notify(NotificationId, CreateNotification(text));
            lastNotificationText = text;
        }
        if (text != lastLiveStatus)
        {
            if (BootStart.RecordLiveStatus(this, text)) lastLiveStatus = text;
        }
    }

    private static string Shorten(string? value)
    {
        if (string.IsNullOrWhiteSpace(value)) return "";
        var text = value.Trim();
        return text.Length <= 100 ? " " + text : " " + text[..100] + "…";
    }

    private void CreateChannel()
    {
        using var channel = new NotificationChannel(ChannelId, "开机自动恢复", NotificationImportance.Low)
            { Description = "开机后恢复功能，并等待 Shizuku 自动重连" };
        ((NotificationManager)GetSystemService(NotificationService)!).CreateNotificationChannel(channel);
    }

    private Notification CreateNotification(string text)
    {
        var open = new Intent(this, typeof(MainActivity)).AddFlags(ActivityFlags.SingleTop | ActivityFlags.ClearTop);
        var openPending = PendingIntent.GetActivity(this, NotificationId, open,
            PendingIntentFlags.Immutable | PendingIntentFlags.UpdateCurrent)!;
        var stopPending = PendingIntent.GetService(this, NotificationId + 1,
            new Intent(this, typeof(BootRestoreService)).SetAction(StopAction),
            PendingIntentFlags.Immutable | PendingIntentFlags.UpdateCurrent)!;
        var builder = new Notification.Builder(this, ChannelId).SetSmallIcon(Resource.Drawable.ic_boot_start)
            .SetContentTitle("深蓝工具箱已开机自启")!
            .SetContentText(text)!
            .SetContentIntent(openPending)!.SetOngoing(true)!.SetCategory(Notification.CategoryService)!
            .AddAction(new Notification.Action.Builder(null, "停止本次等待", stopPending).Build())!;
        var shizuku = PackageManager?.GetLaunchIntentForPackage("moe.shizuku.privileged.api")?
            .AddFlags(ActivityFlags.NewTask | ActivityFlags.ClearTop);
        if (shizuku is not null)
        {
            var shizukuPending = PendingIntent.GetActivity(this, NotificationId + 2, shizuku,
                PendingIntentFlags.Immutable | PendingIntentFlags.UpdateCurrent);
            if (shizukuPending is not null)
                builder.AddAction(new Notification.Action.Builder(null, "打开 Shizuku", shizukuPending).Build());
        }
        return builder.Build();
    }

    private StartCommandResult Finish(int? startId = null)
    {
        if (handler is not null && tick is not null) handler.RemoveCallbacks(tick);
        Running = false;
        StopForeground(StopForegroundFlags.Remove);
        if (startId.HasValue) StopSelfResult(startId.Value); else StopSelf();
        return StartCommandResult.NotSticky;
    }

    public override void OnDestroy()
    {
        Running = false;
        if (handler is not null && tick is not null) handler.RemoveCallbacks(tick);
        handler?.Dispose();
        tick?.Dispose();
        base.OnDestroy();
    }

    public override IBinder? OnBind(Intent? intent) => null;
}
