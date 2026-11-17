using Deepal.Toolbox.Android.Modules;
using System.Text;

int passed = 0, failed = 0;
var testRoot = Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "..", "..", ".."));
if (new DirectoryInfo(testRoot).Name != "diagnostic-export-tests") throw new IOException("Unexpected test workspace");
var runsRoot = Path.Combine(testRoot, "runs");
var folder = Path.Combine(runsRoot, Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(folder);
var sourcePath = Path.Combine(folder, "diagnostic.txt");
await File.WriteAllTextAsync(sourcePath, "diagnostic\n中文\n", new UTF8Encoding(false));
async Task Check(string name, Func<Task> body)
{
    try { await body().WaitAsync(TimeSpan.FromSeconds(5)); Console.WriteLine("PASS " + name); passed++; }
    catch (Exception error) { Console.WriteLine("FAIL " + name + ": " + error.Message); failed++; }
}
void Expect(bool condition, string message) { if (!condition) throw new Exception(message); }
await Check("cancelled save preserves collected history and writes nothing", async () =>
{
    var workflow = new DiagnosticExportWorkflow();
    var result = await workflow.RunAsync(() => sourcePath, _ => Task.FromResult<Func<Stream>?>(null), CancellationToken.None);
    Expect(result.Outcome == DiagnosticExportOutcome.Cancelled && File.Exists(sourcePath), "cancel became success or cleared history");
});
await Check("successful save copies actual UTF8 bytes and closes the output", async () =>
{
    var targetPath = Path.Combine(folder, "saved.txt");
    var workflow = new DiagnosticExportWorkflow();
    var result = await workflow.RunAsync(() => sourcePath,
        _ => Task.FromResult<Func<Stream>?>(() => File.Create(targetPath)), CancellationToken.None);
    Expect(result.Outcome == DiagnosticExportOutcome.Saved, "a completed copy was not reported as saved");
    var expected = await File.ReadAllBytesAsync(sourcePath);
    var actual = await File.ReadAllBytesAsync(targetPath);
    Expect(expected.SequenceEqual(actual), "saved bytes changed");
    using var exclusive = File.Open(targetPath, FileMode.Open, FileAccess.ReadWrite, FileShare.None);
});
await Check("failed SAF output never reports success and keeps history", async () =>
{
    var result = await new DiagnosticExportWorkflow().RunAsync(() => sourcePath,
        _ => Task.FromResult<Func<Stream>?>(() => throw new IOException("provider unavailable")), CancellationToken.None);
    Expect(result.Outcome == DiagnosticExportOutcome.Failed && result.Stage == DiagnosticExportStage.Saving && File.Exists(sourcePath),
        "output failure was misreported or erased evidence");
});
await Check("a device without a save picker offers copy without opening any output", async () =>
{
    var result = await new DiagnosticExportWorkflow().RunAsync(() => sourcePath,
        _ => throw new DiagnosticDocumentUnavailableException(), CancellationToken.None);
    Expect(result.Outcome == DiagnosticExportOutcome.CopyAvailable && result.Path == sourcePath, "no-picker fallback lost the collected log");
});
await Check("double-click and collection timeout retain the original background task", async () =>
{
    var workflow = new DiagnosticExportWorkflow(); using var release = new ManualResetEventSlim();
    var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
    var finished = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously); int calls = 0, pickerCalls = 0;
    string Collect() { Interlocked.Increment(ref calls); entered.TrySetResult(); release.Wait(); finished.TrySetResult(); return sourcePath; }
    Task<Func<Stream>?> Picker(CancellationToken _) { pickerCalls++; return Task.FromResult<Func<Stream>?>(null); }
    try
    {
        var first = workflow.RunAsync(Collect, Picker, CancellationToken.None, TimeSpan.FromMilliseconds(40));
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(2));
        var second = await workflow.RunAsync(Collect, Picker, CancellationToken.None);
        Expect(second.Outcome == DiagnosticExportOutcome.Busy, "double-click launched another collector");
        var timedOut = await first;
        Expect(timedOut.Outcome == DiagnosticExportOutcome.Failed && timedOut.Error is TimeoutException, "blocked collector did not time out");
        Expect(!workflow.IsBusy, "background JNI permanently locked the UI workflow");
        var afterTimeout = await workflow.RunAsync(Collect, Picker, CancellationToken.None);
        Expect(afterTimeout.Outcome == DiagnosticExportOutcome.Busy && calls == 1 && pickerCalls == 0, "timeout released a still-running collector or opened stale picker");
    }
    finally { release.Set(); await finished.Task.WaitAsync(TimeSpan.FromSeconds(2)); }
});
await Check("cancellation while collecting cannot later open a picker", async () =>
{
    var workflow = new DiagnosticExportWorkflow(); using var cancellation = new CancellationTokenSource(); using var release = new ManualResetEventSlim();
    var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously); var finished = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously); int picks = 0;
    try
    {
        var operation = workflow.RunAsync(() => { entered.TrySetResult(); release.Wait(); finished.TrySetResult(); return sourcePath; },
            _ => { picks++; return Task.FromResult<Func<Stream>?>(null); }, cancellation.Token);
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(2)); cancellation.Cancel();
        Expect((await operation).Outcome == DiagnosticExportOutcome.Cancelled, "destroyed activity did not cancel promptly");
    }
    finally { release.Set(); await finished.Task.WaitAsync(TimeSpan.FromSeconds(2)); }
    Expect(picks == 0 && File.Exists(sourcePath), "late collection opened a picker or removed history");
});
await Check("a recreated activity cannot start another collector while the old JNI call remains blocked", async () =>
{
    var oldActivity = new DiagnosticExportWorkflow(); var newActivity = new DiagnosticExportWorkflow();
    using var release = new ManualResetEventSlim();
    var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
    var finished = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously); int newerCalls = 0;
    try
    {
        var result = await oldActivity.RunAsync(() => { entered.TrySetResult(); release.Wait(); finished.TrySetResult(); return sourcePath; },
            _ => Task.FromResult<Func<Stream>?>(null), CancellationToken.None, TimeSpan.FromMilliseconds(40));
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Expect(result.Error is TimeoutException && !oldActivity.IsBusy && !newActivity.IsBusy, "timeout locked either activity UI");
        var second = await newActivity.RunAsync(() => { newerCalls++; return sourcePath; },
            _ => Task.FromResult<Func<Stream>?>(null), CancellationToken.None);
        Expect(second.Outcome == DiagnosticExportOutcome.Busy && newerCalls == 0, "activity recreation bypassed the old JNI ownership");
    }
    finally { release.Set(); await finished.Task.WaitAsync(TimeSpan.FromSeconds(2)); }
    DiagnosticExportResult next;
    do
    {
        next = await newActivity.RunAsync(() => { newerCalls++; return sourcePath; },
            _ => Task.FromResult<Func<Stream>?>(null), CancellationToken.None);
        if (next.Outcome == DiagnosticExportOutcome.Busy) await Task.Delay(1);
    } while (next.Outcome == DiagnosticExportOutcome.Busy);
    Expect(next.Outcome == DiagnosticExportOutcome.Cancelled && newerCalls == 1, "completed old JNI call never released the process slot");
});
await Check("blocked output stays owned after timeout and late completion cannot report saved", async () =>
{
    var workflow = new DiagnosticExportWorkflow(); using var release = new ManualResetEventSlim();
    var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously); var closed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously); int opens = 0;
    try
    {
        var result = await workflow.RunAsync(() => sourcePath, _ => Task.FromResult<Func<Stream>?>(() =>
        {
            Interlocked.Increment(ref opens); entered.TrySetResult(); release.Wait(); return new CompletionStream(closed);
        }), CancellationToken.None, ioTimeout: TimeSpan.FromMilliseconds(40));
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Expect(result.Outcome == DiagnosticExportOutcome.Failed && result.Stage == DiagnosticExportStage.Saving && result.Error is TimeoutException,
            "blocked output never reached a bounded result");
        var next = await new DiagnosticExportWorkflow().RunAsync(() => sourcePath, _ => Task.FromResult<Func<Stream>?>(() => { opens++; return new MemoryStream(); }), CancellationToken.None);
        Expect(next.Outcome == DiagnosticExportOutcome.Busy && opens == 1, "new export overlapped unfinished output");
    }
    finally { release.Set(); await closed.Task.WaitAsync(TimeSpan.FromSeconds(2)); }
});
await Check("stale document callback cannot complete a newer request", async () =>
{
    var requests = new DocumentRequestCoordinator<string>(); using var cancellation = new CancellationTokenSource();
    var old = requests.RequestAsync(1001, () => { }, cancellation.Token); cancellation.Cancel();
    try { await old; throw new Exception("old request remained alive"); } catch (OperationCanceledException) { }
    var current = requests.RequestAsync(1002, () => { }, CancellationToken.None);
    Expect(!requests.Complete(1001, "wrong") && !current.IsCompleted, "stale URI completed the new request");
    Expect(requests.Complete(1002, "current") && await current == "current", "matching current URI was lost");
});
await Check("a pending picker cannot be overwritten and launch failure releases its slot", async () =>
{
    var requests = new DocumentRequestCoordinator<string>();
    var first = requests.RequestAsync(1003, () => { }, CancellationToken.None);
    try { await requests.RequestAsync(1004, () => throw new Exception("must not launch"), CancellationToken.None); throw new Exception("double picker accepted"); }
    catch (InvalidOperationException) { }
    requests.Complete(1003, null); Expect(await first is null, "cancelled picker became a non-null result");
    try { await requests.RequestAsync(1005, () => throw new IOException("no picker"), CancellationToken.None); throw new Exception("launch failure swallowed"); }
    catch (IOException) { }
    var next = requests.RequestAsync(1006, () => { }, CancellationToken.None); requests.Complete(1006, "ok");
    Expect(await next == "ok", "failed launch retained document ownership");
});
await Check("clipboard fallback is bounded and never cuts a surrogate pair", async () =>
{
    var longPath = Path.Combine(folder, "long.txt"); await File.WriteAllTextAsync(longPath, "abc😀trailing-text-to-truncate", new UTF8Encoding(false));
    var text = await DiagnosticExportWorkflow.ReadClipboardTextAsync(longPath, CancellationToken.None, 12);
    Expect(text.StartsWith("abc\n", StringComparison.Ordinal) && !text.Contains('\uD83D') && text.Length <= 12, "clipboard exceeded cap or split emoji");
});
Console.WriteLine($"{passed} passed, {failed} failed");
Environment.ExitCode = failed == 0 ? 0 : 1;
// All files below belong to this unique test directory; leave failed-run evidence for inspection.
if (failed == 0)
{
    var resolved = Path.GetFullPath(folder);
    var allowedRoot = Path.GetFullPath(runsRoot).TrimEnd(Path.DirectorySeparatorChar);
    if (!resolved.StartsWith(allowedRoot + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase)
        || resolved == Path.GetPathRoot(resolved)) throw new IOException("Unsafe test cleanup target");
    Directory.Delete(resolved, true);
}

sealed class CompletionStream(TaskCompletionSource closed) : MemoryStream
{
    protected override void Dispose(bool disposing) { base.Dispose(disposing); closed.TrySetResult(); }
}
