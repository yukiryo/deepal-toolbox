using Deepal.Toolbox.Android.Modules;

var passed = 0;
var failed = 0;

void Check(string name, Action body)
{
    try
    {
        body();
        Console.WriteLine("PASS " + name);
        passed++;
    }
    catch (Exception error)
    {
        Console.WriteLine("FAIL " + name + ": " + error.Message);
        failed++;
    }
}

void Expect(bool value, string message)
{
    if (!value) throw new InvalidOperationException(message);
}

T ExpectThrown<T>(Action action, string message) where T : Exception
{
    try
    {
        action();
    }
    catch (T error)
    {
        return error;
    }

    throw new InvalidOperationException(message);
}

Check("missing desired key uses the caller fallback without inventing persisted state", () =>
{
    var store = new IntentStore(null);
    var desired = new BootAutoScaleDesired(store);

    Expect(!desired.Load(false), "missing key did not use false fallback");
    Expect(desired.Load(true), "missing key did not use true fallback");
    Expect(store.HasValueCalls == 1, "the desired state did not check tri-state exactly once");
    Expect(store.ReadCalls == 0, "missing key attempted to read a fabricated value");
});

Check("explicit true survives a disabled runtime state", () =>
{
    var desired = new BootAutoScaleDesired(new IntentStore(true));
    var confirm = desired.Load(false);

    Expect(confirm, "disabled runtime overrode the explicit true intent");
    Expect(
        new BootAutoScaleDesiredDecision(confirm, RulesNonEmpty: true, RuntimeEnabled: false).ShouldReassert,
        "explicit true did not request reassert while runtime was disabled");
});

Check("explicit false overrides a nonempty rule set", () =>
{
    var desired = new BootAutoScaleDesired(new IntentStore(false));
    var confirm = desired.Load(true);

    Expect(!confirm, "explicit false did not override the true fallback");
    Expect(
        !new BootAutoScaleDesiredDecision(confirm, RulesNonEmpty: true, RuntimeEnabled: false).ShouldReassert,
        "explicit false reasserted auto-scale despite nonempty rules");
});

Check("successful save updates the confirmed intent", () =>
{
    var store = new IntentStore(null);
    var desired = new BootAutoScaleDesired(store);

    var confirmed = desired.Save(true);

    Expect(confirmed && desired.Load(false), "successful save did not update the confirmed intent");
    Expect(store.Writes.SequenceEqual([true]), "successful save did not write the desired value");
});

Check("rejected save throws and keeps the previous confirmed intent", () =>
{
    var store = new IntentStore(true) { WriteSucceeds = false };
    var desired = new BootAutoScaleDesired(store);

    ExpectThrown<IOException>(() => desired.Save(false), "rejected save did not throw IOException");

    Expect(desired.Load(false), "rejected save replaced the confirmed intent");
    Expect(store.ReadCalls == 1, "rejected save re-read the mutated store instead of retaining confirmed state");
});

Check("reassert only when desired rules are nonempty and runtime is disabled", () =>
{
    var cases = new[]
    {
        (Desired: true, RulesNonEmpty: true, RuntimeEnabled: false, Expected: true),
        (Desired: false, RulesNonEmpty: true, RuntimeEnabled: false, Expected: false),
        (Desired: true, RulesNonEmpty: false, RuntimeEnabled: false, Expected: false),
        (Desired: true, RulesNonEmpty: true, RuntimeEnabled: true, Expected: false)
    };

    foreach (var item in cases)
    {
        var decision = new BootAutoScaleDesiredDecision(
            item.Desired,
            item.RulesNonEmpty,
            item.RuntimeEnabled);
        Expect(
            decision.ShouldReassert == item.Expected,
            $"unexpected decision for desired={item.Desired}, rules={item.RulesNonEmpty}, enabled={item.RuntimeEnabled}");
    }
});

Check("stop is always available when either user intent or runtime is enabled", () =>
{
    var cases = new[]
    {
        (Desired: true, RuntimeEnabled: true, Expected: true),
        (Desired: true, RuntimeEnabled: false, Expected: true),
        (Desired: false, RuntimeEnabled: true, Expected: true),
        (Desired: false, RuntimeEnabled: false, Expected: false)
    };

    foreach (var item in cases)
    {
        var decision = new BootAutoScaleDesiredDecision(item.Desired, true, item.RuntimeEnabled);
        Expect(decision.ShouldOfferStop == item.Expected,
            $"unexpected stop visibility for desired={item.Desired}, runtime={item.RuntimeEnabled}");
    }
});

Check("enable is offered only when neither user intent nor runtime is enabled", () =>
{
    var cases = new[]
    {
        (Desired: true, RuntimeEnabled: true, Expected: false),
        (Desired: true, RuntimeEnabled: false, Expected: false),
        (Desired: false, RuntimeEnabled: true, Expected: false),
        (Desired: false, RuntimeEnabled: false, Expected: true)
    };

    foreach (var item in cases)
    {
        var decision = new BootAutoScaleDesiredDecision(item.Desired, true, item.RuntimeEnabled);
        Expect(decision.ShouldOfferEnable == item.Expected,
            $"unexpected enable visibility for desired={item.Desired}, runtime={item.RuntimeEnabled}");
    }
});

Check("reassert retries are bounded for one continuous connection", () =>
{
    Expect(BootAutoScaleReassertPolicy.MaxAttempts == 3,
        "reassert attempt limit changed unexpectedly");
    for (var attempts = 0; attempts < BootAutoScaleReassertPolicy.MaxAttempts; attempts++)
        Expect(BootAutoScaleReassertPolicy.ShouldAttempt(true, attempts, true),
            $"attempt {attempts + 1} was not allowed");
    Expect(!BootAutoScaleReassertPolicy.ShouldAttempt(
            true, BootAutoScaleReassertPolicy.MaxAttempts, true),
        "a fourth reassert attempt was allowed");
    Expect(!BootAutoScaleReassertPolicy.ShouldAttempt(true, 0, false),
        "reassert ignored its retry interval");
    Expect(!BootAutoScaleReassertPolicy.ShouldAttempt(false, 0, true),
        "reassert ran while the intent did not require it");
});

Console.WriteLine($"Auto-scale boot desired: {passed}/{passed + failed} passed.");
Environment.ExitCode = failed == 0 ? 0 : 1;

sealed class IntentStore(bool? initial) : IUserIntentStore
{
    public bool? Current { get; private set; } = initial;
    public bool WriteSucceeds { get; init; } = true;
    public int HasValueCalls { get; private set; }
    public int ReadCalls { get; private set; }
    public List<bool> Writes { get; } = [];

    public bool HasValue()
    {
        HasValueCalls++;
        return Current.HasValue;
    }

    public bool Read()
    {
        ReadCalls++;
        return Current ?? throw new InvalidOperationException("read on missing value");
    }

    public bool Write(bool value)
    {
        Writes.Add(value);
        Current = value;
        return WriteSucceeds;
    }
}
