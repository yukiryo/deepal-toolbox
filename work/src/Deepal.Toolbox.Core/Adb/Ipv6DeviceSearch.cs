using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace Deepal.Toolbox.Core.Adb;

public sealed class Ipv6DeviceSearch
{
    private const int MaxCandidates = 1024;
    private readonly Func<int, IMdnsTransport> transportFactory;
    private readonly IIpv6NeighborSource neighbors;
    private readonly IIpv6DeviceProbe probe;
    private readonly TimeSpan discoveryWindow, budget;
    public string? LastNotice { get; private set; }
    public Ipv6DeviceSearch() : this(index => new MulticastMdnsTransport(index),
        new Ipv6SystemNeighborSource(), new Ipv6ActiveProbe(), TimeSpan.FromSeconds(3), TimeSpan.FromSeconds(10)) { }
    internal Ipv6DeviceSearch(Func<int, IMdnsTransport> transportFactory, IIpv6NeighborSource neighbors,
        IIpv6DeviceProbe probe, TimeSpan discoveryWindow, TimeSpan budget)
    {
        this.transportFactory = transportFactory; this.neighbors = neighbors; this.probe = probe;
        this.discoveryWindow = discoveryWindow; this.budget = budget;
    }
    public async Task<IReadOnlyList<NetworkDevice>> SearchAsync(NetworkSubnet subnet,
        IReadOnlyList<AdbEndpoint>? adbServices = null, IProgress<NetworkDevice>? devices = null,
        IProgress<NetworkSearchProgress>? progress = null, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(subnet);
        cancellationToken.ThrowIfCancellationRequested();
        LastNotice = null;
        if (subnet.InterfaceIndex <= 0)
        {
            LastNotice = "当前网络未提供IPv6网卡信息，无法自动搜索；仍可手动填写完整IPv6地址。";
            return [];
        }
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        deadline.CancelAfter(budget);
        var found = new List<NetworkDevice>();
        var gate = new object();
        try
        {
            var neighborTask = ReadNeighborsAsync();
            var advertised = await DiscoverAsync(subnet.InterfaceIndex, deadline.Token).ConfigureAwait(false);
            var neighbor = await neighborTask.ConfigureAwait(false);
            AddNotice(neighbor.Notice);
            var all = advertised.Concat(neighbor.Candidates).Concat(AdbCandidates(subnet, adbServices ?? []))
                .Where(candidate => candidate.InterfaceIndex == subnet.InterfaceIndex && IsUsable(candidate.Address))
                .GroupBy(candidate => candidate.Address.ToString(), StringComparer.OrdinalIgnoreCase)
                .Take(MaxCandidates + 1).ToArray();
            if (all.Length > MaxCandidates) AddNotice("IPv6候选设备较多，本次最多确认1024个地址。请缩小网络范围后重试。");
            var candidates = all.Take(MaxCandidates).Select(group => new Ipv6DeviceCandidate(group.First().Address,
                subnet.InterfaceIndex, group.Select(c => c.Name).FirstOrDefault(name => !string.IsNullOrWhiteSpace(name)) ?? "",
                group.SelectMany(c => c.Ports).Where(port => port is > 0 and <= 65535).Distinct().Take(8).ToArray())).ToArray();
            var completed = 0;
            progress?.Report(new(0, candidates.Length, 0));
            await Parallel.ForEachAsync(candidates, new ParallelOptions { MaxDegreeOfParallelism = 16, CancellationToken = deadline.Token }, async (candidate, token) =>
            {
                IReadOnlyList<int>? ports;
                try { ports = await probe.ProbeAsync(candidate, token).ConfigureAwait(false); }
                catch (Exception error) when (error is SocketException or IOException or NotSupportedException or UnauthorizedAccessException)
                { token.ThrowIfCancellationRequested(); ports = null; }
                token.ThrowIfCancellationRequested();
                lock (gate)
                {
                    if (ports is not null)
                    {
                        var device = new NetworkDevice(candidate.Address.ToString(), candidate.Name, ports);
                        found.Add(device); devices?.Report(device);
                    }
                    progress?.Report(new(++completed, candidates.Length, found.Count));
                }
            }).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        { AddNotice("IPv6搜索已到本次时间上限，仅列出已确认响应的设备；可刷新或手动填写地址。"); }
        cancellationToken.ThrowIfCancellationRequested();
        if (found.Count == 0) AddNotice("未发现会响应的IPv6设备。未公布服务、网络隔离或休眠的设备可能无法列出。");
        return found.OrderBy(device => device.Address, StringComparer.OrdinalIgnoreCase).ToArray();

        async Task<Ipv6NeighborSnapshot> ReadNeighborsAsync()
        {
            try { return await neighbors.ReadAsync(subnet, deadline.Token).WaitAsync(deadline.Token).ConfigureAwait(false); }
            catch (OperationCanceledException) { throw; }
            catch (Exception error) when (error is IOException or SocketException or NotSupportedException or UnauthorizedAccessException or System.ComponentModel.Win32Exception)
            { return new([], "系统未开放IPv6邻居记录，已使用服务发现。"); }
        }
    }

    private async Task<IReadOnlyList<Ipv6DeviceCandidate>> DiscoverAsync(int interfaceIndex, CancellationToken token)
    {
        var cache = new Ipv6DnsSdCache();
        IMdnsTransport? transport = null;
        Task<MdnsDatagram>? receive = null;
        using var window = CancellationTokenSource.CreateLinkedTokenSource(token);
        window.CancelAfter(discoveryWindow);
        try
        {
            transport = transportFactory(interfaceIndex);
            var initial = cache.GetQuestions(DateTimeOffset.UtcNow);
            await transport.SendAsync(DnsMessage.CreateQuery(initial), window.Token).ConfigureAwait(false);
            var requested = new HashSet<string>(initial.Select(q => q.Type + ":" + q.Name), StringComparer.OrdinalIgnoreCase);
            var retry = Task.Delay(TimeSpan.FromSeconds(1), window.Token);
            while (true)
            {
                window.Token.ThrowIfCancellationRequested();
                receive ??= transport.ReceiveAsync(window.Token);
                var ready = await Task.WhenAny(receive, retry).ConfigureAwait(false);
                if (ready == retry)
                {
                    await retry.ConfigureAwait(false);
                    await transport.SendAsync(DnsMessage.CreateQuery(initial), window.Token).ConfigureAwait(false);
                    retry = Task.Delay(TimeSpan.FromSeconds(1), window.Token);
                    continue;
                }
                var datagram = await receive.ConfigureAwait(false); receive = null;
                if (datagram.InterfaceIndex != interfaceIndex || !DnsMessage.TryParse(datagram.Payload, out var packet) || packet is null || !packet.IsResponse) continue;
                var now = DateTimeOffset.UtcNow;
                cache.Apply(packet, datagram.InterfaceIndex, now);
                var questions = cache.GetQuestions(now).Where(q => requested.Count < 4096 && requested.Add(q.Type + ":" + q.Name)).Take(128).ToArray();
                if (questions.Length > 0) await transport.SendAsync(DnsMessage.CreateQuery(questions), window.Token).ConfigureAwait(false);
            }
        }
        catch (Exception error) when (window.IsCancellationRequested && error is OperationCanceledException or ObjectDisposedException or SocketException) { }
        catch (Exception error) when (error is SocketException or IOException or NotSupportedException or UnauthorizedAccessException)
        { AddNotice("这个网络的IPv6服务发现暂不可用，仍会检查系统允许读取的已知设备。"); }
        finally
        {
            window.Cancel(); transport?.Dispose();
            if (receive is not null)
            {
                try { await receive.ConfigureAwait(false); }
                catch (Exception error) when (error is OperationCanceledException or ObjectDisposedException or SocketException or System.Threading.Channels.ChannelClosedException) { }
            }
        }
        token.ThrowIfCancellationRequested();
        return cache.GetCandidates(DateTimeOffset.UtcNow);
    }

    private IEnumerable<Ipv6DeviceCandidate> AdbCandidates(NetworkSubnet subnet, IReadOnlyList<AdbEndpoint> endpoints)
    {
        var limited = false;
        foreach (var endpoint in endpoints)
        {
            if (!AdbIpAddress.TryNormalize(endpoint.Host, out var normalized)) continue;
            var address = IPAddress.Parse(normalized);
            if (!IsUsable(address) || address.IsIPv6LinkLocal && address.ScopeId != subnet.InterfaceIndex) continue;
            // A global address has no zone. Only use cached ADB results when the selected
            // IPv6 prefix identifies their network; fresh DNS-SD answers carry packet scope.
            if (!address.IsIPv6LinkLocal && !BelongsToInterface(address, subnet)) { limited = true; continue; }
            yield return new(address, subnet.InterfaceIndex, endpoint.Name, [endpoint.Port]);
        }
        if (limited) AddNotice("部分IPv6服务无法确认属于当前网卡，未自动探测；可选择对应IPv6网络后重试。");
    }

    private static bool BelongsToInterface(IPAddress address, NetworkSubnet subnet)
    {
        if (IPAddress.TryParse(subnet.Address, out var local) && local.AddressFamily == AddressFamily.InterNetworkV6
            && SamePrefix(address, local, subnet.PrefixLength)) return true;
        try
        {
            foreach (var network in NetworkInterface.GetAllNetworkInterfaces())
            {
                var properties = network.GetIPProperties();
                if (properties.GetIPv6Properties()?.Index != subnet.InterfaceIndex) continue;
                return properties.UnicastAddresses.Any(unicast => unicast.Address.AddressFamily == AddressFamily.InterNetworkV6
                    && SamePrefix(address, unicast.Address, unicast.PrefixLength));
            }
        }
        catch (Exception error) when (error is NetworkInformationException or NotSupportedException) { }
        return false;
    }

    internal static bool IsUsable(IPAddress address) => address.AddressFamily == AddressFamily.InterNetworkV6
        && !address.IsIPv6Multicast && !address.Equals(IPAddress.IPv6Any) && !address.IsIPv4MappedToIPv6
        && (!address.IsIPv6LinkLocal || address.ScopeId > 0);

    private static bool SamePrefix(IPAddress left, IPAddress right, int prefix)
    {
        if (prefix is < 1 or > 128) return false;
        var a = left.GetAddressBytes(); var b = right.GetAddressBytes();
        for (var bit = 0; bit < prefix; bit++) if ((a[bit / 8] & (1 << (7 - bit % 8))) != (b[bit / 8] & (1 << (7 - bit % 8)))) return false;
        return true;
    }

    private void AddNotice(string? message)
    {
        if (string.IsNullOrWhiteSpace(message)) return;
        LastNotice = string.IsNullOrEmpty(LastNotice) ? message : LastNotice + "\n" + message;
    }
}

internal sealed record Ipv6DeviceCandidate(IPAddress Address, int InterfaceIndex, string Name, IReadOnlyList<int> Ports);
internal sealed record Ipv6NeighborSnapshot(IReadOnlyList<Ipv6DeviceCandidate> Candidates, string? Notice = null);
internal interface IIpv6NeighborSource
{
    Task<Ipv6NeighborSnapshot> ReadAsync(NetworkSubnet subnet, CancellationToken token);
}
internal interface IIpv6DeviceProbe
{
    Task<IReadOnlyList<int>?> ProbeAsync(Ipv6DeviceCandidate candidate, CancellationToken token);
}
internal sealed class Ipv6ActiveProbe(IReadOnlyList<int>? fallbackPorts = null) : IIpv6DeviceProbe
{
    private static readonly TimeSpan Timeout = TimeSpan.FromMilliseconds(300);
    public async Task<IReadOnlyList<int>?> ProbeAsync(Ipv6DeviceCandidate candidate, CancellationToken token)
    {
        if (!Ipv6DeviceSearch.IsUsable(candidate.Address)) return null;
        var ping = PingAsync(candidate.Address, token);
        var results = new List<(int Port, bool Responsive, bool Open)>();
        foreach (var port in candidate.Ports.Concat(fallbackPorts ?? new[] { 5555, 5556, 80, 443 }).Where(port => port is > 0 and <= 65535).Distinct().Take(8))
        {
            var result = await ProbeTcpAsync(candidate.Address, port, Timeout, token).ConfigureAwait(false);
            results.Add((port, result.Responsive, result.Open));
        }
        var responsive = await ping.ConfigureAwait(false) || results.Any(result => result.Responsive);
        return responsive ? results.Where(result => result.Open).Select(result => result.Port).ToArray() : null;
    }

    private static async Task<bool> PingAsync(IPAddress address, CancellationToken token)
    {
        try { using var ping = new Ping(); return (await ping.SendPingAsync(address, Timeout, [], null, token).ConfigureAwait(false)).Status == IPStatus.Success; }
        catch (Exception error) when (error is PingException or SocketException or NotSupportedException or UnauthorizedAccessException)
        { token.ThrowIfCancellationRequested(); return false; }
    }

    internal static async Task<(bool Responsive, bool Open)> ProbeTcpAsync(IPAddress address, int port, TimeSpan timeout, CancellationToken token)
    {
        using var socket = new Socket(AddressFamily.InterNetworkV6, SocketType.Stream, ProtocolType.Tcp);
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token); deadline.CancelAfter(timeout);
        try { await socket.ConnectAsync(new IPEndPoint(address, port), deadline.Token).ConfigureAwait(false); return (true, true); }
        catch (SocketException error) { token.ThrowIfCancellationRequested(); return (error.SocketErrorCode == SocketError.ConnectionRefused, false); }
        catch (OperationCanceledException) { token.ThrowIfCancellationRequested(); return (false, false); }
    }
}
internal sealed class Ipv6DnsSdCache
{
    private const string Enumeration = "_services._dns-sd._udp.local";
    private const int Maximum = 1024;
    private static readonly string[] CommonTypes = ["_workstation._tcp.local", "_http._tcp.local", "_https._tcp.local", "_smb._tcp.local", "_ipp._tcp.local", "_printer._tcp.local", "_airplay._tcp.local", "_googlecast._tcp.local", "_device-info._tcp.local", "_adb._tcp.local", "_adb-tls-connect._tcp.local", "_adb-tls-pairing._tcp.local"];
    private readonly Dictionary<int, InterfaceCache> interfaces = [];

    public void Apply(DnsPacket packet, int interfaceIndex, DateTimeOffset now)
    {
        if (!packet.IsResponse || interfaceIndex <= 0) return;
        if (!interfaces.TryGetValue(interfaceIndex, out var cache))
        {
            if (interfaces.Count >= 64) return;
            interfaces[interfaceIndex] = cache = new();
        }
        cache.Prune(now);
        var flushed = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var record in packet.Records)
        {
            if (record.Type == 28 && record.CacheFlush && record.Ttl > 0 && flushed.Add(record.Name)) cache.Addresses.Remove(record.Name);
        }
        foreach (var record in packet.Records)
        {
            var expires = now.AddSeconds(Math.Min(record.Ttl, 86400));
            if (record.Type == 12 && record.Target is not null)
            {
                if (record.Name.Equals(Enumeration, StringComparison.OrdinalIgnoreCase) && IsType(record.Target))
                {
                    if (record.Ttl == 0) cache.Types.Remove(record.Target);
                    else if (cache.Types.Count < 128 || cache.Types.ContainsKey(record.Target)) cache.Types[record.Target] = expires;
                }
                else if (IsType(record.Name) && record.Target.EndsWith("." + record.Name, StringComparison.OrdinalIgnoreCase))
                {
                    if (record.Ttl == 0) cache.Pointers.Remove(record.Target);
                    else if (cache.Pointers.Count < Maximum || cache.Pointers.ContainsKey(record.Target)) cache.Pointers[record.Target] = (record.Name, expires);
                }
            }
            else if (record.Type == 33 && record.Target is not null)
            {
                if (record.Ttl == 0)
                {
                    if (cache.Services.TryGetValue(record.Name, out var previous) && previous.Record.Port == record.Port && previous.Record.Target == record.Target) cache.Services.Remove(record.Name);
                }
                else if (cache.Services.Count < Maximum || cache.Services.ContainsKey(record.Name)) cache.Services[record.Name] = (record, expires);
            }
            else if (record.Type == 28 && record.Address is not null)
            {
                var address = new IPAddress(record.Address.GetAddressBytes());
                if (address.IsIPv6LinkLocal) address.ScopeId = interfaceIndex;
                if (!Ipv6DeviceSearch.IsUsable(address)) continue;
                if (!cache.Addresses.TryGetValue(record.Name, out var addresses))
                {
                    if (record.Ttl == 0 || cache.Addresses.Count >= Maximum) continue;
                    cache.Addresses[record.Name] = addresses = [];
                }
                if (record.Ttl == 0) addresses.Remove(address);
                else if (addresses.Count < 16 || addresses.ContainsKey(address)) addresses[address] = expires;
            }
        }
    }

    public IReadOnlyList<DnsQuestion> GetQuestions(DateTimeOffset now)
    {
        var questions = new List<DnsQuestion> { new(Enumeration, 12) };
        questions.AddRange(CommonTypes.Select(type => new DnsQuestion(type, 12)));
        foreach (var cache in interfaces.Values)
        {
            cache.Prune(now);
            questions.AddRange(cache.Types.Keys.Select(type => new DnsQuestion(type, 12)));
            foreach (var (instance, _) in cache.Pointers)
            {
                if (!cache.Services.TryGetValue(instance, out var service)) questions.Add(new(instance, 33));
                else if (service.Record.Target is { } host && (!cache.Addresses.TryGetValue(host, out var addresses) || addresses.Count == 0)) questions.Add(new(host, 28));
                if (questions.Count >= 128) break;
            }
        }
        return questions.DistinctBy(q => q.Type + ":" + q.Name, StringComparer.OrdinalIgnoreCase).Take(128).ToArray();
    }

    public IReadOnlyList<Ipv6DeviceCandidate> GetCandidates(DateTimeOffset now)
    {
        var found = new List<Ipv6DeviceCandidate>();
        foreach (var (index, cache) in interfaces)
        {
            cache.Prune(now);
            foreach (var (instance, pointer) in cache.Pointers)
            {
                if (!cache.Services.TryGetValue(instance, out var service) || service.Record.Target is null || service.Record.Port == 0
                    || !cache.Addresses.TryGetValue(service.Record.Target, out var addresses)) continue;
                var name = Unescape(instance[..^(pointer.Type.Length + 1)]);
                foreach (var address in addresses.Keys) found.Add(new(address, index, name, [service.Record.Port]));
                if (found.Count >= Maximum * 8) break;
            }
        }
        return found.GroupBy(candidate => candidate.InterfaceIndex + ":" + candidate.Address, StringComparer.OrdinalIgnoreCase)
            .Take(Maximum).Select(group => new Ipv6DeviceCandidate(group.First().Address, group.First().InterfaceIndex, group.First().Name,
                group.SelectMany(candidate => candidate.Ports).Distinct().Take(8).ToArray())).ToArray();
    }

    private static bool IsType(string name) => name.Length <= 100 && name.StartsWith('_')
        && (name.EndsWith("._tcp.local", StringComparison.OrdinalIgnoreCase) || name.EndsWith("._udp.local", StringComparison.OrdinalIgnoreCase))
        && name.Count(character => character == '.') == 2;

    private static string Unescape(string name)
    {
        var result = new System.Text.StringBuilder();
        for (var index = 0; index < name.Length; index++) { if (name[index] == '\\' && index + 1 < name.Length) index++; result.Append(name[index]); }
        return result.ToString();
    }

    private sealed class InterfaceCache
    {
        public Dictionary<string, DateTimeOffset> Types { get; } = new(StringComparer.OrdinalIgnoreCase);
        public Dictionary<string, (string Type, DateTimeOffset Expires)> Pointers { get; } = new(StringComparer.OrdinalIgnoreCase);
        public Dictionary<string, (DnsRecord Record, DateTimeOffset Expires)> Services { get; } = new(StringComparer.OrdinalIgnoreCase);
        public Dictionary<string, Dictionary<IPAddress, DateTimeOffset>> Addresses { get; } = new(StringComparer.OrdinalIgnoreCase);
        public void Prune(DateTimeOffset now)
        {
            foreach (var key in Types.Where(pair => pair.Value <= now).Select(pair => pair.Key).ToArray()) Types.Remove(key);
            foreach (var key in Pointers.Where(pair => pair.Value.Expires <= now).Select(pair => pair.Key).ToArray()) Pointers.Remove(key);
            foreach (var key in Services.Where(pair => pair.Value.Expires <= now).Select(pair => pair.Key).ToArray()) Services.Remove(key);
            foreach (var addresses in Addresses.Values)
                foreach (var key in addresses.Where(pair => pair.Value <= now).Select(pair => pair.Key).ToArray()) addresses.Remove(key);
            foreach (var key in Addresses.Where(pair => pair.Value.Count == 0).Select(pair => pair.Key).ToArray()) Addresses.Remove(key);
        }
    }
}
