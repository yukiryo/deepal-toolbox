using System.Globalization;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace Deepal.Toolbox.Core.Adb;

/// <summary>Numeric target addresses with an explicit IPv6 link-local interface.</summary>
public static class AdbIpAddress
{
    public static string Normalize(string text) => Parse(text, 0).ToString();

    public static string NormalizeForInterface(string text, int interfaceIndex) => Parse(text, interfaceIndex).ToString();

    public static bool TryNormalize(string text, out string address)
    {
        try { address = Normalize(text); return true; }
        catch (ArgumentException) { address = ""; return false; }
    }

    public static bool SameHost(string left, string right) =>
        TryNormalize(left, out var a) && TryNormalize(right, out var b) &&
        IPAddress.Parse(a).Equals(IPAddress.Parse(b));

    private static IPAddress Parse(string text, int fallbackInterface)
    {
        ArgumentNullException.ThrowIfNull(text);
        var value = text.Trim();
        if (value.StartsWith('[') && value.EndsWith(']')) value = value[1..^1];
        if (value.Length == 0 || value.Contains('[') || value.Contains(']')) throw Invalid();
        var split = value.IndexOf('%');
        var literal = split < 0 ? value : value[..split];
        if (!IPAddress.TryParse(literal, out var address)) throw Invalid();
        if (address.AddressFamily == AddressFamily.InterNetwork)
        {
            if (split >= 0) throw Invalid();
            return address;
        }
        if (address.AddressFamily != AddressFamily.InterNetworkV6) throw Invalid();
        if (split >= 0)
        {
            var zone = value[(split + 1)..];
            if (zone.Length == 0 || zone.Contains('%')) throw Invalid();
            var scope = int.TryParse(zone, NumberStyles.None, CultureInfo.InvariantCulture, out var index)
                ? index : ResolveInterface(zone);
            if (scope <= 0) throw MissingScope();
            address.ScopeId = scope;
        }
        else if (address.IsIPv6LinkLocal && fallbackInterface > 0) address.ScopeId = fallbackInterface;
        if (address.IsIPv6LinkLocal && address.ScopeId == 0) throw MissingScope();
        return address;
    }

    private static int ResolveInterface(string zone)
    {
        try
        {
            foreach (var network in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (!network.Name.Equals(zone, StringComparison.OrdinalIgnoreCase) &&
                    !network.Id.Equals(zone, StringComparison.OrdinalIgnoreCase)) continue;
                try { return network.GetIPProperties().GetIPv6Properties()?.Index ?? 0; }
                catch (Exception error) when (error is NetworkInformationException or NotSupportedException) { return 0; }
            }
        }
        catch (Exception error) when (error is NetworkInformationException or NotSupportedException) { }
        throw new ArgumentException("未找到这个IPv6网卡标识，请从设备列表选择，或填写实际的数字网卡编号。", nameof(zone));
    }

    private static ArgumentException MissingScope() => new("此IPv6地址需要所属网卡信息。请先选择当前网络，或使用设备列表中带%网卡编号的地址。");
    private static ArgumentException Invalid() => new("请输入有效的IPv4或IPv6地址，端口请填写在单独的端口栏。");
}
