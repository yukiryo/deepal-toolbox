using System.Reflection;
using System.Security.Cryptography;
using Deepal.Toolbox.Core;

// Real filesystem tests: transferring the generated APK must outlive its source
// page while never giving the destination ownership of the original file.
var type = typeof(ApkService).Assembly.GetType("Deepal.Toolbox.Core.ApkInstallRequest");
if (type is null) { Console.WriteLine("FAIL: independent APK install handoff is not implemented"); return 1; }
var create = type.GetMethod("CreateAsync", BindingFlags.Public | BindingFlags.Static)!;
var root = Path.Combine(Path.GetTempPath(), "DeepalQuickInstallTests", Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(root);
int total = 0, failures = 0;

async Task<object> Prepare(string source, string name, string stage, CancellationToken ct = default)
{
    var task = (Task)create.Invoke(null, [source, name, stage, ct])!;
    await task;
    return task.GetType().GetProperty("Result")!.GetValue(task)!;
}
string FileOf(object request) => (string)type.GetProperty("FilePath")!.GetValue(request)!;
string NameOf(object request) => (string)type.GetProperty("DisplayName")!.GetValue(request)!;
void Dispose(object request) => ((IDisposable)request).Dispose();

await Test("copy is exact and survives source page cleanup", async () =>
{
    string source = Path.Combine(root, "generated.apk"), stage = Path.Combine(root, "stage-one");
    byte[] bytes = Enumerable.Range(0, 150000).Select(i => (byte)(i * 13)).ToArray();
    await File.WriteAllBytesAsync(source, bytes);
    var request = await Prepare(source, "音乐-分屏.apk", stage);
    try
    {
        Check(NameOf(request) == "音乐-分屏.apk", "display name lost");
        Check(Path.GetFullPath(FileOf(request)) != Path.GetFullPath(source), "source used as owned handoff");
        File.Delete(source);
        Check((await File.ReadAllBytesAsync(FileOf(request))).SequenceEqual(bytes), "generated payload was lost or changed");
    }
    finally { Dispose(request); }
    Check(!File.Exists(FileOf(request)), "owned copy leaked");
});

await Test("disposing handoff never deletes or rewrites original", async () =>
{
    string source = Path.Combine(root, "original.apk");
    byte[] bytes = "preserve original APK"u8.ToArray();
    await File.WriteAllBytesAsync(source, bytes);
    var request = await Prepare(source, "原包.apk", Path.Combine(root, "stage-two"));
    Dispose(request); Dispose(request);
    Check((await File.ReadAllBytesAsync(source)).SequenceEqual(bytes), "original changed on destination cleanup");
});

await Test("independent requests cannot delete each other's files", async () =>
{
    string source = Path.Combine(root, "repeat.apk"), stage = Path.Combine(root, "stage-three");
    await File.WriteAllBytesAsync(source, [4, 3, 2, 1]);
    var one = await Prepare(source, "same.apk", stage);
    var two = await Prepare(source, "same.apk", stage);
    try
    {
        Check(FileOf(one) != FileOf(two), "handoffs share one file");
        Dispose(one);
        Check(File.Exists(FileOf(two)), "disposing old input deleted the current input");
        Check((await File.ReadAllBytesAsync(FileOf(two))).SequenceEqual(new byte[] { 4, 3, 2, 1 }), "wrong input transferred");
    }
    finally { Dispose(one); Dispose(two); }
});

await Test("cancelled handoff leaves source and no partial APK", async () =>
{
    string source = Path.Combine(root, "cancel.apk"), stage = Path.Combine(root, "stage-four");
    await File.WriteAllBytesAsync(source, [1, 2, 3]);
    using var cancel = new CancellationTokenSource(); cancel.Cancel();
    await Reject<OperationCanceledException>(() => Prepare(source, "cancel.apk", stage, cancel.Token));
    Check(File.Exists(source), "cancel deleted source");
    Check(!Directory.Exists(stage) || Directory.GetFiles(stage).Length == 0, "cancel left a partial handoff");
});

await Test("missing source cannot leave a selected or partial APK", async () =>
{
    string stage = Path.Combine(root, "stage-five");
    await Reject<FileNotFoundException>(() => Prepare(Path.Combine(root, "missing.apk"), "missing.apk", stage));
    Check(!Directory.Exists(stage) || Directory.GetFiles(stage).Length == 0, "failure left a partial handoff");
});

Console.WriteLine($"RESULT {total - failures}/{total} passed");
return failures == 0 ? 0 : 1;

async Task Test(string name, Func<Task> action)
{
    total++;
    try { await action(); Console.WriteLine("PASS " + name); }
    catch (Exception e) { failures++; Console.WriteLine("FAIL " + name + ": " + e.GetType().Name + ": " + e.Message); }
}
static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }
static async Task Reject<T>(Func<Task> action) where T : Exception
{
    try { await action(); }
    catch (T) { return; }
    catch (TargetInvocationException e) when (e.InnerException is T) { return; }
    throw new Exception("Expected " + typeof(T).Name);
}
