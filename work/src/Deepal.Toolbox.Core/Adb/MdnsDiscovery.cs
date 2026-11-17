using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;

namespace Deepal.Toolbox.Core.Adb;

public sealed class MdnsDiscovery : IAdbDiscovery
{
    private readonly Func<IMdnsTransport> _transportFactory;
    private readonly TimeSpan _timeout;
    private readonly CancellationTokenSource _lifetime = new();
    private readonly CancellationToken _disposeToken;
    private readonly object _gate = new();
    private readonly HashSet<IMdnsTransport> _transports = [];
    private bool _disposed;

    public MdnsDiscovery(TimeSpan? timeout = null, int interfaceIndex = 0)
        : this(() => new MulticastMdnsTransport(interfaceIndex), timeout ?? TimeSpan.FromSeconds(5))
    {
        ArgumentOutOfRangeException.ThrowIfNegative(interfaceIndex);
    }

    internal MdnsDiscovery(Func<IMdnsTransport> transportFactory, TimeSpan timeout)
    {
        ArgumentNullException.ThrowIfNull(transportFactory);
        if (timeout <= TimeSpan.Zero || timeout > TimeSpan.FromSeconds(30))
            throw new ArgumentOutOfRangeException(nameof(timeout), "自动发现的等待时间应大于0且不超过30秒。");
        _transportFactory = transportFactory;
        _timeout = timeout;
        _disposeToken = _lifetime.Token;
    }

    public async Task<IReadOnlyList<AdbEndpoint>> DiscoverAsync(CancellationToken cancellationToken)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, _disposeToken);
        deadline.CancelAfter(_timeout);
        IMdnsTransport transport;
        lock (_gate)
        {
            ObjectDisposedException.ThrowIf(_disposed, this);
            cancellationToken.ThrowIfCancellationRequested();
            transport = _transportFactory();
            _transports.Add(transport);
        }
        var cache = new MdnsServiceCache();
        Task<MdnsDatagram>? receive = null;
        try
        {
            var initial = DnsMessage.CreateQuery(MdnsServiceCache.ServiceQuestions);
            await transport.SendAsync(initial, deadline.Token).ConfigureAwait(false);
            var retry = Task.Delay(TimeSpan.FromSeconds(1), deadline.Token);
            var requested = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            while (true)
            {
                deadline.Token.ThrowIfCancellationRequested();
                receive ??= transport.ReceiveAsync(deadline.Token);
                var ready = await Task.WhenAny(receive, retry).ConfigureAwait(false);
                if (ready == retry)
                {
                    await retry.ConfigureAwait(false);
                    await transport.SendAsync(initial, deadline.Token).ConfigureAwait(false);
                    retry = Task.Delay(TimeSpan.FromSeconds(2), deadline.Token);
                    continue;
                }
                var data = await receive.ConfigureAwait(false);
                receive = null;
                if (!DnsMessage.TryParse(data.Payload, out var packet) || packet is null || !packet.IsResponse) continue;
                var now = DateTimeOffset.UtcNow;
                cache.Apply(packet, now, data.InterfaceIndex);
                var missing = cache.GetMissingQuestions(now, data.InterfaceIndex)
                    .Where(q => requested.Count < 1024 && requested.Add(data.InterfaceIndex + ":" + q.Type + ":" + q.Name)).Take(128).ToArray();
                if (missing.Length > 0)
                    await transport.SendAsync(DnsMessage.CreateQuery(missing), deadline.Token).ConfigureAwait(false);
            }
        }
        catch (Exception ex) when (deadline.IsCancellationRequested &&
            ex is OperationCanceledException or ObjectDisposedException or SocketException)
        {
            // The bounded discovery window returns the current snapshot; user cancellation remains cancellation below.
        }
        finally
        {
            deadline.Cancel();
            lock (_gate) _transports.Remove(transport);
            transport.Dispose();
            if (receive is not null)
            {
                try { await receive.ConfigureAwait(false); }
                catch (Exception ex) when (ex is OperationCanceledException or ObjectDisposedException or SocketException) { }
            }
        }
        cancellationToken.ThrowIfCancellationRequested();
        _disposeToken.ThrowIfCancellationRequested();
        return cache.GetEndpoints(DateTimeOffset.UtcNow);
    }

    public void Dispose()
    {
        IMdnsTransport[] active;
        lock (_gate)
        {
            if (_disposed) return;
            _disposed = true;
            active = _transports.ToArray();
        }
        _lifetime.Cancel();
        foreach (var transport in active) transport.Dispose();
        _lifetime.Dispose();
    }
}

internal sealed record MdnsDatagram(byte[] Payload, int InterfaceIndex = 0);

internal interface IMdnsTransport : IDisposable
{
    Task SendAsync(byte[] data, CancellationToken token);
    Task<MdnsDatagram> ReceiveAsync(CancellationToken token);
}

internal sealed class MdnsServiceCache
{
    internal static readonly IReadOnlyList<DnsQuestion> ServiceQuestions = MdnsInterfaceCache.ServiceQuestions;
    private readonly Dictionary<int, MdnsInterfaceCache> _interfaces = [];

    internal void Apply(DnsPacket packet, DateTimeOffset now, int interfaceIndex = 0)
    {
        ArgumentOutOfRangeException.ThrowIfNegative(interfaceIndex);
        if (!_interfaces.TryGetValue(interfaceIndex, out var cache))
        {
            if (_interfaces.Count >= 64) return;
            _interfaces[interfaceIndex] = cache = new(interfaceIndex);
        }
        cache.Apply(packet, now);
    }

    internal IReadOnlyList<AdbEndpoint> GetEndpoints(DateTimeOffset now) => _interfaces.Values
        .SelectMany(cache => cache.GetEndpoints(now)).DistinctBy(endpoint => (endpoint.Host, endpoint.Port, endpoint.Kind))
        .OrderBy(endpoint => endpoint.Kind).ThenBy(endpoint => endpoint.Host, StringComparer.OrdinalIgnoreCase)
        .ThenBy(endpoint => endpoint.Port).ToArray();

    internal IReadOnlyList<DnsQuestion> GetMissingQuestions(DateTimeOffset now, int? interfaceIndex = null)
    {
        var caches = interfaceIndex.HasValue
            ? _interfaces.TryGetValue(interfaceIndex.Value, out var cache) ? [cache] : Array.Empty<MdnsInterfaceCache>()
            : _interfaces.Values.ToArray();
        return caches.SelectMany(cache => cache.GetMissingQuestions(now))
            .DistinctBy(question => question.Type + ":" + question.Name, StringComparer.OrdinalIgnoreCase).Take(128).ToArray();
    }
}

internal sealed class MdnsInterfaceCache(int interfaceIndex)
{
    private const int MaxEntries = 1024;
    private static readonly (string Name, AdbServiceKind Kind)[] ServiceTypes =
    [
        ("_adb._tcp.local", AdbServiceKind.Legacy),
        ("_adb-tls-connect._tcp.local", AdbServiceKind.TlsConnect),
        ("_adb-tls-pairing._tcp.local", AdbServiceKind.Pairing)
    ];
    internal static readonly IReadOnlyList<DnsQuestion> ServiceQuestions = ServiceTypes.Select(x => new DnsQuestion(x.Name, 12)).ToArray();
    private readonly Dictionary<string, Dictionary<string, DateTimeOffset>> _pointers = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, (DnsRecord Record, DateTimeOffset Expires)> _services = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, Dictionary<IPAddress, DateTimeOffset>> _addresses = new(StringComparer.OrdinalIgnoreCase);

    internal void Apply(DnsPacket packet, DateTimeOffset now)
    {
        if (!packet.IsResponse) return;
        Prune(now);
        // Cache-flush applies to the complete address RRset in this packet, not to each individual A/AAAA record.
        var flushed = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var record in packet.Records)
        {
            if (record.Type is not (1 or 28) || !record.CacheFlush || record.Ttl == 0 ||
                !flushed.Add(record.Type + ":" + record.Name) || !_addresses.TryGetValue(record.Name, out var addresses)) continue;
            var family = record.Type == 1 ? AddressFamily.InterNetwork : AddressFamily.InterNetworkV6;
            foreach (var address in addresses.Keys.Where(a => a.AddressFamily == family).ToArray()) addresses.Remove(address);
        }
        foreach (var record in packet.Records)
        {
            var expires = now.AddSeconds(record.Ttl);
            switch (record.Type)
            {
                case 12 when record.Target is not null:
                    if (!ServiceTypes.Any(x => x.Name.Equals(record.Name, StringComparison.OrdinalIgnoreCase)) ||
                        !record.Target.EndsWith("." + record.Name, StringComparison.OrdinalIgnoreCase)) break;
                    if (!_pointers.TryGetValue(record.Name, out var pointers))
                        _pointers[record.Name] = pointers = new(StringComparer.OrdinalIgnoreCase);
                    if (record.Ttl == 0) pointers.Remove(record.Target);
                    else if (pointers.ContainsKey(record.Target) || pointers.Count < MaxEntries) pointers[record.Target] = expires;
                    break;
                case 33 when record.Target is not null:
                    if (record.Ttl == 0)
                    {
                        if (_services.TryGetValue(record.Name, out var previous) && previous.Record.Port == record.Port &&
                            string.Equals(previous.Record.Target, record.Target, StringComparison.OrdinalIgnoreCase)) _services.Remove(record.Name);
                    }
                    else if (_services.ContainsKey(record.Name) || _services.Count < MaxEntries) _services[record.Name] = (record, expires);
                    break;
                case 1 or 28 when record.Address is not null:
                    var address = record.Address;
                    if (!IsUnicast(address)) break;
                    if (address.IsIPv6LinkLocal)
                    {
                        if (interfaceIndex == 0) break;
                        address = new IPAddress(address.GetAddressBytes(), interfaceIndex);
                    }
                    if (!_addresses.TryGetValue(record.Name, out var addresses))
                    {
                        if (record.Ttl == 0 || _addresses.Count >= MaxEntries) break;
                        _addresses[record.Name] = addresses = [];
                    }
                    if (record.Ttl == 0) addresses.Remove(address);
                    else if (addresses.ContainsKey(address) || addresses.Count < 16) addresses[address] = expires;
                    break;
            }
        }
    }

    internal IReadOnlyList<AdbEndpoint> GetEndpoints(DateTimeOffset now)
    {
        Prune(now);
        var endpoints = new Dictionary<string, AdbEndpoint>(StringComparer.OrdinalIgnoreCase);
        foreach (var (service, kind) in ServiceTypes)
        {
            if (!_pointers.TryGetValue(service, out var instances)) continue;
            foreach (var instance in instances.Keys)
            {
                if (!_services.TryGetValue(instance, out var srv) || srv.Record.Port == 0 || srv.Record.Target is null ||
                    !_addresses.TryGetValue(srv.Record.Target, out var addresses)) continue;
                var name = Unescape(instance[..^(service.Length + 1)]);
                foreach (var address in addresses.Keys)
                {
                    var endpoint = new AdbEndpoint(address.ToString(), srv.Record.Port, kind, name);
                    endpoints.TryAdd(kind + ":" + endpoint.Address, endpoint);
                }
            }
        }
        return endpoints.Values.OrderBy(x => x.Kind).ThenBy(x => x.Host, StringComparer.OrdinalIgnoreCase).ThenBy(x => x.Port).ToArray();
    }

    internal IReadOnlyList<DnsQuestion> GetMissingQuestions(DateTimeOffset now)
    {
        Prune(now);
        var questions = new List<DnsQuestion>();
        foreach (var instances in _pointers.Values)
        foreach (var instance in instances.Keys)
        {
            if (questions.Count >= 128) return questions;
            if (!_services.TryGetValue(instance, out var srv)) questions.Add(new(instance, 33));
            else if (srv.Record.Target is { Length: > 0 } target && srv.Record.Port > 0)
            {
                _addresses.TryGetValue(target, out var addresses);
                if (addresses is null || !addresses.Keys.Any(a => a.AddressFamily == AddressFamily.InterNetwork)) questions.Add(new(target, 1));
                if (questions.Count < 128 && (addresses is null || !addresses.Keys.Any(a => a.AddressFamily == AddressFamily.InterNetworkV6))) questions.Add(new(target, 28));
            }
        }
        return questions;
    }

    private void Prune(DateTimeOffset now)
    {
        foreach (var pointers in _pointers.Values)
            foreach (var key in pointers.Where(x => x.Value <= now).Select(x => x.Key).ToArray()) pointers.Remove(key);
        foreach (var key in _services.Where(x => x.Value.Expires <= now).Select(x => x.Key).ToArray()) _services.Remove(key);
        foreach (var addresses in _addresses.Values)
            foreach (var key in addresses.Where(x => x.Value <= now).Select(x => x.Key).ToArray()) addresses.Remove(key);
        foreach (var key in _addresses.Where(x => x.Value.Count == 0).Select(x => x.Key).ToArray()) _addresses.Remove(key);
    }

    private static string Unescape(string name)
    {
        var display = new StringBuilder();
        for (var i = 0; i < name.Length; i++)
        {
            if (name[i] == '\\' && i + 1 < name.Length) i++;
            display.Append(name[i]);
        }
        return display.ToString();
    }

    private static bool IsUnicast(IPAddress address)
    {
        if (address.Equals(IPAddress.IPv6Any) || address.IsIPv6Multicast) return false;
        var effective = address.IsIPv4MappedToIPv6 ? address.MapToIPv4() : address;
        return effective.AddressFamily != AddressFamily.InterNetwork ||
            !effective.Equals(IPAddress.Any) && !effective.Equals(IPAddress.Broadcast) &&
            effective.GetAddressBytes()[0] is not (>= 224 and <= 239);
    }
}

internal readonly record struct MdnsSendTarget(IPEndPoint Destination, IPAddress? LocalAddress = null, int InterfaceIndex = 0);
internal sealed record MdnsSocketBinding(Socket Socket, IReadOnlyList<MdnsSendTarget> Targets);

internal sealed class MulticastMdnsTransport : IMdnsTransport
{
    private static readonly IPAddress Group4 = IPAddress.Parse("224.0.0.251");
    private static readonly IPAddress Group6 = IPAddress.Parse("ff02::fb");
    private readonly MdnsSocketBinding[] _bindings;
    private readonly IReadOnlyDictionary<int, int> _ipv4Interfaces;
    private readonly int _interfaceIndex;
    private readonly Task<MdnsDatagram>?[] _pending;
    private readonly bool[] _failed;
    private readonly SemaphoreSlim _receiving = new(1, 1);
    private readonly SemaphoreSlim _sending = new(1, 1);
    private readonly CancellationTokenSource _lifetime = new();
    private readonly CancellationToken _disposeToken;
    private int _disposed;

    internal MulticastMdnsTransport(IReadOnlyList<MdnsSocketBinding> bindings, int interfaceIndex = 0,
        IReadOnlyDictionary<int, int>? ipv4Interfaces = null)
    {
        ArgumentOutOfRangeException.ThrowIfNegative(interfaceIndex);
        if (bindings.Count is < 1 or > 2) throw new ArgumentException("需要一个或两个UDP套接字。", nameof(bindings));
        _bindings = bindings.ToArray();
        _ipv4Interfaces = ipv4Interfaces ?? new Dictionary<int, int>();
        _interfaceIndex = _ipv4Interfaces.TryGetValue(interfaceIndex, out var canonical) ? canonical : interfaceIndex;
        _pending = new Task<MdnsDatagram>?[_bindings.Length];
        _failed = new bool[_bindings.Length];
        _disposeToken = _lifetime.Token;
        try
        {
            foreach (var binding in _bindings) ConfigureDatagrams(binding.Socket);
        }
        catch
        {
            foreach (var binding in _bindings) binding.Socket.Dispose();
            _lifetime.Dispose();
            throw;
        }
    }

    internal MulticastMdnsTransport(int interfaceIndex = 0)
        : this(CreateConfiguration(interfaceIndex), interfaceIndex) { }

    private MulticastMdnsTransport(TransportConfiguration configuration, int interfaceIndex)
        : this(configuration.Bindings, interfaceIndex, configuration.Ipv4Interfaces) { }

    public async Task SendAsync(byte[] data, CancellationToken token)
    {
        ObjectDisposedException.ThrowIf(Volatile.Read(ref _disposed) != 0, this);
        using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(token, _disposeToken);
        await _sending.WaitAsync(cancellation.Token).ConfigureAwait(false);
        try
        {
            SocketException? failure = null;
            var sent = false;
            foreach (var binding in _bindings)
            foreach (var target in binding.Targets)
            {
                cancellation.Token.ThrowIfCancellationRequested();
                if (_interfaceIndex > 0 && target.InterfaceIndex > 0 && target.InterfaceIndex != _interfaceIndex) continue;
                try
                {
                    if (binding.Socket.AddressFamily == AddressFamily.InterNetwork && target.LocalAddress is not null)
                        binding.Socket.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.MulticastInterface, target.LocalAddress.GetAddressBytes());
                    else if (binding.Socket.AddressFamily == AddressFamily.InterNetworkV6 && target.InterfaceIndex > 0)
                        binding.Socket.SetSocketOption(SocketOptionLevel.IPv6, SocketOptionName.MulticastInterface, target.InterfaceIndex);
                    await binding.Socket.SendToAsync(data, SocketFlags.None, target.Destination, cancellation.Token).ConfigureAwait(false);
                    sent = true;
                }
                catch (SocketException ex) { failure = ex; }
            }
            if (!sent) throw failure ?? new SocketException((int)SocketError.NetworkUnreachable);
        }
        finally { _sending.Release(); }
    }

    public async Task<MdnsDatagram> ReceiveAsync(CancellationToken token)
    {
        ObjectDisposedException.ThrowIf(Volatile.Read(ref _disposed) != 0, this);
        using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(token, _disposeToken);
        await _receiving.WaitAsync(cancellation.Token).ConfigureAwait(false);
        try
        {
            while (true)
            {
                cancellation.Token.ThrowIfCancellationRequested();
                for (var i = 0; i < _bindings.Length; i++)
                {
                    if (_failed[i] || _pending[i] is not null) continue;
                    var pending = _pending[i] = ReadDatagramAsync(_bindings[i].Socket);
                    _ = pending.ContinueWith(static failed => { _ = failed.Exception; }, CancellationToken.None,
                        TaskContinuationOptions.OnlyOnFaulted | TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
                }
                var waiting = _pending.OfType<Task<MdnsDatagram>>().ToArray();
                if (waiting.Length == 0) throw new SocketException((int)SocketError.NetworkUnreachable);
                var ready = await Task.WhenAny(waiting).WaitAsync(cancellation.Token).ConfigureAwait(false);
                var index = Array.FindIndex(_pending, pending => ReferenceEquals(pending, ready));
                _pending[index] = null;
                MdnsDatagram received;
                try { received = await ready.ConfigureAwait(false); }
                catch (SocketException) when (!cancellation.IsCancellationRequested)
                {
                    _failed[index] = true;
                    continue;
                }
                if (_interfaceIndex > 0 && received.InterfaceIndex != _interfaceIndex) continue;
                return received;
            }
        }
        finally { _receiving.Release(); }
    }

    private async Task<MdnsDatagram> ReadDatagramAsync(Socket socket)
    {
        var buffer = new byte[65535];
        EndPoint sender = socket.AddressFamily == AddressFamily.InterNetwork
            ? new IPEndPoint(IPAddress.Any, 0) : new IPEndPoint(IPAddress.IPv6Any, 0);
        var result = await socket.ReceiveMessageFromAsync(buffer, SocketFlags.None, sender, _disposeToken).ConfigureAwait(false);
        var index = result.PacketInformation.Interface;
        if (index == 0 && result.RemoteEndPoint is IPEndPoint remote && remote.Address.IsIPv6LinkLocal)
            index = checked((int)remote.Address.ScopeId);
        if (socket.AddressFamily == AddressFamily.InterNetwork && _ipv4Interfaces.TryGetValue(index, out var canonical)) index = canonical;
        return new(buffer.AsSpan(0, result.ReceivedBytes).ToArray(), index);
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref _disposed, 1) != 0) return;
        _lifetime.Cancel();
        foreach (var binding in _bindings) binding.Socket.Dispose();
        _lifetime.Dispose();
    }

    private static TransportConfiguration CreateConfiguration(int interfaceIndex)
    {
        ArgumentOutOfRangeException.ThrowIfNegative(interfaceIndex);
        var interfaces = GetInterfaces(interfaceIndex);
        if (interfaces.Count == 0 && interfaceIndex > 0) throw new SocketException((int)SocketError.NetworkUnreachable);
        if (interfaces.Count == 0) interfaces.Add(new(0, 0, 0, IPAddress.Any, false));
        var map = interfaces.Where(item => item.Ipv4Index > 0)
            .ToDictionary(item => item.Ipv4Index, item => item.Index);
        var bindings = new List<MdnsSocketBinding>();
        if (Socket.OSSupportsIPv4) AddBinding(AddressFamily.InterNetwork);
        if (Socket.OSSupportsIPv6) AddBinding(AddressFamily.InterNetworkV6);
        if (bindings.Count == 0) throw new SocketException((int)SocketError.NetworkUnreachable);
        return new(bindings, map);

        void AddBinding(AddressFamily family)
        {
            Socket? socket = null;
            try
            {
                socket = new Socket(family, SocketType.Dgram, ProtocolType.Udp);
                if (family == AddressFamily.InterNetworkV6) socket.DualMode = false;
                socket.ExclusiveAddressUse = false;
                socket.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
                var level = family == AddressFamily.InterNetwork ? SocketOptionLevel.IP : SocketOptionLevel.IPv6;
                ConfigureDatagrams(socket);
                socket.Bind(new IPEndPoint(family == AddressFamily.InterNetwork ? IPAddress.Any : IPAddress.IPv6Any, 5353));
                var targets = new List<MdnsSendTarget>();
                foreach (var item in interfaces)
                {
                    try
                    {
                        if (family == AddressFamily.InterNetwork && item.Ipv4Address is not null)
                        {
                            socket.SetSocketOption(level, SocketOptionName.AddMembership, new MulticastOption(Group4, item.Ipv4Address));
                            targets.Add(new(new(Group4, 5353), item.Ipv4Address, item.Index));
                        }
                        else if (family == AddressFamily.InterNetworkV6 && item.HasIpv6 && item.Ipv6Index > 0)
                        {
                            socket.SetSocketOption(level, SocketOptionName.AddMembership, new IPv6MulticastOption(Group6, item.Ipv6Index));
                            targets.Add(new(new(new IPAddress(Group6.GetAddressBytes(), item.Ipv6Index), 5353), InterfaceIndex: item.Ipv6Index));
                        }
                    }
                    catch (SocketException) { }
                }
                if (targets.Count == 0) socket.Dispose();
                else bindings.Add(new(socket, targets));
            }
            catch (Exception ex) when (ex is SocketException or NotSupportedException)
            {
                socket?.Dispose();
            }
        }
    }

    private static List<MdnsInterface> GetInterfaces(int interfaceIndex)
    {
        var interfaces = new List<MdnsInterface>();
        try
        {
            foreach (var network in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (network.OperationalStatus != OperationalStatus.Up || !network.SupportsMulticast ||
                    network.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                try
                {
                    var properties = network.GetIPProperties();
                    var index4 = network.Supports(NetworkInterfaceComponent.IPv4) ? properties.GetIPv4Properties()?.Index ?? 0 : 0;
                    var index6 = network.Supports(NetworkInterfaceComponent.IPv6) ? properties.GetIPv6Properties()?.Index ?? 0 : 0;
                    if (interfaceIndex > 0 && interfaceIndex != index4 && interfaceIndex != index6) continue;
                    var address4 = properties.UnicastAddresses.Select(address => address.Address)
                        .FirstOrDefault(address => address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(address));
                    var has6 = properties.UnicastAddresses.Any(address => address.Address.AddressFamily == AddressFamily.InterNetworkV6 &&
                        !IPAddress.IsLoopback(address.Address));
                    if (address4 is not null || has6) interfaces.Add(new(index6 > 0 ? index6 : index4, index4, index6, address4, has6));
                }
                catch (Exception ex) when (ex is NetworkInformationException or NotSupportedException) { }
            }
        }
        catch (Exception ex) when (ex is NetworkInformationException or NotSupportedException) { }
        return interfaces;
    }

    private static void ConfigureDatagrams(Socket socket)
    {
        var level = socket.AddressFamily == AddressFamily.InterNetwork ? SocketOptionLevel.IP : SocketOptionLevel.IPv6;
        socket.SetSocketOption(level, SocketOptionName.PacketInformation, true);
        socket.SetSocketOption(level, SocketOptionName.MulticastTimeToLive, 255);
        socket.SetSocketOption(level, SocketOptionName.MulticastLoopback, false);
    }

    private sealed record MdnsInterface(int Index, int Ipv4Index, int Ipv6Index, IPAddress? Ipv4Address, bool HasIpv6);
    private sealed record TransportConfiguration(IReadOnlyList<MdnsSocketBinding> Bindings, IReadOnlyDictionary<int, int> Ipv4Interfaces);
}
