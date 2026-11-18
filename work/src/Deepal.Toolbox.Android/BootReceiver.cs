using Android.App;
using Android.Content;
using Android.OS;
using Deepal.Toolbox.Android.Modules;

namespace Deepal.Toolbox.Android;

[BroadcastReceiver(Name = ComponentName, Exported = true, Enabled = true, DirectBootAware = true)]
public sealed class BootReceiver : BroadcastReceiver
{
    public const string ComponentName = "dev.deepal.toolbox.BootReceiver";
    private const long RetryDelayMilliseconds = 3_000;

    public override void OnReceive(Context? context, Intent? intent)
    {
        if (context is null || !BootSignalPolicy.IsBootSignal(intent?.Action)) return;
        var appContext = context.ApplicationContext ?? context;
        var action = intent!.Action!;
        BootStart.RecordBootSignal(appContext, action);
        RequestRestore(appContext, action, retry: false);
        if (!BootStart.ShouldStartThisBoot(appContext)) return;
        try
        {
            var retryHandler = new Handler(Looper.MainLooper!);
            var retry = new Java.Lang.Runnable(() =>
            {
                RequestRestore(appContext, action, retry: true);
                retryHandler.Dispose();
            });
            retryHandler.PostDelayed(retry, RetryDelayMilliseconds);
        }
        catch (Exception error)
        {
            BootStart.RecordBootStage(appContext, "retry_schedule_failed:" + error.GetType().Name);
            if (BootStart.IsUserUnlocked(appContext))
                DiagnosticBridge.Event("boot-start", "retry_schedule_failed", error.GetType().Name);
        }
    }

    private static void RequestRestore(Context appContext, string action, bool retry)
    {
        var unlocked = BootStart.IsUserUnlocked(appContext);
        if (unlocked)
        {
            DiagnosticBridge.Initialize(appContext);
            DiagnosticBridge.Event("boot-start", retry ? "receiver_retry" : "receiver_signal", action);
        }
        if (!BootStart.ShouldStartThisBoot(appContext))
        {
            BootStart.RecordBootStage(appContext, retry ? "receiver_retry_blocked" : "receiver_blocked");
            if (unlocked) DiagnosticBridge.Event("boot-start", "receiver_blocked");
            return;
        }
        BootStart.RecordBootStage(appContext, retry ? "service_retry_requested" : "service_requested");
        try
        {
            var request = new Intent(appContext, typeof(BootRestoreService))
                .SetAction(BootRestoreService.StartAction);
            if (appContext.StartForegroundService(request) is null)
                throw new InvalidOperationException("开机恢复服务未能启动。");
            BootStart.RecordBootStage(appContext, retry ? "service_retry_start_requested" : "service_start_requested");
            if (unlocked) DiagnosticBridge.Event("boot-start", retry ? "service_retry_start_requested" : "service_start_requested");
        }
        catch (Exception error)
        {
            BootStart.RecordBootStage(appContext, "service_start_failed:" + error.GetType().Name);
            if (unlocked)
            {
                DiagnosticBridge.Initialize(appContext);
                DiagnosticBridge.Event("boot-start", "receiver_start_failed", error.GetType().Name);
            }
        }
    }
}
