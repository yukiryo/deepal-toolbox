namespace Deepal.Toolbox.Android.Modules;

internal enum LandscapeMonitorFailure { None, OverlayRequired, UsageRequired, TargetRequired, ForegroundUnavailable, WindowOperationFailed }

internal sealed class LandscapeMonitor(LandscapeLockController controller)
{
    private LandscapeScope scope;
    private string? target;
    private bool cleanupPending = controller.Active && controller.Failure != LandscapeFailure.None;
    private LandscapeMonitorFailure afterCleanup;

    public bool Enabled { get; private set; }
    public bool Active => controller.Active;
    public LandscapeMonitorFailure Failure { get; private set; }

    public void Start(LandscapeScope scope, string? target, bool overlayGranted, bool usageGranted)
    {
        var replacing = cleanupPending || scope == LandscapeScope.SelectedApp || (Enabled && this.scope != scope);
        Enabled = false;
        this.scope = scope;
        this.target = target;
        var prerequisite = !overlayGranted ? LandscapeMonitorFailure.OverlayRequired :
            scope == LandscapeScope.SelectedApp && string.IsNullOrWhiteSpace(target) ? LandscapeMonitorFailure.TargetRequired :
            scope == LandscapeScope.SelectedApp && !usageGranted ? LandscapeMonitorFailure.UsageRequired :
            LandscapeMonitorFailure.None;
        if (prerequisite != LandscapeMonitorFailure.None)
        {
            Withdraw(prerequisite);
            return;
        }
        if (replacing)
        {
            Withdraw(LandscapeMonitorFailure.None);
            if (Active) return;
        }
        Enabled = true;
        Failure = LandscapeMonitorFailure.None;
        if (scope == LandscapeScope.Global) Apply();
    }

    public void Update(string? foreground, bool screenUsable, bool overlayGranted, bool usageGranted, bool querySucceeded = true)
    {
        if (!Enabled)
        {
            if (cleanupPending || Active) Withdraw(afterCleanup);
            return;
        }
        if (!overlayGranted || (scope == LandscapeScope.SelectedApp && !usageGranted))
        {
            Enabled = false;
            Withdraw(!overlayGranted ? LandscapeMonitorFailure.OverlayRequired : LandscapeMonitorFailure.UsageRequired);
            return;
        }
        if (cleanupPending)
        {
            Withdraw(afterCleanup);
            if (Active) return;
        }

        var selected = scope == LandscapeScope.SelectedApp;
        if (!screenUsable || (selected && (!querySucceeded || !string.Equals(target, foreground, StringComparison.Ordinal))))
        {
            Withdraw(selected && screenUsable && !querySucceeded
                ? LandscapeMonitorFailure.ForegroundUnavailable : LandscapeMonitorFailure.None);
            return;
        }
        Apply();
    }

    public void Stop()
    {
        Enabled = false;
        Withdraw(LandscapeMonitorFailure.None);
    }

    private void Apply()
    {
        controller.Handle(LandscapeCommand.Enable, true);
        Failure = Active && controller.Failure == LandscapeFailure.None
            ? LandscapeMonitorFailure.None : LandscapeMonitorFailure.WindowOperationFailed;
        cleanupPending = Active && Failure == LandscapeMonitorFailure.WindowOperationFailed;
        afterCleanup = Failure;
    }

    private void Withdraw(LandscapeMonitorFailure outcome)
    {
        controller.Handle(LandscapeCommand.Stop, false);
        cleanupPending = Active;
        afterCleanup = outcome;
        Failure = Active ? LandscapeMonitorFailure.WindowOperationFailed : outcome;
    }
}
