using System.Reflection;
using System.Security.Cryptography;
using Deepal.Toolbox.Core.Adb;

var tests = new (string Name, Func<Task> Body)[]
{
    ("local RSA identity and GoogleADB public key", HostKeyTests.RunAllAsync),
    ("connect and padded L06 frames", () => ConnectTest("normal")),
    ("prehashed AUTH signature and own public key", () => ConnectTest("auth")),
    ("reject corrupt checksum", () => ConnectFailure("checksum")),
    ("reject oversized frame before reading payload", () => ConnectFailure("oversize")),
    ("reject nonzero padding", () => ConnectFailure("padding")),
    ("STLS is rejected rather than called paired", () => ConnectFailure("tls")),
    ("EOF during handshake is failure", () => ConnectFailure("eof")),
    ("handshake cancellation closes connection", CancelHandshake),
    ("dispose interrupts a pending handshake", DisposeHandshake),
    ("numeric sync requires ACK and installs with unique marker", () => InstallTest(new(), true)),
    ("ASCII fallback and prompted password authenticate before upload", () => InstallTest(new() { AsciiOnly = true, Password = "local-test-secret" }, true)),
    ("quiet window retains a partially received frame", () => InstallTest(new() { SlowInitialFrame = true }, true)),
    ("password is never sent without a device prompt", () => InstallTest(new() { SuppliedPassword = "unused-test-secret" }, true)),
    ("delayed password echo is removed from returned output", () => InstallTest(new() { Password = "echo-test-secret", InstallOutput = "echo-test-secret\nSuccess\n" }, true)),
    ("missing sync ACK cannot become success", () => InstallTest(new() { OmitSyncAck = true }, false)),
    ("actual sync response timeout is failure and cleans the APK", () => InstallTest(new() { SilentSyncAck = true }, false)),
    ("unexpected sync ACK is failure", () => InstallTest(new() { InvalidSyncAck = true }, false)),
    ("nonzero install exit cannot become success", () => InstallTest(new() { InstallExitCode = 1 }, false)),
    ("Success substring is insufficient", () => InstallTest(new() { InstallOutput = "AlmostSuccessButNotInstalled\n" }, false)),
    ("Success without command marker is failure", () => InstallTest(new() { OmitInstallMarker = true }, false)),
    ("wrong password prevents any upload", WrongPassword),
    ("cancel while waiting for stream ACK", CancelOpen)
};
var failed = 0;
var executed = 0;
foreach (var (name, body) in tests)
{
    if (args.Length > 0 && !name.Contains(args[0], StringComparison.OrdinalIgnoreCase)) continue;
    executed++;
    try { await body(); Console.WriteLine($"PASS {name}"); }
    catch (Exception error) { failed++; Console.WriteLine($"FAIL {name}: {error.GetType().Name}: {error.Message}"); }
}
Console.WriteLine($"{executed - failed}/{executed} passed");
return failed == 0 ? 0 : 1;

static async Task ConnectTest(string mode)
{
    await WithServer(mode, null, async (client, endpoint, server) =>
    {
        await client.Connect(endpoint);
        Check(client.IsConnected, "Handshake did not establish a connected session.");
    });
}

static async Task ConnectFailure(string mode)
{
    await WithServer(mode, null, async (client, endpoint, server) =>
    {
        await MustFail(() => client.Connect(endpoint));
        Check(!client.IsConnected, "A rejected handshake remained connected.");
    });
}

static async Task CancelHandshake()
{
    await WithServer("silent", null, async (client, endpoint, server) =>
    {
        using var cancel = new CancellationTokenSource(150);
        await MustCancel(() => client.Connect(endpoint, cancel.Token));
        Check(!client.IsConnected, "Canceled handshake remained connected.");
    });
}

static async Task DisposeHandshake()
{
    await WithServer("silent", null, async (client, endpoint, server) =>
    {
        using var cancel = new CancellationTokenSource(TimeSpan.FromSeconds(3));
        var connect = client.Connect(endpoint, cancel.Token);
        await server.HandshakeReceived.WaitAsync(TimeSpan.FromSeconds(2));
        var dispose = client.DisposeAsync().AsTask();
        try { await dispose.WaitAsync(TimeSpan.FromMilliseconds(300)); }
        finally
        {
            cancel.Cancel();
            try { await connect; } catch (Exception e) when (e is OperationCanceledException or IOException or ObjectDisposedException) { }
            await dispose;
        }
    });
}

static async Task InstallTest(InstallScenario scenario, bool success)
{
    var file = Path.Combine(Path.GetTempPath(), $"deepal-adb-test-{Guid.NewGuid():N}.apk");
    scenario.Apk = Enumerable.Range(0, 150_003).Select(i => (byte)(i * 31)).ToArray();
    await File.WriteAllBytesAsync(file, scenario.Apk);
    var messages = new List<AdbProgress>();
    try
    {
        await WithServer("normal", scenario, async (client, endpoint, server) =>
        {
            await client.Connect(endpoint);
            if (success)
            {
                var result = await client.Install(file, scenario.SuppliedPassword ?? scenario.Password, true, new InlineProgress(messages.Add));
                Check(result.Split('\n').Any(line => line.Trim() == "Success"), "Independent Success line is absent.");
                Check(scenario.Password is null || !result.Contains(scenario.Password), "Password echo leaked to returned output.");
            }
            else
            {
                var error = await MustFail(() => client.Install(file, null, false, new InlineProgress(messages.Add)));
                if (scenario.SilentSyncAck) Check(error.Message.Contains("超时", StringComparison.Ordinal), "Timeout did not explain the failure in Chinese.");
            }
        });
        Check(scenario.AuthenticatedBeforeUpload, "Upload began without a proven shell command marker.");
        Check(scenario.RemotePath is not null && System.Text.RegularExpressions.Regex.IsMatch(scenario.RemotePath,
            "^/data/local/tmp/deepal-toolbox-[a-f0-9]{32}\\.apk$"), "Upload did not use its own GUID path.");
        if (!scenario.OmitInstallMarker)
            Check(scenario.CleanedPath == scenario.RemotePath, "Its own remote APK was not cleaned after the operation.");
        if (success)
        {
            Check(scenario.Uploaded.SequenceEqual(scenario.Apk), "Transferred APK bytes differ.");
            Check(scenario.InstallCommand?.Contains("setprop vecentek.model 1 && pm install -r ") == true,
                "L06 install flag did not use conditional chaining.");
        }
        else if (scenario.InstallCommand is not null)
            Check(!scenario.InstallCommand.Contains("setprop"), "Install flag was applied without opting in.");
        Check(!messages.Any(p => (scenario.Password is not null && p.Message.Contains(scenario.Password)) ||
            (scenario.SuppliedPassword is not null && p.Message.Contains(scenario.SuppliedPassword))), "Password leaked to progress.");
    }
    finally { File.Delete(file); }
}

static async Task WrongPassword()
{
    var scenario = new InstallScenario { Password = "correct-test-secret" };
    var file = Path.Combine(Path.GetTempPath(), $"deepal-adb-test-{Guid.NewGuid():N}.apk");
    await File.WriteAllBytesAsync(file, [1, 2, 3]);
    try
    {
        await WithServer("normal", scenario, async (client, endpoint, server) =>
        {
            await client.Connect(endpoint);
            await MustFail(() => client.Install(file, "wrong-test-secret", false));
        });
        Check(scenario.RemotePath is null, "Wrong password still uploaded a file.");
    }
    finally { File.Delete(file); }
}

static async Task CancelOpen()
{
    var file = Path.Combine(Path.GetTempPath(), $"deepal-adb-test-{Guid.NewGuid():N}.apk");
    await File.WriteAllBytesAsync(file, [1, 2, 3]);
    try
    {
        await WithServer("no-open-ack", new(), async (client, endpoint, server) =>
        {
            await client.Connect(endpoint);
            using var cancel = new CancellationTokenSource(200);
            await MustCancel(() => client.Install(file, null, false, token: cancel.Token));
            Check(!client.IsConnected, "Canceled install retained an uncertain connection.");
        });
    }
    finally { File.Delete(file); }
}

static async Task WithServer(string mode, InstallScenario? scenario, Func<Client, AdbEndpoint, FakeAdbd, Task> body)
{
    var keys = Path.Combine(Path.GetTempPath(), $"deepal-adb-keys-{Guid.NewGuid():N}");
    await using var server = new FakeAdbd(mode, scenario);
    await using var client = new Client(keys);
    try { await body(client, server.Endpoint, server); }
    finally { await client.DisposeAsync(); await server.Finish(); if (Directory.Exists(keys)) Directory.Delete(keys, true); }
}

static async Task<Exception> MustFail(Func<Task> body)
{
    try { await body(); }
    catch (Exception error) when (error is IOException or InvalidOperationException or NotSupportedException or TimeoutException) { return error; }
    throw new Exception("The failed protocol operation was accepted as successful.");
}

static async Task MustCancel(Func<Task> body)
{
    try { await body(); }
    catch (OperationCanceledException) { return; }
    throw new Exception("Cancellation was not propagated.");
}

static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }

sealed class InlineProgress(Action<AdbProgress> callback) : IProgress<AdbProgress>
{
    public void Report(AdbProgress value) => callback(value);
}

// Reflection lets the initial RED run report the missing implementation as a test failure.
sealed class Client : IAsyncDisposable
{
    private readonly object target;
    private readonly Type type;
    public Client(string keys)
    {
        type = typeof(AdbEndpoint).Assembly.GetType("Deepal.Toolbox.Core.Adb.L06AdbClient")
            ?? throw new Exception("L06 ADB implementation is missing.");
        target = Activator.CreateInstance(type, keys)!;
    }
    public bool IsConnected => (bool)type.GetProperty("IsConnected")!.GetValue(target)!;
    public Task Connect(AdbEndpoint endpoint, CancellationToken token = default) =>
        Invoke<Task>("ConnectAsync", endpoint, token);
    public Task<string> Install(string path, string? password, bool flag, IProgress<AdbProgress>? progress = null, CancellationToken token = default) =>
        Invoke<Task<string>>("InstallAsync", path, password, flag, progress, token);
    public ValueTask DisposeAsync() => Invoke<ValueTask>("DisposeAsync");
    private T Invoke<T>(string name, params object?[] args)
    {
        try { return (T)type.GetMethod(name)!.Invoke(target, args)!; }
        catch (TargetInvocationException error) when (error.InnerException is not null)
        { System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(error.InnerException).Throw(); throw; }
    }
}
