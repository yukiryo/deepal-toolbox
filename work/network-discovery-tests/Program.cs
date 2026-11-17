using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using Deepal.Toolbox.Core.Adb;

var tests = new List<(string Name, Func<Task> Run)>
{
    ("IPv4 CIDR uses the real network and handles /16, /31 and /32", CidrBoundaries),
    ("CIDR larger than /16 and IPv6 are rejected explicitly", RejectUnsupportedSubnets),
    ("A real loopback listener is found and streamed with its open port", LoopbackDevice),
    ("A real refused TCP connection confirms a responding host", RefusedConnection),
    ("A real TCP connect timeout does not confirm an online host", SilentConnection),
    ("Unresponsive probes produce no devices", UnresponsiveHosts),
    ("A reverse DNS failure preserves a responding device", ReverseDnsFailure),
    ("A subnet scan uses at most 32 concurrent host probes", BoundedConcurrency),
    ("Cancellation stops an active scan promptly", Cancellation),
};
tests.AddRange(MdnsTests.All);
var failed = 0;
foreach (var (name, run) in tests)
{
    try { await run(); Console.WriteLine("PASS " + name); }
    catch (Exception ex) { failed++; Console.WriteLine("FAIL " + name + ": " + ex); }
}
Console.WriteLine($"{tests.Count - failed}/{tests.Count} passed");
return failed == 0 ? 0 : 1;

static Task CidrBoundaries()
{
    Equal((0x7F000005u, 2), NetworkDeviceSearch.GetRange(new("127.0.0.6", 30, "loopback")));
    Equal((0x7F000004u, 2), NetworkDeviceSearch.GetRange(new("127.0.0.5", 31, "loopback")));
    Equal((0x7F000005u, 1), NetworkDeviceSearch.GetRange(new("127.0.0.5", 32, "loopback")));
    Equal((0x7F010001u, 65534), NetworkDeviceSearch.GetRange(new("127.1.20.50", 16, "loopback")));
    return Task.CompletedTask;
}

static async Task RejectUnsupportedSubnets()
{
    await Throws<ArgumentException>(() => NetworkDeviceSearch.ScanAsync(new("127.0.0.1", 15, "too large")));
    await Throws<ArgumentException>(() => NetworkDeviceSearch.ScanAsync(new("::1", 32, "IPv6")));
    await Throws<ArgumentException>(() => NetworkDeviceSearch.ScanAsync(new("bad address", 24, "invalid")));
    await Throws<ArgumentException>(() => NetworkDeviceSearch.ScanAsync(new("127.0.0.1", 33, "invalid")));
}

static async Task LoopbackDevice()
{
    var address = IPAddress.Parse("127.0.0.42");
    using var listener = new TcpListener(address, 5556);
    listener.Start();
    var streamed = new List<NetworkDevice>();
    var reported = new List<NetworkSearchProgress>();
    var result = await NetworkDeviceSearch.ScanAsync(new(address.ToString(), 32, "loopback"),
        new InlineProgress<NetworkDevice>(streamed.Add), new InlineProgress<NetworkSearchProgress>(reported.Add));
    Equal(1, result.Count);
    Equal("127.0.0.42", result[0].Address);
    Check(result[0].OpenPorts.Contains(5556), "The open listener port was not reported.");
    Equal(1, streamed.Count);
    Equal(new NetworkSearchProgress(1, 1, 1), reported[^1]);
}

static async Task RefusedConnection()
{
    var address = IPAddress.Parse("127.0.0.43");
    var listener = new TcpListener(address, 0);
    listener.Start();
    var port = ((IPEndPoint)listener.LocalEndpoint).Port;
    listener.Stop();
    // Windows retries a refused connect before surfacing WSAECONNREFUSED (about two seconds).
    var result = await SystemNetworkDeviceProbe.ProbeTcpAsync(address, port, TimeSpan.FromSeconds(4), default);
    Check(result.Responsive && !result.Open, "ConnectionRefused must confirm the host without calling its port open.");
}

static async Task SilentConnection()
{
    using var listener = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp);
    listener.Bind(new IPEndPoint(IPAddress.Parse("127.0.0.44"), 0));
    listener.Listen(1);
    var endpoint = (IPEndPoint)listener.LocalEndPoint!;
    var sockets = new List<Socket>();
    try
    {
        // Fill the real kernel accept queue without accepting connections. Further SYNs time out.
        using var fillTimeout = new CancellationTokenSource(TimeSpan.FromMilliseconds(400));
        var attempts = Enumerable.Range(0, 32).Select(async _ =>
        {
            var socket = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp);
            lock (sockets) sockets.Add(socket);
            try { await socket.ConnectAsync(endpoint, fillTimeout.Token); }
            catch (OperationCanceledException) { }
            catch (SocketException) { }
        });
        await Task.WhenAll(attempts);
        Check(sockets.Any(s => s.Connected), "The loopback accept queue could not be filled.");
        var result = await SystemNetworkDeviceProbe.ProbeTcpAsync(endpoint.Address, endpoint.Port,
            TimeSpan.FromMilliseconds(180), default);
        Check(!result.Responsive && !result.Open, "A timed out TCP connect was falsely reported as an online host.");
    }
    finally { foreach (var socket in sockets) socket.Dispose(); }
}

static async Task UnresponsiveHosts()
{
    var seen = new List<string>();
    var probe = new DelegateProbe((address, _) =>
    {
        lock (seen) seen.Add(address.ToString());
        return Task.FromResult(new HostProbeResult(false, []));
    });
    var result = await NetworkDeviceSearch.ScanCoreAsync(new("127.0.0.6", 30, "loopback"), probe);
    Equal(0, result.Count);
    Equal("127.0.0.5,127.0.0.6", string.Join(',', seen.Order(StringComparer.Ordinal)));
}

static async Task ReverseDnsFailure()
{
    var probe = new DelegateProbe((_, _) => Task.FromResult(new HostProbeResult(true, [443])),
        (_, _) => throw new SocketException((int)SocketError.HostNotFound));
    var result = await NetworkDeviceSearch.ScanCoreAsync(new("127.0.0.45", 32, "loopback"), probe);
    Equal(1, result.Count);
    Equal("127.0.0.45", result[0].Address);
    Equal("", result[0].Name);
    Check(result[0].OpenPorts.SequenceEqual([443]), "An open port was lost after failed reverse DNS.");
}

static async Task BoundedConcurrency()
{
    var active = 0;
    var maximum = 0;
    var probe = new DelegateProbe(async (_, token) =>
    {
        var current = Interlocked.Increment(ref active);
        int previous;
        do { previous = Volatile.Read(ref maximum); }
        while (current > previous && Interlocked.CompareExchange(ref maximum, current, previous) != previous);
        try { await Task.Delay(15, token); return new(false, []); }
        finally { Interlocked.Decrement(ref active); }
    });
    var progress = new List<NetworkSearchProgress>();
    await NetworkDeviceSearch.ScanCoreAsync(new("127.0.1.123", 24, "loopback"), probe,
        progress: new InlineProgress<NetworkSearchProgress>(progress.Add));
    Check(maximum is > 1 and <= 32, $"Unexpected concurrent probe count: {maximum}");
    Equal(new NetworkSearchProgress(254, 254, 0), progress[^1]);
    Check(progress.Zip(progress.Skip(1), (a, b) => a.Checked <= b.Checked).All(x => x), "Progress moved backwards.");
}

static async Task Cancellation()
{
    var probe = new DelegateProbe(async (_, token) =>
    {
        await Task.Delay(5000, token);
        return new(true, []);
    });
    using var cancellation = new CancellationTokenSource(70);
    var timer = Stopwatch.StartNew();
    await Throws<OperationCanceledException>(() => NetworkDeviceSearch.ScanCoreAsync(
        new("127.0.2.1", 24, "loopback"), probe, cancellationToken: cancellation.Token));
    Check(timer.Elapsed < TimeSpan.FromSeconds(1), "Cancellation waited for host timeouts.");
    using var alreadyCanceled = new CancellationTokenSource();
    alreadyCanceled.Cancel();
    await Throws<OperationCanceledException>(() => NetworkDeviceSearch.ScanAsync(
        new("127.0.0.1", 32, "loopback"), cancellationToken: alreadyCanceled.Token));
}

static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }
static void Equal<T>(T expected, T actual) where T : notnull
{
    if (!EqualityComparer<T>.Default.Equals(expected, actual)) throw new Exception($"Expected {expected}; actual {actual}");
}
static async Task Throws<T>(Func<Task> run) where T : Exception
{
    try { await run(); } catch (T) { return; }
    throw new Exception("Expected " + typeof(T).Name);
}

sealed class InlineProgress<T>(Action<T> report) : IProgress<T>
{
    public void Report(T value) => report(value);
}

sealed class DelegateProbe(Func<IPAddress, CancellationToken, Task<HostProbeResult>> probe,
    Func<IPAddress, CancellationToken, Task<string>>? name = null) : INetworkDeviceProbe
{
    public Task<HostProbeResult> ProbeAsync(IPAddress address, CancellationToken token) => probe(address, token);
    public Task<string> GetHostNameAsync(IPAddress address, CancellationToken token) => name?.Invoke(address, token) ?? Task.FromResult("");
}
