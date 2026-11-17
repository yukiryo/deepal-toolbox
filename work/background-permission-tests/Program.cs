using Deepal.Toolbox.Android.Modules;

// Exercise the shipping permission sequence. Only the Android permission state
// and external permission-window launches are replaced at the system boundary.
var passed = 0;
var failed = 0;
void Check(string name, Action body)
{
    try { body(); Console.WriteLine("PASS " + name); passed++; }
    catch (Exception error) { Console.WriteLine("FAIL " + name + ": " + error.Message); failed++; }
}
void Expect(bool value, string message) { if (!value) throw new InvalidOperationException(message); }
void Events(PermissionBoundary platform, params string[] expected)
    => Expect(platform.Events.SequenceEqual(expected), "Unexpected permission launches: " + string.Join(", ", platform.Events));
void Throws(Action body)
{
    try { body(); }
    catch (InvalidOperationException) { return; }
    throw new Exception("System launch exception was swallowed.");
}

Check("missing permissions request notifications before the battery prompt", () =>
{
    var platform = new PermissionBoundary();
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    Expect(flow.WaitingForNotification, "Notification result was not awaited.");
    Events(platform, "notification");
    platform.NotificationGranted = true;
    flow.NotificationResult();
    Expect(!flow.WaitingForNotification, "Result retained notification waiting state.");
    Events(platform, "notification", "battery");
});
Check("notification denial still offers the battery exemption", () =>
{
    var platform = new PermissionBoundary();
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    flow.NotificationResult();
    Expect(!platform.NotificationGranted && !flow.WaitingForNotification, "Denied result changed permission or retained waiting.");
    Events(platform, "notification", "battery");
});
Check("granted notifications go directly to the missing battery exemption", () =>
{
    var platform = new PermissionBoundary { NotificationGranted = true };
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    Expect(!flow.WaitingForNotification, "Already granted notification awaited a callback.");
    Events(platform, "battery");
});
Check("fully granted permissions launch no window", () =>
{
    var platform = new PermissionBoundary { NotificationGranted = true, BatteryExempt = true };
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    flow.NotificationResult();
    Expect(!flow.WaitingForNotification, "Fully granted flow retained waiting state.");
    Events(platform);
});
Check("battery exemption does not suppress a missing notification request", () =>
{
    var platform = new PermissionBoundary { BatteryExempt = true };
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    Expect(flow.WaitingForNotification, "Missing notification was skipped.");
    flow.NotificationResult();
    Expect(!flow.WaitingForNotification, "Result retained waiting state.");
    Events(platform, "notification");
});
Check("repeated request while notification is pending launches nothing else", () =>
{
    var platform = new PermissionBoundary();
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    flow.Request();
    Expect(flow.WaitingForNotification, "Duplicate request cleared waiting state.");
    Events(platform, "notification");
});
Check("unsolicited notification callback cannot launch the battery window", () =>
{
    var platform = new PermissionBoundary();
    var flow = new BackgroundPermissionFlow(platform);
    flow.NotificationResult();
    Events(platform);
});
Check("duplicate notification callback launches battery only once", () =>
{
    var platform = new PermissionBoundary();
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    flow.NotificationResult();
    flow.NotificationResult();
    Expect(!flow.WaitingForNotification, "Duplicate result recreated waiting state.");
    Events(platform, "notification", "battery");
});
Check("cancel ignores the late notification result", () =>
{
    var platform = new PermissionBoundary();
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    flow.Cancel();
    flow.NotificationResult();
    Expect(!flow.WaitingForNotification, "Cancelled flow retained waiting state.");
    Events(platform, "notification");
});
Check("explicit request after cancellation can start a fresh permission sequence", () =>
{
    var platform = new PermissionBoundary();
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    flow.Cancel();
    flow.Request();
    Expect(flow.WaitingForNotification, "New explicit request was blocked by cancellation.");
    flow.NotificationResult();
    Events(platform, "notification", "notification", "battery");
});
Check("notification launch failure clears waiting and allows explicit retry", () =>
{
    var platform = new PermissionBoundary { FailNotification = true };
    var flow = new BackgroundPermissionFlow(platform);
    Throws(flow.Request);
    Expect(!flow.WaitingForNotification, "Failed launch left notification waiting.");
    platform.FailNotification = false;
    flow.Request();
    Expect(flow.WaitingForNotification, "Explicit retry did not request notifications.");
    Events(platform, "notification", "notification");
});
Check("direct battery launch failure never leaves notification waiting", () =>
{
    var platform = new PermissionBoundary { NotificationGranted = true, FailBattery = true };
    var flow = new BackgroundPermissionFlow(platform);
    Throws(flow.Request);
    Expect(!flow.WaitingForNotification, "Battery exception left notification waiting.");
    platform.FailBattery = false;
    flow.Request();
    Events(platform, "battery", "battery");
});
Check("battery failure after notification result clears waiting before the launch", () =>
{
    var platform = new PermissionBoundary { FailBattery = true };
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    Throws(flow.NotificationResult);
    Expect(!flow.WaitingForNotification, "Battery result exception retained notification waiting.");
    flow.NotificationResult();
    Events(platform, "notification", "battery");
});
Check("notification waiting is set before the platform can synchronously reenter", () =>
{
    var platform = new PermissionBoundary();
    var flow = new BackgroundPermissionFlow(platform);
    platform.OnNotification = () =>
    {
        Expect(flow.WaitingForNotification, "Waiting was set after launching the notification window.");
        flow.Request();
    };
    flow.Request();
    Events(platform, "notification");
});
Check("battery state is rechecked when the notification result arrives", () =>
{
    var platform = new PermissionBoundary();
    var flow = new BackgroundPermissionFlow(platform);
    flow.Request();
    platform.BatteryExempt = true;
    flow.NotificationResult();
    Expect(!flow.WaitingForNotification, "Result retained waiting state.");
    Events(platform, "notification");
});

Console.WriteLine($"{passed} passed, {failed} failed.");
return failed == 0 ? 0 : 1;

sealed class PermissionBoundary : IBackgroundPermissionPlatform
{
    public bool NotificationGranted { get; set; }
    public bool BatteryExempt { get; set; }
    public bool FailNotification { get; set; }
    public bool FailBattery { get; set; }
    public Action? OnNotification { get; set; }
    public List<string> Events { get; } = [];
    public void RequestNotifications()
    {
        Events.Add("notification");
        if (FailNotification) throw new InvalidOperationException("Notification window unavailable.");
        OnNotification?.Invoke();
    }
    public void RequestBatteryExemption()
    {
        Events.Add("battery");
        if (FailBattery) throw new InvalidOperationException("Battery window unavailable.");
    }
}
