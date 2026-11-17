using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text;
using Deepal.Toolbox.Core.Adb;

var tests = new (string, Func<Task>)[]
{
    ("DNS-SD discovers a non-ADB IPv6 service through PTR/SRV/AAAA", GenericService),
    ("DNS-SD asks for advertised service types and missing records", FollowupQuestions),
    ("IPv6 link-local addresses stay separated by receiving interface", ScopedServices),
    ("Unscoped link-local, multicast and unrelated addresses are excluded", InvalidCandidates),
    ("AAAA cache flush and goodbye TTL update actual candidates", CacheLifetime),
    ("Windows neighbor-table fixture honors 8-byte header and 88-byte rows", WindowsNeighbors),
    ("Android neighbor text filters failed states and other interfaces", AndroidNeighbors),
    ("Android interface-filtered ip output may omit dev without losing neighbors", AndroidFilteredNeighbors),
    ("A real IPv6 loopback TCP listener confirms an online device", RealListener),
    ("A refused real IPv6 TCP connect confirms response but not an open port", RefusedListener),
    ("A stale neighbor is not online without an active response", StaleNotOnline),
    ("Neighbor permission failure retains DNS-SD devices and notice", NeighborFailure),
    ("A real IPv6 loopback UDP peer drives generic DNS-SD and active confirmation", RealUdpDiscovery),
    ("IPv6 discovery respects cancellation and disposes its transport", Cancellation),
    ("IPv6 probe concurrency stays bounded at sixteen", BoundedProbeConcurrency),
    ("Missing interface does not launch a multicast search", MissingInterface),
};
var failed = 0;
foreach (var (name, run) in tests)
{
    try { await run(); Console.WriteLine("PASS " + name); }
    catch (Exception e) { failed++; Console.WriteLine("FAIL " + name + ": " + e.Message); }
}
Console.WriteLine($"{tests.Length - failed}/{tests.Length} passed");
return failed == 0 ? 0 : 1;

static DateTimeOffset Now() => new(2026, 11, 13, 4, 0, 0, TimeSpan.Zero);
static DnsPacket Service(string address, string instance = "printer", string type = "_ipp._tcp.local", ushort port = 631, uint ttl = 120)
    => new(true, [], [new(type, 12, ttl, false, instance + "." + type), new(instance + "." + type, 33, ttl, true, instance + ".local", port), new(instance + ".local", 28, ttl, true, Address: IPAddress.Parse(address))]);
static Task GenericService()
{
    var cache = new Ipv6DnsSdCache(); cache.Apply(Service("2001:db8::10"), 7, Now());
    var candidate = cache.GetCandidates(Now()).Single();
    Equal("2001:db8::10", candidate.Address.ToString()); Equal("printer", candidate.Name);
    Check(candidate.Ports.Contains(631), "The actual non-ADB service port was lost"); return Task.CompletedTask;
}
static Task FollowupQuestions()
{
    var cache = new Ipv6DnsSdCache();
    Check(cache.GetQuestions(Now()).Any(q => q.Name == "_services._dns-sd._udp.local" && q.Type == 12), "No DNS-SD enumeration query");
    cache.Apply(new(true, [], [new("_services._dns-sd._udp.local", 12, 120, false, "_example._tcp.local")]), 7, Now());
    Check(cache.GetQuestions(Now()).Any(q => q.Name == "_example._tcp.local" && q.Type == 12), "Advertised type not browsed");
    cache.Apply(new(true, [], [new("_example._tcp.local", 12, 120, false, "device._example._tcp.local")]), 7, Now());
    Check(cache.GetQuestions(Now()).Any(q => q.Name == "device._example._tcp.local" && q.Type == 33), "Missing SRV not queried");
    cache.Apply(new(true, [], [new("device._example._tcp.local", 33, 120, false, "host.local", 8123)]), 7, Now());
    Check(cache.GetQuestions(Now()).Any(q => q.Name == "host.local" && q.Type == 28), "Missing AAAA not queried"); return Task.CompletedTask;
}
static Task ScopedServices()
{
    var cache = new Ipv6DnsSdCache(); cache.Apply(Service("fe80::5", port: 631), 7, Now()); cache.Apply(Service("fe80::5", port: 8631), 8, Now());
    var candidates = cache.GetCandidates(Now()); Equal(2, candidates.Count);
    Check(candidates.Any(c => c.Address.ToString() == "fe80::5%7" && c.Ports.SequenceEqual([631])), "Interface 7 mixed up");
    Check(candidates.Any(c => c.Address.ToString() == "fe80::5%8" && c.Ports.SequenceEqual([8631])), "Interface 8 mixed up"); return Task.CompletedTask;
}
static Task InvalidCandidates()
{
    var cache = new Ipv6DnsSdCache(); cache.Apply(Service("fe80::5"), 0, Now()); cache.Apply(Service("ff02::1", "multicast"), 7, Now()); cache.Apply(Service("::", "unspecified"), 7, Now());
    cache.Apply(new(true, [], [new("noise.local", 28, 120, false, Address: IPAddress.Parse("2001:db8::99"))]), 7, Now());
    Equal(0, cache.GetCandidates(Now()).Count); return Task.CompletedTask;
}
static Task CacheLifetime()
{
    var cache = new Ipv6DnsSdCache(); cache.Apply(Service("2001:db8::10"), 7, Now());
    cache.Apply(new(true, [], [new("printer.local", 28, 120, true, Address: IPAddress.Parse("2001:db8::11")), new("printer.local", 28, 120, true, Address: IPAddress.Parse("2001:db8::12"))]), 7, Now());
    Equal(2, cache.GetCandidates(Now()).Count);
    cache.Apply(new(true, [], [new("printer.local", 28, 0, false, Address: IPAddress.Parse("2001:db8::11"))]), 7, Now());
    Equal("2001:db8::12", cache.GetCandidates(Now()).Single().Address.ToString()); Equal(0, cache.GetCandidates(Now().AddSeconds(121)).Count); return Task.CompletedTask;
}
static Task WindowsNeighbors()
{
    var table = new byte[8 + 88 * 4]; BinaryPrimitives.WriteUInt32LittleEndian(table, 4);
    Row(0, "fe80::1", 7, 4); Row(1, "2001:db8::2", 7, 5); Row(2, "2001:db8::3", 8, 5); Row(3, "2001:db8::4", 7, 1);
    var candidates = Ipv6SystemNeighborSource.ParseWindowsTable(table, 7); Equal(2, candidates.Count);
    Check(candidates.Any(c => c.Address.ToString() == "fe80::1%7"), "Missing scope from row interface");
    Check(candidates.Any(c => c.Address.ToString() == "2001:db8::2"), "Missing reachable address"); Equal(0, Ipv6SystemNeighborSource.ParseWindowsTable(table[..^1], 7).Count); return Task.CompletedTask;
    void Row(int index, string address, int iface, int state)
    {
        var row = table.AsSpan(8 + index * 88, 88); BinaryPrimitives.WriteUInt16LittleEndian(row, 23); IPAddress.Parse(address).GetAddressBytes().CopyTo(row[8..]);
        BinaryPrimitives.WriteInt32LittleEndian(row[28..], iface); BinaryPrimitives.WriteUInt32LittleEndian(row[72..], 6); BinaryPrimitives.WriteInt32LittleEndian(row[76..], state);
    }
}
static Task AndroidNeighbors()
{
    const string text = "fe80::1 dev wlan0 lladdr 00:11:22:33:44:55 REACHABLE\n2001:db8::2 dev wlan0 router STALE\nfe80::3 dev wlan1 REACHABLE\n2001:db8::4 dev wlan0 FAILED\n2001:db8::5 dev wlan0 INCOMPLETE\nff02::1 dev wlan0 PERMANENT\n";
    var candidates = Ipv6SystemNeighborSource.ParseAndroidNeighbors(text, "wlan0", 7); Equal(2, candidates.Count);
    Check(candidates.Any(c => c.Address.ToString() == "fe80::1%7"), "No interface scope"); return Task.CompletedTask;
}

static Task AndroidFilteredNeighbors()
{
    var text = "fe80::1 lladdr 02:00:00:00:00:01 REACHABLE\n2001:db8::2 lladdr 02:00:00:00:00:02 STALE\nfe80::3 dev eth0 lladdr 02:00:00:00:00:03 REACHABLE\nfe80::4 FAILED\n";
    var candidates = Ipv6SystemNeighborSource.ParseAndroidNeighbors(text, "wlan0", 7);
    Equal(2,candidates.Count);
    Check(candidates.Any(candidate => candidate.Address.ToString()=="fe80::1%7"),"Filtered link-local entry lost its selected-interface scope");
    Check(candidates.All(candidate => candidate.InterfaceIndex==7),"A different interface was accepted");
    return Task.CompletedTask;
}
static async Task RealListener()
{
    using var listener = new TcpListener(IPAddress.IPv6Loopback, 0); listener.Start(); var port = ((IPEndPoint)listener.LocalEndpoint).Port;
    var result = await new Ipv6ActiveProbe([]).ProbeAsync(new(IPAddress.IPv6Loopback, 1, "loopback", [port]), default);
    Check(result is not null && result.Contains(port), "The owned IPv6 listener was not reported open");
}
static async Task RefusedListener()
{
    using var listener = new TcpListener(IPAddress.IPv6Loopback, 0); listener.Start(); var port = ((IPEndPoint)listener.LocalEndpoint).Port; listener.Stop();
    var result = await Ipv6ActiveProbe.ProbeTcpAsync(IPAddress.IPv6Loopback, port, TimeSpan.FromSeconds(4), default);
    Check(result.Responsive && !result.Open, "Refusal must confirm response without calling the port open");
}
static async Task StaleNotOnline()
{
    var transport = new MemoryTransport(); var probe = new FixtureProbe(false);
    var search = new Ipv6DeviceSearch(_ => transport, new FixtureNeighbors([new(IPAddress.Parse("fe80::7%7"), 7, "stale", [])]), probe, TimeSpan.FromMilliseconds(15), TimeSpan.FromSeconds(1));
    Equal(0, (await search.SearchAsync(new("fe80::100%7", 64, "fixture", 7))).Count); Equal(1, probe.Calls); Check(transport.Disposed, "Transport leaked");
}
static async Task NeighborFailure()
{
    var transport = new MemoryTransport(); transport.Add(Service("::1"), 7);
    var search = new Ipv6DeviceSearch(_ => transport, new FixtureNeighbors([], "邻居记录不可用"), new FixtureProbe(true), TimeSpan.FromMilliseconds(20), TimeSpan.FromSeconds(1));
    Equal(1, (await search.SearchAsync(new("fe80::100%7", 64, "fixture", 7))).Count); Check(search.LastNotice?.Contains("邻居") == true, "Permission limitation hidden");
}
static async Task RealUdpDiscovery()
{
    using var peer = new UdpClient(new IPEndPoint(IPAddress.IPv6Loopback, 0)); using var listener = new TcpListener(IPAddress.IPv6Loopback, 0); listener.Start(); var port = (ushort)((IPEndPoint)listener.LocalEndpoint).Port;
    var transport = new UdpTransport((IPEndPoint)peer.Client.LocalEndPoint!, 7);
    var search = new Ipv6DeviceSearch(_ => transport, new FixtureNeighbors([]), new Ipv6ActiveProbe([]), TimeSpan.FromMilliseconds(250), TimeSpan.FromSeconds(3));
    using var deadline = new CancellationTokenSource(3000); var reply = Reply();
    var results = await search.SearchAsync(new("fe80::100%7", 64, "loopback", 7), cancellationToken: deadline.Token); await reply;
    Equal(1, results.Count); Equal("::1", results[0].Address); Check(results[0].OpenPorts.Contains(port), "Advertised port was not confirmed"); Check(transport.Disposed, "UDP receiver active");
    async Task Reply()
    {
        var query = await peer.ReceiveAsync(deadline.Token); Check(DnsMessage.TryParse(query.Buffer, out var parsed) && parsed!.Questions.Any(q => q.Name == "_services._dns-sd._udp.local"), "No generic query");
        await peer.SendAsync(PacketWriter.Wire(Service("::1", port: port)), query.RemoteEndPoint, deadline.Token);
    }
}
static async Task Cancellation()
{
    var transport = new MemoryTransport(); var search = new Ipv6DeviceSearch(_ => transport, new FixtureNeighbors([]), new FixtureProbe(true), TimeSpan.FromSeconds(4), TimeSpan.FromSeconds(5));
    using var cancel = new CancellationTokenSource(50); var timer = Stopwatch.StartNew();
    await Throws<OperationCanceledException>(() => search.SearchAsync(new("fe80::100%7", 64, "fixture", 7), cancellationToken: cancel.Token));
    Check(timer.Elapsed < TimeSpan.FromSeconds(1) && transport.Disposed, "Cancel did not release transport");
}
static async Task BoundedProbeConcurrency()
{
    var candidates = Enumerable.Range(1, 80).Select(i => new Ipv6DeviceCandidate(IPAddress.Parse($"2001:db8::{i:x}"), 7, "fixture", [])).ToArray(); var probe = new FixtureProbe(true, 20);
    var search = new Ipv6DeviceSearch(_ => new MemoryTransport(), new FixtureNeighbors(candidates), probe, TimeSpan.FromMilliseconds(10), TimeSpan.FromSeconds(2));
    Equal(80, (await search.SearchAsync(new("fe80::100%7", 64, "fixture", 7))).Count); Check(probe.Maximum <= 16 && probe.Maximum > 1, "Parallelism not bounded at 16");
}
static async Task MissingInterface()
{
    var created = false; var search = new Ipv6DeviceSearch(_ => { created = true; return new MemoryTransport(); }, new FixtureNeighbors([]), new FixtureProbe(true), TimeSpan.FromMilliseconds(10), TimeSpan.FromSeconds(1));
    Equal(0, (await search.SearchAsync(new("2001:db8::1", 64, "missing"))).Count); Check(!created && search.LastNotice is not null, "Missing scope initiated broad discovery");
}
static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }
static void Equal<T>(T expected, T actual) { if (!EqualityComparer<T>.Default.Equals(expected, actual)) throw new Exception($"Expected {expected}, got {actual}"); }
static async Task Throws<T>(Func<Task> action) where T : Exception { try { await action(); } catch (T) { return; } throw new Exception("Expected " + typeof(T).Name); }

sealed class FixtureNeighbors(IReadOnlyList<Ipv6DeviceCandidate> candidates, string? notice = null) : IIpv6NeighborSource
{
    public Task<Ipv6NeighborSnapshot> ReadAsync(NetworkSubnet subnet, CancellationToken token) => Task.FromResult(new Ipv6NeighborSnapshot(candidates, notice));
}
sealed class FixtureProbe(bool responsive, int delay = 0) : IIpv6DeviceProbe
{
    private int active, maximum, calls; public int Maximum => maximum; public int Calls => calls;
    public async Task<IReadOnlyList<int>?> ProbeAsync(Ipv6DeviceCandidate candidate, CancellationToken token)
    {
        Interlocked.Increment(ref calls); var count = Interlocked.Increment(ref active); lock (this) maximum = Math.Max(maximum, count);
        try { if (delay > 0) await Task.Delay(delay, token); return responsive ? candidate.Ports : null; } finally { Interlocked.Decrement(ref active); }
    }
}
sealed class MemoryTransport : IMdnsTransport
{
    private readonly System.Threading.Channels.Channel<MdnsDatagram> queue = System.Threading.Channels.Channel.CreateUnbounded<MdnsDatagram>(); public bool Disposed;
    public void Add(DnsPacket packet, int index) => queue.Writer.TryWrite(new(PacketWriter.Wire(packet), index));
    public Task SendAsync(byte[] data, CancellationToken token) => Task.CompletedTask;
    public async Task<MdnsDatagram> ReceiveAsync(CancellationToken token) => await queue.Reader.ReadAsync(token);
    public void Dispose() { Disposed = true; queue.Writer.TryComplete(); }
}
sealed class UdpTransport(IPEndPoint peer, int index) : IMdnsTransport
{
    private readonly UdpClient client = new(new IPEndPoint(IPAddress.IPv6Loopback, 0)); public bool Disposed;
    public async Task SendAsync(byte[] data, CancellationToken token) => await client.SendAsync(data, peer, token);
    public async Task<MdnsDatagram> ReceiveAsync(CancellationToken token) => new((await client.ReceiveAsync(token)).Buffer, index);
    public void Dispose() { Disposed = true; client.Dispose(); }
}
static class PacketWriter
{
    public static byte[] Wire(DnsPacket packet)
    {
        using var stream = new MemoryStream(); var header = new byte[12]; header[2] = 0x84; BinaryPrimitives.WriteUInt16BigEndian(header.AsSpan(6), (ushort)packet.Records.Count); stream.Write(header);
        foreach (var record in packet.Records)
        {
            Name(stream, record.Name); using var body = new MemoryStream();
            if (record.Type == 12) Name(body, record.Target!);
            else if (record.Type == 33) { body.Write([0, 0, 0, 0, (byte)(record.Port >> 8), (byte)record.Port]); Name(body, record.Target!); }
            else body.Write(record.Address!.GetAddressBytes());
            var tail = new byte[10]; BinaryPrimitives.WriteUInt16BigEndian(tail, record.Type); BinaryPrimitives.WriteUInt16BigEndian(tail.AsSpan(2), (ushort)(record.CacheFlush ? 0x8001 : 1)); BinaryPrimitives.WriteUInt32BigEndian(tail.AsSpan(4), record.Ttl); BinaryPrimitives.WriteUInt16BigEndian(tail.AsSpan(8), (ushort)body.Length); stream.Write(tail); body.Position = 0; body.CopyTo(stream);
        }
        return stream.ToArray();
    }
    private static void Name(Stream stream, string name) { foreach (var label in name.Split('.')) { var bytes = Encoding.UTF8.GetBytes(label); stream.WriteByte((byte)bytes.Length); stream.Write(bytes); } stream.WriteByte(0); }
}
