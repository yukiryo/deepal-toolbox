using Android.App;
using Android.Content;
using Deepal.Toolbox.Android.Modules;

namespace Deepal.Toolbox.Android;

[BroadcastReceiver(Name = ComponentName, Exported = false, Enabled = true)]
public sealed class BootReceiver : BroadcastReceiver
{
    public const string ComponentName = "dev.deepal.toolbox.BootReceiver";

    public override void OnReceive(Context? context, Intent? intent)
    {
        if (context is null || intent?.Action != Intent.ActionBootCompleted) return;
        var appContext = context.ApplicationContext ?? context;
        if (!BootStart.ShouldStartThisBoot(appContext)) return;
        try
        {
            var request = new Intent(appContext, typeof(BootRestoreService))
                .SetAction(BootRestoreService.StartAction);
            if (appContext.StartForegroundService(request) is null)
                throw new InvalidOperationException("开机恢复服务未能启动。");
        }
        catch (Exception error)
        {
            DiagnosticBridge.Initialize(appContext);
            DiagnosticBridge.Event("boot-start", "receiver_start_failed", error.GetType().Name);
        }
    }
}
