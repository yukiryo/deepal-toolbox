using System.Net;

namespace Deepal.Toolbox.Core.Adb;

public enum AdbServiceKind { Legacy, TlsConnect, Pairing }
public enum AdbConnectionMode { Standard, L06Compatible }
public enum AdbStage { Discovering, Pairing, Connecting, Uploading, Installing, Cleaning }

public sealed record AdbEndpoint(string Host, int Port, AdbServiceKind Kind = AdbServiceKind.Legacy, string Name = "")
{
    public string Address
    {
        get
        {
            var host = AdbIpAddress.Normalize(Host);
            return host.Contains(':') ? $"[{host}]:{Port}" : $"{host}:{Port}";
        }
    }
    public string DisplayName => string.IsNullOrWhiteSpace(Name) ? Address : $"{Name} · {Address}";
    public string KindLabel => Kind switch
    {
        AdbServiceKind.Pairing => "配对端口",
        AdbServiceKind.TlsConnect => "无线调试连接",
        _ => "传统ADB连接"
    };

    public void Validate()
    {
        _ = AdbIpAddress.Normalize(Host);
        if (Port is < 1 or > 65535)
            throw new ArgumentException("请输入正确的设备IP地址和1–65535之间的端口。");
    }
}

public sealed record AdbProgress(AdbStage Stage, int Percent, string Message);
public sealed record AdbInstallResult(string PackageName, string Output, string DeviceAddress);
public sealed record AdbPairResult(string Output, string? DeviceGuid);
public sealed record AdbCommandResult(int ExitCode, string Output);
public sealed record AdbRuntimeOptions(string ExecutablePath, string StateDirectory, bool IsAndroid);
public sealed record NetworkSubnet(string Address, int PrefixLength, string Name, int InterfaceIndex = 0)
{
    public bool IsIpv6 => IPAddress.TryParse(Address, out var address) && address.AddressFamily == System.Net.Sockets.AddressFamily.InterNetworkV6;
    public string DisplayName => $"{Name} · {(IsIpv6 ? "IPv6 " : "")}{Address}/{PrefixLength}";
}
public sealed record NetworkDevice(string Address, string Name, IReadOnlyList<int> OpenPorts)
{
    public string DisplayName => string.IsNullOrWhiteSpace(Name) ? Address : $"{Name} · {Address}";
}
public sealed record NetworkSearchProgress(int Checked, int Total, int Found);

public interface IAdbCommandClient : IAsyncDisposable
{
    Task<AdbCommandResult> RunAsync(IReadOnlyList<string> arguments, string? standardInput = null,
        CancellationToken cancellationToken = default);
}

public interface IAdbDiscovery : IDisposable
{
    Task<IReadOnlyList<AdbEndpoint>> DiscoverAsync(CancellationToken cancellationToken);
}
