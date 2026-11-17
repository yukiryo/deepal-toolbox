using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using Deepal.Toolbox.Core.Adb;

internal static class MdnsTests
{
    private const string Legacy = "_adb._tcp.local";
    private const string Connect = "_adb-tls-connect._tcp.local";
    private const string Pairing = "_adb-tls-pairing._tcp.local";
    private static readonly DateTimeOffset Now = new(2026, 11, 13, 0, 0, 0, TimeSpan.Zero);
    public static IEnumerable<(string Name, Func<Task> Run)> All =>
    [
        ("Compressed PTR/SRV/A records bind one real endpoint", CompressedRecords),
        ("DNS compression cycles, out-of-bounds pointers and truncation are rejected", InvalidDns),
        ("mDNS binds each service only to its own SRV target, including IPv6", CorrectBindings),
        ("Duplicate responses, port/IP updates and goodbye TTLs update the service list", CacheUpdates),
        ("An address goodbye does not remove another host address", AddressGoodbye),
        ("Out-of-order mDNS records resolve only after their PTR arrives", OutOfOrder),
        ("A silent real loopback UDP peer returns an empty list within the discovery deadline", SilentUdp),
        ("Real loopback UDP discovery asks for all services and follows PTR/SRV/address records", FollowupUdp),
        ("mDNS cancellation disposes its receive socket promptly", CancelUdp),
        ("Disposing mDNS stops only its own socket", DisposeUdp),
        ("IPv6-only UDP replies discover an AAAA-only service", Ipv6OnlyUdp),
        ("Dual-stack transport preserves queued packets and receiving interfaces", DualStackPacketInformation),
        ("An IPv4 DNS reply scopes its link-local AAAA address to the receiving interface", Ipv4CarriesLinkLocal),
        ("The same link-local address on two interfaces retains separate ports and goodbyes", InterfaceScopedCache),
        ("Records from different interfaces cannot complete each other's service", InterfacePartialRecords),
        ("Unscoped link-local AAAA records are unavailable while global IPv6 remains usable", MissingLinkLocalScope),
        ("Unspecified, broadcast and multicast DNS addresses never become connection endpoints", NonUnicastAddresses),
        ("Canceling discovery closes both owned IPv4 and IPv6 sockets", CancelDualStackUdp),
        ("Disposing discovery closes both owned sockets without closing another IPv6 client", DisposeDualStackUdp),
    ];

    private static Task CompressedRecords()
    {
        using var stream = new MemoryStream();
        stream.Write(new byte[] { 0, 0, 0x84, 0, 0, 0, 0, 3, 0, 0, 0, 0 });
        Name(stream, Legacy); // owner offset 12; the local label starts at offset 22.
        Header(stream, 12, 120, 8);
        var instance = (int)stream.Position;
        stream.Write(new byte[] { 5, (byte)'p', (byte)'h', (byte)'o', (byte)'n', (byte)'e', 0xC0, 12 });
        Pointer(stream, instance);
        Header(stream, 33, 120, 19, true);
        stream.Write(new byte[] { 0, 0, 0, 0, 0x15, 0xB3 }); // priority, weight, port 5555.
        var host = (int)stream.Position;
        stream.Write(new byte[] { 10, (byte)'p', (byte)'h', (byte)'o', (byte)'n', (byte)'e', (byte)'-', (byte)'h', (byte)'o', (byte)'s', (byte)'t', 0xC0, 22 });
        Pointer(stream, host);
        Header(stream, 1, 120, 4, true);
        stream.Write(new byte[] { 127, 0, 0, 60 });
        var packet = Parse(stream.ToArray());
        Equal(3, packet.Records.Count);
        var cache = new MdnsServiceCache();
        cache.Apply(packet, Now);
        var endpoints = cache.GetEndpoints(Now);
        Equal(1, endpoints.Count);
        Equal(new AdbEndpoint("127.0.0.60", 5555, AdbServiceKind.Legacy, "phone"), endpoints[0]);
        return Task.CompletedTask;
    }

    private static Task InvalidDns()
    {
        Check(!DnsMessage.TryParse(new byte[] { 0, 0, 0x84, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0xC0, 12, 0, 12, 0, 1 }, out _), "A self-referencing name pointer was accepted.");
        Check(!DnsMessage.TryParse(new byte[] { 0, 0, 0x84, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0xC0, 14, 0xC0, 12 }, out _), "A compression pointer cycle was accepted.");
        Check(!DnsMessage.TryParse(new byte[] { 0, 0, 0x84, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0xFF, 0xFF, 0, 12, 0, 1 }, out _), "An out-of-bounds name pointer was accepted.");
        var valid = Packet(Ptr(Legacy, "phone." + Legacy), Srv("phone." + Legacy, "phone.local", 5555), Address("phone.local", "127.0.0.61"));
        Check(!DnsMessage.TryParse(valid[..^1], out _), "A truncated A record was accepted.");
        var excessive = new byte[12];
        excessive[6] = 0xFF;
        excessive[7] = 0xFF;
        Check(!DnsMessage.TryParse(excessive, out _), "An excessive record count was accepted.");
        var random = new Random(5150);
        for (var i = 0; i < 1000; i++)
        {
            var data = new byte[random.Next(0, 300)];
            random.NextBytes(data);
            DnsMessage.TryParse(data, out _);
        }
        return Task.CompletedTask;
    }

    private static Task CorrectBindings()
    {
        var cache = new MdnsServiceCache();
        cache.Apply(Parse(Packet(
            Address("noise.local", "127.0.0.99"), Srv("noise." + Legacy, "noise.local", 9999),
            Ptr(Legacy, "old." + Legacy), Srv("old." + Legacy, "old.local", 5555), Address("old.local", "127.0.0.62"),
            Ptr(Connect, "new." + Connect), Srv("new." + Connect, "new.local", 37001), Address("new.local", "127.0.0.63"), Address("new.local", "::1"),
            Ptr(Pairing, "pair." + Pairing), Srv("pair." + Pairing, "pair.local", 37002), Address("pair.local", "127.0.0.64"))), Now);
        var endpoints = cache.GetEndpoints(Now);
        Equal(4, endpoints.Count);
        Check(endpoints.Contains(new("127.0.0.62", 5555, AdbServiceKind.Legacy, "old")), "Legacy service target was mixed up.");
        Check(endpoints.Contains(new("127.0.0.63", 37001, AdbServiceKind.TlsConnect, "new")), "TLS service target was mixed up.");
        Check(endpoints.Contains(new("::1", 37001, AdbServiceKind.TlsConnect, "new")), "An AAAA target was lost.");
        Check(endpoints.Contains(new("127.0.0.64", 37002, AdbServiceKind.Pairing, "pair")), "Pairing service target was mixed up.");
        return Task.CompletedTask;
    }

    private static Task CacheUpdates()
    {
        var cache = new MdnsServiceCache();
        var instance = "phone." + Connect;
        var initial = Parse(Packet(Ptr(Connect, instance), Srv(instance, "old.local", 37000), Address("old.local", "127.0.0.65")));
        cache.Apply(initial, Now);
        cache.Apply(initial, Now.AddSeconds(1));
        Equal(1, cache.GetEndpoints(Now.AddSeconds(1)).Count);
        cache.Apply(Parse(Packet(Srv(instance, "new.local", 38000), Address("new.local", "127.0.0.66"))), Now.AddSeconds(2));
        cache.Apply(Parse(Packet(Srv(instance, "old.local", 37000, 0))), Now.AddSeconds(3));
        Equal("127.0.0.66:38000", cache.GetEndpoints(Now.AddSeconds(3)).Single().Address);
        cache.Apply(Parse(Packet(Address("new.local", "127.0.0.67"), Address("new.local", "127.0.0.68"))), Now.AddSeconds(4));
        Equal("127.0.0.67:38000,127.0.0.68:38000", string.Join(',', cache.GetEndpoints(Now.AddSeconds(4)).Select(x => x.Address).Order(StringComparer.Ordinal)));
        cache.Apply(Parse(Packet(Ptr(Connect, instance, 0))), Now.AddSeconds(5));
        Equal(0, cache.GetEndpoints(Now.AddSeconds(5)).Count);
        cache.Apply(Parse(Packet(Ptr(Connect, instance))), Now.AddSeconds(6));
        Equal(2, cache.GetEndpoints(Now.AddSeconds(6)).Count);
        Equal(0, cache.GetEndpoints(Now.AddSeconds(130)).Count);
        return Task.CompletedTask;
    }

    private static Task AddressGoodbye()
    {
        var cache = new MdnsServiceCache();
        var instance = "phone." + Legacy;
        cache.Apply(Parse(Packet(Ptr(Legacy, instance), Srv(instance, "phone.local", 5556),
            Address("phone.local", "127.0.0.69"), Address("phone.local", "::1"))), Now);
        cache.Apply(Parse(Packet(Address("phone.local", "127.0.0.69", 0))), Now.AddSeconds(1));
        Equal("[::1]:5556", cache.GetEndpoints(Now.AddSeconds(1)).Single().Address);
        cache.Apply(Parse(Packet(Srv(instance, "phone.local", 5556, 0))), Now.AddSeconds(2));
        Equal(0, cache.GetEndpoints(Now.AddSeconds(2)).Count);
        return Task.CompletedTask;
    }

    private static Task OutOfOrder()
    {
        var cache = new MdnsServiceCache();
        var instance = "phone." + Legacy;
        cache.Apply(Parse(Packet(Address("phone.local", "127.0.0.70"), Srv(instance, "phone.local", 5555))), Now);
        Equal(0, cache.GetEndpoints(Now).Count);
        cache.Apply(Parse(Packet(Ptr(Legacy, instance))), Now.AddSeconds(1));
        Equal("127.0.0.70:5555", cache.GetEndpoints(Now.AddSeconds(1)).Single().Address);
        return Task.CompletedTask;
    }

    private static async Task SilentUdp()
    {
        using var peer = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        var transport = new LoopbackMdnsTransport((IPEndPoint)peer.Client.LocalEndPoint!);
        using var discovery = new MdnsDiscovery(() => transport, TimeSpan.FromMilliseconds(150));
        var timer = Stopwatch.StartNew();
        var result = await discovery.DiscoverAsync(default);
        Equal(0, result.Count);
        Check(timer.Elapsed < TimeSpan.FromSeconds(1), "An unanswered UDP query exceeded its deadline.");
        Check(transport.Disposed, "The completed scan left its UDP socket open.");
    }

    private static async Task Ipv6OnlyUdp()
    {
        using var peer4 = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        using var peer6 = new UdpClient(new IPEndPoint(IPAddress.IPv6Loopback, 0));
        using var fixture = new DualStackFixture((IPEndPoint)peer4.Client.LocalEndPoint!, (IPEndPoint)peer6.Client.LocalEndPoint!);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(2));
        using var discovery = new MdnsDiscovery(() => fixture.Transport, TimeSpan.FromMilliseconds(200));
        var reply = Reply();
        var endpoints = await discovery.DiscoverAsync(deadline.Token);
        await reply;
        Equal(new AdbEndpoint("::1", 37100, AdbServiceKind.TlsConnect, "v6-only"), endpoints.Single());
        Check(fixture.Handle4.IsClosed && fixture.Handle6.IsClosed, "The completed discovery retained a socket.");

        async Task Reply()
        {
            var query = await peer6.ReceiveAsync(deadline.Token);
            Check(Parse(query.Buffer).Questions.Any(q => q.Name == Connect), "The IPv6 socket did not emit the service query.");
            await peer6.SendAsync(Packet(Ptr(Connect, "v6-only." + Connect), Srv("v6-only." + Connect, "v6.local", 37100),
                Address("v6.local", "::1")), query.RemoteEndPoint, deadline.Token);
        }
    }

    private static async Task DualStackPacketInformation()
    {
        using var peer4 = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        using var peer6 = new UdpClient(new IPEndPoint(IPAddress.IPv6Loopback, 0));
        using var fixture = new DualStackFixture((IPEndPoint)peer4.Client.LocalEndPoint!, (IPEndPoint)peer6.Client.LocalEndPoint!);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(2));
        await fixture.Transport.SendAsync([1], deadline.Token);
        var outbound4 = await peer4.ReceiveAsync(deadline.Token);
        var outbound6 = await peer6.ReceiveAsync(deadline.Token);
        var waiting = fixture.Transport.ReceiveAsync(deadline.Token);
        await Task.WhenAll(peer4.SendAsync(new byte[] { 4 }, outbound4.RemoteEndPoint, deadline.Token).AsTask(),
            peer6.SendAsync(new byte[] { 6 }, outbound6.RemoteEndPoint, deadline.Token).AsTask());
        var received = new[] { await waiting, await fixture.Transport.ReceiveAsync(deadline.Token) };
        Equal("4,6", string.Join(',', received.Select(d => d.Payload.Single()).Order()));
        Check(received.All(d => d.InterfaceIndex > 0), "PacketInformation did not identify the receiving loopback interface.");
    }

    private static async Task Ipv4CarriesLinkLocal()
    {
        using var peer4 = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        using var peer6 = new UdpClient(new IPEndPoint(IPAddress.IPv6Loopback, 0));
        using var fixture = new DualStackFixture((IPEndPoint)peer4.Client.LocalEndPoint!, (IPEndPoint)peer6.Client.LocalEndPoint!);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(2));
        using var discovery = new MdnsDiscovery(() => fixture.Transport, TimeSpan.FromMilliseconds(200));
        var reply = Reply();
        var endpoints = await discovery.DiscoverAsync(deadline.Token);
        await reply;
        Equal($"[fe80::123%{NetworkInterface.IPv6LoopbackInterfaceIndex}]:37101", endpoints.Single().Address);

        async Task Reply()
        {
            var query = await peer4.ReceiveAsync(deadline.Token);
            await peer4.SendAsync(Packet(Ptr(Connect, "v4-answer." + Connect), Srv("v4-answer." + Connect, "v4-answer.local", 37101),
                Address("v4-answer.local", "fe80::123")), query.RemoteEndPoint, deadline.Token);
        }
    }

    private static Task InterfaceScopedCache()
    {
        var cache = new MdnsServiceCache();
        var instance = "same-name." + Connect;
        cache.Apply(Parse(Packet(Ptr(Connect, instance), Srv(instance, "same.local", 37102), Address("same.local", "fe80::123"))), Now, 4);
        cache.Apply(Parse(Packet(Ptr(Connect, instance), Srv(instance, "same.local", 37103), Address("same.local", "fe80::123"))), Now, 7);
        Equal("[fe80::123%4]:37102,[fe80::123%7]:37103", string.Join(',', cache.GetEndpoints(Now).Select(x => x.Address).Order(StringComparer.Ordinal)));
        cache.Apply(Parse(Packet(Ptr(Connect, instance, 0))), Now.AddSeconds(1), 7);
        Equal("[fe80::123%4]:37102", cache.GetEndpoints(Now.AddSeconds(1)).Single().Address);
        return Task.CompletedTask;
    }

    private static Task InterfacePartialRecords()
    {
        var cache = new MdnsServiceCache();
        var instance = "split." + Connect;
        cache.Apply(Parse(Packet(Ptr(Connect, instance))), Now, 4);
        cache.Apply(Parse(Packet(Srv(instance, "split.local", 37104), Address("split.local", "fe80::456"))), Now, 7);
        Equal(0, cache.GetEndpoints(Now).Count);
        cache.Apply(Parse(Packet(Srv(instance, "split.local", 37105))), Now, 4);
        Equal(0, cache.GetEndpoints(Now).Count);
        cache.Apply(Parse(Packet(Address("split.local", "fe80::456"))), Now, 4);
        Equal("[fe80::456%4]:37105", cache.GetEndpoints(Now).Single().Address);
        return Task.CompletedTask;
    }

    private static Task MissingLinkLocalScope()
    {
        var cache = new MdnsServiceCache();
        var instance = "no-scope." + Connect;
        cache.Apply(Parse(Packet(Ptr(Connect, instance), Srv(instance, "no-scope.local", 37106), Address("no-scope.local", "fe80::789"))), Now);
        Equal(0, cache.GetEndpoints(Now).Count);
        cache.Apply(Parse(Packet(Address("no-scope.local", "fd00::789"))), Now);
        Equal("[fd00::789]:37106", cache.GetEndpoints(Now).Single().Address);
        return Task.CompletedTask;
    }

    private static async Task CancelDualStackUdp()
    {
        using var peer4 = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        using var peer6 = new UdpClient(new IPEndPoint(IPAddress.IPv6Loopback, 0));
        using var fixture = new DualStackFixture((IPEndPoint)peer4.Client.LocalEndPoint!, (IPEndPoint)peer6.Client.LocalEndPoint!);
        using var discovery = new MdnsDiscovery(() => fixture.Transport, TimeSpan.FromSeconds(5));
        using var cancellation = new CancellationTokenSource(70);
        await Throws<OperationCanceledException>(() => discovery.DiscoverAsync(cancellation.Token));
        Check(fixture.Handle4.IsClosed && fixture.Handle6.IsClosed, "Cancellation left one address family's socket open.");
    }

    private static Task NonUnicastAddresses()
    {
        var cache = new MdnsServiceCache();
        var instance = "unicast-only." + Legacy;
        cache.Apply(Parse(Packet(Ptr(Legacy, instance), Srv(instance, "unicast-only.local", 37107),
            Address("unicast-only.local", "0.0.0.0"), Address("unicast-only.local", "255.255.255.255"),
            Address("unicast-only.local", "224.0.0.251"), Address("unicast-only.local", "::"),
            Address("unicast-only.local", "ff02::fb"), Address("unicast-only.local", "::ffff:239.1.2.3"),
            Address("unicast-only.local", "127.0.0.1"), Address("unicast-only.local", "::1"))), Now, 4);
        Equal("127.0.0.1:37107,[::1]:37107", string.Join(',', cache.GetEndpoints(Now).Select(x => x.Address).Order(StringComparer.Ordinal)));
        return Task.CompletedTask;
    }

    private static async Task DisposeDualStackUdp()
    {
        using var peer4 = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        using var peer6 = new UdpClient(new IPEndPoint(IPAddress.IPv6Loopback, 0));
        using var fixture = new DualStackFixture((IPEndPoint)peer4.Client.LocalEndPoint!, (IPEndPoint)peer6.Client.LocalEndPoint!);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(2));
        using var discovery = new MdnsDiscovery(() => fixture.Transport, TimeSpan.FromSeconds(5));
        var pending = discovery.DiscoverAsync(deadline.Token);
        await peer6.ReceiveAsync(deadline.Token);
        discovery.Dispose();
        await Throws<OperationCanceledException>(() => pending);
        Check(fixture.Handle4.IsClosed && fixture.Handle6.IsClosed, "Dispose left one address family's socket open.");
        using var unrelated = new UdpClient(new IPEndPoint(IPAddress.IPv6Loopback, 0));
        await unrelated.SendAsync(new byte[] { 42 }, (IPEndPoint)peer6.Client.LocalEndPoint!, deadline.Token);
        Equal(42, (int)(await peer6.ReceiveAsync(deadline.Token)).Buffer.Single());
    }

    private static async Task FollowupUdp()
    {
        using var peer = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(2));
        var transport = new LoopbackMdnsTransport((IPEndPoint)peer.Client.LocalEndPoint!);
        using var discovery = new MdnsDiscovery(() => transport, TimeSpan.FromMilliseconds(450));
        var reply = Reply();
        var endpoints = await discovery.DiscoverAsync(deadline.Token);
        await reply;
        Equal(1, endpoints.Count);
        Equal("127.0.0.72:39000", endpoints[0].Address);

        async Task Reply()
        {
            var first = await peer.ReceiveAsync(deadline.Token);
            var query = Parse(first.Buffer);
            Check(!query.IsResponse, "Discovery did not emit a DNS query.");
            Equal("_adb-tls-connect._tcp.local,_adb-tls-pairing._tcp.local,_adb._tcp.local",
                string.Join(',', query.Questions.Select(x => x.Name).Order(StringComparer.Ordinal)));
            Check(query.Questions.All(x => x.Type == 12), "Initial discovery questions must be PTR queries.");
            var instance = "phone." + Connect;
            await peer.SendAsync(Packet(Ptr(Connect, instance)), first.RemoteEndPoint, deadline.Token);
            var second = Parse((await peer.ReceiveAsync(deadline.Token)).Buffer);
            Check(second.Questions.Any(x => x.Name == instance && x.Type == 33), "A PTR-only reply did not trigger an SRV lookup.");
            await peer.SendAsync(Packet(Srv(instance, "phone.local", 38000)), first.RemoteEndPoint, deadline.Token);
            var third = Parse((await peer.ReceiveAsync(deadline.Token)).Buffer);
            Check(third.Questions.Any(x => x.Name == "phone.local" && x.Type == 1), "An SRV reply did not trigger an A lookup.");
            Check(third.Questions.Any(x => x.Name == "phone.local" && x.Type == 28), "An SRV reply did not trigger an AAAA lookup.");
            await peer.SendAsync(Packet(Address("phone.local", "127.0.0.71"), Address("unrelated.local", "127.0.0.99")), first.RemoteEndPoint, deadline.Token);
            await peer.SendAsync(Packet(Srv(instance, "phone.local", 39000), Address("phone.local", "127.0.0.72")), first.RemoteEndPoint, deadline.Token);
        }
    }

    private static async Task CancelUdp()
    {
        using var peer = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        var transport = new LoopbackMdnsTransport((IPEndPoint)peer.Client.LocalEndPoint!);
        using var discovery = new MdnsDiscovery(() => transport, TimeSpan.FromSeconds(5));
        using var cancellation = new CancellationTokenSource(70);
        var timer = Stopwatch.StartNew();
        await Throws<OperationCanceledException>(() => discovery.DiscoverAsync(cancellation.Token));
        Check(timer.Elapsed < TimeSpan.FromSeconds(1) && transport.Disposed, "Cancellation did not promptly close the discovery socket.");
    }

    private static async Task DisposeUdp()
    {
        using var peer = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        using var unrelated = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(2));
        var transport = new LoopbackMdnsTransport((IPEndPoint)peer.Client.LocalEndPoint!);
        using var discovery = new MdnsDiscovery(() => transport, TimeSpan.FromSeconds(5));
        var pending = discovery.DiscoverAsync(deadline.Token);
        await peer.ReceiveAsync(deadline.Token);
        discovery.Dispose();
        await Throws<OperationCanceledException>(() => pending);
        Check(transport.Disposed, "Dispose did not close its own receive socket.");
        await unrelated.SendAsync(new byte[] { 42 }, (IPEndPoint)peer.Client.LocalEndPoint!, deadline.Token);
        Equal(42, (int)(await peer.ReceiveAsync(deadline.Token)).Buffer.Single());
    }

    private static DnsPacket Parse(byte[] data)
    {
        Check(DnsMessage.TryParse(data, out var packet), "The synthetic DNS packet was rejected.");
        return packet!;
    }

    private static byte[] Packet(params FixtureRecord[] records)
    {
        using var stream = new MemoryStream();
        stream.Write(new byte[] { 0, 0, 0x84, 0, 0, 0, (byte)(records.Length >> 8), (byte)records.Length, 0, 0, 0, 0 });
        foreach (var record in records)
        {
            Name(stream, record.Name);
            Header(stream, record.Type, record.Ttl, (ushort)record.Data.Length, record.Flush);
            stream.Write(record.Data);
        }
        return stream.ToArray();
    }

    private static FixtureRecord Ptr(string service, string instance, uint ttl = 120) => new(service, 12, ttl, EncodedName(instance), false);
    private static FixtureRecord Srv(string instance, string host, ushort port, uint ttl = 120)
    {
        using var stream = new MemoryStream();
        stream.Write(new byte[] { 0, 0, 0, 0, (byte)(port >> 8), (byte)port });
        Name(stream, host);
        return new(instance, 33, ttl, stream.ToArray(), true);
    }
    private static FixtureRecord Address(string host, string address, uint ttl = 120)
    {
        var ip = IPAddress.Parse(address);
        return new(host, (ushort)(ip.AddressFamily == AddressFamily.InterNetwork ? 1 : 28), ttl, ip.GetAddressBytes(), true);
    }
    private static byte[] EncodedName(string name) { using var stream = new MemoryStream(); Name(stream, name); return stream.ToArray(); }
    private static void Name(Stream stream, string name)
    {
        foreach (var label in name.Split('.'))
        {
            var bytes = Encoding.UTF8.GetBytes(label);
            stream.WriteByte((byte)bytes.Length);
            stream.Write(bytes);
        }
        stream.WriteByte(0);
    }
    private static void Header(Stream stream, ushort type, uint ttl, ushort length, bool flush = false)
    {
        Span<byte> data = stackalloc byte[10];
        BinaryPrimitives.WriteUInt16BigEndian(data, type);
        BinaryPrimitives.WriteUInt16BigEndian(data[2..], (ushort)(flush ? 0x8001 : 1));
        BinaryPrimitives.WriteUInt32BigEndian(data[4..], ttl);
        BinaryPrimitives.WriteUInt16BigEndian(data[8..], length);
        stream.Write(data);
    }
    private static void Pointer(Stream stream, int offset) { stream.WriteByte((byte)(0xC0 | (offset >> 8))); stream.WriteByte((byte)offset); }
    private static void Check(bool value, string message) { if (!value) throw new Exception(message); }
    private static void Equal<T>(T expected, T actual) where T : notnull
    {
        if (!EqualityComparer<T>.Default.Equals(expected, actual)) throw new Exception($"Expected {expected}; actual {actual}");
    }
    private static async Task Throws<T>(Func<Task> run) where T : Exception
    {
        try { await run(); } catch (T) { return; }
        throw new Exception("Expected " + typeof(T).Name);
    }
    private sealed record FixtureRecord(string Name, ushort Type, uint Ttl, byte[] Data, bool Flush);
}

internal sealed class LoopbackMdnsTransport : IMdnsTransport
{
    private readonly UdpClient _client = new(new IPEndPoint(IPAddress.Loopback, 0));
    private readonly IPEndPoint _peer;
    public bool Disposed { get; private set; }
    public LoopbackMdnsTransport(IPEndPoint peer) => _peer = peer;
    public async Task SendAsync(byte[] data, CancellationToken token) => await _client.SendAsync(data, _peer, token);
    public async Task<MdnsDatagram> ReceiveAsync(CancellationToken token) => new((await _client.ReceiveAsync(token)).Buffer);
    public void Dispose() { Disposed = true; _client.Dispose(); }
}

internal sealed class DualStackFixture : IDisposable
{
    internal MulticastMdnsTransport Transport { get; }
    internal System.Runtime.InteropServices.SafeHandle Handle4 { get; }
    internal System.Runtime.InteropServices.SafeHandle Handle6 { get; }

    internal DualStackFixture(IPEndPoint peer4, IPEndPoint peer6)
    {
        var socket4 = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
        var socket6 = new Socket(AddressFamily.InterNetworkV6, SocketType.Dgram, ProtocolType.Udp) { DualMode = false };
        Handle4 = socket4.SafeHandle;
        Handle6 = socket6.SafeHandle;
        try
        {
            socket4.Bind(new IPEndPoint(IPAddress.Loopback, 0));
            socket6.Bind(new IPEndPoint(IPAddress.IPv6Loopback, 0));
            Transport = new MulticastMdnsTransport(
                [new(socket4, [new(peer4)]), new(socket6, [new(peer6)])],
                ipv4Interfaces: new Dictionary<int, int> { [NetworkInterface.LoopbackInterfaceIndex] = NetworkInterface.IPv6LoopbackInterfaceIndex });
        }
        catch { socket4.Dispose(); socket6.Dispose(); throw; }
    }

    public void Dispose() => Transport.Dispose();
}
