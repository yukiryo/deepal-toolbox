namespace Deepal.Toolbox.Android.Modules;

internal readonly record struct LandscapeQueryRange(long Begin, long End, bool Reset);
internal sealed class LandscapeQueryWindow(long startedAt)
{
    private long lastEnd = startedAt;
    private long epoch = startedAt;
    public LandscapeQueryRange Next(long now)
    {
        var rollback = now < lastEnd;
        var gap = now - lastEnd > 30000;
        if (rollback) epoch = now;
        else if (gap) epoch = Math.Max(0, now - 5000);
        var begin = rollback || gap ? epoch : Math.Max(epoch, lastEnd - 5000);
        lastEnd = now;
        return new(begin, now + 1, rollback || gap);
    }
}
