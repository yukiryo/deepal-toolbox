namespace Deepal.Toolbox.Android.Modules;

internal enum BootFeature
{
    KeepBackground = 1,
    ForceLandscape = 2,
    AutoScale = 4,
    HudLyrics = 8
}

internal enum BootOutcome
{
    AlreadyRunning,
    Requested,
    Waiting,
    Blocked,
    Failed,
    Disabled
}

internal sealed record BootFeatureResult(
    BootFeature Feature,
    BootOutcome Outcome,
    string Detail);

internal sealed record BootRestoreReport(
    DateTimeOffset AttemptedAt,
    IReadOnlyList<BootFeatureResult> Results);

internal interface IBootRestorePlan
{
    bool StartOnBoot { get; }
    IReadOnlyList<BootFeature> RequestedFeatures { get; }
}

internal interface IBootRestoreExecutor
{
    BootFeatureResult Restore(BootFeature feature);
    void RecordBootReport(BootRestoreReport report);
}
