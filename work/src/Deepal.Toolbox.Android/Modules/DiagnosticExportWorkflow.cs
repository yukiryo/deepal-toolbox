namespace Deepal.Toolbox.Android.Modules;

internal enum DiagnosticExportOutcome { Saved, Cancelled, Busy, CopyAvailable, Failed }
internal enum DiagnosticExportStage { Collecting, Saving }
internal sealed record DiagnosticExportResult(DiagnosticExportOutcome Outcome,
    string? Path = null, DiagnosticExportStage Stage = DiagnosticExportStage.Collecting, Exception? Error = null);
internal sealed class DiagnosticDocumentUnavailableException : Exception;

internal sealed class DiagnosticExportWorkflow
{
    private static readonly object sync = new();
    private bool active;
    private static bool foregroundLease;
    private static Task? inFlight;
    // A timed-out worker only retains its background slot, not the About page or navigation.
    public bool IsBusy { get { lock (sync) return active; } }

    public async Task<DiagnosticExportResult> RunAsync(Func<string> collect,
        Func<CancellationToken, Task<Func<Stream>?>> chooseDestination, CancellationToken token,
        TimeSpan? collectionTimeout = null, TimeSpan? ioTimeout = null)
    {
        lock (sync)
        {
            if (foregroundLease || inFlight is { IsCompleted: false }) return new(DiagnosticExportOutcome.Busy);
            active = true; foregroundLease = true;
        }
        var stage = DiagnosticExportStage.Collecting;
        string? path = null;
        try
        {
            token.ThrowIfCancellationRequested();
            var collection = Task.Run(collect, token);
            Track(collection);
            path = await collection.WaitAsync(collectionTimeout ?? TimeSpan.FromSeconds(10), token);
            token.ThrowIfCancellationRequested();
            stage = DiagnosticExportStage.Saving;
            Func<Stream>? open;
            try { open = await chooseDestination(token); }
            catch (DiagnosticDocumentUnavailableException) { return new(DiagnosticExportOutcome.CopyAvailable, path); }
            token.ThrowIfCancellationRequested();
            if (open is null) return new(DiagnosticExportOutcome.Cancelled, path);
            // Opening a document provider and the entire copy/disposal can block; keep them off the UI.
            var writing = Task.Run(async () =>
            {
                token.ThrowIfCancellationRequested();
                await using var source = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read,
                    81920, FileOptions.Asynchronous | FileOptions.SequentialScan);
                await using var target = open();
                token.ThrowIfCancellationRequested();
                await source.CopyToAsync(target, token).ConfigureAwait(false);
                await target.FlushAsync(token).ConfigureAwait(false);
            }, CancellationToken.None);
            Track(writing);
            await writing.WaitAsync(ioTimeout ?? TimeSpan.FromSeconds(10), token);
            token.ThrowIfCancellationRequested();
            return new(DiagnosticExportOutcome.Saved, path, stage);
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        { return new(DiagnosticExportOutcome.Cancelled, path, stage); }
        catch (Exception error) { return new(DiagnosticExportOutcome.Failed, path, stage, error); }
        finally { lock (sync) { active = false; foregroundLease = false; } }
    }

    private void Track(Task task)
    {
        lock (sync) inFlight = task;
        _ = task.ContinueWith(completed => { _ = completed.Exception; }, CancellationToken.None,
            TaskContinuationOptions.OnlyOnFaulted | TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
    }

    public async Task<string> PrepareClipboardAsync(string path, CancellationToken token)
    {
        lock (sync)
        {
            if (foregroundLease || inFlight is { IsCompleted: false }) throw new InvalidOperationException("上一项日志操作仍在结束，请稍后再试。");
            active = true; foregroundLease = true;
        }
        try
        {
            var reading = ReadClipboardTextAsync(path, token);
            Track(reading);
            return await reading.WaitAsync(TimeSpan.FromSeconds(10), token);
        }
        finally { lock (sync) { active = false; foregroundLease = false; } }
    }

    public static Task<string> ReadClipboardTextAsync(string path, CancellationToken token, int maxCharacters = 65536)
        => Task.Run(async () =>
        {
            const string suffix = "\n[日志已截断]";
            if (maxCharacters <= suffix.Length) throw new ArgumentOutOfRangeException(nameof(maxCharacters));
            using var reader = new StreamReader(path, System.Text.Encoding.UTF8, true);
            var buffer = new char[maxCharacters + 1];
            int total = 0, read;
            while (total < buffer.Length && (read = await reader.ReadAsync(buffer.AsMemory(total), token)) != 0) total += read;
            var truncated = total > maxCharacters;
            var count = truncated ? maxCharacters - suffix.Length : total;
            if (count > 0 && char.IsHighSurrogate(buffer[count - 1])) count--;
            return new string(buffer, 0, count) + (truncated ? suffix : "");
        }, token);
}

internal sealed class DocumentRequestCoordinator<T> where T : class
{
    private readonly object sync = new();
    private TaskCompletionSource<T?>? pending;
    private int pendingCode;
    public bool IsPending { get { lock (sync) return pending is not null; } }

    public Task<T?> RequestAsync(int code, Action launch, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var source = new TaskCompletionSource<T?>(TaskCreationOptions.RunContinuationsAsynchronously);
        lock (sync)
        {
            if (pending is not null) throw new InvalidOperationException("请先完成当前文件选择。");
            pending = source; pendingCode = code;
        }
        try { launch(); }
        catch { Release(source); source.TrySetCanceled(); throw; }
        return AwaitAsync(source, token);
    }

    private async Task<T?> AwaitAsync(TaskCompletionSource<T?> source, CancellationToken token)
    {
        try { return await source.Task.WaitAsync(token); }
        finally { Release(source); }
    }
    private void Release(TaskCompletionSource<T?> source)
    { lock (sync) { if (ReferenceEquals(pending, source)) { pending = null; pendingCode = 0; } } }

    public bool Complete(int code, T? value)
    {
        TaskCompletionSource<T?>? source;
        lock (sync)
        {
            if (pending is null || pendingCode != code) return false;
            source = pending; pending = null; pendingCode = 0;
        }
        return source.TrySetResult(value);
    }
    public void Cancel()
    {
        TaskCompletionSource<T?>? source;
        lock (sync) { source = pending; pending = null; pendingCode = 0; }
        source?.TrySetCanceled();
    }
}
