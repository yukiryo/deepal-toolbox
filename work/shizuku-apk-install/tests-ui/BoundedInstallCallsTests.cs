using System.Collections.Concurrent;
using System.Diagnostics;
using Deepal.Toolbox.Android.Modules;

internal static class BoundedInstallCallsTests
{
    private static readonly TimeSpan Short = TimeSpan.FromMilliseconds(40);
    private static readonly TimeSpan Limit = TimeSpan.FromSeconds(2);
    private static ShizukuInstallState Accepted(string id = "original-install") => new(true, true, true, true, null)
    {
        Accepted = true, Busy = true, OperationId = id, Phase = "connecting", CleanupComplete = false
    };
    private static void Expect(bool value, string message) { if (!value) throw new Exception(message); }
    private static async Task<T> ThrowsAsync<T>(Func<Task> action) where T : Exception
    {
        try { await action(); }
        catch (T error) { return error; }
        throw new Exception("Expected " + typeof(T).Name);
    }
    private sealed class Blocking<T>(Func<T> result) : IDisposable
    {
        private readonly ManualResetEventSlim release = new(false);
        public readonly TaskCompletionSource Entered = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public readonly TaskCompletionSource Finished = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public int Calls;
        public T Invoke()
        {
            Interlocked.Increment(ref Calls); Entered.TrySetResult();
            try { release.Wait(); return result(); }
            finally { Finished.TrySetResult(); }
        }
        public async Task ReleaseAsync()
        {
            release.Set();
            if (Volatile.Read(ref Calls) != 0) await Finished.Task.WaitAsync(Limit);
        }
        public void Dispose() { release.Set(); release.Dispose(); }
    }
    private static async Task AvailableAsync(BoundedInstallCalls gate)
    {
        var clock = Stopwatch.StartNew();
        while (true)
        {
            try
            {
                var result = await gate.BeginAsync(() => Accepted("probe"), _ => Task.CompletedTask,
                    CancellationToken.None, Limit);
                Expect(result.OperationId == "probe", "the next normal begin changed identity"); return;
            }
            catch (InvalidOperationException) when (clock.Elapsed < Limit) { await Task.Delay(1); }
        }
    }
    private static Task BlockedBeginAsync(BoundedInstallCalls gate, Action invoked)
        => ThrowsAsync<InvalidOperationException>(() => gate.BeginAsync(() => { invoked(); return Accepted("must-not-start"); },
            _ => Task.CompletedTask, CancellationToken.None, Short));

    public static async Task<(int Passed, int Failed)> RunAsync()
    {
        int passed = 0, failed = 0;
        async Task Check(string name, Func<Task> body)
        {
            try { await body().WaitAsync(TimeSpan.FromSeconds(5)); Console.WriteLine("PASS " + name); passed++; }
            catch (Exception error) { Console.WriteLine("FAIL " + name + ": " + error.Message); failed++; }
        }

        await Check("a blocked read has one shared original call across repeated waiter deadlines", async () =>
        {
            var gate = new BoundedInstallCalls(); var expected = Accepted();
            using var blocked = new Blocking<ShizukuInstallState>(() => expected);
            try
            {
                var first = gate.ReadAsync(blocked.Invoke, CancellationToken.None, Short);
                await blocked.Entered.Task.WaitAsync(Limit);
                await ThrowsAsync<TimeoutException>(() => first);
                for (int attempt = 0; attempt < 12; attempt++)
                    await ThrowsAsync<TimeoutException>(() => gate.ReadAsync(blocked.Invoke, CancellationToken.None, TimeSpan.FromMilliseconds(2)));
                int alternateCalls = 0;
                var shared = gate.ReadAsync(() => { alternateCalls++; return Accepted("wrong"); }, CancellationToken.None, Limit);
                await blocked.ReleaseAsync();
                Expect(ReferenceEquals(await shared, expected) && blocked.Calls == 1 && alternateCalls == 0,
                    "a timed-out read created another worker or replaced the original result");
                var next = await gate.ReadAsync(() => Accepted("fresh"), CancellationToken.None, Limit);
                Expect(next.OperationId == "fresh", "a completed read prevented a fresh snapshot");
            }
            finally { await blocked.ReleaseAsync(); }
        });
        await Check("cancelling one read waiter returns promptly without cancelling another waiter", async () =>
        {
            var gate = new BoundedInstallCalls(); using var cancellation = new CancellationTokenSource();
            using var blocked = new Blocking<ShizukuInstallState>(() => Accepted());
            try
            {
                var first = gate.ReadAsync(blocked.Invoke, cancellation.Token, Limit);
                await blocked.Entered.Task.WaitAsync(Limit);
                var second = gate.ReadAsync(blocked.Invoke, CancellationToken.None, Limit);
                var clock = Stopwatch.StartNew(); cancellation.Cancel();
                var error = await ThrowsAsync<OperationCanceledException>(() => first);
                Expect(clock.Elapsed < TimeSpan.FromMilliseconds(500) && error.CancellationToken == cancellation.Token && !second.IsCompleted,
                    "waiter cancellation waited for the synchronous original call or poisoned another caller");
                await blocked.ReleaseAsync(); await second;
                Expect(blocked.Calls == 1, "a separate waiter started a duplicate read");
            }
            finally { await blocked.ReleaseAsync(); }
        });
        await Check("a read that faults after timeout is observed and does not retain the read slot", async () =>
        {
            var gate = new BoundedInstallCalls();
            using var blocked = new Blocking<ShizukuInstallState>(() => throw new IOException("late read failure"));
            try
            {
                await ThrowsAsync<TimeoutException>(() => gate.ReadAsync(blocked.Invoke, CancellationToken.None, Short));
                var late = gate.ReadAsync(blocked.Invoke, CancellationToken.None, Limit);
                await blocked.ReleaseAsync();
                await ThrowsAsync<IOException>(() => late);
                var next = await gate.ReadAsync(() => Accepted("fresh"), CancellationToken.None, Limit);
                Expect(next.OperationId == "fresh", "a late read failure retained or poisoned the read slot");
            }
            finally { await blocked.ReleaseAsync(); }
        });
        await Check("pre-cancelled read begin and cancel do not invoke any synchronous delegate", async () =>
        {
            var gate = new BoundedInstallCalls(); using var source = new CancellationTokenSource(); source.Cancel(); int calls = 0;
            await ThrowsAsync<OperationCanceledException>(() => gate.ReadAsync(() => { calls++; return Accepted(); }, source.Token));
            await ThrowsAsync<OperationCanceledException>(() => gate.BeginAsync(() => { calls++; return Accepted(); }, _ => { calls++; return Task.CompletedTask; }, source.Token));
            await ThrowsAsync<OperationCanceledException>(() => gate.CancelAsync("original-install", _ => { calls++; return Task.CompletedTask; }, source.Token));
            await ThrowsAsync<OperationCanceledException>(() => gate.RequestPermissionAsync(() => { calls++; return Task.CompletedTask; }, source.Token));
            Expect(calls == 0, "a pre-cancelled caller started backend work");
        });
        await Check("a normal accepted begin returns unchanged and never automatically cancels", async () =>
        {
            var gate = new BoundedInstallCalls(); var expected = Accepted(); int cancels = 0;
            var result = await gate.BeginAsync(() => expected, _ => { cancels++; return Task.CompletedTask; }, CancellationToken.None, Limit);
            Expect(ReferenceEquals(result, expected) && cancels == 0, "normal handoff was cancelled or replaced");
            await AvailableAsync(gate);
        });
        await Check("begin timeout retains ownership and cancels a late accepted result by its original id", async () =>
        {
            var gate = new BoundedInstallCalls(); using var blocked = new Blocking<ShizukuInstallState>(() => Accepted("late-original"));
            var cancelled = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously); int newBegins = 0, cancels = 0;
            try
            {
                await ThrowsAsync<TimeoutException>(() => gate.BeginAsync(blocked.Invoke, id => { Interlocked.Increment(ref cancels); cancelled.TrySetResult(id); return Task.CompletedTask; }, CancellationToken.None, Short));
                for (int attempt = 0; attempt < 12; attempt++) await BlockedBeginAsync(gate, () => newBegins++);
                Expect(blocked.Calls == 1 && newBegins == 0 && !cancelled.Task.IsCompleted, "an outstanding begin released its slot or invented an id");
                await blocked.ReleaseAsync();
                Expect(await cancelled.Task.WaitAsync(Limit) == "late-original" && cancels == 1, "the late accepted installation lost matching cancellation");
                await AvailableAsync(gate);
            }
            finally { await blocked.ReleaseAsync(); }
        });
        await Check("caller cancellation returns promptly but retains a late begin cancellation observer", async () =>
        {
            var gate = new BoundedInstallCalls(); using var source = new CancellationTokenSource();
            using var blocked = new Blocking<ShizukuInstallState>(() => Accepted("cancelled-caller"));
            var cancelled = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
            try
            {
                var pending = gate.BeginAsync(blocked.Invoke, id => { cancelled.TrySetResult(id); return Task.CompletedTask; }, source.Token, Limit);
                await blocked.Entered.Task.WaitAsync(Limit); var clock = Stopwatch.StartNew(); source.Cancel();
                var error = await ThrowsAsync<OperationCanceledException>(() => pending);
                Expect(error.CancellationToken == source.Token && clock.Elapsed < TimeSpan.FromMilliseconds(500), "begin cancellation waited for the original call");
                await BlockedBeginAsync(gate, () => throw new Exception("duplicate begin"));
                await blocked.ReleaseAsync(); Expect(await cancelled.Task.WaitAsync(Limit) == "cancelled-caller", "late result was abandoned after token cancellation");
                await AvailableAsync(gate);
            }
            finally { await blocked.ReleaseAsync(); }
        });
        await Check("late rejected or identity-less begins never cancel an unrelated operation", async () =>
        {
            foreach (var state in new[] { Accepted() with { Accepted = false }, Accepted() with { OperationId = "" } })
            {
                var gate = new BoundedInstallCalls(); using var blocked = new Blocking<ShizukuInstallState>(() => state); int cancels = 0;
                try
                {
                    await ThrowsAsync<TimeoutException>(() => gate.BeginAsync(blocked.Invoke, _ => { cancels++; return Task.CompletedTask; }, CancellationToken.None, Short));
                    await blocked.ReleaseAsync(); await AvailableAsync(gate);
                    Expect(cancels == 0, "a rejected or identity-less begin cancelled another operation");
                }
                finally { await blocked.ReleaseAsync(); }
            }
        });
        await Check("a normal begin exception releases ownership without inventing cancellation", async () =>
        {
            var gate = new BoundedInstallCalls(); int cancels = 0;
            var error = await ThrowsAsync<IOException>(() => gate.BeginAsync(() => throw new IOException("begin failed"), _ => { cancels++; return Task.CompletedTask; }, CancellationToken.None, Limit));
            Expect(error.Message == "begin failed" && cancels == 0, "begin failure was replaced or cancelled a nonexistent operation"); await AvailableAsync(gate);
        });
        await Check("a late accepted begin keeps the gate while its synchronous cancellation does not return", async () =>
        {
            var gate = new BoundedInstallCalls(); using var begin = new Blocking<ShizukuInstallState>(() => Accepted("held-cancel"));
            using var cancel = new Blocking<bool>(() => true); var ids = new ConcurrentQueue<string>(); int otherBegins = 0, alternateCancels = 0;
            Task Cancel(string id) { ids.Enqueue(id); cancel.Invoke(); return Task.CompletedTask; }
            try
            {
                await ThrowsAsync<TimeoutException>(() => gate.BeginAsync(begin.Invoke, Cancel, CancellationToken.None, Short));
                await begin.ReleaseAsync(); await cancel.Entered.Task.WaitAsync(Limit);
                for (int attempt = 0; attempt < 12; attempt++) await BlockedBeginAsync(gate, () => otherBegins++);
                await ThrowsAsync<TimeoutException>(() => gate.CancelAsync("held-cancel", _ => { alternateCancels++; return Task.CompletedTask; }, timeout: Short));
                Expect(cancel.Calls == 1 && ids.SequenceEqual(["held-cancel"]) && otherBegins == 0 && alternateCancels == 0,
                    "a timed-out late cancel lost its task identity or accumulated workers");
                await BlockedBeginAsync(gate, () => otherBegins++);
                var snapshot = await gate.ReadAsync(() => Accepted("read-still-works"), CancellationToken.None, Limit);
                Expect(snapshot.OperationId == "read-still-works", "late cancellation blocked independent state reads");
                await cancel.ReleaseAsync(); await AvailableAsync(gate);
            }
            finally { await begin.ReleaseAsync(); await cancel.ReleaseAsync(); }
        });
        await Check("same-id cancels share the raw pending call while different ids and begin are rejected", async () =>
        {
            var gate = new BoundedInstallCalls(); using var blocked = new Blocking<bool>(() => true); int alternate = 0, begins = 0;
            Task Cancel(string _) { blocked.Invoke(); return Task.CompletedTask; }
            try
            {
                var first = gate.CancelAsync("one", Cancel, timeout: Limit); await blocked.Entered.Task.WaitAsync(Limit);
                var shared = gate.CancelAsync("one", _ => { alternate++; return Task.CompletedTask; }, timeout: Limit);
                await ThrowsAsync<InvalidOperationException>(() => gate.CancelAsync("two", _ => { alternate++; return Task.CompletedTask; }, timeout: Short));
                await BlockedBeginAsync(gate, () => begins++);
                await blocked.ReleaseAsync(); await Task.WhenAll(first, shared);
                Expect(blocked.Calls == 1 && alternate == 0 && begins == 0, "pending cancel identity was not shared or isolated"); await AvailableAsync(gate);
            }
            finally { await blocked.ReleaseAsync(); }
        });
        await Check("cancel wait timeout and token cancellation retain the raw call until it actually exits", async () =>
        {
            var gate = new BoundedInstallCalls(); using var blocked = new Blocking<bool>(() => true); using var source = new CancellationTokenSource(); int alternate = 0;
            Task Cancel(string _) { blocked.Invoke(); return Task.CompletedTask; }
            try
            {
                var pending = gate.CancelAsync("same", Cancel, source.Token, Limit); await blocked.Entered.Task.WaitAsync(Limit); source.Cancel();
                await ThrowsAsync<OperationCanceledException>(() => pending);
                await ThrowsAsync<TimeoutException>(() => gate.CancelAsync("same", _ => { alternate++; return Task.CompletedTask; }, timeout: Short));
                for (int attempt = 0; attempt < 12; attempt++) await BlockedBeginAsync(gate, () => alternate++);
                Expect(blocked.Calls == 1 && alternate == 0, "a cancelled or timed-out wait discarded a still-running cancel call");
                await blocked.ReleaseAsync(); await AvailableAsync(gate);
            }
            finally { await blocked.ReleaseAsync(); }
        });
        await Check("a failed raw cancel is observed and releases the slot after the actual call ends", async () =>
        {
            var gate = new BoundedInstallCalls();
            var error = await ThrowsAsync<IOException>(() => gate.CancelAsync("one", _ => throw new IOException("cancel transport failed"), timeout: Limit));
            Expect(error.Message == "cancel transport failed", "cancel failure was replaced"); await AvailableAsync(gate);
        });
        await Check("cancellation at completed begin handoff still cancels the accepted original id", async () =>
        {
            var gate = new BoundedInstallCalls(); using var source = new CancellationTokenSource();
            var cancelled = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
            await ThrowsAsync<OperationCanceledException>(() => gate.BeginAsync(() => { source.Cancel(); return Accepted("handoff-race"); },
                id => { cancelled.TrySetResult(id); return Task.CompletedTask; }, source.Token, Limit));
            Expect(await cancelled.Task.WaitAsync(Limit) == "handoff-race", "a cancellation during handoff lost the accepted begin"); await AvailableAsync(gate);
        });
        await Check("invalid finite deadlines are rejected before creating any backend calls", async () =>
        {
            var gate = new BoundedInstallCalls(); int calls = 0;
            foreach (var timeout in new[] { TimeSpan.Zero, TimeSpan.FromMilliseconds(-1), TimeSpan.MaxValue })
            {
                await ThrowsAsync<ArgumentOutOfRangeException>(() => gate.ReadAsync(() => { calls++; return Accepted(); }, CancellationToken.None, timeout));
                await ThrowsAsync<ArgumentOutOfRangeException>(() => gate.BeginAsync(() => { calls++; return Accepted(); }, _ => Task.CompletedTask, CancellationToken.None, timeout));
                await ThrowsAsync<ArgumentOutOfRangeException>(() => gate.CancelAsync("one", _ => { calls++; return Task.CompletedTask; }, timeout: timeout));
            }
            Expect(calls == 0, "invalid deadlines started backend work");
        });
        await Check("blocked authorization is bounded shared and prevents begin until the raw request exits", async () =>
        {
            var gate = new BoundedInstallCalls(); using var blocked = new Blocking<bool>(() => true); int alternate = 0;
            Task Request() { blocked.Invoke(); return Task.CompletedTask; }
            try
            {
                await ThrowsAsync<TimeoutException>(() => gate.RequestPermissionAsync(Request, CancellationToken.None, Short));
                for (int attempt = 0; attempt < 12; attempt++)
                    await ThrowsAsync<TimeoutException>(() => gate.RequestPermissionAsync(() => { alternate++; return Task.CompletedTask; }, CancellationToken.None, TimeSpan.FromMilliseconds(2)));
                await BlockedBeginAsync(gate, () => alternate++);
                Expect(blocked.Calls == 1 && alternate == 0, "a hung authorization request accumulated calls or allowed installation");
                await blocked.ReleaseAsync(); await AvailableAsync(gate);
            }
            finally { await blocked.ReleaseAsync(); }
        });
        await Check("completed authorization permits an explicit begin and never starts installation itself", async () =>
        {
            var gate = new BoundedInstallCalls(); int requests = 0, begins = 0;
            await gate.RequestPermissionAsync(() => { requests++; return Task.CompletedTask; }, CancellationToken.None, Limit);
            Expect(requests == 1 && begins == 0, "authorization itself started installation");
            var result = await gate.BeginAsync(() => { begins++; return Accepted("after-permission"); }, _ => Task.CompletedTask, CancellationToken.None, Limit);
            Expect(begins == 1 && result.OperationId == "after-permission", "a completed authorization retained the begin gate");
        });

        Console.WriteLine($"BoundedInstallCallsTests: {passed} passed, {failed} failed");
        return (passed, failed);
    }
}
