using System.Diagnostics;

namespace Deepal.Toolbox.Android.Modules;

internal static class LocalInstallOperation
{
    public static async Task<ShizukuInstallState> WaitAsync(
        string operationId,
        ShizukuInstallState initialState,
        Func<Task<ShizukuInstallState>> readState,
        Func<string, Task> cancelOperation,
        Action<ShizukuInstallState> report,
        CancellationToken token,
        TimeSpan? timeout = null,
        TimeSpan? pollInterval = null,
        TimeSpan? cleanupTimeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(operationId);
        ArgumentNullException.ThrowIfNull(initialState);
        ArgumentNullException.ThrowIfNull(readState);
        ArgumentNullException.ThrowIfNull(cancelOperation);
        ArgumentNullException.ThrowIfNull(report);
        var limit = Positive(timeout ?? TimeSpan.FromSeconds(170), nameof(timeout));
        var interval = Positive(pollInterval ?? TimeSpan.FromMilliseconds(250), nameof(pollInterval));
        var cleanupLimit = Positive(cleanupTimeout ?? TimeSpan.FromSeconds(5), nameof(cleanupTimeout));
        var clock = Stopwatch.StartNew();
        var state = initialState;

        try
        {
            while (true)
            {
                token.ThrowIfCancellationRequested();
                Remaining(clock, limit);
                if (state is null || !string.Equals(state.OperationId, operationId, StringComparison.Ordinal))
                    throw new InvalidOperationException("安装状态已改变，结果未确认。请在本机确认后再重试。");

                try { report(state); }
                catch (Exception exception)
                {
                    throw new InvalidOperationException("安装状态更新失败，结果未确认。", exception);
                }
                token.ThrowIfCancellationRequested();
                Remaining(clock, limit);
                // The backend has already bounded its own cleanup. A terminal
                // snapshot may explicitly leave cleanup unconfirmed forever;
                // return that truthful failure instead of restarting the wait.
                if (!state.Busy) return state;

                await DelayAsync(clock, limit, interval, token);
                state = await Task.Run(readState).WaitAsync(Remaining(clock, limit), token);
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            await CleanupAsync(operationId, readState, cancelOperation, interval, cleanupLimit);
            throw new OperationCanceledException("已取消本次安装等待，请在本机确认最终结果。", token);
        }
        catch (TimeoutException exception)
        {
            await CleanupAsync(operationId, readState, cancelOperation, interval, cleanupLimit);
            throw new TimeoutException("本机安装等待超时，结果未确认。请在本机确认后再重试。", exception);
        }
        catch (Exception exception)
        {
            await CleanupAsync(operationId, readState, cancelOperation, interval, cleanupLimit);
            if (exception is InvalidOperationException) throw;
            throw new InvalidOperationException("无法继续读取本机安装状态，结果未确认。", exception);
        }
    }

    private static async Task CleanupAsync(
        string operationId,
        Func<Task<ShizukuInstallState>> readState,
        Func<string, Task> cancelOperation,
        TimeSpan interval,
        TimeSpan limit)
    {
        // Cleanup owns a fresh, finite budget. A cancelled caller must not
        // cancel cleanup itself, and cleanup can never promote an error to success.
        var clock = Stopwatch.StartNew();
        try { await Task.Run(() => cancelOperation(operationId)).WaitAsync(Remaining(clock, limit)); }
        catch (Exception) { }

        while (clock.Elapsed < limit)
        {
            try
            {
                var state = await Task.Run(readState).WaitAsync(Remaining(clock, limit));
                if (state is not null && string.Equals(state.OperationId, operationId, StringComparison.Ordinal)
                    && !state.Busy && state.CleanupComplete) return;
            }
            catch (Exception) { }

            var remaining = limit - clock.Elapsed;
            if (remaining <= TimeSpan.Zero) return;
            await Task.Delay(remaining < interval ? remaining : interval);
        }
    }

    private static async Task DelayAsync(Stopwatch clock, TimeSpan limit, TimeSpan interval, CancellationToken token)
    {
        var remaining = Remaining(clock, limit);
        await Task.Delay(remaining < interval ? remaining : interval, token);
    }

    private static TimeSpan Remaining(Stopwatch clock, TimeSpan limit)
    {
        var remaining = limit - clock.Elapsed;
        if (remaining <= TimeSpan.Zero) throw new TimeoutException("Installation deadline elapsed.");
        return remaining;
    }

    private static TimeSpan Positive(TimeSpan value, string name)
    {
        if (value <= TimeSpan.Zero || value.TotalMilliseconds > uint.MaxValue - 1)
            throw new ArgumentOutOfRangeException(name, "The operation deadline must be finite and positive.");
        return value;
    }
}
