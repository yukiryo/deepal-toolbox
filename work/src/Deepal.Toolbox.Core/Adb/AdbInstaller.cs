using System.Text.RegularExpressions;

namespace Deepal.Toolbox.Core.Adb;

public sealed class AdbInstaller : IAsyncDisposable
{
    private readonly IAdbCommandClient native;
    private readonly IAdbDiscovery discovery;
    private readonly string keyDirectory;
    private L06AdbClient? compatible;
    public AdbEndpoint? ConnectedEndpoint { get; private set; }
    public AdbConnectionMode Mode { get; private set; }
    public bool IsConnected => ConnectedEndpoint is not null && (Mode != AdbConnectionMode.L06Compatible || compatible?.IsConnected == true);

    public AdbInstaller(AdbRuntimeOptions options, IAdbDiscovery? discovery = null, IAdbCommandClient? commands = null)
    {
        native = commands ?? new NativeAdbClient(options);
        this.discovery = discovery ?? new MdnsDiscovery();
        keyDirectory = Path.Combine(options.StateDirectory, "l06-keys");
    }

    public Task<IReadOnlyList<AdbEndpoint>> DiscoverAsync(CancellationToken token = default) => discovery.DiscoverAsync(token);

    public async Task<AdbPairResult> PairAsync(AdbEndpoint endpoint, string code, CancellationToken token = default)
    {
        endpoint.Validate();
        if (!Regex.IsMatch(code.Trim(), "^[0-9]{6}$")) throw new ArgumentException("请输入车机显示的6位配对码。");
        var result = await native.RunAsync(["pair", endpoint.Address], code.Trim(), token);
        if (result.ExitCode != 0 || !result.Output.Contains("Successfully paired", StringComparison.OrdinalIgnoreCase))
            throw new IOException("配对没有完成：" + result.Output.Replace(code.Trim(), "******", StringComparison.Ordinal));
        var match = Regex.Match(result.Output, @"\[guid=([^\]]+)\]");
        return new AdbPairResult("配对成功。请搜索并选择这台设备的连接端口。", match.Success ? match.Groups[1].Value : null);
    }

    public async Task ConnectAsync(AdbEndpoint endpoint, AdbConnectionMode mode = AdbConnectionMode.Standard,
        CancellationToken token = default)
    {
        endpoint.Validate();
        if (endpoint.Kind == AdbServiceKind.Pairing) throw new ArgumentException("这是配对端口，请先配对，再选择连接端口。");
        await DisconnectAsync();
        if (mode == AdbConnectionMode.L06Compatible)
        {
            if (endpoint.Kind == AdbServiceKind.TlsConnect) throw new ArgumentException("TLS无线调试请使用标准连接；L06兼容方式只用于明文连接。");
            compatible = new L06AdbClient(keyDirectory);
            await compatible.ConnectAsync(endpoint, token);
        }
        else
        {
            try
            {
                var result = await native.RunAsync(["connect", endpoint.Address], cancellationToken: token);
                var state = await native.RunAsync(["-s", endpoint.Address, "get-state"], cancellationToken: token);
                if (result.ExitCode != 0 || state.ExitCode != 0 || state.Output.Trim() != "device")
                    throw new IOException("尚未连上设备。请检查连接端口，并在车机确认调试授权。\n" + result.Output + "\n" + state.Output);
            }
            catch
            {
                using var cleanup = new CancellationTokenSource(TimeSpan.FromSeconds(3));
                try { await native.RunAsync(["disconnect", endpoint.Address], cancellationToken: cleanup.Token); }
                catch (Exception) { /* Preserve the original connection/cancellation error. */ }
                throw;
            }
        }
        ConnectedEndpoint = endpoint;
        Mode = mode;
    }

    public async Task<AdbInstallResult> InstallAsync(string apkPath, string? password = null, bool applyL06InstallFlag = true,
        IProgress<AdbProgress>? progress = null, CancellationToken token = default)
    {
        var endpoint = ConnectedEndpoint ?? throw new InvalidOperationException("请先选择并连接设备。");
        var info = await new ApkService().InspectAsync(apkPath, token);
        string output;
        if (Mode == AdbConnectionMode.L06Compatible)
            output = await compatible!.InstallAsync(apkPath, password, applyL06InstallFlag, progress, token);
        else
        {
            progress?.Report(new AdbProgress(AdbStage.Installing, -1, "正在上传并安装，请保留网络连接…"));
            var result = await native.RunAsync(["-s", endpoint.Address, "install", "-r", "--no-streaming", apkPath], cancellationToken: token);
            output = result.Output;
            if (result.ExitCode != 0 || !Regex.IsMatch(output, @"(?m)^\s*Success\s*$"))
                throw new IOException("设备没有确认安装成功：\n" + output);
        }
        progress?.Report(new AdbProgress(AdbStage.Installing, 100, "设备已确认安装成功。"));
        return new AdbInstallResult(info.PackageName, output, endpoint.Address);
    }

    public async Task DisconnectAsync()
    {
        var endpoint = ConnectedEndpoint;
        ConnectedEndpoint = null;
        if (compatible is not null)
        {
            await compatible.DisposeAsync();
            compatible = null;
        }
        else if (endpoint is not null)
        {
            try { await native.RunAsync(["disconnect", endpoint.Address]); }
            catch (IOException) { }
            catch (OperationCanceledException) { }
        }
    }

    public async ValueTask DisposeAsync()
    {
        var nativeCleanup = native.DisposeAsync().AsTask();
        discovery.Dispose();
        if (compatible is not null) await compatible.DisposeAsync();
        await nativeCleanup;
        ConnectedEndpoint = null;
    }
}
