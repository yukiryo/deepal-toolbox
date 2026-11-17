using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace Deepal.Toolbox.Core.Adb;

public static class NetworkDeviceSearch
{
    public static Task<IReadOnlyList<NetworkDevice>> ScanAsync(NetworkSubnet subnet,
        IProgress<NetworkDevice>? devices = null, IProgress<NetworkSearchProgress>? progress = null,
        CancellationToken cancellationToken = default)
        => ScanCoreAsync(subnet, new SystemNetworkDeviceProbe(), devices, progress, cancellationToken);

    internal static (uint First, int Count) GetRange(NetworkSubnet subnet)
    {
        ArgumentNullException.ThrowIfNull(subnet);
        if (!IPAddress.TryParse(subnet.Address, out var address) || address.AddressFamily != AddressFamily.InterNetwork)
            throw new ArgumentException("请选择有效的IPv4网段。", nameof(subnet));
        if (subnet.PrefixLength is < 16 or > 32)
            throw new ArgumentException("网络搜索支持/16至/32的网段，单次最多搜索65534个地址；请缩小网段后重试。", nameof(subnet));
        var bytes = address.GetAddressBytes();
        var value = (uint)bytes[0] << 24 | (uint)bytes[1] << 16 | (uint)bytes[2] << 8 | bytes[3];
        var mask = uint.MaxValue << (32 - subnet.PrefixLength);
        var network = value & mask;
        var count = 1 << (32 - subnet.PrefixLength);
        // /31 point-to-point networks and /32 host routes have no broadcast address.
        return subnet.PrefixLength >= 31 ? (network, count) : (network + 1, count - 2);
    }

    internal static async Task<IReadOnlyList<NetworkDevice>> ScanCoreAsync(NetworkSubnet subnet, INetworkDeviceProbe probe,
        IProgress<NetworkDevice>? devices = null, IProgress<NetworkSearchProgress>? progress = null,
        CancellationToken cancellationToken = default)
    {
        var (first, count) = GetRange(subnet);
        cancellationToken.ThrowIfCancellationRequested();
        var found = new SortedDictionary<uint, NetworkDevice>();
        var gate = new object();
        var completed = 0;
        progress?.Report(new(0, count, 0));
        await Parallel.ForEachAsync(Enumerable.Range(0, count), new ParallelOptions
        {
            MaxDegreeOfParallelism = 32,
            CancellationToken = cancellationToken
        }, async (offset, token) =>
        {
            var value = first + (uint)offset;
            var address = new IPAddress(new byte[] { (byte)(value >> 24), (byte)(value >> 16), (byte)(value >> 8), (byte)value });
            var observation = await probe.ProbeAsync(address, token).ConfigureAwait(false);
            NetworkDevice? device = null;
            if (observation.Responsive)
            {
                var name = "";
                try { name = await probe.GetHostNameAsync(address, token).ConfigureAwait(false); }
                catch (Exception ex) when (ex is SocketException or TimeoutException or ArgumentException or NotSupportedException)
                {
                    token.ThrowIfCancellationRequested();
                }
                device = new(address.ToString(), name, observation.OpenPorts);
            }
            token.ThrowIfCancellationRequested();
            // Keep synchronous and UI-posted progress in a consistent, increasing order.
            lock (gate)
            {
                if (device is not null)
                {
                    found.Add(value, device);
                    devices?.Report(device);
                }
                progress?.Report(new(++completed, count, found.Count));
            }
        }).ConfigureAwait(false);
        return found.Values.ToArray();
    }
}

internal sealed record HostProbeResult(bool Responsive, IReadOnlyList<int> OpenPorts);
internal readonly record struct TcpProbeResult(bool Responsive, bool Open);

internal interface INetworkDeviceProbe
{
    Task<HostProbeResult> ProbeAsync(IPAddress address, CancellationToken token);
    Task<string> GetHostNameAsync(IPAddress address, CancellationToken token);
}

internal sealed class SystemNetworkDeviceProbe : INetworkDeviceProbe
{
    private static readonly int[] Ports = [80, 443, 5555, 5556];
    private static readonly TimeSpan ProbeTimeout = TimeSpan.FromMilliseconds(250);

    public async Task<HostProbeResult> ProbeAsync(IPAddress address, CancellationToken token)
    {
        var ping = ProbePingAsync(address, token);
        var ports = ProbePortsAsync(address, token);
        await Task.WhenAll(ping, ports).ConfigureAwait(false);
        return new(ping.Result || ports.Result.Any(p => p.Result.Responsive),
            ports.Result.Where(p => p.Result.Open).Select(p => p.Port).ToArray());
    }

    private static async Task<IReadOnlyList<(int Port, TcpProbeResult Result)>> ProbePortsAsync(IPAddress address, CancellationToken token)
    {
        var results = new List<(int, TcpProbeResult)>();
        // Ports are sequential so the 32 host workers also bound simultaneous TCP connections to 32.
        foreach (var port in Ports)
            results.Add((port, await ProbeTcpAsync(address, port, ProbeTimeout, token).ConfigureAwait(false)));
        return results;
    }

    private static async Task<bool> ProbePingAsync(IPAddress address, CancellationToken token)
    {
        try
        {
            using var ping = new Ping();
            var reply = await ping.SendPingAsync(address, ProbeTimeout, [], null, token).ConfigureAwait(false);
            return reply.Status == IPStatus.Success;
        }
        catch (Exception ex) when (ex is PingException or SocketException or NotSupportedException or UnauthorizedAccessException)
        {
            token.ThrowIfCancellationRequested();
            return false;
        }
    }

    public async Task<string> GetHostNameAsync(IPAddress address, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (IPAddress.IsLoopback(address)) return "localhost";
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromMilliseconds(250));
        try
        {
            var entry = await Dns.GetHostEntryAsync(address.ToString(), deadline.Token)
                .WaitAsync(deadline.Token).ConfigureAwait(false);
            return IPAddress.TryParse(entry.HostName, out _) ? "" : entry.HostName.TrimEnd('.');
        }
        catch (Exception ex) when (ex is SocketException or OperationCanceledException or ArgumentException or NotSupportedException)
        {
            token.ThrowIfCancellationRequested();
            return "";
        }
    }

    internal static async Task<TcpProbeResult> ProbeTcpAsync(IPAddress address, int port, TimeSpan timeout, CancellationToken token)
    {
        using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp);
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(timeout);
        try
        {
            await socket.ConnectAsync(address, port, deadline.Token).ConfigureAwait(false);
            return new(true, true);
        }
        catch (SocketException ex)
        {
            token.ThrowIfCancellationRequested();
            return new(ex.SocketErrorCode == SocketError.ConnectionRefused, false);
        }
        catch (OperationCanceledException)
        {
            token.ThrowIfCancellationRequested();
            return new(false, false);
        }
    }
}
