using System.Diagnostics;
using System.Reflection;
using Deepal.Toolbox.Android.Modules;

internal static class LocalInstallOperationTests
{
    private const string CurrentId = "this-install";
    private static readonly TimeSpan ShortDeadline = TimeSpan.FromMilliseconds(60);
    private static readonly TimeSpan TestDeadline = TimeSpan.FromSeconds(1);
    private static readonly TimeSpan PollInterval = TimeSpan.FromMilliseconds(1);

    // Only the asynchronous bridge boundary is controlled. Every ownership,
    // deadline, cancellation and terminal-state decision runs in production code.
    private static Task<ShizukuInstallState> WaitAsync(
        ShizukuInstallState initialState,
        Func<Task<ShizukuInstallState>> readState,
        Func<string, Task> cancelOperation,
        Action<ShizukuInstallState>? report = null,
        CancellationToken token = default,
        TimeSpan? timeout = null,
        TimeSpan? cleanupTimeout = null)
    {
        var type = typeof(ShizukuInstallState).Assembly.GetType("Deepal.Toolbox.Android.Modules.LocalInstallOperation");
        if (type is null)
            throw new InvalidOperationException("production local-install orchestration is missing");
        return (Task<ShizukuInstallState>)type.GetMethod("WaitAsync", BindingFlags.Public | BindingFlags.Static)!.Invoke(null,
            [CurrentId, initialState, readState, cancelOperation, report ?? (_ => { }), token,
                timeout ?? TestDeadline, PollInterval, cleanupTimeout ?? TestDeadline])!;
    }

    private static ShizukuInstallState Busy(string id = CurrentId) => new(true, true, true, true, null)
    {
        OperationId = id, Busy = true, Phase = "installing", CleanupComplete = false, Accepted = true
    };
    private static ShizukuInstallState Succeeded(string id = CurrentId) => Busy(id) with
    {
        Busy = false, Phase = "succeeded", ExitCode = 0, CleanupComplete = true
    };
    private static ShizukuInstallState Failed(string id = CurrentId) => Busy(id) with
    {
        Busy = false, Phase = "failed", ExitCode = 1, CleanupComplete = true, Error = "system rejected package"
    };
    private static void Expect(bool condition, string message)
    {
        if (!condition) throw new Exception(message);
    }
    private static async Task<T> ThrowsAsync<T>(Func<Task> action) where T : Exception
    {
        try { await action(); }
        catch (T exception) { return exception; }
        throw new Exception("expected " + typeof(T).Name);
    }
    private static TaskCompletionSource<T> Gate<T>() => new(TaskCreationOptions.RunContinuationsAsynchronously);

    public static async Task<(int Passed, int Failed)> RunAsync()
    {
        int passed = 0, failed = 0;
        async Task Check(string name, Func<Task> body)
        {
            try
            {
                await body().WaitAsync(TimeSpan.FromSeconds(4));
                Console.WriteLine("PASS " + name);
                passed++;
            }
            catch (Exception exception)
            {
                Console.WriteLine("FAIL " + name + ": " + exception.Message);
                failed++;
            }
        }

        await Check("matching completed success returns the real state without cancelling", async () =>
        {
            var completed = Succeeded();
            int reads = 0, cancels = 0;
            var reports = new List<ShizukuInstallState>();
            var result = await WaitAsync(Busy(), () => { reads++; return Task.FromResult(completed); },
                _ => { cancels++; return Task.CompletedTask; }, reports.Add);
            Expect(ReferenceEquals(result, completed) && result.Succeeded, "confirmed success was lost");
            Expect(reads == 1 && cancels == 0 && reports.Count == 2, "normal completion cancelled or omitted progress");
        });
        await Check("matching cleaned failure returns for the page to display without recancelling", async () =>
        {
            var completed = Failed();
            int reads = 0, cancels = 0;
            var result = await WaitAsync(completed, () => { reads++; return Task.FromResult(Succeeded()); },
                _ => { cancels++; return Task.CompletedTask; });
            Expect(ReferenceEquals(result, completed) && !result.Succeeded && result.Error == "system rejected package",
                "failure terminal state was rewritten or treated as success");
            Expect(reads == 0 && cancels == 0, "already cleaned failure caused another operation");
        });
        await Check("stale successful snapshots cancel only the original operation and never report that success", async () =>
        {
            int reads = 0;
            var cancelledIds = new List<string>();
            var reports = new List<ShizukuInstallState>();
            await ThrowsAsync<InvalidOperationException>(() => WaitAsync(Busy(),
                () => Task.FromResult(++reads == 1 ? Succeeded("older-install") : Failed()),
                id => { cancelledIds.Add(id); return Task.CompletedTask; }, reports.Add));
            Expect(cancelledIds.SequenceEqual([CurrentId]), "wrong operation was cancelled");
            Expect(reads >= 2 && reports.All(state => state.OperationId == CurrentId && !state.Succeeded),
                "foreign terminal result was accepted or cleanup was skipped");
        });
        await Check("an initial operation mismatch is rejected before report and still cancels the owned ID", async () =>
        {
            var cancelledIds = new List<string>();
            int reports = 0;
            await ThrowsAsync<InvalidOperationException>(() => WaitAsync(Succeeded("foreign-install"),
                () => Task.FromResult(Failed()), id => { cancelledIds.Add(id); return Task.CompletedTask; }, _ => reports++));
            Expect(cancelledIds.SequenceEqual([CurrentId]) && reports == 0, "unowned initial state escaped identity validation");
        });
        await Check("malformed state after acceptance cancels and waits for the matching cleanup", async () =>
        {
            int reads = 0, cancels = 0;
            await ThrowsAsync<InvalidOperationException>(() => WaitAsync(Busy(),
                () => Task.FromResult(++reads == 1 ? ShizukuInstallJson.ParseState("[]") : Failed()),
                _ => { cancels++; return Task.CompletedTask; }));
            Expect(cancels == 1 && reads >= 2, "parse failure abandoned the accepted operation");
        });
        await Check("a transport exception cancels and cannot be upgraded to success by cleanup", async () =>
        {
            int reads = 0, cancels = 0;
            var error = await ThrowsAsync<InvalidOperationException>(() => WaitAsync(Busy(),
                () => ++reads == 1 ? Task.FromException<ShizukuInstallState>(new IOException("binder read failed"))
                    : Task.FromResult(Succeeded()),
                _ => { cancels++; return Task.CompletedTask; }));
            Expect(error.InnerException is IOException && cancels == 1 && reads >= 2,
                "transport failure lost its cause, cleanup or failure classification");
        });
        await Check("a progress callback exception cancels and cleanup does not call the broken reporter", async () =>
        {
            int reads = 0, cancels = 0, reports = 0;
            var error = await ThrowsAsync<InvalidOperationException>(() => WaitAsync(Busy(),
                () => { reads++; return Task.FromResult(Failed()); },
                _ => { cancels++; return Task.CompletedTask; },
                _ => { reports++; throw new IOException("view detached"); }));
            Expect(error.InnerException is IOException && cancels == 1 && reads >= 1 && reports == 1,
                "report failure skipped cleanup or called the failed reporter again");
        });
        await Check("a terminal progress callback exception cannot return successful completion", async () =>
        {
            int reads = 0, cancels = 0;
            await ThrowsAsync<InvalidOperationException>(() => WaitAsync(Busy(),
                () => { reads++; return Task.FromResult(Succeeded()); },
                _ => { cancels++; return Task.CompletedTask; },
                state => { if (state.Succeeded) throw new InvalidOperationException("view detached at completion"); }));
            Expect(cancels == 1 && reads >= 2, "terminal reporting error skipped the ownership cleanup path");
        });
        await Check("caller cancellation bounds an in-flight read and waits for cleanup", async () =>
        {
            using var cancellation = new CancellationTokenSource();
            var readEntered = Gate<bool>();
            var delayedRead = Gate<ShizukuInstallState>();
            var cancelledIds = new List<string>();
            var reports = new List<ShizukuInstallState>();
            int reads = 0;
            var waiting = WaitAsync(Busy(), () =>
            {
                if (++reads == 1) { readEntered.TrySetResult(true); return delayedRead.Task; }
                return Task.FromResult(Failed());
            }, id => { cancelledIds.Add(id); return Task.CompletedTask; }, reports.Add, cancellation.Token);
            await readEntered.Task.WaitAsync(TestDeadline);
            cancellation.Cancel();
            var error = await ThrowsAsync<OperationCanceledException>(() => waiting);
            int completedReports = reports.Count;
            delayedRead.SetResult(Succeeded());
            await Task.Yield();
            Expect(error.CancellationToken == cancellation.Token && cancelledIds.SequenceEqual([CurrentId]) && reads >= 2,
                "cancellation lost its token or skipped matching cleanup");
            Expect(reports.Count == completedReports && reports.All(state => !state.Succeeded),
                "a late read changed the cancelled result");
        });
        await Check("pre-cancelled callers still cancel the accepted operation and never report success", async () =>
        {
            using var cancellation = new CancellationTokenSource();
            cancellation.Cancel();
            int cancels = 0, reports = 0, reads = 0;
            await ThrowsAsync<OperationCanceledException>(() => WaitAsync(Succeeded(),
                () => { reads++; return Task.FromResult(Succeeded()); },
                _ => { cancels++; return Task.CompletedTask; }, _ => reports++, cancellation.Token));
            Expect(cancels == 1 && reads >= 1 && reports == 0,
                "cancellation was turned into success or did not request cleanup");
        });
        await Check("a hung state read hits the total deadline then cancels before returning timeout", async () =>
        {
            var delayedRead = Gate<ShizukuInstallState>();
            int reads = 0, cancels = 0;
            var clock = Stopwatch.StartNew();
            await ThrowsAsync<TimeoutException>(() => WaitAsync(Busy(),
                () => ++reads == 1 ? delayedRead.Task : Task.FromResult(Failed()),
                _ => { cancels++; return Task.CompletedTask; }, timeout: ShortDeadline));
            delayedRead.SetResult(Succeeded());
            Expect(cancels == 1 && reads >= 2 && clock.Elapsed < TimeSpan.FromSeconds(2),
                "a hung read escaped the deadline or skipped cleanup");
        });
        await Check("a hung cancellation request cannot hold the cancelled page indefinitely", async () =>
        {
            using var cancellation = new CancellationTokenSource();
            cancellation.Cancel();
            var delayedCancel = Gate<bool>();
            int cancels = 0;
            var clock = Stopwatch.StartNew();
            await ThrowsAsync<OperationCanceledException>(() => WaitAsync(Busy(), () => Task.FromResult(Failed()),
                _ => { cancels++; return delayedCancel.Task; }, token: cancellation.Token, cleanupTimeout: ShortDeadline));
            delayedCancel.SetResult(true);
            Expect(cancels == 1 && clock.Elapsed < TimeSpan.FromSeconds(2), "cancel bridge request was not bounded");
        });
        await Check("a hung cleanup read cannot hold the cancelled page indefinitely", async () =>
        {
            using var cancellation = new CancellationTokenSource();
            cancellation.Cancel();
            var delayedRead = Gate<ShizukuInstallState>();
            int reads = 0, cancels = 0;
            var clock = Stopwatch.StartNew();
            await ThrowsAsync<OperationCanceledException>(() => WaitAsync(Busy(),
                () => { reads++; return delayedRead.Task; }, _ => { cancels++; return Task.CompletedTask; },
                token: cancellation.Token, cleanupTimeout: ShortDeadline));
            delayedRead.SetResult(Succeeded());
            Expect(cancels == 1 && reads >= 1 && clock.Elapsed < TimeSpan.FromSeconds(2), "cleanup read was not bounded");
        });
        await Check("cleanup ignores foreign success and waits until its own cleanup is complete", async () =>
        {
            using var cancellation = new CancellationTokenSource();
            cancellation.Cancel();
            int reads = 0;
            await ThrowsAsync<OperationCanceledException>(() => WaitAsync(Busy(), () => Task.FromResult(++reads switch
            {
                1 => Succeeded("foreign-install"),
                2 => Failed() with { CleanupComplete = false },
                _ => Failed()
            }), _ => Task.CompletedTask, token: cancellation.Token));
            Expect(reads == 3, "cleanup trusted a foreign operation or unfinished cleanup");
        });
        await Check("a failed cancel request still attempts bounded state cleanup and preserves the original failure", async () =>
        {
            int reads = 0, cancels = 0;
            var error = await ThrowsAsync<InvalidOperationException>(() => WaitAsync(Busy(),
                () => ++reads == 1 ? Task.FromException<ShizukuInstallState>(new IOException("original read failure"))
                    : Task.FromResult(Failed()),
                _ => { cancels++; return Task.FromException(new IOException("cancel transport failed")); }));
            Expect(error.InnerException?.Message == "original read failure" && cancels == 1 && reads >= 2,
                "cancel failure replaced the original failure or skipped cleanup observation");
        });
        await Check("a nonbusy cleanup-unconfirmed terminal returns immediately without claiming success", async () =>
        {
            int reads = 0, cancels = 0;
            var unfinished = Succeeded() with { CleanupComplete = false };
            var reports = new List<ShizukuInstallState>();
            var result = await WaitAsync(unfinished, () => { reads++; return Task.FromResult(Succeeded()); },
                _ => { cancels++; return Task.CompletedTask; }, reports.Add);
            Expect(ReferenceEquals(result, unfinished) && !result.Succeeded && !result.CleanupComplete,
                "cleanup-unconfirmed terminal was replaced or turned into success");
            Expect(reads == 0 && cancels == 0 && reports.Count == 1,
                "terminal cleanup uncertainty started another wait, cancel or retry");
        });
        await Check("cancellation cleanup stays bounded when snapshots never confirm resource cleanup", async () =>
        {
            using var cancellation = new CancellationTokenSource();
            cancellation.Cancel();
            int cancels = 0, reads = 0;
            var unfinished = Succeeded() with { CleanupComplete = false };
            var clock = Stopwatch.StartNew();
            await ThrowsAsync<OperationCanceledException>(() => WaitAsync(Busy(),
                () => { reads++; return Task.FromResult(unfinished); },
                _ => { cancels++; return Task.CompletedTask; }, token: cancellation.Token, cleanupTimeout: ShortDeadline));
            Expect(cancels == 1 && reads >= 1 && clock.Elapsed < TimeSpan.FromSeconds(2),
                "unconfirmed cleanup became success or escaped the cleanup deadline");
        });
        await Check("a read cancelled without the caller token is a transport failure requiring cleanup", async () =>
        {
            int reads = 0, cancels = 0;
            await ThrowsAsync<InvalidOperationException>(() => WaitAsync(Busy(),
                () => ++reads == 1 ? Task.FromCanceled<ShizukuInstallState>(new CancellationToken(true)) : Task.FromResult(Failed()),
                _ => { cancels++; return Task.CompletedTask; }));
            Expect(cancels == 1 && reads >= 2, "unrelated read cancellation bypassed transport failure cleanup");
        });

        Console.WriteLine($"LocalInstallOperationTests: {passed} passed, {failed} failed");
        return (passed, failed);
    }
}
