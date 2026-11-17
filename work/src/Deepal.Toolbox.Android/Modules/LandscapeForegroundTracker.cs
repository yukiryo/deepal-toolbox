namespace Deepal.Toolbox.Android.Modules;

internal readonly record struct LandscapeActivityEvent(long Timestamp, int Kind, string PackageName, string? ActivityName);

internal sealed class LandscapeForegroundTracker(long startedAt)
{
    private readonly HashSet<LandscapeActivityEvent> observed = [];
    private long acceptAfter = startedAt;
    private long lastNow = startedAt;
    private long lastAppliedAt = startedAt;
    private string? packageName, activityName;
    private long? pausedAt;

    public void Observe(IEnumerable<LandscapeActivityEvent> events, long now)
    {
        if (!AdvanceClock(now)) return;
        // UsageEvents is normally ordered, but overlap and delayed reporting can
        // mix batches. Decide only after the entire ordered batch is consumed.
        foreach (var activity in events.OrderBy(item => item.Timestamp))
        {
            if (activity.Timestamp <= acceptAfter || activity.Timestamp > now ||
                activity.Kind is not (1 or 2) || string.IsNullOrWhiteSpace(activity.PackageName) ||
                !observed.Add(activity) || activity.Timestamp < lastAppliedAt)
                continue;

            if (activity.Kind == 1)
            {
                packageName = activity.PackageName;
                activityName = activity.ActivityName;
                pausedAt = null;
                lastAppliedAt = activity.Timestamp;
            }
            else if (activity.PackageName == packageName &&
                (activityName is null || activity.ActivityName is null || activity.ActivityName == activityName))
            {
                // Keep the first pause deadline. Repeated reports must not
                // prolong a reconstruction grace or reactivate an expired app.
                pausedAt ??= activity.Timestamp;
                lastAppliedAt = activity.Timestamp;
            }
        }
    }

    public string? Foreground(long now)
    {
        if (!AdvanceClock(now)) return null;
        return pausedAt.HasValue && now - pausedAt.Value >= 900 ? null : packageName;
    }

    public void Forget()
    {
        packageName = activityName = null;
        pausedAt = null;
        acceptAfter = lastAppliedAt = lastNow;
        // Preserve replay identities across a clock change. No usage history is
        // written to disk; this set exists only for the current monitor session.
    }

    private bool AdvanceClock(long now)
    {
        var forward = now >= lastNow;
        lastNow = now;
        if (!forward) Forget();
        return forward;
    }
}
