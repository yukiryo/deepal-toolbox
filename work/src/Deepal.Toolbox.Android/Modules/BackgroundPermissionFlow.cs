namespace Deepal.Toolbox.Android.Modules;

internal interface IBackgroundPermissionPlatform
{
    bool NotificationGranted { get; }
    bool BatteryExempt { get; }
    void RequestNotifications();
    void RequestBatteryExemption();
}

internal sealed class BackgroundPermissionFlow(IBackgroundPermissionPlatform platform)
{
    public bool WaitingForNotification { get; private set; }

    public void Request()
    {
        if (WaitingForNotification) return;
        if (!platform.NotificationGranted)
        {
            WaitingForNotification = true;
            try { platform.RequestNotifications(); }
            catch { WaitingForNotification = false; throw; }
            return;
        }
        if (!platform.BatteryExempt) platform.RequestBatteryExemption();
    }

    public void NotificationResult()
    {
        if (!WaitingForNotification) return;
        WaitingForNotification = false;
        if (!platform.BatteryExempt) platform.RequestBatteryExemption();
    }

    public void Cancel() => WaitingForNotification = false;
}
