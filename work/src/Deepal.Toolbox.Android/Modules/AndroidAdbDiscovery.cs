using System.Collections.Concurrent;
using System.Net;
using Android.Content;
using Android.Net;
using Android.Net.Nsd;
using Android.Net.Wifi;
using Deepal.Toolbox.Core.Adb;

namespace Deepal.Toolbox.Android.Modules;

/// <summary>Foreground-only Android DNS-SD discovery; pairing and connection ports stay distinct.</summary>
internal sealed class AndroidAdbDiscovery(Context context) : IAdbDiscovery
{
    // Android <34 cannot cancel resolveService. Keep this lease until its actual terminal
    // callback, including when a search/page has already stopped waiting for the result.
    private static readonly SemaphoreSlim ResolveGate = new(1, 1);
    private readonly Context application = context.ApplicationContext!;
    private readonly CancellationTokenSource lifetime = new();
    private readonly SemaphoreSlim operation = new(1, 1);
    private bool disposed;

    public async Task<IReadOnlyList<AdbEndpoint>> DiscoverAsync(CancellationToken cancellationToken)
    {
        ObjectDisposedException.ThrowIf(disposed, this);
        await operation.WaitAsync(cancellationToken);
        try
        {
            ObjectDisposedException.ThrowIf(disposed, this);
            var manager = application.GetSystemService(Context.NsdService) as NsdManager
                ?? throw new IOException("这台设备无法使用无线调试搜索，请手动填写IP和端口。");
            var pending = new ConcurrentQueue<(AdbServiceKind Kind, NsdServiceInfo Service)>();
            var advertised = new ConcurrentDictionary<string, byte>();
            var found = new Dictionary<string, IReadOnlyList<AdbEndpoint>>();
            using var available = new SemaphoreSlim(0);
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, lifetime.Token);
            deadline.CancelAfter(TimeSpan.FromSeconds(7));
            var listeners = new List<DiscoveryListener>();
            WifiManager.MulticastLock? multicast = null;
            ResolveListener? activeResolver = null;
            var waitingForResolver = false;
            try
            {
                var wifi = application.GetSystemService(Context.WifiService) as WifiManager;
                multicast = wifi?.CreateMulticastLock("deepal-adb-discovery");
                multicast?.SetReferenceCounted(false);
                multicast?.Acquire();
                foreach (var (type, kind) in new[]
                {
                    ("_adb._tcp.", AdbServiceKind.Legacy),
                    ("_adb-tls-connect._tcp.", AdbServiceKind.TlsConnect),
                    ("_adb-tls-pairing._tcp.", AdbServiceKind.Pairing)
                })
                {
                    var listener = new DiscoveryListener(kind, pending, advertised, available);
                    listeners.Add(listener);
                    try { manager.DiscoverServices(type, NsdProtocol.DnsSd, listener); }
                    catch (Java.Lang.IllegalArgumentException) { listener.Failed = true; }
                }

                try
                {
                    while (true)
                    {
                        await available.WaitAsync(deadline.Token);
                        // Older Android releases permit only one NSD resolve request at a time.
                        while (pending.TryDequeue(out var item))
                        {
                            deadline.Token.ThrowIfCancellationRequested();
                            var name = item.Service.ServiceName ?? "";
                            var key = ServiceKey(item.Kind, item.Service);
                            if (!advertised.ContainsKey(key)) continue;
                            waitingForResolver = true;
                            await ResolveGate.WaitAsync(deadline.Token);
                            waitingForResolver = false;
                            var resolver = activeResolver = new ResolveListener(ResolveGate);
                            try
                            {
                                try
                                {
                                    deadline.Token.ThrowIfCancellationRequested();
                                    if (OperatingSystem.IsAndroidVersionAtLeast(34))
                                        manager.ResolveService(item.Service, application.MainExecutor!, resolver);
                                    else manager.ResolveService(item.Service, resolver);
                                }
                                catch
                                {
                                    resolver.Complete(null);
                                    throw;
                                }
                                var resolved = await resolver.Result.Task.WaitAsync(deadline.Token);
                                activeResolver = null;
                                if (resolved is null || !advertised.ContainsKey(key)) continue;
                                found[key] = ResolvedEndpoints(resolved, item.Kind, name, ServiceInterfaceIndex(item.Service));
                            }
                            catch (Java.Lang.IllegalArgumentException) { }
                        }
                        if (listeners.All(listener => listener.Failed)) break;
                    }
                }
                catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested && !lifetime.IsCancellationRequested)
                {
                    if (!found.Values.Any(endpoints => endpoints.Count > 0) && (waitingForResolver || activeResolver is not null))
                        throw new IOException("无线服务地址解析尚未完成，请稍后刷新，或手动填写设备IP和端口。");
                }
                cancellationToken.ThrowIfCancellationRequested();
                lifetime.Token.ThrowIfCancellationRequested();
                if (listeners.All(listener => listener.Failed))
                    throw new IOException("无线服务搜索未能启动，请确认网络已连接，或手动填写设备IP和端口。");
                return found.Where(item => advertised.ContainsKey(item.Key))
                    .SelectMany(item => item.Value).DistinctBy(endpoint => (endpoint.Host, endpoint.Port, endpoint.Kind))
                    .OrderBy(endpoint => endpoint.Host, StringComparer.Ordinal).ThenBy(endpoint => endpoint.Kind)
                    .ThenBy(endpoint => endpoint.Port).ToArray();
            }
            finally
            {
                if (activeResolver is not null && !activeResolver.Result.Task.IsCompleted && OperatingSystem.IsAndroidVersionAtLeast(34))
                {
                    try { manager.StopServiceResolution(activeResolver); }
                    catch (Java.Lang.IllegalArgumentException) { }
                    catch (Java.Lang.IllegalStateException) { }
                }
                foreach (var listener in listeners)
                {
                    listener.StopAccepting();
                    try { manager.StopServiceDiscovery(listener); }
                    catch (Java.Lang.IllegalArgumentException) { }
                    catch (Java.Lang.IllegalStateException) { }
                }
                if (multicast?.IsHeld == true) multicast.Release();
                multicast?.Dispose();
            }
        }
        finally { operation.Release(); }
    }

    private IReadOnlyList<AdbEndpoint> ResolvedEndpoints(NsdServiceInfo service, AdbServiceKind kind, string name, int discoveredIndex)
    {
        if (service.Port is < 1 or > 65535) return [];
        var addresses = new List<Java.Net.InetAddress>();
        if (OperatingSystem.IsAndroidVersionAtLeast(34) && service.HostAddresses is { Count: > 0 } hosts)
            addresses.AddRange(hosts);
        else if (service.Host is { } host) addresses.Add(host);

        // Only the network attached to this DNS-SD result may supply a missing scope.
        // The current/default network can be a different interface and is never guessed.
        var networkIndex = ServiceInterfaceIndex(service);
        if (networkIndex > 0 && discoveredIndex > 0 && networkIndex != discoveredIndex) return [];
        if (networkIndex <= 0) networkIndex = discoveredIndex;
        var result = new List<AdbEndpoint>();
        foreach (var address in addresses)
        {
            var text = address.HostAddress;
            if (string.IsNullOrWhiteSpace(text)) continue;
            if (address is Java.Net.Inet6Address ipv6 && ipv6.IsLinkLocalAddress)
            {
                var scope = ipv6.ScopeId;
                var scopedIndex = ipv6.ScopedInterface?.Index ?? 0;
                if (scope > 0 && scopedIndex > 0 && scope != scopedIndex) continue;
                if (scope <= 0) scope = scopedIndex;
                if (scope > 0 && networkIndex > 0 && scope != networkIndex) continue;
                if (scope > 0) text = text.Split('%')[0] + "%" + scope;
            }
            try
            {
                var normalized = AdbIpAddress.NormalizeForInterface(text, networkIndex);
                var parsed = IPAddress.Parse(normalized);
                if (parsed.IsIPv6LinkLocal && (parsed.ScopeId <= 0 || networkIndex > 0 && parsed.ScopeId != networkIndex)) continue;
                result.Add(new AdbEndpoint(normalized, service.Port, kind, name));
            }
            catch (ArgumentException) { }
            catch (FormatException) { }
        }
        return result.DistinctBy(endpoint => endpoint.Host).ToArray();
    }

    private int ServiceInterfaceIndex(NsdServiceInfo service)
    {
        if (!OperatingSystem.IsAndroidVersionAtLeast(33) || service.Network is not { } network) return 0;
        var manager = application.GetSystemService(Context.ConnectivityService) as ConnectivityManager;
        var name = manager?.GetLinkProperties(network)?.InterfaceName;
        if (string.IsNullOrWhiteSpace(name)) return 0;
        try { return Java.Net.NetworkInterface.GetByName(name)?.Index ?? 0; }
        catch (Java.Net.SocketException) { return 0; }
    }

    private static string ServiceKey(AdbServiceKind kind, NsdServiceInfo service)
    {
        var network = OperatingSystem.IsAndroidVersionAtLeast(33) ? service.Network?.NetworkHandle.ToString() ?? "" : "";
        return ((int)kind) + ":" + (service.ServiceName ?? "") + ":" + network;
    }

    private sealed class DiscoveryListener(AdbServiceKind kind,
        ConcurrentQueue<(AdbServiceKind Kind, NsdServiceInfo Service)> pending,
        ConcurrentDictionary<string, byte> advertised, SemaphoreSlim available)
        : Java.Lang.Object, NsdManager.IDiscoveryListener
    {
        private volatile bool accepting = true;
        public volatile bool Failed;
        public void StopAccepting() => accepting = false;
        public void OnDiscoveryStarted(string? serviceType) { }
        public void OnDiscoveryStopped(string? serviceType) { }
        public void OnServiceFound(NsdServiceInfo? serviceInfo)
        {
            if (!accepting || serviceInfo is null) return;
            if (!advertised.TryAdd(ServiceKey(kind, serviceInfo), 0)) return;
            pending.Enqueue((kind, serviceInfo));
            Signal();
        }
        public void OnServiceLost(NsdServiceInfo? serviceInfo)
        {
            if (accepting && serviceInfo is not null)
                advertised.TryRemove(ServiceKey(kind, serviceInfo), out _);
        }
        public void OnStartDiscoveryFailed(string? serviceType, NsdFailure errorCode)
        { Failed = true; Signal(); }
        public void OnStopDiscoveryFailed(string? serviceType, NsdFailure errorCode) { }
        private void Signal()
        {
            if (!accepting) return;
            try { available.Release(); }
            catch (ObjectDisposedException) { }
        }
    }

    private sealed class ResolveListener(SemaphoreSlim lease) : Java.Lang.Object, NsdManager.IResolveListener
    {
        public TaskCompletionSource<NsdServiceInfo?> Result { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public void Complete(NsdServiceInfo? serviceInfo)
        {
            if (Result.TrySetResult(serviceInfo)) lease.Release();
        }
        public void OnResolveFailed(NsdServiceInfo? serviceInfo, NsdFailure errorCode) => Complete(null);
        public void OnServiceResolved(NsdServiceInfo? serviceInfo) => Complete(serviceInfo);
        public void OnResolutionStopped(NsdServiceInfo? serviceInfo) => Complete(null);
        public void OnStopResolutionFailed(NsdServiceInfo? serviceInfo, NsdFailure errorCode) { }
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        lifetime.Cancel();
    }
}
