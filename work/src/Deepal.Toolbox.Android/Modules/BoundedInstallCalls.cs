namespace Deepal.Toolbox.Android.Modules;

internal sealed class BoundedInstallCalls
{
    private readonly object sync = new();
    private Task<ShizukuInstallState>? pendingRead;
    private Task? pendingPermission;
    private BeginCall? pendingBegin;
    private CancelCall? pendingCancel;

    private sealed record BeginCall(Task<ShizukuInstallState> Task);
    private sealed record CancelCall(string OperationId, Task Task);

    public async Task<ShizukuInstallState> ReadAsync(Func<ShizukuInstallState> read, CancellationToken token,
        TimeSpan? timeout = null)
    {
        ArgumentNullException.ThrowIfNull(read);
        var limit = Deadline(timeout);
        token.ThrowIfCancellationRequested();
        Task<ShizukuInstallState> original;
        lock (sync)
        {
            if (pendingRead is null || pendingRead.IsCompleted)
            {
                // The caller's token cancels only its wait, never the original JNI call.
                pendingRead = Task.Run(read);
                ObserveFault(pendingRead);
            }
            original = pendingRead;
        }
        return await original.WaitAsync(limit, token).ConfigureAwait(false);
    }

    public async Task RequestPermissionAsync(Func<Task> request, CancellationToken token, TimeSpan? timeout = null)
    {
        ArgumentNullException.ThrowIfNull(request);
        var limit = Deadline(timeout);
        token.ThrowIfCancellationRequested();
        Task original;
        lock (sync)
        {
            if (pendingPermission is null || pendingPermission.IsCompleted)
            {
                pendingPermission = Task.Run(request);
                ObserveFault(pendingPermission);
            }
            original = pendingPermission;
        }
        await original.WaitAsync(limit, token).ConfigureAwait(false);
    }

    // cancel is the raw bridge call. Late results enter this class's shared cancel gate;
    // callers must not recursively wrap that delegate in this instance's CancelAsync.
    public async Task<ShizukuInstallState> BeginAsync(Func<ShizukuInstallState> begin, Func<string, Task> cancel,
        CancellationToken token, TimeSpan? timeout = null)
    {
        ArgumentNullException.ThrowIfNull(begin);
        ArgumentNullException.ThrowIfNull(cancel);
        var limit = Deadline(timeout);
        token.ThrowIfCancellationRequested();
        BeginCall call;
        lock (sync)
        {
            ClearCompletedCancel();
            if (pendingBegin is not null || pendingCancel is not null || pendingPermission is { IsCompleted: false })
                throw new InvalidOperationException("上一次本机安装或授权调用尚未退出，请稍后重试；若持续出现，请重启 Shizuku 或工具箱。");
            call = new BeginCall(Task.Run(begin));
            pendingBegin = call;
        }
        try
        {
            var result = await call.Task.WaitAsync(limit, token).ConfigureAwait(false);
            lock (sync)
            {
                // Cancellation at handoff still owns an accepted result and must reclaim it.
                token.ThrowIfCancellationRequested();
                if (ReferenceEquals(pendingBegin, call)) pendingBegin = null;
            }
            return result;
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            _ = ReclaimLateBeginAsync(call, cancel);
            throw;
        }
        catch (TimeoutException)
        {
            _ = ReclaimLateBeginAsync(call, cancel);
            throw;
        }
        catch
        {
            ReleaseBegin(call);
            throw;
        }
    }

    public async Task CancelAsync(string operationId, Func<string, Task> cancel, CancellationToken token = default,
        TimeSpan? timeout = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(operationId);
        ArgumentNullException.ThrowIfNull(cancel);
        var limit = Deadline(timeout);
        token.ThrowIfCancellationRequested();
        CancelCall call;
        lock (sync)
        {
            ClearCompletedCancel();
            if (pendingCancel is not null && !string.Equals(pendingCancel.OperationId, operationId, StringComparison.Ordinal))
                throw new InvalidOperationException("另一项安装的取消调用尚未退出，请先等待其结束。");
            call = pendingCancel ?? StartCancel(operationId, cancel);
        }
        // A timed-out waiter cannot drop the identity of the underlying cancel task.
        await call.Task.WaitAsync(limit, token).ConfigureAwait(false);
    }

    private async Task ReclaimLateBeginAsync(BeginCall call, Func<string, Task> cancel)
    {
        try
        {
            var result = await call.Task.ConfigureAwait(false);
            if (result is null || !result.Accepted || string.IsNullOrWhiteSpace(result.OperationId)) return;
            while (true)
            {
                CancelCall selected;
                bool matching;
                lock (sync)
                {
                    ClearCompletedCancel();
                    selected = pendingCancel ?? StartCancel(result.OperationId, cancel);
                    matching = string.Equals(selected.OperationId, result.OperationId, StringComparison.Ordinal);
                }
                // No extra worker waits here. Retain begin ownership until the raw cancel
                // really exits, even when every foreground waiter has already timed out.
                try { await selected.Task.ConfigureAwait(false); }
                catch (Exception) { }
                if (matching) return;
            }
        }
        catch (Exception) { }
        finally { ReleaseBegin(call); }
    }

    private CancelCall StartCancel(string operationId, Func<string, Task> cancel)
    {
        var call = new CancelCall(operationId, Task.Run(() => cancel(operationId)));
        pendingCancel = call;
        _ = ObserveCancelAsync(call);
        return call;
    }

    private async Task ObserveCancelAsync(CancelCall call)
    {
        try { await call.Task.ConfigureAwait(false); }
        catch (Exception) { }
        finally
        {
            lock (sync) { if (ReferenceEquals(pendingCancel, call)) pendingCancel = null; }
        }
    }

    private void ReleaseBegin(BeginCall call)
    {
        lock (sync) { if (ReferenceEquals(pendingBegin, call)) pendingBegin = null; }
    }

    private void ClearCompletedCancel()
    {
        if (pendingCancel?.Task.IsCompleted == true) pendingCancel = null;
    }

    private static void ObserveFault(Task task)
        => _ = task.ContinueWith(static completed => { _ = completed.Exception; }, CancellationToken.None,
            TaskContinuationOptions.OnlyOnFaulted | TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);

    private static TimeSpan Deadline(TimeSpan? timeout)
    {
        var value = timeout ?? TimeSpan.FromSeconds(5);
        if (value <= TimeSpan.Zero || value.TotalMilliseconds > uint.MaxValue - 1)
            throw new ArgumentOutOfRangeException(nameof(timeout), "调用等待时间必须为有限正数。");
        return value;
    }
}
