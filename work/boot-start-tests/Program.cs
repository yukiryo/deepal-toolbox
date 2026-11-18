using Deepal.Toolbox.Android.Modules;

var passed = 0;
var failed = 0;

void Check(string name, Action body)
{
    try
    {
        body();
        passed++;
        Console.WriteLine("PASS " + name);
    }
    catch (Exception exception)
    {
        failed++;
        Console.WriteLine("FAIL " + name + ": " + exception.Message);
    }
}

void Expect(bool condition, string message)
{
    if (!condition)
        throw new InvalidOperationException(message);
}

void ExpectCalls(FakeExecutor executor, params BootFeature[] expected)
    => Expect(
        executor.Calls.SequenceEqual(expected),
        "Unexpected restore calls: " + string.Join(", ", executor.Calls));

Check("master switch off performs no restore calls and records nothing", () =>
{
    var plan = new FakePlan(false, BootFeature.KeepBackground, BootFeature.AutoScale);
    var executor = new FakeExecutor();

    var report = new BootRestoreCoordinator(plan, executor).Run();

    Expect(report.Results.Count == 0, "Disabled master switch produced results.");
    ExpectCalls(executor);
    Expect(executor.Reports.Count == 0, "Disabled master switch recorded a boot report.");
});

Check("all requested features run exactly once in fixed order", () =>
{
    var plan = new FakePlan(
        true,
        BootFeature.AutoScale,
        BootFeature.KeepBackground,
        BootFeature.ForceLandscape,
        BootFeature.KeepBackground,
        BootFeature.AutoScale,
        BootFeature.ForceLandscape);
    var executor = new FakeExecutor();

    var report = new BootRestoreCoordinator(plan, executor).Run();

    ExpectCalls(
        executor,
        BootFeature.KeepBackground,
        BootFeature.ForceLandscape,
        BootFeature.AutoScale);
    Expect(
        report.Results.Select(result => result.Feature).SequenceEqual(
            [BootFeature.KeepBackground, BootFeature.ForceLandscape, BootFeature.AutoScale]),
        "Results were not reported in fixed execution order.");
});

Check("requested subset only runs its features in fixed order", () =>
{
    var plan = new FakePlan(
        true,
        BootFeature.AutoScale,
        BootFeature.KeepBackground);
    var executor = new FakeExecutor();

    new BootRestoreCoordinator(plan, executor).Run();

    ExpectCalls(executor, BootFeature.KeepBackground, BootFeature.AutoScale);
});

Check("HUD lyric bridge follows the existing fixed boot order", () =>
{
    var plan = new FakePlan(
        true,
        BootFeature.HudLyrics,
        BootFeature.AutoScale,
        BootFeature.HudLyrics);
    var executor = new FakeExecutor();

    var report = new BootRestoreCoordinator(plan, executor).Run();

    ExpectCalls(executor, BootFeature.AutoScale, BootFeature.HudLyrics);
    Expect(
        report.Results.Select(result => result.Feature).SequenceEqual(
            [BootFeature.AutoScale, BootFeature.HudLyrics]),
        "HUD lyric bridge was not restored after auto-scale.");
});

Check("single requested feature does not trigger any extra feature", () =>
{
    var plan = new FakePlan(true, BootFeature.ForceLandscape);
    var executor = new FakeExecutor();

    var report = new BootRestoreCoordinator(plan, executor).Run();

    ExpectCalls(executor, BootFeature.ForceLandscape);
    Expect(
        report.Results.Count == 1 && report.Results[0].Feature == BootFeature.ForceLandscape,
        "A single-feature plan produced an extra result.");
});

Check("empty requested feature list records one empty report", () =>
{
    var plan = new FakePlan(true);
    var executor = new FakeExecutor();

    var report = new BootRestoreCoordinator(plan, executor).Run();

    Expect(report.Results.Count == 0, "Empty plan produced results.");
    ExpectCalls(executor);
    Expect(
        executor.Reports.Count == 1 && ReferenceEquals(executor.Reports[0], report),
        "Empty enabled plan did not record the exact report once.");
});

Check("one restore exception becomes Failed and later features still run", () =>
{
    var plan = new FakePlan(
        true,
        BootFeature.KeepBackground,
        BootFeature.ForceLandscape,
        BootFeature.AutoScale);
    var executor = new FakeExecutor
    {
        ExceptionFeature = BootFeature.KeepBackground,
        ExceptionMessage = "private exception detail"
    };

    var report = new BootRestoreCoordinator(plan, executor).Run();

    ExpectCalls(
        executor,
        BootFeature.KeepBackground,
        BootFeature.ForceLandscape,
        BootFeature.AutoScale);
    Expect(report.Results[0].Outcome == BootOutcome.Failed, "Thrown restore was not marked Failed.");
    Expect(!string.IsNullOrWhiteSpace(report.Results[0].Detail), "Failed restore had no readable detail.");
    Expect(
        !report.Results[0].Detail.Contains(executor.ExceptionMessage, StringComparison.Ordinal),
        "Failed restore exposed the raw exception message.");
    Expect(
        report.Results[1].Outcome == BootOutcome.Requested &&
        report.Results[2].Outcome == BootOutcome.Requested,
        "A failure stopped or changed later restore requests.");
});

Check("mismatched executor feature becomes Failed and later features still run", () =>
{
    var plan = new FakePlan(
        true,
        BootFeature.KeepBackground,
        BootFeature.ForceLandscape,
        BootFeature.AutoScale);
    var executor = new FakeExecutor
    {
        MismatchFeature = BootFeature.ForceLandscape,
        MismatchedResultDetail = "wrong feature detail"
    };

    var report = new BootRestoreCoordinator(plan, executor).Run();

    ExpectCalls(
        executor,
        BootFeature.KeepBackground,
        BootFeature.ForceLandscape,
        BootFeature.AutoScale);
    Expect(
        report.Results[1].Feature == BootFeature.ForceLandscape &&
        report.Results[1].Outcome == BootOutcome.Failed,
        "Mismatched result was not associated with the requested feature as Failed.");
    Expect(
        !string.IsNullOrWhiteSpace(report.Results[1].Detail) &&
        !report.Results[1].Detail.Contains(executor.MismatchedResultDetail, StringComparison.Ordinal),
        "Mismatched result did not produce a generic readable failure.");
    Expect(
        report.Results[2].Outcome == BootOutcome.Requested,
        "A mismatched result prevented a later restore.");
});

Check("unknown requested enum values are ignored", () =>
{
    var plan = new FakePlan(
        true,
        (BootFeature)99,
        BootFeature.KeepBackground);
    var executor = new FakeExecutor();

    var report = new BootRestoreCoordinator(plan, executor).Run();

    ExpectCalls(executor, BootFeature.KeepBackground);
    Expect(
        report.Results.Count == 1 && report.Results[0].Feature == BootFeature.KeepBackground,
        "Unknown feature value leaked into restore calls or results.");
});

Check("enabled run records exactly one report after all features complete", () =>
{
    var plan = new FakePlan(
        true,
        BootFeature.KeepBackground,
        BootFeature.ForceLandscape,
        BootFeature.AutoScale);
    var executor = new FakeExecutor();

    var report = new BootRestoreCoordinator(plan, executor).Run();

    Expect(report.Results.Count == 3, "Completed report lost a feature result.");
    Expect(executor.Reports.Count == 1, "Enabled run did not record exactly one report.");
    Expect(ReferenceEquals(executor.Reports[0], report), "Recorded report differs from returned report.");
    Expect(
        executor.Reports[0].Results.Select(result => result.Feature).SequenceEqual(
            [BootFeature.KeepBackground, BootFeature.ForceLandscape, BootFeature.AutoScale]),
        "Reported results did not retain execution order.");
});

Check("coordinator does not modify the plan feature list", () =>
{
    var requested = new List<BootFeature>
    {
        BootFeature.AutoScale,
        BootFeature.KeepBackground,
        BootFeature.AutoScale
    };
    var original = requested.ToArray();
    var plan = new FakePlan(true, requested);
    var executor = new FakeExecutor();

    new BootRestoreCoordinator(plan, executor).Run();

    Expect(requested.SequenceEqual(original), "Coordinator changed the plan feature list.");
});

Check("boot setting defaults to off", () =>
{
    var preference = new BootStartPreference(new PreferenceStore(false));
    Expect(!preference.Value, "Boot setting did not default to off.");
});

Check("successful boot setting write changes the confirmed value", () =>
{
    var store = new PreferenceStore(false);
    var preference = new BootStartPreference(store);
    preference.Save(true);
    Expect(preference.Value && store.Value, "Successful write was not confirmed.");
});

Check("failed boot setting commit does not change the confirmed value", () =>
{
    var store = new PreferenceStore(true) { WriteResult = false, MutateBeforeResult = true };
    var preference = new BootStartPreference(store);
    var failed = false;
    try { preference.Save(false); }
    catch (IOException) { failed = true; }
    Expect(failed, "Failed boot setting write was accepted.");
    Expect(preference.Value, "Failed write replaced the confirmed boot setting.");
});

Check("boot setting can retry after a failed write", () =>
{
    var store = new PreferenceStore(false) { WriteResult = false, MutateBeforeResult = true };
    var preference = new BootStartPreference(store);
    try { preference.Save(true); } catch (IOException) { }
    store.WriteResult = true;
    preference.Save(true);
    Expect(preference.Value && store.Value, "Retry did not confirm the boot setting.");
});

Check("auto-scale boot request is false when monitoring is disabled", () =>
{
    Expect(!BootAutoScalePreference.IsRequested(false,
        "[{\"packageName\":\"qa.app\",\"appLabel\":\"A\",\"scalePercent\":100}]", "qa.app"),
        "Disabled auto-scale was treated as a boot request.");
});

Check("auto-scale boot request requires a nonempty saved app list", () =>
{
    Expect(!BootAutoScalePreference.IsRequested(true, "[]", null), "Empty rules requested boot restore.");
    Expect(!BootAutoScalePreference.IsRequested(true, "  ", null), "Blank rules requested boot restore.");
    Expect(BootAutoScalePreference.IsRequested(true,
        "[{\"packageName\":\"qa.app\",\"appLabel\":\"A\",\"scalePercent\":100}]", null),
        "A saved app did not request boot restore.");
});

Check("auto-scale boot request migrates the legacy single-app preference", () =>
{
    Expect(BootAutoScalePreference.IsRequested(true, null, "qa.legacy"),
        "Legacy enabled package did not request boot restore.");
    Expect(!BootAutoScalePreference.IsRequested(true, null, ""),
        "Empty legacy package requested boot restore.");
});

Check("boot reconnect waits before its first retry", () =>
{
    var policy = new BootRetryPolicy();
    Expect(!policy.Due(1000, terminalError: true), "First terminal error retried immediately.");
    Expect(!policy.Due(5999, terminalError: true), "First retry ignored its five-second delay.");
    Expect(policy.Due(6000, terminalError: false) == false, "A clearing error scheduled a retry.");
});

Check("boot reconnect increases its delay after each retry", () =>
{
    var policy = new BootRetryPolicy();
    policy.Due(1000, true);
    Expect(policy.Due(6000, true), "First backoff did not become due.");
    policy.Due(6001, true);
    Expect(!policy.Due(16000, true), "Second retry ignored its ten-second delay.");
    Expect(policy.Due(16001, true), "Second backoff did not become due.");
});

Check("boot reconnect resets after readiness and stops after bounded retries", () =>
{
    var policy = new BootRetryPolicy();
    for (var attempt = 0; attempt < 5; attempt++)
    {
        policy.Due(attempt * 100000, true);
        Expect(policy.Due(attempt * 100000 + 61000, true), "Retry " + attempt + " did not become due.");
    }
    policy.Due(1000000, true);
    Expect(!policy.Due(2000000, true), "Retry policy exceeded its maximum attempts.");
    policy.Connected();
    Expect(!policy.Due(3000000, true), "Connected reset retried without a new failure.");
    Expect(policy.Due(3005001, true), "Connected reset did not restart the first backoff.");
});

Console.WriteLine($"RESULT {passed} passed, {failed} failed");
return failed == 0 ? 0 : 1;

sealed class FakePlan : IBootRestorePlan
{
    public FakePlan(bool startOnBoot, params BootFeature[] features)
    {
        StartOnBoot = startOnBoot;
        RequestedFeatures = features;
    }

    public FakePlan(bool startOnBoot, IReadOnlyList<BootFeature> features)
    {
        StartOnBoot = startOnBoot;
        RequestedFeatures = features;
    }

    public bool StartOnBoot { get; }
    public IReadOnlyList<BootFeature> RequestedFeatures { get; }
}

sealed class FakeExecutor : IBootRestoreExecutor
{
    public BootFeature? ExceptionFeature { get; init; }
    public string ExceptionMessage { get; init; } = "";
    public BootFeature? MismatchFeature { get; init; }
    public string MismatchedResultDetail { get; init; } = "";
    public List<BootFeature> Calls { get; } = [];
    public List<BootRestoreReport> Reports { get; } = [];

    public BootFeatureResult Restore(BootFeature feature)
    {
        Calls.Add(feature);

        if (feature == ExceptionFeature)
            throw new InvalidOperationException(ExceptionMessage);

        if (feature == MismatchFeature)
        {
            var wrongFeature = feature == BootFeature.AutoScale
                ? BootFeature.KeepBackground
                : BootFeature.AutoScale;
            return new BootFeatureResult(wrongFeature, BootOutcome.Requested, MismatchedResultDetail);
        }

        return new BootFeatureResult(feature, BootOutcome.Requested, "requested");
    }

    public void RecordBootReport(BootRestoreReport report) => Reports.Add(report);
}

sealed class PreferenceStore(bool value) : IBootStartPreferenceStore
{
    public bool Value { get; private set; } = value;
    public bool WriteResult { get; set; } = true;
    public bool MutateBeforeResult { get; init; }
    public bool Read() => Value;
    public bool Write(bool enabled)
    {
        if (MutateBeforeResult) Value = enabled;
        if (WriteResult) Value = enabled;
        return WriteResult;
    }
}
