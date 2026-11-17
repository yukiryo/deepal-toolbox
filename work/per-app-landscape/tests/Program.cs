using Deepal.Toolbox.Android.Modules;

// Keep the actual tracker, monitor and lock controller. Only Android's external
// window manager is replaced, including failures before/after a real attachment.
var passed = 0;
var failed = 0;
void Check(string name, Action body)
{
    try { body(); Console.WriteLine("PASS " + name); passed++; }
    catch (Exception e) { Console.WriteLine("FAIL " + name + ": " + e.Message); failed++; }
}
void Expect(bool value, string message) { if (!value) throw new InvalidOperationException(message); }
LandscapeActivityEvent Resume(long at, string package, string? activity = "Main") => new(at, 1, package, activity);
LandscapeActivityEvent Pause(long at, string package, string? activity = "Main") => new(at, 2, package, activity);
(LandscapeMonitor Monitor, WindowBoundary Window) Fixture()
{
    var window = new WindowBoundary();
    return (new LandscapeMonitor(new LandscapeLockController(window)), window);
}

Check("tracker ignores pre-session and exact-start history", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(999, "old"), Resume(1000, "old")], 1200);
    Expect(tracker.Foreground(1200) is null, "old history enabled an application");
    tracker.Observe([Resume(1100, "target")], 1200);
    Expect(tracker.Foreground(1200) == "target", "new session resume was ignored");
});
Check("tracker ignores future events without consuming them", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    var future = Resume(1400, "target");
    tracker.Observe([future], 1300);
    Expect(tracker.Foreground(1300) is null, "future resume changed the present");
    tracker.Observe([future], 1400);
    Expect(tracker.Foreground(1400) == "target", "future event was incorrectly consumed early");
});
Check("tracker reduces the whole unsorted activity batch by timestamp", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1400, "other"), Pause(1200, "target"), Resume(1100, "target")], 1500);
    Expect(tracker.Foreground(1500) == "other", "enumeration order replaced the latest foreground");
});
Check("tracker late old resume cannot overwrite a newer package", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1500, "other")], 1600);
    tracker.Observe([Resume(1200, "target")], 1700);
    Expect(tracker.Foreground(1700) == "other", "late history reactivated the target");
});
Check("tracker old activity pause does not clear a newer activity in the same package", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1100, "target", "A"), Resume(1200, "target", "B"), Pause(1300, "target", "A")], 1400);
    Expect(tracker.Foreground(4000) == "target", "old activity pause cleared the new activity");
});
Check("tracker irrelevant old activity pause does not suppress a delayed current pause", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1100, "target", "A"), Resume(1200, "target", "B"), Pause(1400, "target", "A")], 1450);
    Expect(tracker.Foreground(1450) == "target", "new activity did not become foreground");
    tracker.Observe([Pause(1300, "target", "B")], 1500);
    Expect(tracker.Foreground(2200) is null, "an unrelated pause hid the real current pause");
});
Check("tracker current component pause has a bounded reconstruction grace", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1100, "target"), Pause(1200, "target")], 1300);
    Expect(tracker.Foreground(2099) == "target", "reconstruction grace ended early");
    Expect(tracker.Foreground(2100) is null, "pause grace retained the target indefinitely");
});
Check("tracker overlapping replay cannot revive or prolong a paused component", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    var events = new[] { Resume(1100, "target"), Pause(1200, "target") };
    tracker.Observe(events, 1300);
    Expect(tracker.Foreground(1300) == "target", "initial foreground was never established");
    tracker.Observe(events, 2000);
    Expect(tracker.Foreground(2100) is null, "overlap extended or cancelled the original pause");
    tracker.Observe(events, 2400);
    Expect(tracker.Foreground(2400) is null, "replayed resume revived an expired target");
});
Check("tracker new foreign resume bypasses target pause grace", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1100, "target"), Pause(1200, "target"), Resume(1250, "other")], 1300);
    Expect(tracker.Foreground(1300) == "other", "target grace obscured another foreground package");
});
Check("tracker a fresh same-component resume ends a reconstruction pause", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1100, "target"), Pause(1200, "target"), Resume(1300, "target")], 1400);
    Expect(tracker.Foreground(6000) == "target", "fresh resumed activity inherited an old pause");
});
Check("tracker repeated distinct pause reports do not renew the original grace", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1100, "target"), Pause(1200, "target")], 1300);
    tracker.Observe([Pause(1800, "target")], 1900);
    Expect(tracker.Foreground(1900) == "target", "initial pause grace was never established");
    Expect(tracker.Foreground(2100) is null, "another pause indefinitely renewed reconstruction grace");
});
Check("tracker unrelated service and old stopped events are not new foreground evidence", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1100, "target"), Pause(1200, "target"), Resume(1300, "target"),
        new(1400, 23, "target", "Main"), new(1500, 19, "background", "Service")], 1600);
    Expect(tracker.Foreground(4000) == "target", "non-focus events invalidated a fresh resumed component");
});
Check("tracker unknown class pause is conservative rather than silently ignored", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1100, "target"), Pause(1200, "target", null)], 1300);
    Expect(tracker.Foreground(1300) == "target", "initial target was never established");
    Expect(tracker.Foreground(2100) is null, "missing activity identity left the target locked");
});
Check("tracker Forget rejects processed overlap but accepts a new resume", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    var old = Resume(1100, "target");
    tracker.Observe([old], 1200);
    tracker.Forget();
    tracker.Observe([old, Resume(1150, "target")], 1300);
    Expect(tracker.Foreground(1300) is null, "old or delayed pre-forget history revived the target");
    tracker.Observe([Resume(1400, "target")], 1500);
    Expect(tracker.Foreground(1500) == "target", "fresh post-forget resume did not restore detection");
});
Check("tracker backward clock read clears old foreground immediately", () =>
{
    var tracker = new LandscapeForegroundTracker(2000);
    tracker.Observe([Resume(2500, "target")], 3000);
    Expect(tracker.Foreground(500) is null, "clock rollback retained old foreground");
    tracker.Observe([Resume(600, "other")], 700);
    Expect(tracker.Foreground(700) == "other", "tracker could not recover in the new clock epoch");
});
Check("tracker backward observation cannot revive old processed future history later", () =>
{
    var tracker = new LandscapeForegroundTracker(2000);
    var old = Resume(2500, "target");
    tracker.Observe([old], 3000);
    tracker.Observe([old], 500);
    tracker.Observe([Resume(600, "other")], 700);
    tracker.Observe([old], 2600);
    Expect(tracker.Foreground(2600) == "other", "clock epoch replay restored old target evidence");
});
Check("tracker ignores malformed package names without losing known foreground", () =>
{
    var tracker = new LandscapeForegroundTracker(1000);
    tracker.Observe([Resume(1100, "target"), Resume(1200, " ")], 1300);
    Expect(tracker.Foreground(1300) == "target", "empty package was treated as a foreground app");
});

Check("selected start monitors without immediately rotating the toolbox", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    Expect(monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.None && window.Adds == 0,
        "selected start globally attached instead of waiting for the target");
});
Check("selected successful empty query is normal initial waiting", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update(null, true, true, true, true);
    Expect(monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.None && window.Adds == 0,
        "successful empty query was reported as a foreground error");
});
Check("global mode starts without usage access and ignores foreground query failures", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.Global, null, true, false);
    monitor.Update(null, true, true, false, false);
    Expect(monitor.Enabled && monitor.Active && monitor.Failure == LandscapeMonitorFailure.None && window.Adds == 1,
        "global mode depended on usage access or foreground history");
});
Check("global repeated explicit start keeps one owned window", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.Global, null, true, false);
    monitor.Start(LandscapeScope.Global, null, true, false);
    Expect(monitor.Active && window.Adds == 1 && window.Removes == 0, "repeat start unnecessarily replaced its window");
});
Check("start rejects missing overlay authorization", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.Global, null, false, false);
    Expect(!monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.OverlayRequired && window.Adds == 0,
        "missing overlay authorization was not an explicit failure");
});
Check("selected start rejects missing usage access", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, false);
    Expect(!monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.UsageRequired && window.Adds == 0,
        "selected mode ran without usage access");
});
Check("selected start rejects an empty target", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, " ", true, true);
    Expect(!monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.TargetRequired && window.Adds == 0,
        "selected mode enabled without a target");
});
Check("selected matching foreground attaches and another package releases but keeps monitoring", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    Expect(monitor.Enabled && monitor.Active, "target did not rotate");
    monitor.Update("other", true, true, true);
    Expect(monitor.Enabled && !monitor.Active && window.Removes == 1, "leaving target stopped monitoring or kept its overlay");
    monitor.Update("target", true, true, true);
    Expect(monitor.Enabled && monitor.Active && window.Adds == 2, "returning target did not resume rotation");
});
Check("selected unknown foreground releases rather than keeping a cached target", () =>
{
    var (monitor, _) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    monitor.Update(null, true, true, true);
    Expect(monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.None,
        "successful unknown foreground kept the overlay or incorrectly reported a query failure");
});
Check("selected foreground matching is an exact package identity", () =>
{
    var (monitor, _) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "com.Target", true, true);
    monitor.Update("com.target", true, true, true);
    Expect(monitor.Enabled && !monitor.Active, "case-insensitive package comparison rotated another identity");
});
Check("selected locked screen releases and can resume after a new target observation", () =>
{
    var (monitor, _) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    monitor.Update("target", false, true, true);
    Expect(monitor.Enabled && !monitor.Active, "locked screen retained overlay");
    monitor.Update("target", true, true, true);
    Expect(monitor.Enabled && monitor.Active, "monitor could not resume after unlocking");
});
Check("selected query failure releases even if the caller still supplies the cached target", () =>
{
    var (monitor, _) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    monitor.Update("target", true, true, true, false);
    Expect(monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.ForegroundUnavailable,
        "failed query kept applying cached foreground");
    monitor.Update("target", true, true, true);
    Expect(monitor.Active && monitor.Failure == LandscapeMonitorFailure.None, "successful query could not recover");
});
Check("overlay revocation releases and disables monitoring until another explicit start", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    monitor.Update("target", true, false, true);
    Expect(!monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.OverlayRequired,
        "overlay revocation retained the session");
    monitor.Update("target", true, true, true);
    Expect(!monitor.Enabled && !monitor.Active && window.Adds == 1, "grant returning silently restarted rotation");
});
Check("usage revocation releases and disables selected monitoring", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    monitor.Update("target", true, true, false);
    Expect(!monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.UsageRequired,
        "usage revocation retained selected monitoring");
    monitor.Update("target", true, true, true);
    Expect(!monitor.Active && window.Adds == 1, "usage authorization returning silently restarted rotation");
});
Check("stop is idempotent and late updates cannot restart a stopped session", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    monitor.Stop();
    monitor.Stop();
    monitor.Update("target", true, true, true);
    Expect(!monitor.Enabled && !monitor.Active && window.Adds == 1 && window.Removes == 1,
        "late work reactivated a stopped session or duplicated removal");
});
Check("stop detach failure stays truthful and late update retries cleanup without reattaching", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    window.RemoveThrows = true;
    monitor.Stop();
    Expect(!monitor.Enabled && monitor.Active && monitor.Failure == LandscapeMonitorFailure.WindowOperationFailed,
        "failed stop claimed there was no remaining window");
    window.RemoveThrows = false;
    monitor.Update("target", true, true, true);
    Expect(!monitor.Enabled && !monitor.Active && window.Adds == 1 && monitor.Failure == LandscapeMonitorFailure.None,
        "cleanup retry re-enabled a stopped target");
});
Check("failed leave cannot be treated as a fresh valid window when the target returns", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    window.RemoveThrows = true;
    monitor.Update("other", true, true, true);
    monitor.Update("target", true, true, true);
    Expect(monitor.Enabled && monitor.Active && monitor.Failure == LandscapeMonitorFailure.WindowOperationFailed && window.Adds == 1,
        "failed cleanup was silently adopted as a new successful enable");
    window.RemoveThrows = false;
    monitor.Update("other", true, true, true);
    Expect(monitor.Enabled && !monitor.Active, "leaving target could not complete pending cleanup");
});
Check("permission failure prioritizes a remaining window then reports the original missing permission", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    window.RemoveThrows = true;
    monitor.Update("target", true, true, false);
    Expect(!monitor.Enabled && monitor.Active && monitor.Failure == LandscapeMonitorFailure.WindowOperationFailed,
        "revocation hid its remaining overlay");
    window.RemoveThrows = false;
    monitor.Update("target", true, true, true);
    Expect(!monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.UsageRequired && window.Adds == 1,
        "cleanup lost the permission failure or restarted the disabled session");
});
Check("attachment failure is explicit and a still-enabled session can recover", () =>
{
    var (monitor, window) = Fixture();
    window.AddThrows = true;
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    Expect(monitor.Enabled && !monitor.Active && monitor.Failure == LandscapeMonitorFailure.WindowOperationFailed,
        "window rejection was reported successful");
    window.AddThrows = false;
    monitor.Update("target", true, true, true);
    Expect(monitor.Active && monitor.Failure == LandscapeMonitorFailure.None, "recoverable window failure stayed permanently broken");
});
Check("partial attach failure remains a cleanup problem before any new attach", () =>
{
    var (monitor, window) = Fixture();
    window.AddThrowsAfterAttach = true;
    window.RemoveThrows = true;
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    monitor.Update("target", true, true, true);
    Expect(monitor.Active && monitor.Failure == LandscapeMonitorFailure.WindowOperationFailed, "partial attachment was hidden");
    monitor.Update("target", true, true, true);
    Expect(window.Adds == 1 && monitor.Failure == LandscapeMonitorFailure.WindowOperationFailed,
        "pending partial attachment was accepted or another window was added");
    window.AddThrowsAfterAttach = false;
    window.RemoveThrows = false;
    monitor.Update("target", true, true, true);
    Expect(monitor.Active && monitor.Failure == LandscapeMonitorFailure.None && window.Adds == 2,
        "completed cleanup could not create the valid target window");
});
Check("changing the selected target first releases the previous overlay and waits", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.SelectedApp, "first", true, true);
    monitor.Update("first", true, true, true);
    monitor.Start(LandscapeScope.SelectedApp, "second", true, true);
    Expect(monitor.Enabled && !monitor.Active && window.Removes == 1, "target change carried the old global overlay into waiting");
    monitor.Update("first", true, true, true);
    Expect(!monitor.Active, "old target still matched the new selection");
    monitor.Update("second", true, true, true);
    Expect(monitor.Active && window.Adds == 2, "new selected target could not activate");
});
Check("changing mode cannot bypass failed cleanup", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.Global, null, true, false);
    window.RemoveThrows = true;
    monitor.Start(LandscapeScope.SelectedApp, "target", true, true);
    Expect(!monitor.Enabled && monitor.Active && monitor.Failure == LandscapeMonitorFailure.WindowOperationFailed,
        "mode change silently adopted an uncleared global window");
    window.RemoveThrows = false;
    monitor.Stop();
    Expect(!monitor.Active && window.Adds == 1, "mode-change failure could not be explicitly stopped");
});
Check("global screen gate releases without acquiring a usage dependency", () =>
{
    var (monitor, window) = Fixture();
    monitor.Start(LandscapeScope.Global, null, true, false);
    monitor.Update(null, false, true, false, false);
    Expect(monitor.Enabled && !monitor.Active, "screen-off global overlay was retained");
    monitor.Update(null, true, true, false, false);
    Expect(monitor.Active && window.Adds == 2, "global screen return incorrectly required usage access");
});

Console.WriteLine($"{passed}/{passed + failed} passed");
return failed == 0 ? 0 : 1;

sealed class WindowBoundary : ILandscapeOverlay
{
    public bool IsAttached { get; private set; }
    public int Adds { get; private set; }
    public int Removes { get; private set; }
    public bool AddThrows, AddThrowsAfterAttach, RemoveThrows;
    public void Attach()
    {
        Adds++;
        if (AddThrows) throw new InvalidOperationException("window manager rejected attachment");
        IsAttached = true;
        if (AddThrowsAfterAttach) throw new InvalidOperationException("window manager failed after attachment");
    }
    public void Detach()
    {
        Removes++;
        if (RemoveThrows) throw new InvalidOperationException("window manager rejected removal");
        IsAttached = false;
    }
}
