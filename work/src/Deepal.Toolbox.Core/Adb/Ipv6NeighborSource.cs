using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;

namespace Deepal.Toolbox.Core.Adb;

internal sealed class Ipv6SystemNeighborSource : IIpv6NeighborSource
{
    internal const int WindowsRowSize = 88;
    internal const int WindowsTableOffset = 8;
    public async Task<Ipv6NeighborSnapshot> ReadAsync(NetworkSubnet subnet, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (OperatingSystem.IsWindows()) return await Task.Run(() => ReadWindows(subnet.InterfaceIndex, token), token).ConfigureAwait(false);
        if (OperatingSystem.IsAndroid()) return await ReadAndroidAsync(subnet, token).ConfigureAwait(false);
        return new([], "当前系统未提供IPv6邻居记录，已使用服务发现。");
    }

    private static Ipv6NeighborSnapshot ReadWindows(int interfaceIndex, CancellationToken token)
    {
        IntPtr table = IntPtr.Zero;
        try
        {
            var status = GetIpNetTable2(23, out table); // AF_INET6 in the Windows SDK.
            if (status != 0 || table == IntPtr.Zero) return new([], "系统未开放IPv6邻居记录，已使用服务发现。");
            var count = Marshal.ReadInt32(table);
            if (count is < 0 or > 8192) return new([], "系统IPv6邻居记录过多，本次仅使用服务发现。");
            token.ThrowIfCancellationRequested();
            var bytes = new byte[checked(WindowsTableOffset + count * WindowsRowSize)];
            Marshal.Copy(table, bytes, 0, bytes.Length);
            return new(ParseWindowsTable(bytes, interfaceIndex));
        }
        catch (Exception error) when (error is DllNotFoundException or EntryPointNotFoundException or System.ComponentModel.Win32Exception)
        { return new([], "当前系统无法读取IPv6邻居记录，已使用服务发现。"); }
        finally { if (table != IntPtr.Zero) FreeMibTable(table); }
    }

    private static async Task<Ipv6NeighborSnapshot> ReadAndroidAsync(NetworkSubnet subnet, CancellationToken token)
    {
        var name = InterfaceName(subnet);
        if (name is null) return new([], "系统未提供这个网络的IPv6邻居接口，已使用服务发现。");
        var start = new ProcessStartInfo("/system/bin/ip")
        {
            UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true,
            RedirectStandardError = true, RedirectStandardInput = true
        };
        foreach (var argument in new[] { "-6", "neigh", "show", "dev", name }) start.ArgumentList.Add(argument);
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(2));
        using var process = Process.Start(start);
        if (process is null) return new([], "系统未开放IPv6邻居记录，已使用服务发现。");
        using var registration = deadline.Token.Register(() =>
        {
            try { if (!process.HasExited) process.Kill(); }
            catch (Exception error) when (error is InvalidOperationException or System.ComponentModel.Win32Exception) { }
        });
        process.StandardInput.Close();
        var output = ReadLimitedAsync(process.StandardOutput, 65536);
        var errorOutput = ReadLimitedAsync(process.StandardError, 8192);
        try
        {
            await process.WaitForExitAsync(deadline.Token).ConfigureAwait(false);
            var text = await output.ConfigureAwait(false); var error = await errorOutput.ConfigureAwait(false);
            if (process.ExitCode != 0 || error.Contains("Permission denied", StringComparison.OrdinalIgnoreCase) || error.Contains("Operation not permitted", StringComparison.OrdinalIgnoreCase))
                return new([], "系统未开放IPv6邻居记录，已使用服务发现。");
            return new(ParseAndroidNeighbors(text, name, subnet.InterfaceIndex));
        }
        catch (OperationCanceledException) when (!token.IsCancellationRequested)
        { return new([], "读取IPv6邻居记录超时，已使用服务发现。"); }
    }

    private static async Task<string> ReadLimitedAsync(StreamReader reader, int maximum)
    {
        var result = new StringBuilder(); var buffer = new char[2048];
        while (true)
        {
            var count = await reader.ReadAsync(buffer).ConfigureAwait(false); if (count == 0) break;
            if (result.Length < maximum) result.Append(buffer, 0, Math.Min(count, maximum - result.Length));
        }
        return result.ToString();
    }

    private static string? InterfaceName(NetworkSubnet subnet)
    {
        try
        {
            foreach (var network in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (network.GetIPProperties().GetIPv6Properties()?.Index == subnet.InterfaceIndex) return network.Name;
            }
        }
        catch (Exception error) when (error is NetworkInformationException or NotSupportedException) { }
        // Android's frontend obtains LinkProperties.InterfaceName directly. Do not pass
        // arbitrary display text to ip or fall back to reading every interface.
        var value = subnet.Name;
        return value.Length is > 0 and <= 32 && value.All(character => char.IsAsciiLetterOrDigit(character) || character is '_' or '-' or '.' or ':') ? value : null;
    }

    internal static IReadOnlyList<Ipv6DeviceCandidate> ParseWindowsTable(ReadOnlySpan<byte> table, int interfaceIndex)
    {
        if (interfaceIndex <= 0 || table.Length < WindowsTableOffset) return [];
        var count = BinaryPrimitives.ReadUInt32LittleEndian(table);
        if (count > 8192 || WindowsTableOffset + (long)count * WindowsRowSize > table.Length) return [];
        var candidates = new List<Ipv6DeviceCandidate>();
        for (var index = 0; index < count; index++)
        {
            var row = table.Slice(WindowsTableOffset + index * WindowsRowSize, WindowsRowSize);
            var iface = BinaryPrimitives.ReadInt32LittleEndian(row[28..]);
            var state = BinaryPrimitives.ReadInt32LittleEndian(row[76..]);
            var physicalLength = BinaryPrimitives.ReadUInt32LittleEndian(row[72..]);
            if (BinaryPrimitives.ReadUInt16LittleEndian(row) != 23 || iface != interfaceIndex || state is < 2 or > 6 || physicalLength > 32 || (row[80] & 2) != 0) continue;
            var scope = BinaryPrimitives.ReadUInt32LittleEndian(row[24..]);
            var address = new IPAddress(row.Slice(8, 16));
            if (address.IsIPv6LinkLocal)
            {
                if (scope != 0 && scope != interfaceIndex) continue;
                address.ScopeId = interfaceIndex;
            }
            if (Ipv6DeviceSearch.IsUsable(address)) candidates.Add(new(address, interfaceIndex, "", []));
            if (candidates.Count == 1024) break;
        }
        return candidates.DistinctBy(candidate => candidate.Address.ToString(), StringComparer.OrdinalIgnoreCase).ToArray();
    }

    internal static IReadOnlyList<Ipv6DeviceCandidate> ParseAndroidNeighbors(string text, string interfaceName, int interfaceIndex)
    {
        if (interfaceIndex <= 0) return [];
        var candidates = new List<Ipv6DeviceCandidate>();
        foreach (var line in text.Split('\n'))
        {
            var fields = line.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
            var dev = Array.IndexOf(fields, "dev");
            // The command already filters by this interface. AOSP iproute2 omits
            // "dev <name>" in that case; implementations which still print it
            // must match the requested interface explicitly.
            if (fields.Length < 2 || (dev >= 0 && (dev < 1 || dev + 1 >= fields.Length || fields[dev + 1] != interfaceName))
                || fields.Contains("FAILED") || fields.Contains("INCOMPLETE")
                || !fields.Any(field => field is "REACHABLE" or "STALE" or "DELAY" or "PROBE" or "PERMANENT" or "NOARP")) continue;
            var literal = fields[0].Split('%')[0];
            if (!IPAddress.TryParse(literal, out var address) || address.AddressFamily != AddressFamily.InterNetworkV6) continue;
            if (address.IsIPv6LinkLocal) address.ScopeId = interfaceIndex;
            if (Ipv6DeviceSearch.IsUsable(address)) candidates.Add(new(address, interfaceIndex, "", []));
            if (candidates.Count == 1024) break;
        }
        return candidates.DistinctBy(candidate => candidate.Address.ToString(), StringComparer.OrdinalIgnoreCase).ToArray();
    }

    [DllImport("iphlpapi.dll", ExactSpelling = true)]
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    private static extern uint GetIpNetTable2(ushort family, out IntPtr table);
    [DllImport("iphlpapi.dll", ExactSpelling = true)]
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    private static extern void FreeMibTable(IntPtr memory);
}
