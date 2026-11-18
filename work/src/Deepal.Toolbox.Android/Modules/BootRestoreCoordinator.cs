namespace Deepal.Toolbox.Android.Modules;

internal sealed class BootRestoreCoordinator
{
    private static readonly BootFeature[] FeatureOrder =
    [
        BootFeature.KeepBackground,
        BootFeature.ForceLandscape,
        BootFeature.AutoScale,
        BootFeature.HudLyrics
    ];

    private readonly IBootRestorePlan plan;
    private readonly IBootRestoreExecutor executor;

    public BootRestoreCoordinator(
        IBootRestorePlan plan,
        IBootRestoreExecutor executor)
    {
        this.plan = plan ?? throw new ArgumentNullException(nameof(plan));
        this.executor = executor ?? throw new ArgumentNullException(nameof(executor));
    }

    public BootRestoreReport Run()
    {
        var attemptedAt = DateTimeOffset.UtcNow;
        if (!plan.StartOnBoot)
            return new BootRestoreReport(attemptedAt, []);

        var requested = new HashSet<BootFeature>(plan.RequestedFeatures);
        var results = new List<BootFeatureResult>(FeatureOrder.Length);

        foreach (var feature in FeatureOrder)
        {
            if (!requested.Contains(feature))
                continue;

            results.Add(Restore(feature));
        }

        var report = new BootRestoreReport(attemptedAt, results.ToArray());
        executor.RecordBootReport(report);
        return report;
    }

    private BootFeatureResult Restore(BootFeature feature)
    {
        BootFeatureResult? result;
        try
        {
            result = executor.Restore(feature);
        }
        catch (Exception)
        {
            return new BootFeatureResult(
                feature,
                BootOutcome.Failed,
                "开机恢复失败，后续功能仍会继续尝试。");
        }

        if (result is null || result.Feature != feature)
        {
            return new BootFeatureResult(
                feature,
                BootOutcome.Failed,
                "开机恢复返回了异常结果，后续功能仍会继续尝试。");
        }

        return result;
    }
}
