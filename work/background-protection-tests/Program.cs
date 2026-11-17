using Deepal.Toolbox.Android.Modules;

// Exercise the shipping controller. Only Android preferences, service requests
// and the recent-task boundary are replaced; no lifecycle policy is faked.
var passed = 0;
var failed = 0;
void Check(string name, Action body)
{
    try { body(); Console.WriteLine("PASS " + name); passed++; }
    catch (Exception error) { Console.WriteLine("FAIL " + name + ": " + error.Message); failed++; }
}
void Expect(bool value, string message) { if (!value) throw new InvalidOperationException(message); }
void Events(PlatformBoundary platform, params string[] expected)
    => Expect(platform.Events.SequenceEqual(expected), "Unexpected effects: " + string.Join(", ", platform.Events));

Check("enabling persists before requesting service and leaves pending task visible", () =>
{
    var platform = new PlatformBoundary();
    var controller = new BackgroundProtectionController(platform);
    Expect(controller.SetEnabled(true), "enable request was rejected");
    Expect(controller.Enabled && !controller.Running && !platform.Hidden, "pending startup hid the task or lost preference");
    Expect(controller.Error is null, "successful request reported an error");
    Events(platform, "save:True", "start");
});
Check("saving enable failure causes no start or task changes", () =>
{
    var platform = new PlatformBoundary { FailSaveCalls = [1] };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(true) && !controller.Enabled, "failed save was accepted");
    Expect(!string.IsNullOrWhiteSpace(controller.Error), "save failure was hidden");
    Events(platform, "save:True");
});
Check("saving disable failure keeps the running service and task untouched", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Running = true, Hidden = true, FailSaveCalls = [1] };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(false), "failed disable save was accepted");
    Expect(controller.Enabled && controller.Running && platform.Hidden, "failed save changed the live protection");
    Expect(!string.IsNullOrWhiteSpace(controller.Error), "disable save failure was hidden");
    Events(platform, "save:False");
});
Check("startup failure rolls back a previously disabled preference without hiding", () =>
{
    var platform = new PlatformBoundary { FailStart = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(true) && !controller.Enabled, "startup failure kept protection enabled");
    Expect(!platform.Hidden && !string.IsNullOrWhiteSpace(controller.Error), "startup failure hid the card or error");
    Events(platform, "save:True", "start", "save:False");
});
Check("startup failure restores the original enabled preference", () =>
{
    var platform = new PlatformBoundary { Enabled = true, FailStart = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(true) && controller.Enabled, "rollback replaced the original preference");
    Events(platform, "save:True", "start", "save:True");
});
Check("startup rollback failure is separately reported", () =>
{
    var normal = new BackgroundProtectionController(new PlatformBoundary { FailStart = true });
    normal.SetEnabled(true);
    var platform = new PlatformBoundary { FailStart = true, FailSaveCalls = [2] };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(true), "rollback failure was accepted");
    Expect(!string.IsNullOrWhiteSpace(controller.Error) && controller.Error != normal.Error, "rollback failure was omitted");
    Expect(!platform.Hidden, "failed startup hid the task");
    Events(platform, "save:True", "start", "save:False");
});
Check("service confirmation hides only the enabled task", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Running = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(controller.ServiceStarted(), "authorized service was rejected");
    Expect(platform.Hidden && controller.Error is null, "confirmed task was not hidden");
    Events(platform, "hide:True");
});
Check("late service confirmation after disable never hides or reenables", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Running = true, Hidden = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(controller.SetEnabled(false), "disable failed");
    platform.Events.Clear();
    Expect(!controller.ServiceStarted(), "late service startup was authorized");
    Expect(!controller.Enabled && !platform.Hidden, "late startup revived the disabled protection");
    Events(platform);
});
Check("unrequested service startup cannot grant its own preference", () =>
{
    var platform = new PlatformBoundary { Running = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.ServiceStarted() && !controller.Enabled && !platform.Hidden, "service enabled itself");
    Events(platform);
});
Check("hiding failure keeps an authorized foreground service accepted", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Running = true, FailHide = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(controller.ServiceStarted(), "task visibility failure rejected background protection");
    Expect(!platform.Hidden && controller.Enabled && controller.Running, "visibility failure changed service policy");
    Expect(!string.IsNullOrWhiteSpace(controller.Error), "hidden-card failure was omitted");
    Events(platform, "hide:True");
});
Check("disabling clears preference before restoring the card and stopping", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Running = true, Hidden = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(controller.SetEnabled(false), "disable failed");
    Expect(!controller.Enabled && !platform.Hidden, "disable retained preference or hidden card");
    Events(platform, "save:False", "hide:False", "stop");
});
Check("card restoration failure still stops and keeps restart disabled", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Running = true, Hidden = true, FailShow = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(false), "card restoration failure was reported as complete");
    Expect(!controller.Enabled && !string.IsNullOrWhiteSpace(controller.Error), "failure retained restart permission");
    Events(platform, "save:False", "hide:False", "stop");
});
Check("stop failure does not restore an enabled preference", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Running = true, Hidden = true, FailStop = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(false), "stop failure was reported as complete");
    Expect(!controller.Enabled && !platform.Hidden && !string.IsNullOrWhiteSpace(controller.Error), "stop failure reenabled restart");
    Events(platform, "save:False", "hide:False", "stop");
});
Check("combined show and stop failure reports both without reenabling", () =>
{
    var single = new BackgroundProtectionController(new PlatformBoundary { Enabled = true, FailShow = true });
    single.SetEnabled(false);
    var platform = new PlatformBoundary { Enabled = true, Running = true, Hidden = true, FailShow = true, FailStop = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(false) && !controller.Enabled, "combined failure revived protection");
    Expect(!string.IsNullOrWhiteSpace(controller.Error) && controller.Error != single.Error, "stop failure was lost after show failure");
    Events(platform, "save:False", "hide:False", "stop");
});
Check("rebuilt task hides when saved permission and live service match", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Running = true };
    var controller = new BackgroundProtectionController(platform);
    controller.ReconcileTask();
    Expect(platform.Hidden, "rebuilt task lost hidden state");
    Events(platform, "hide:True");
});
Check("rebuilt task stays visible while enabled service is absent", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Hidden = true };
    var controller = new BackgroundProtectionController(platform);
    controller.ReconcileTask();
    Expect(!platform.Hidden, "saved preference hid an unprotected task");
    Events(platform, "hide:False");
});
Check("rebuilt task stays visible when a late service is no longer permitted", () =>
{
    var platform = new PlatformBoundary { Running = true, Hidden = true };
    var controller = new BackgroundProtectionController(platform);
    controller.ReconcileTask();
    Expect(!platform.Hidden, "late service hid a disabled task");
    Events(platform, "hide:False");
});
Check("reconciliation reads live state instead of cached construction state", () =>
{
    var platform = new PlatformBoundary();
    var controller = new BackgroundProtectionController(platform);
    platform.Enabled = true;
    platform.Running = true;
    controller.ReconcileTask();
    Expect(controller.Enabled && controller.Running && platform.Hidden, "external service state was cached");
    platform.Running = false;
    controller.ReconcileTask();
    Expect(!controller.Running && !platform.Hidden, "lost service left the task hidden");
    Events(platform, "hide:True", "hide:False");
});
Check("reconciliation records task visibility failures without changing preference", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Running = true, FailHide = true };
    var controller = new BackgroundProtectionController(platform);
    controller.ReconcileTask();
    Expect(controller.Enabled && controller.Running && !string.IsNullOrWhiteSpace(controller.Error), "task failure changed protection state or was hidden");
    Events(platform, "hide:True");
});
Check("unexpected service stop restores the card and reports interruption", () =>
{
    var platform = new PlatformBoundary { Enabled = true, Hidden = true };
    var controller = new BackgroundProtectionController(platform);
    controller.ServiceStopped();
    Expect(!platform.Hidden && controller.Enabled, "unexpected stop hid the task or changed restart preference");
    Expect(!string.IsNullOrWhiteSpace(controller.Error), "unexpected stop was not visible");
    Events(platform, "hide:False");
});
Check("requested service stop restores the card without an interruption error", () =>
{
    var platform = new PlatformBoundary { Hidden = true };
    var controller = new BackgroundProtectionController(platform);
    controller.ServiceStopped();
    Expect(!platform.Hidden && controller.Error is null && !controller.Enabled, "requested stop was treated as interruption");
    Events(platform, "hide:False");
});
Check("service stop show failure is reported while restart policy remains unchanged", () =>
{
    var platform = new PlatformBoundary { Hidden = true, FailShow = true };
    var controller = new BackgroundProtectionController(platform);
    controller.ServiceStopped();
    Expect(!controller.Enabled && !string.IsNullOrWhiteSpace(controller.Error), "show failure granted restart or was lost");
    Events(platform, "hide:False");
});
Check("successful retry replaces an earlier operational error", () =>
{
    var platform = new PlatformBoundary { FailStart = true };
    var controller = new BackgroundProtectionController(platform);
    controller.SetEnabled(true);
    platform.FailStart = false;
    Expect(controller.SetEnabled(true) && controller.Error is null, "successful retry retained an obsolete failure");
    Expect(controller.Enabled && !platform.Hidden, "retry hid the task before service confirmation");
});

Check("rejected mutating enable commit cannot authorize a late service or hide its task", () =>
{
    var store = new MutatingPreferenceStore(false) { WriteSucceeds = false };
    var platform = new PreferencePlatform(store);
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(true), "failed commit was accepted");
    Expect(store.Read(), "fixture did not reproduce SharedPreferences memory mutation");
    Expect(!controller.Enabled && !controller.ServiceStarted(), "failed commit granted permission to a late service");
    controller.ReconcileTask();
    Expect(!platform.Hidden && platform.Starts == 0 && platform.Stops == 0, "rejected preference caused service or task effects");
});
Check("rejected mutating disable commit retains running protection and hidden task", () =>
{
    var store = new MutatingPreferenceStore(true) { WriteSucceeds = false };
    var platform = new PreferencePlatform(store) { Running = true, Hidden = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(false), "failed disable commit was accepted");
    Expect(!store.Read(), "fixture did not mutate the underlying read before rejection");
    Expect(controller.Enabled && controller.Running && platform.Hidden, "failed disable replaced confirmed live protection");
    Expect(platform.Starts == 0 && platform.Stops == 0 && platform.VisibilityChanges == 0, "failed disable caused lifecycle effects");
    controller.ReconcileTask();
    Expect(platform.Hidden, "rebuilding a task trusted an unconfirmed false value");
});
Check("throwing mutating enable write cannot authorize protection", () =>
{
    var store = new MutatingPreferenceStore(false) { ThrowAfterMutation = true };
    var platform = new PreferencePlatform(store);
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(true), "throwing save was accepted");
    Expect(store.Read() && !controller.Enabled, "write exception replaced the confirmed preference");
    Expect(!controller.ServiceStarted() && !platform.Hidden && platform.Starts == 0, "write exception authorized a service");
    Expect(!string.IsNullOrWhiteSpace(controller.Error), "write exception was not reported");
});
Check("throwing mutating disable write cannot stop confirmed protection", () =>
{
    var store = new MutatingPreferenceStore(true) { ThrowAfterMutation = true };
    var platform = new PreferencePlatform(store) { Running = true, Hidden = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(false), "throwing disable was accepted");
    Expect(!store.Read() && controller.Enabled, "write exception replaced the confirmed enabled value");
    Expect(controller.Running && platform.Hidden && platform.Stops == 0 && platform.VisibilityChanges == 0, "throwing disable disrupted protection");
});
Check("successful enable retry advances confirmed preference then waits for service confirmation", () =>
{
    var store = new MutatingPreferenceStore(false) { WriteSucceeds = false };
    var platform = new PreferencePlatform(store);
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(true) && !controller.Enabled, "rejected first commit changed confirmed preference");
    store.WriteSucceeds = true;
    Expect(controller.SetEnabled(true) && controller.Enabled, "successful retry did not confirm enable");
    Expect(platform.Starts == 1 && !platform.Hidden && controller.Error is null, "retry hid before a service was confirmed");
    platform.Running = true;
    Expect(controller.ServiceStarted() && platform.Hidden, "confirmed retry did not hide the protected task");
    platform.Running = false;
    controller.ReconcileTask();
    Expect(!platform.Hidden, "reconciliation retained a hidden task after protection ended");
});
Check("successful disable retry changes confirmed preference and rejects late restart", () =>
{
    var store = new MutatingPreferenceStore(true) { WriteSucceeds = false };
    var platform = new PreferencePlatform(store) { Running = true, Hidden = true };
    var controller = new BackgroundProtectionController(platform);
    Expect(!controller.SetEnabled(false) && controller.Enabled, "rejected first disable lost confirmed state");
    store.WriteSucceeds = true;
    Expect(controller.SetEnabled(false) && !controller.Enabled, "successful retry did not confirm disable");
    Expect(platform.Stops == 1 && !platform.Hidden && controller.Error is null, "successful disable did not release protection");
    Expect(!controller.ServiceStarted(), "late startup ignored the confirmed disable");
    controller.ReconcileTask();
    Expect(!platform.Hidden && platform.Starts == 0, "late running state reactivated a disabled task");
});

Console.WriteLine($"Background protection controller: {passed}/{passed + failed} passed.");
Environment.ExitCode = failed == 0 ? 0 : 1;

sealed class PlatformBoundary : IBackgroundProtectionPlatform
{
    public bool Enabled { get; set; }
    public bool Running { get; set; }
    public bool Hidden { get; set; }
    public HashSet<int> FailSaveCalls { get; init; } = [];
    public bool FailStart { get; set; }
    public bool FailStop { get; init; }
    public bool FailHide { get; init; }
    public bool FailShow { get; init; }
    public List<string> Events { get; } = [];
    private int saveCalls;

    public void SaveEnabled(bool enabled)
    {
        Events.Add("save:" + enabled);
        if (FailSaveCalls.Contains(++saveCalls)) throw new IOException("preference boundary failure");
        Enabled = enabled;
    }
    public void RequestStart()
    {
        Events.Add("start");
        if (FailStart) throw new InvalidOperationException("service start boundary failure");
    }
    public void RequestStop()
    {
        Events.Add("stop");
        if (FailStop) throw new InvalidOperationException("service stop boundary failure");
    }
    public void SetTaskHidden(bool hidden)
    {
        Events.Add("hide:" + hidden);
        if (hidden ? FailHide : FailShow) throw new InvalidOperationException("task boundary failure");
        Hidden = hidden;
    }
}

// SharedPreferences commits alter their process-local memory before disk
// completion. This store reproduces that external behavior, including a throw
// after mutation; the actual preference and controller enforce the policy.
sealed class MutatingPreferenceStore(bool initial) : IBackgroundPreferenceStore
{
    private bool current = initial;
    public bool WriteSucceeds { get; set; } = true;
    public bool ThrowAfterMutation { get; init; }
    public bool Read() => current;
    public bool Write(bool enabled)
    {
        current = enabled;
        if (ThrowAfterMutation) throw new IOException("disk write interrupted after memory mutation");
        return WriteSucceeds;
    }
}

sealed class PreferencePlatform(IBackgroundPreferenceStore store) : IBackgroundProtectionPlatform
{
    private readonly BackgroundProtectionPreference preference = new(store);
    public bool Enabled => preference.Value;
    public bool Running { get; set; }
    public bool Hidden { get; set; }
    public int Starts { get; private set; }
    public int Stops { get; private set; }
    public int VisibilityChanges { get; private set; }
    public void SaveEnabled(bool enabled) => preference.Save(enabled);
    public void RequestStart() => Starts++;
    public void RequestStop() => Stops++;
    public void SetTaskHidden(bool hidden) { VisibilityChanges++; Hidden = hidden; }
}
