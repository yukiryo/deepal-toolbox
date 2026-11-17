using System.Collections.ObjectModel;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using Deepal.Toolbox.Core;
using Deepal.Toolbox.Core.Adb;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;

namespace Deepal.Toolbox.App.Modules.AdbInstall;

public sealed partial class AdbInstallPage : Page, ICancellableTool, IApkInstallTarget
{
    private readonly ToolContext context;
    private readonly ObservableCollection<AdbDeviceRow> rows = [];
    private readonly List<AdbEndpoint> wireless = [];
    private AdbInstaller? installer;
    private CancellationTokenSource? cancellation;
    private Task? operation;
    private string? input;
    private ApkInstallRequest? ownedRequest;
    private bool busy;
    private bool pairingSelected;

    public AdbInstallPage(ToolContext context)
    {
        InitializeComponent();
        this.context = context;
        DevicesList.ItemsSource = rows;
        SubnetBox.ItemsSource = GetSubnets();
        if (SubnetBox.Items.Count > 0) SubnetBox.SelectedIndex = 0;
        Loaded += (_, _) => EnsureInstaller();
        Unloaded += async (_, _) =>
        {
            cancellation?.Cancel();
            var previous = installer;
            installer = null;
            if (previous is not null) await previous.DisposeAsync();
            ConnectionLabel.Text = "尚未连接设备";
            UpdateButtons();
        };
        context.Window.Closed += async (_, _) => await CancelAndWaitAsync();
    }

    private AdbInstaller EnsureInstaller() => installer ??= new AdbInstaller(new AdbRuntimeOptions(
        Path.Combine(AppContext.BaseDirectory, "AdbTools", "adb.exe"),
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DeepalToolbox", "adb"), false));

    public async Task AcceptApkInstallAsync(ApkInstallRequest request, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        if (busy) throw new InvalidOperationException("安装页仍在处理任务，请稍后重试。");
        using var source = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        cancellation = source;
        SetBusy(true);
        StatusBar.IsOpen = false;
        try
        {
            operation = InspectAndAcceptAsync(request, source.Token);
            await operation;
        }
        finally
        {
            operation = null;
            cancellation = null;
            SetBusy(false);
        }
        PageScroll.UpdateLayout();
        PageScroll.ChangeView(null, 0, null, true);
    }

    private async Task InspectAndAcceptAsync(ApkInstallRequest request, CancellationToken token)
    {
        var info = await new ApkService().InspectAsync(request.FilePath, token);
        token.ThrowIfCancellationRequested();
        // The sender retains ownership until inspection and navigation both succeed.
        var previous = ownedRequest;
        ownedRequest = request;
        input = request.FilePath;
        FileLabel.Text = $"{request.DisplayName}\n{info.PackageName} · {info.VersionName} · {info.FileSize / 1048576d:0.0} MB";
        SourceLabel.Text = $"来自 APK 修改 · 已选中刚生成的 APK\n{request.DisplayName}";
        SourceLabel.Visibility = Visibility.Visible;
        StatusLabel.Text = "已带入修改后的 APK。请确认设备 IP、连接端口和连接方式，再选择安装操作。";
        if (!ReferenceEquals(previous, request)) previous?.Dispose();
    }

    private static IReadOnlyList<NetworkSubnet> GetSubnets()
    {
        var result = new List<NetworkSubnet>();
        foreach (var network in NetworkInterface.GetAllNetworkInterfaces().Where(n => n.OperationalStatus == OperationalStatus.Up &&
                     n.NetworkInterfaceType is not NetworkInterfaceType.Loopback and not NetworkInterfaceType.Tunnel))
        {
            try
            {
                var properties = network.GetIPProperties();
                var index = 0;
                try { index = properties.GetIPv6Properties()?.Index ?? 0; }
                catch (NetworkInformationException) { }
                if (index == 0) index = properties.GetIPv4Properties()?.Index ?? 0;
                foreach (var unicast in properties.UnicastAddresses)
                {
                    var address = unicast.Address;
                    if (address.AddressFamily is not (AddressFamily.InterNetwork or AddressFamily.InterNetworkV6) ||
                        IPAddress.IsLoopback(address) || address.Equals(IPAddress.Any) || address.Equals(IPAddress.IPv6Any) || address.IsIPv6Multicast) continue;
                    if (address.IsIPv6LinkLocal && address.ScopeId == 0)
                    {
                        if (index == 0) continue;
                        address = new IPAddress(address.GetAddressBytes(), index);
                    }
                    result.Add(new NetworkSubnet(address.ToString(), unicast.PrefixLength, network.Name, index));
                }
            }
            catch (NetworkInformationException) { }
        }
        return result.DistinctBy(n => (n.Address, n.PrefixLength, n.InterfaceIndex)).OrderBy(n => n.IsIpv6).ToList();
    }

    private async Task RunAsync(Func<CancellationToken, Task> work)
    {
        if (busy) return;
        using var source = new CancellationTokenSource();
        cancellation = source;
        SetBusy(true);
        StatusBar.IsOpen = false;
        try { operation = work(source.Token); await operation; }
        catch (OperationCanceledException)
        { StatusLabel.Text = "已停止等待。若设备已经开始安装，可能仍会继续，请查看车机。"; }
        catch (Exception exception)
        {
            StatusBar.Title = "未能完成";
            StatusBar.Message = exception.Message;
            StatusBar.Severity = InfoBarSeverity.Error;
            StatusBar.IsOpen = true;
        }
        finally
        {
            operation = null;
            cancellation = null;
            SetBusy(false);
        }
    }

    private async Task FindWirelessAsync(CancellationToken token)
    {
        StatusLabel.Text = "正在搜索无线调试设备…";
        var found = await EnsureInstaller().DiscoverAsync(token);
        wireless.Clear();
        wireless.AddRange(found);
        for (var index = rows.Count - 1; index >= 0; index--)
            if (rows[index].Endpoint is not null) rows.RemoveAt(index);
        foreach (var endpoint in found)
        {
            if (!rows.Any(row => row.Endpoint == endpoint))
                rows.Add(new AdbDeviceRow(endpoint.DisplayName, endpoint.KindLabel, endpoint, null));
        }
        StatusLabel.Text = found.Count == 0
            ? "未发现无线调试服务。请检查是否同一网络、车机是否开启调试；也可搜索网络设备或手填地址。"
            : $"发现{found.Count}个IPv4/IPv6调试服务，请选择设备。配对端口用于配对，不能直接安装。";
    }

    private async void WirelessButton_Click(object sender, RoutedEventArgs args)
    {
        rows.Clear();
        await RunAsync(FindWirelessAsync);
    }

    private async void NetworkButton_Click(object sender, RoutedEventArgs args)
    {
        var previous = SubnetBox.SelectedItem as NetworkSubnet;
        var current = GetSubnets();
        SubnetBox.ItemsSource = current;
        var subnet = current.FirstOrDefault(s => previous is not null && s.Address == previous.Address && s.PrefixLength == previous.PrefixLength && s.InterfaceIndex == previous.InterfaceIndex)
            ?? current.FirstOrDefault();
        SubnetBox.SelectedItem = subnet;
        if (subnet is null) { StatusLabel.Text = "未找到可用网络，请先连接车机所在的Wi-Fi或有线网络。"; return; }
        rows.Clear();
        await RunAsync(async token =>
        {
            wireless.Clear();
            var scanning = true;
            var allDevices = new Dictionary<string, NetworkDevice>(StringComparer.OrdinalIgnoreCase);
            string? discoveryError = null;
            string? ipv4Error = null;
            async Task DiscoverServicesAsync()
            {
                try { wireless.AddRange(await EnsureInstaller().DiscoverAsync(token)); }
                catch (OperationCanceledException) { throw; }
                catch (Exception) { discoveryError = "调试服务搜索未完成，可手动填写端口。"; }
            }
            var devices = new Progress<NetworkDevice>(device =>
            {
                if (!scanning) return;
                allDevices[device.Address] = device;
                if (!rows.Any(row => row.Device?.Address == device.Address))
                    rows.Add(NetworkRow(device));
            });
            var progress = new Progress<NetworkSearchProgress>(value =>
            {
                if (!scanning) return;
                OperationProgress.IsIndeterminate = false;
                OperationProgress.Value = value.Total == 0 ? 0 : 100d * value.Checked / value.Total;
                StatusLabel.Text = $"IPv4：已检查{value.Checked}/{value.Total}个地址，发现{value.Found}台在线设备…";
            });
            async Task<IReadOnlyList<NetworkDevice>> ScanIpv4Async()
            {
                if (subnet.IsIpv6) return [];
                try { return await NetworkDeviceSearch.ScanAsync(subnet, devices, progress, token); }
                catch (OperationCanceledException) { throw; }
                catch (Exception error) { ipv4Error = "IPv4搜索未完成：" + error.Message; return []; }
            }
            var scan = ScanIpv4Async();
            try { await Task.WhenAll(scan, DiscoverServicesAsync()); }
            finally { scanning = false; }
            foreach (var device in await scan) allDevices[device.Address] = device;
            var ipv6 = new Ipv6DeviceSearch();
            var scanning6 = true;
            var devices6 = new Progress<NetworkDevice>(device =>
            {
                if (!scanning6) return;
                allDevices[device.Address] = device;
                if (!rows.Any(row => row.Device?.Address == device.Address)) rows.Add(NetworkRow(device));
            });
            var progress6 = new Progress<NetworkSearchProgress>(value =>
            {
                if (!scanning6) return;
                OperationProgress.IsIndeterminate = value.Total == 0;
                if (value.Total > 0) OperationProgress.Value = 100d * value.Checked / value.Total;
                StatusLabel.Text = value.Total == 0 ? "正在发现当前网络中的IPv6设备…"
                    : $"IPv6：已检查{value.Checked}/{value.Total}个已发现地址，确认{value.Found}台在线设备…";
            });
            string? ipv6Error = null;
            try
            {
                foreach (var device in await ipv6.SearchAsync(subnet, wireless, devices6, progress6, token))
                    allDevices[device.Address] = device;
            }
            catch (OperationCanceledException) { throw; }
            catch (Exception error) { ipv6Error = "IPv6搜索未完成：" + error.Message; }
            finally { scanning6 = false; }
            // Rebuild from the completed result so queued streaming callbacks cannot duplicate rows.
            rows.Clear();
            foreach (var device in allDevices.Values.OrderBy(d => d.Address.Contains(':')).ThenBy(d => d.Address, StringComparer.OrdinalIgnoreCase)) rows.Add(NetworkRow(device));
            var ipv6Count = allDevices.Values.Count(device => device.Address.Contains(':'));
            StatusLabel.Text = $"发现{rows.Count}台在线设备（IPv6 {ipv6Count}台），请选择目标IP。无响应或被网络隔离的设备可能无法列出。" +
                string.Join(" ", new[] { discoveryError, ipv4Error, ipv6Error, ipv6.LastNotice }.Where(message => !string.IsNullOrWhiteSpace(message)));
        });
    }

    private AdbDeviceRow NetworkRow(NetworkDevice device)
    {
        var services = wireless.Where(endpoint => SameHost(endpoint.Host, device.Address)).ToArray();
        var family = device.Address.Contains(':') ? "IPv6" : "IPv4";
        var detail = services.Length == 0 ? family + " · 在线 · 未发现调试服务"
            : family + " · 在线 · " + string.Join(" · ", services.Select(endpoint => $"{endpoint.KindLabel} {endpoint.Port}"));
        return new AdbDeviceRow(device.DisplayName, detail, null, device);
    }

    private static bool SameHost(string left, string right) => AdbIpAddress.SameHost(left, right);

    private void DevicesList_SelectionChanged(object sender, SelectionChangedEventArgs args)
    {
        if (DevicesList.SelectedItem is not AdbDeviceRow row) return;
        if (row.Endpoint is { } endpoint)
        {
            HostBox.Text = endpoint.Host;
            if (endpoint.Kind == AdbServiceKind.Pairing)
            {
                pairingSelected = true;
                ModeBox.SelectedIndex = 0;
                PairPortBox.Value = endpoint.Port;
                PairingExpander.IsExpanded = true;
                StatusLabel.Text = "已选择配对端口。请输入车机显示的6位码，配对后再选择连接端口。";
            }
            else
            {
                pairingSelected = false;
                if (endpoint.Kind == AdbServiceKind.TlsConnect) ModeBox.SelectedIndex = 0;
                PortBox.Value = endpoint.Port;
            }
        }
        else if (row.Device is { } device)
        {
            HostBox.Text = device.Address;
            pairingSelected = false;
            var endpointForHost = wireless.Where(e => SameHost(e.Host, device.Address) && e.Kind != AdbServiceKind.Pairing).ToArray();
            PortBox.Value = endpointForHost.Length == 1 ? endpointForHost[0].Port : 5555;
            if (endpointForHost is [{ Kind: AdbServiceKind.TlsConnect }]) ModeBox.SelectedIndex = 0;
            StatusLabel.Text = "已选择此设备IP。在线不代表调试已开启，请确认连接端口。";
        }
        UpdateButtons();
    }

    private AdbEndpoint ConnectionEndpoint()
    {
        var host = AdbIpAddress.NormalizeForInterface(HostBox.Text, (SubnetBox.SelectedItem as NetworkSubnet)?.InterfaceIndex ?? 0);
        if (double.IsNaN(PortBox.Value) || PortBox.Value != Math.Truncate(PortBox.Value)) throw new ArgumentException("请输入整数连接端口。");
        var known = wireless.FirstOrDefault(e => SameHost(e.Host, host) && e.Port == (int)PortBox.Value);
        return known ?? new AdbEndpoint(host, (int)PortBox.Value);
    }

    private AdbConnectionMode SelectedMode => ModeBox.SelectedIndex == 1 ? AdbConnectionMode.L06Compatible : AdbConnectionMode.Standard;

    private AdbEndpoint InstallationEndpoint()
    {
        if (pairingSelected) throw new ArgumentException("请先配对，再选择设备的连接端口。");
        var endpoint = ConnectionEndpoint();
        endpoint.Validate();
        if (endpoint.Kind == AdbServiceKind.Pairing) throw new ArgumentException("这是配对端口，请先配对，再选择连接端口。");
        if (SelectedMode == AdbConnectionMode.L06Compatible && endpoint.Kind == AdbServiceKind.TlsConnect)
            throw new ArgumentException("TLS无线调试请使用标准连接；L06兼容方式只用于明文连接。");
        return endpoint;
    }

    private static bool MatchesConnection(AdbInstaller? active, AdbEndpoint endpoint, AdbConnectionMode mode)
        => active?.IsConnected == true && active.ConnectedEndpoint is { } connected &&
            SameHost(connected.Host, endpoint.Host) && connected.Port == endpoint.Port && active.Mode == mode;

    private async void ConnectButton_Click(object sender, RoutedEventArgs args) => await RunAsync(async token =>
    {
        var endpoint = InstallationEndpoint();
        HostBox.Text = endpoint.Host;
        StatusLabel.Text = "正在连接，请在车机允许调试…";
        await EnsureInstaller().ConnectAsync(endpoint, SelectedMode, token);
        token.ThrowIfCancellationRequested();
        StatusLabel.Text = "设备已确认连接，可以选择APK安装。";
    });

    private async void DisconnectButton_Click(object sender, RoutedEventArgs args) => await RunAsync(async _ =>
    {
        await EnsureInstaller().DisconnectAsync();
        ConnectionLabel.Text = "尚未连接设备";
        StatusLabel.Text = "已断开本工具箱的连接。";
    });

    private async void PairButton_Click(object sender, RoutedEventArgs args) => await RunAsync(async token =>
    {
        if (double.IsNaN(PairPortBox.Value) || PairPortBox.Value != Math.Truncate(PairPortBox.Value)) throw new ArgumentException("请输入整数配对端口，它与连接端口通常不同。");
        var host = AdbIpAddress.NormalizeForInterface(HostBox.Text, (SubnetBox.SelectedItem as NetworkSubnet)?.InterfaceIndex ?? 0);
        var endpoint = new AdbEndpoint(host, (int)PairPortBox.Value, AdbServiceKind.Pairing);
        HostBox.Text = endpoint.Host;
        StatusLabel.Text = "正在配对…";
        var result = await EnsureInstaller().PairAsync(endpoint, PairCodeBox.Password, token);
        PairCodeBox.Password = "";
        pairingSelected = true;
        await FindWirelessAsync(token);
        var candidates = wireless.Where(e => SameHost(e.Host, endpoint.Host) && e.Kind == AdbServiceKind.TlsConnect).ToArray();
        if (result.DeviceGuid is { } guid)
        {
            candidates = candidates.Where(e => e.Name.Equals(guid, StringComparison.OrdinalIgnoreCase)
                || e.Name.StartsWith(guid + "-", StringComparison.OrdinalIgnoreCase)
                || e.Name.Equals("adb-" + guid, StringComparison.OrdinalIgnoreCase)
                || e.Name.StartsWith("adb-" + guid + "-", StringComparison.OrdinalIgnoreCase)).ToArray();
        }
        if (candidates.Length == 1)
        {
            pairingSelected = false;
            PortBox.Value = candidates[0].Port;
            StatusLabel.Text = "配对成功，已填入这台设备的连接端口，请点“连接”。";
        }
        else StatusLabel.Text = "配对成功。请选择这台设备的无线调试连接端口，或在车机无线调试主页查看并填写。";
    });

    private async void ChooseButton_Click(object sender, RoutedEventArgs args) => await RunAsync(async token =>
    {
        var picker = new FileOpenPicker(context.Window.AppWindow.Id);
        picker.FileTypeFilter.Add(".apk");
        if (await picker.PickSingleFileAsync() is not { } selected) return;
        var info = await new ApkService().InspectAsync(selected.Path, token);
        token.ThrowIfCancellationRequested();
        var previous = ownedRequest;
        ownedRequest = null;
        input = selected.Path;
        FileLabel.Text = $"{Path.GetFileName(input)}\n{info.PackageName} · {info.VersionName} · {info.FileSize / 1048576d:0.0} MB";
        SourceLabel.Visibility = Visibility.Collapsed;
        previous?.Dispose();
    });

    private async void InstallButton_Click(object sender, RoutedEventArgs args) => await RunAsync(async token =>
    {
        var path = input ?? throw new InvalidOperationException("请先选择APK。");
        var endpoint = InstallationEndpoint();
        var active = EnsureInstaller();
        if (!MatchesConnection(active, endpoint, SelectedMode))
            throw new InvalidOperationException("所选目标尚未连接，请先确认目标后点击“连接并安装”。");
        await InstallAsync(active, path, token);
    });

    private async void ConnectInstallButton_Click(object sender, RoutedEventArgs args) => await RunAsync(async token =>
    {
        var path = input ?? throw new InvalidOperationException("请先选择APK。");
        var endpoint = InstallationEndpoint();
        var mode = SelectedMode;
        var active = EnsureInstaller();
        HostBox.Text = endpoint.Host;
        if (!MatchesConnection(active, endpoint, mode))
        {
            StatusLabel.Text = "正在连接：" + endpoint.Address + "，请在车机允许调试…";
            await active.ConnectAsync(endpoint, mode, token);
        }
        token.ThrowIfCancellationRequested();
        if (!MatchesConnection(active, endpoint, mode)) throw new IOException("设备连接已断开，请重新连接。");
        ConnectionLabel.Text = "已连接：" + endpoint.Address;
        await InstallAsync(active, path, token);
    });

    private async Task InstallAsync(AdbInstaller active, string path, CancellationToken token)
    {
        var currentOperation = cancellation;
        var progress = new Progress<AdbProgress>(value =>
        {
            if (!busy || token.IsCancellationRequested || !ReferenceEquals(cancellation, currentOperation)) return;
            OperationProgress.IsIndeterminate = value.Percent < 0;
            if (value.Percent >= 0) OperationProgress.Value = value.Percent;
            StatusLabel.Text = value.Message;
        });
        var result = await active.InstallAsync(path, CarPasswordBox.Password, InstallFlagBox.IsChecked == true, progress, token);
        CarPasswordBox.Password = "";
        token.ThrowIfCancellationRequested();
        StatusBar.Title = "安装成功";
        StatusBar.Message = $"{result.PackageName}\n设备：{result.DeviceAddress}";
        StatusBar.Severity = InfoBarSeverity.Success;
        StatusBar.IsOpen = true;
    }

    private void Target_Changed(object sender, TextChangedEventArgs args) { pairingSelected = false; if (IsLoaded) UpdateButtons(); }
    private void ModeBox_SelectionChanged(object sender, SelectionChangedEventArgs args)
    {
        if (CompatibilityOptions is null) return;
        CompatibilityOptions.Visibility = ModeBox.SelectedIndex == 1 ? Visibility.Visible : Visibility.Collapsed;
        PairingExpander.IsEnabled = ModeBox.SelectedIndex == 0;
        if (IsLoaded) UpdateButtons();
    }
    private void PortBox_ValueChanged(NumberBox sender, NumberBoxValueChangedEventArgs args) { pairingSelected = false; if (IsLoaded) UpdateButtons(); }
    private void CancelButton_Click(object sender, RoutedEventArgs args)
    {
        cancellation?.Cancel();
        StopButton.IsEnabled = false;
        StatusLabel.Text = "正在取消，请稍候…";
    }

    private void SetBusy(bool value)
    {
        busy = value;
        context.SetBusy(value);
        OperationProgress.Visibility = value ? Visibility.Visible : Visibility.Collapsed;
        OperationProgress.IsIndeterminate = true;
        StopButton.Visibility = value ? Visibility.Visible : Visibility.Collapsed;
        StopButton.IsEnabled = true;
        UpdateButtons();
    }

    private void UpdateButtons()
    {
        foreach (var control in new Control[] { WirelessButton, NetworkButton, ChooseButton, ConnectButton, PairButton,
                     HostBox, PortBox, ModeBox, PairCodeBox, PairPortBox, CarPasswordBox, InstallFlagBox, SubnetBox }) control.IsEnabled = !busy;
        DisconnectButton.IsEnabled = !busy && installer?.IsConnected == true;
        ConnectButton.IsEnabled = !busy && !pairingSelected;
        PairButton.IsEnabled = !busy && ModeBox.SelectedIndex == 0;
        DevicesList.IsEnabled = !busy;
        AdbEndpoint? selectedEndpoint = null;
        try { selectedEndpoint = InstallationEndpoint(); }
        catch (ArgumentException) { }
        var selectedMatches = selectedEndpoint is not null && MatchesConnection(installer, selectedEndpoint, SelectedMode);
        InstallButton.IsEnabled = !busy && !pairingSelected && input is not null && installer?.IsConnected == true && selectedMatches;
        ConnectInstallButton.IsEnabled = !busy && input is not null && selectedEndpoint is not null && !selectedMatches;
        TargetLabel.Text = selectedEndpoint is null ? "请确认设备IP、连接端口和连接方式；配对端口不能用于安装。"
            : $"本次安装目标：{selectedEndpoint.Address} · {(SelectedMode == AdbConnectionMode.L06Compatible ? "L06兼容协议" : "标准ADB")}。";
        ConnectionLabel.Text = installer?.IsConnected == true && installer.ConnectedEndpoint is { } connected
            ? "已连接：" + connected.Address : "尚未连接设备";
    }

    public async Task CancelAndWaitAsync()
    {
        cancellation?.Cancel();
        if (operation is { } task) { try { await task; } catch (Exception) { /* The active operation reports its own error. */ } }
        var request = ownedRequest;
        ownedRequest = null;
        input = null;
        request?.Dispose();
        if (installer is { } active) { installer = null; await active.DisposeAsync(); }
    }

}

public sealed record AdbDeviceRow(string Title, string Detail, AdbEndpoint? Endpoint, NetworkDevice? Device);
