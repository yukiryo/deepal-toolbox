namespace Deepal.Toolbox.Android.Modules;

internal sealed class BootRetryPolicy
{
    private static readonly long[] DelaysMilliseconds = [5000, 10000, 20000, 40000, 60000];
    private int attempt;
    private long nextAttemptAt = -1;

    public bool Exhausted => attempt >= DelaysMilliseconds.Length;

    public bool Due(long nowMilliseconds, bool terminalError)
    {
        if (!terminalError)
        {
            nextAttemptAt = -1;
            return false;
        }
        if (attempt >= DelaysMilliseconds.Length) return false;
        if (nextAttemptAt < 0)
        {
            nextAttemptAt = nowMilliseconds + DelaysMilliseconds[attempt];
            return false;
        }
        if (nowMilliseconds < nextAttemptAt) return false;
        attempt++;
        nextAttemptAt = -1;
        return true;
    }

    public void Connected() => Reset();
    public void NotReady() => Reset();

    private void Reset()
    {
        attempt = 0;
        nextAttemptAt = -1;
    }
}
