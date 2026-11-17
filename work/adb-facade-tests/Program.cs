using Deepal.Toolbox.Core.Adb;

var fixture = Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "../../../../src/Deepal.Toolbox.Tests/Fixtures/standalone-metadata.apk"));
var a = new AdbEndpoint("192.0.2.10", 37111, AdbServiceKind.TlsConnect, "adb-device-a");
var b = new AdbEndpoint("192.0.2.11", 38222, AdbServiceKind.Pairing, "adb-device-b");
var tests = new (string Name, Func<Task> Run)[]
{
    ("pair keeps the existing connection target and uses its own endpoint", async () =>
    {
        var commands = new FakeCommands(); await using var installer = New(commands);
        await installer.ConnectAsync(a); await installer.PairAsync(b, "123456");
        Check(installer.ConnectedEndpoint == a, "Pairing changed the install target.");
        Check(commands.Commands.Last().SequenceEqual(new[] { "pair", "192.0.2.11:38222" }), "Pair was not pinned to its endpoint.");
    }),
    ("pairing endpoint cannot be connected", async () =>
    {
        var commands = new FakeCommands(); await using var installer = New(commands);
        await Throws<ArgumentException>(() => installer.ConnectAsync(b));
        Check(commands.Commands.Count == 0, "A pairing port reached the native connection client.");
    }),
    ("get-state and install use exact connected serial", async () =>
    {
        var commands = new FakeCommands(); await using var installer = New(commands);
        await installer.ConnectAsync(a); var result = await installer.InstallAsync(fixture);
        Check(commands.Commands[1].SequenceEqual(new[] { "-s", "192.0.2.10:37111", "get-state" }), "get-state used an unpinned target.");
        Check(commands.Commands.Last().SequenceEqual(new[] { "-s", "192.0.2.10:37111", "install", "-r", "--no-streaming", fixture }), "Install used an unpinned target or invalid argument order.");
        Check(result.DeviceAddress == "192.0.2.10:37111", "Reported device differs from actual native target.");
    }),
    ("Success substring is rejected", async () =>
    {
        var commands = new FakeCommands { InstallOutput = "AlmostSuccessButNotInstalled" }; await using var installer = New(commands);
        await installer.ConnectAsync(a); await Throws<IOException>(() => installer.InstallAsync(fixture));
    }),
    ("nonzero native exit rejects a Success line", async () =>
    {
        var commands = new FakeCommands { InstallExit = 1 }; await using var installer = New(commands);
        await installer.ConnectAsync(a); await Throws<IOException>(() => installer.InstallAsync(fixture));
    }),
    ("canceled get-state cleans the connection it just established", async () =>
    {
        using var cancel = new CancellationTokenSource();
        var commands = new FakeCommands { CancelAtGetState = cancel }; await using var installer = New(commands);
        await Throws<OperationCanceledException>(() => installer.ConnectAsync(a, token: cancel.Token));
        Check(installer.ConnectedEndpoint is null, "Canceled connection is still offered for installation.");
        Check(commands.Transports.Count == 0, "The canceled connection left its native transport connected.");
    }),
    ("failed get-state cleans the connection it just established", async () =>
    {
        var commands = new FakeCommands { State = "unauthorized" }; await using var installer = New(commands);
        await Throws<IOException>(() => installer.ConnectAsync(a));
        Check(installer.ConnectedEndpoint is null, "Rejected connection is still offered for installation.");
        Check(commands.Transports.Count == 0, "The rejected connection left its native transport connected.");
    })
};
var failures = 0;
foreach (var (name, run) in tests)
{
    try { await run(); Console.WriteLine("PASS " + name); }
    catch (Exception error) { failures++; Console.WriteLine($"FAIL {name}: {error.Message}"); }
}
Console.WriteLine($"{tests.Length - failures}/{tests.Length} passed");
return failures == 0 ? 0 : 1;

static AdbInstaller New(FakeCommands commands) => new(new AdbRuntimeOptions("not-executed", "not-written", false), new FakeDiscovery(), commands);
static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }
static async Task Throws<T>(Func<Task> action) where T : Exception
{
    try { await action(); } catch (T) { return; }
    throw new Exception($"Expected {typeof(T).Name}.");
}

sealed class FakeDiscovery : IAdbDiscovery
{
    public Task<IReadOnlyList<AdbEndpoint>> DiscoverAsync(CancellationToken token) => Task.FromResult<IReadOnlyList<AdbEndpoint>>([]);
    public void Dispose() { }
}

sealed class FakeCommands : IAdbCommandClient
{
    public List<string[]> Commands { get; } = [];
    public HashSet<string> Transports { get; } = [];
    public CancellationTokenSource? CancelAtGetState { get; init; }
    public string State { get; init; } = "device";
    public string InstallOutput { get; init; } = "Success";
    public int InstallExit { get; init; }
    public Task<AdbCommandResult> RunAsync(IReadOnlyList<string> arguments, string? standardInput = null, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        var args = arguments.ToArray(); Commands.Add(args);
        if (args[0] == "connect") Transports.Add(args[1]);
        if (args[0] == "disconnect") Transports.Remove(args[1]);
        if (args.Contains("get-state"))
        {
            CancelAtGetState?.Cancel(); cancellationToken.ThrowIfCancellationRequested();
            return Task.FromResult(new AdbCommandResult(0, State));
        }
        if (args[0] == "pair") return Task.FromResult(new AdbCommandResult(0, "Successfully paired to 192.0.2.11:38222 [guid=adb-device-b]"));
        if (args.Contains("install")) return Task.FromResult(new AdbCommandResult(InstallExit, InstallOutput));
        return Task.FromResult(new AdbCommandResult(0, "connected"));
    }
    public ValueTask DisposeAsync() { Transports.Clear(); return ValueTask.CompletedTask; }
}
