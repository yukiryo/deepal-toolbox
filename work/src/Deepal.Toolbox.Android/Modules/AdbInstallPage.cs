using System.Net;
using Android.Content;
using Android.Net;
using Android.Net.Wifi;
using Android.Text;
using Android.Views;
using Android.Widget;
using Deepal.Toolbox.Core;
using Deepal.Toolbox.Core.Adb;
using Google.Android.Material.Button;
using Google.Android.Material.Card;
using Google.Android.Material.CheckBox;
using Google.Android.Material.Dialog;
using Google.Android.Material.ProgressIndicator;
using Google.Android.Material.RadioButton;
using Google.Android.Material.TextField;
using Google.Android.Material.TextView;

namespace Deepal.Toolbox.Android.Modules;

internal sealed class AdbInstallPage : IToolPage
{
    private static readonly BoundedInstallCalls InstallCalls = new();
    private readonly MainActivity activity;
    private readonly Context installContext;
    private readonly AdbInstaller installer;
    private readonly ApkService apkService = new();
    private readonly List<AdbEndpoint> wireless = [];
    private readonly List<NetworkDevice> networkDevices = [];
    private IReadOnlyList<NetworkSubnet> subnets = [];
    private (string Path, string Name)? input;
    private ApkInstallRequest? installRequest;
    private bool ownsInput = true;
    private string fileText = "尚未选择 APK";
    private string host = "", connectionPort = "5555", pairingHost = "", pairingPort = "";
    private string connectionName = "", password = "", activeSecret = "";
    private string statusText = "选择 APK，确认安装目标后开始安装。";
    private readonly ApkInstallChoice destination = new();
    private readonly CancellationTokenSource stateCancellation = new();
    private bool permissionPromptShown, updatingDestination, receivedInstallState;
    private AndroidX.AppCompat.App.AlertDialog? permissionDialog;
    private string? pairedHost, pairedGuid;
    private AdbServiceKind connectionKind = AdbServiceKind.Legacy;
    private AdbConnectionMode mode = AdbConnectionMode.Standard;
    private bool applyFlag = true, pairingSelected, showNetworkResults, disposed, settingTarget;
    private bool progressVisible, progressIndeterminate = true;
    private int progressValue, subnetIndex;
    private string operationName = "";
    private CancellationTokenSource? cancellation;
    private Task? runningTask;
    private Task? stateTask;
    private MaterialButton discover = null!, scan = null!, connect = null!, disconnect = null!, pair = null!;
    private MaterialButton choose = null!, install = null!, cancel = null!;
    private TextInputEditText hostInput = null!, connectionPortInput = null!, pairingHostInput = null!, pairingPortInput = null!, passwordInput = null!;
    private MaterialTextView fileInfo = null!, connectionInfo = null!, status = null!, resultsTitle = null!;
    private MaterialTextView addressHint = null!;
    private LinearProgressIndicator progress = null!;
    private LinearLayout wirelessRows = null!, networkRows = null!, l06Options = null!;
    private RadioGroup modePicker = null!;
    private Spinner subnetPicker = null!;
    private MaterialCheckBox flag = null!;
    private RadioGroup destinationPicker = null!;
    private MaterialRadioButton localDestination = null!, adbDestination = null!;
    private MaterialButton authorizeShizuku = null!;
    private MaterialTextView shizukuInfo = null!;
    private MaterialCardView targetCard = null!;
    private LinearLayout networkSection = null!;

    public View View { get; private set; } = null!;
    public bool IsBusy { get; private set; }

    public AdbInstallPage(MainActivity activity, ApkInstallRequest? request = null, ApkInfo? info = null)
    {
        this.activity = activity;
        installContext = activity.ApplicationContext!;
        var options = new AdbRuntimeOptions(
            Path.Combine(activity.ApplicationInfo!.NativeLibraryDir!, "libadb.so"),
            Path.Combine(activity.FilesDir!.AbsolutePath, "adb"), true);
        installer = new AdbInstaller(options, new AndroidAdbDiscovery(activity));
        try
        {
            if (request is not null)
            {
                if (info is null || !string.Equals(Path.GetFullPath(info.FilePath), Path.GetFullPath(request.FilePath), StringComparison.Ordinal))
                    throw new InvalidOperationException("安装包信息与修改结果不一致，请重新准备安装。");
                input = (request.FilePath, request.DisplayName);
                ownsInput = false;
                fileText = $"来自APK修改\n{request.DisplayName}\n{info.PackageName}\n版本 {info.VersionName} · {info.FileSize / 1048576d:0.0} MB";
                statusText = "修改后的 APK 已准备好。请确认安装目标，再点击安装。";
            }
            subnets = ReadSubnets();
            RefreshLayout();
            stateTask = PollInstallStateAsync(stateCancellation.Token);
        }
        catch
        {
            _ = installer.DisposeAsync();
            throw;
        }
    }

    internal void TakeInstallRequest(ApkInstallRequest request)
    {
        installRequest = request;
        ownsInput = true;
    }

    private async Task PollInstallStateAsync(CancellationToken token)
    {
        while (!token.IsCancellationRequested)
        {
            try
            {
                var state = await ReadInstallStateAsync(installContext, token);
                if (disposed || token.IsCancellationRequested) break;
                receivedInstallState = true;
                destination.Apply(state);
                UpdateControls();
                if (!IsBusy && !permissionPromptShown && state.Supported && state.Running && !state.Granted
                    && activity.HasWindowFocus && !activity.IsFinishing && !activity.IsDestroyed)
                    AskShizukuPermission();
            }
            catch (OperationCanceledException) { break; }
            catch (TimeoutException)
            {
                if (!disposed)
                {
                    receivedInstallState = true;
                    destination.Apply(ShizukuInstallState.Unknown with
                        { Error = "Shizuku 响应超时。请重新启动 Shizuku 后重新打开安装页。" });
                    UpdateControls();
                }
                break;
            }
            catch (Exception)
            {
                if (!disposed)
                {
                    receivedInstallState = true;
                    destination.Apply(ShizukuInstallState.Unknown with { Error = "暂时无法检查 Shizuku，请稍后重试。" });
                    UpdateControls();
                }
            }
            try { await Task.Delay(1000, token); }
            catch (OperationCanceledException) { break; }
        }
    }

    private static Task<ShizukuInstallState> ReadInstallStateAsync(Context context, CancellationToken token = default)
        => InstallCalls.ReadAsync(() => ApkInstallBridge.GetState(context), token);

    private static Task CancelInstallAsync(Context context, string operationId)
        => InstallCalls.CancelAsync(operationId, id => RawCancelInstallAsync(context, id));

    private static Task RawCancelInstallAsync(Context context, string operationId)
    {
        ApkInstallBridge.Cancel(context, operationId);
        return Task.CompletedTask;
    }

    private static Task<ShizukuInstallState> BeginInstallAsync(Context context, string path, CancellationToken token)
        => InstallCalls.BeginAsync(() => ApkInstallBridge.Begin(context, path),
            id => RawCancelInstallAsync(context, id), token);

    private static Task RequestInstallPermissionAsync(global::Android.App.Activity activity, CancellationToken token)
        => InstallCalls.RequestPermissionAsync(() =>
        {
            ApkInstallBridge.RequestPermission(activity);
            return Task.CompletedTask;
        }, token);

    private void AskShizukuPermission()
    {
        permissionPromptShown = true;
        permissionDialog = new MaterialAlertDialogBuilder(activity.UiContext).SetTitle("使用 Shizuku 安装？")!
            .SetMessage("授权后将默认把 APK 安装到本机，无需连接 ADB。授权后仍需选择 APK 并点击安装。")!
            .SetPositiveButton("授权 Shizuku", async (_, _) => await RequestShizukuAsync())!
            .SetNegativeButton("使用 ADB", (_, _) =>
            {
                if (disposed) return;
                destination.Select(ApkInstallDestination.Adb);
                UpdateControls();
            })!.Create();
        permissionDialog.Show();
        activity.FitDialogWindow(permissionDialog);
    }

    private async Task RequestShizukuAsync()
    {
        permissionPromptShown = true;
        await RunAsync("请求 Shizuku 授权", async token =>
        {
            var state = await ReadInstallStateAsync(installContext, token);
            receivedInstallState = true;
            destination.Apply(state);
            if (!state.Running)
                throw new InvalidOperationException(state.Installed ? "请先在 Shizuku 中启动服务，再返回本页。" : "请先安装并启动官方 Shizuku，再返回本页。");
            if (!state.Supported) throw new InvalidOperationException(state.Error ?? "请更新到 Shizuku v13 或更高版本并重新启动服务。");
            token.ThrowIfCancellationRequested();
            destination.Select(ApkInstallDestination.Local);
            if (!state.Granted) await RequestInstallPermissionAsync(activity, token);
            statusText = state.Granted ? "Shizuku 已授权。选择 APK 后点击“安装到本机”。" : "请在 Shizuku 授权窗口中选择允许。";
        });
    }

    private string DescribeShizuku()
    {
        var state = destination.State;
        if (!receivedInstallState) return "正在检查 Shizuku 权限…";
        if (!string.IsNullOrWhiteSpace(state.Error) && !state.Ready && !state.Busy) return state.Error;
        if (!state.Installed && !state.Running) return "未检测到 Shizuku。可安装并启动它，或继续使用 ADB。";
        if (!state.Running) return "Shizuku 服务未启动。启动后返回本页即可重新检查。";
        if (!state.Supported) return "Shizuku 版本暂不支持本机安装，请更新到 v13 或更高版本。";
        if (!state.Granted) return "Shizuku 未授权。授权后可直接安装到本机，也可继续使用 ADB。";
        return state.Busy ? state.Status ?? "正在处理本机安装。" : "Shizuku 已授权。本机安装无需填写 IP 和端口。";
    }

    public void RefreshLayout()
    {
        var column = activity.Column();
        column.AddView(activity.Text("安装 APK", Resource.Style.TextAppearance_Material3_HeadlineMedium));
        activity.AddSpace(column, 8);
        column.AddView(activity.Text("使用 Shizuku 安装到本机，或通过 ADB 安装到其他设备。", Resource.Style.TextAppearance_Material3_BodyLarge));
        activity.AddSpace(column, 20);
        var destinationContent = activity.Column(20);
        destinationContent.AddView(activity.Text("安装到", Resource.Style.TextAppearance_Material3_TitleLarge));
        destinationPicker = new RadioGroup(activity.UiContext)
            { Orientation = activity.WideLayout ? Orientation.Horizontal : Orientation.Vertical };
        localDestination = new MaterialRadioButton(activity.UiContext)
            { Text = "本机（Shizuku）", Id = global::Android.Views.View.GenerateViewId() };
        adbDestination = new MaterialRadioButton(activity.UiContext)
            { Text = "其他设备（ADB）", Id = global::Android.Views.View.GenerateViewId() };
        localDestination.SetMinimumHeight(activity.Dp(56));
        adbDestination.SetMinimumHeight(activity.Dp(56));
        destinationPicker.AddView(localDestination);
        destinationPicker.AddView(adbDestination);
        destinationPicker.Check(destination.Destination == ApkInstallDestination.Local ? localDestination.Id : adbDestination.Id);
        destinationPicker.CheckedChange += (_, args) =>
        {
            if (updatingDestination || IsBusy || disposed) return;
            destination.Select(args.CheckedId == localDestination.Id ? ApkInstallDestination.Local : ApkInstallDestination.Adb);
            statusText = destination.Destination == ApkInstallDestination.Local
                ? "安装目标：本机。选择 APK 后点击“安装到本机”。"
                : "安装目标：ADB 设备。请确认设备地址和连接端口。";
            UpdateControls();
        };
        destinationContent.AddView(destinationPicker);
        shizukuInfo = activity.Text("正在检查 Shizuku 权限…", Resource.Style.TextAppearance_Material3_BodyLarge);
        shizukuInfo.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        destinationContent.AddView(shizukuInfo);
        activity.AddSpace(destinationContent, 8);
        authorizeShizuku = Button("授权 Shizuku", RequestShizukuAsync, true);
        destinationContent.AddView(authorizeShizuku, new LinearLayout.LayoutParams(-1, -2));
        var destinationCard = new MaterialCardView(activity.UiContext);
        destinationCard.AddView(destinationContent);
        column.AddView(destinationCard, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(column, 20);
        var panels = new LinearLayout(activity.UiContext)
            { Orientation = activity.WideLayout ? Orientation.Horizontal : Orientation.Vertical };
        var target = activity.Column(20);
        target.AddView(activity.Text("连接设备", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(target, 12);
        var searchButtons = new LinearLayout(activity.UiContext) { Orientation = Orientation.Horizontal };
        discover = Button("无线调试", async () => await DiscoverAsync(), true);
        scan = Button("局域网设备", async () => await ScanNetworkAsync(), true);
        searchButtons.AddView(discover, new LinearLayout.LayoutParams(0, -2, 1) { MarginEnd = activity.Dp(8) });
        searchButtons.AddView(scan, new LinearLayout.LayoutParams(0, -2, 1));
        target.AddView(searchButtons);
        activity.AddSpace(target, 12);
        hostInput = AddInput(target, "设备 IP（IPv4 / IPv6）", host, InputTypes.ClassText | InputTypes.TextVariationUri | InputTypes.TextFlagNoSuggestions, text =>
        {
            if (settingTarget) return;
            host = text.Trim(); connectionKind = AdbServiceKind.Legacy; connectionName = ""; pairingSelected = false; UpdateControls();
        });
        connectionPortInput = AddInput(target, "连接端口", connectionPort, InputTypes.ClassNumber, text =>
        {
            if (settingTarget) return;
            connectionPort = text.Trim(); connectionKind = AdbServiceKind.Legacy; connectionName = ""; pairingSelected = false; UpdateControls();
        });
        addressHint = activity.Text(AddressHint(), Resource.Style.TextAppearance_Material3_BodyMedium);
        target.AddView(addressHint);
        hostInput.FocusChange += (_, args) => { if (args.HasFocus && !IsBusy) { pairingSelected = false; UpdateControls(); } };
        connectionPortInput.FocusChange += (_, args) => { if (args.HasFocus && !IsBusy) { pairingSelected = false; UpdateControls(); } };
        modePicker = new RadioGroup(activity.UiContext) { Orientation = activity.WideLayout ? Orientation.Horizontal : Orientation.Vertical };
        var standard = new MaterialRadioButton(activity.UiContext) { Text = "标准 ADB", Id = global::Android.Views.View.GenerateViewId() };
        var compatible = new MaterialRadioButton(activity.UiContext) { Text = "L06 兼容", Id = global::Android.Views.View.GenerateViewId() };
        standard.SetMinimumHeight(activity.Dp(52)); compatible.SetMinimumHeight(activity.Dp(52));
        modePicker.AddView(standard); modePicker.AddView(compatible);
        modePicker.Check(mode == AdbConnectionMode.Standard ? standard.Id : compatible.Id);
        modePicker.CheckedChange += (_, args) =>
        {
            mode = args.CheckedId == compatible.Id ? AdbConnectionMode.L06Compatible : AdbConnectionMode.Standard;
            if (mode == AdbConnectionMode.Standard) { password = ""; passwordInput.Text = ""; }
            UpdateControls();
        };
        target.AddView(modePicker);
        var connectionButtons = new LinearLayout(activity.UiContext) { Orientation = Orientation.Horizontal };
        connect = Button("连接设备", async () => await ConnectAsync());
        disconnect = Button("断开", async () => await RunAsync("断开连接", async _ =>
        { await installer.DisconnectAsync(); statusText = "连接已断开。"; }), true);
        connectionButtons.AddView(connect, new LinearLayout.LayoutParams(0, -2, 1) { MarginEnd = activity.Dp(8) });
        connectionButtons.AddView(disconnect, new LinearLayout.LayoutParams(-2, -2));
        target.AddView(connectionButtons);
        activity.AddSpace(target, 12);
        connectionInfo = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        connectionInfo.SetTextIsSelectable(true);
        target.AddView(connectionInfo);
        activity.AddSpace(target, 20);
        target.AddView(activity.Text("首次无线配对", Resource.Style.TextAppearance_Material3_TitleMedium));
        activity.AddSpace(target, 6);
        target.AddView(activity.Text("标准 ADB 首次无线连接时，在设备上打开“使用配对码配对设备”。配对端口与连接端口不同。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        activity.AddSpace(target, 8);
        pairingHostInput = AddInput(target, "配对设备 IP（IPv4 / IPv6）", pairingHost, InputTypes.ClassText | InputTypes.TextVariationUri | InputTypes.TextFlagNoSuggestions, text =>
        { if (!settingTarget) { pairingHost = text.Trim(); pairingSelected = true; UpdateControls(); } });
        pairingPortInput = AddInput(target, "配对端口", pairingPort, InputTypes.ClassNumber, text =>
        { if (!settingTarget) { pairingPort = text.Trim(); pairingSelected = true; UpdateControls(); } });
        pair = Button("输入配对码", () => { ShowPairingDialog(); return Task.CompletedTask; }, true);
        target.AddView(pair, new LinearLayout.LayoutParams(-1, -2));
        targetCard = AddPanel(panels, target, true);

        var package = activity.Column(20);
        package.AddView(activity.Text("安装 APK", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(package, 12);
        choose = Button(input is null ? "选择 APK" : "更换 APK", async () => await ChooseAsync(), true);
        package.AddView(choose, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(package, 12);
        fileInfo = activity.Text(fileText, Resource.Style.TextAppearance_Material3_BodyLarge);
        fileInfo.SetTextIsSelectable(true);
        package.AddView(fileInfo);
        l06Options = activity.Column(0);
        activity.AddSpace(l06Options, 12);
        passwordInput = AddInput(l06Options, "L06 密码（可选，仅本次使用）", password,
            InputTypes.ClassText | InputTypes.TextVariationPassword, text => password = text);
        flag = new MaterialCheckBox(activity.UiContext) { Text = "写入 L06 安装标记", Checked = applyFlag };
        flag.SetMinimumHeight(activity.Dp(56));
        flag.CheckedChange += (_, args) => applyFlag = args.IsChecked;
        l06Options.AddView(flag);
        l06Options.AddView(activity.Text("启用后会先执行 setprop vecentek.model 1，再安装应用。标准 ADB 不使用此标记。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        package.AddView(l06Options);
        activity.AddSpace(package, 16);
        install = Button("安装到本机", async () =>
        {
            if (destination.Destination == ApkInstallDestination.Local) await InstallLocalAsync();
            else await InstallAsync(connectFirst: !TargetMatchesConnection());
        });
        package.AddView(install, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(package, 14);
        status = activity.Text(statusText, Resource.Style.TextAppearance_Material3_BodyLarge);
        status.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        package.AddView(status);
        activity.AddSpace(package, 12);
        progress = new LinearProgressIndicator(activity.UiContext) { Max = 100 };
        package.AddView(progress, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(package, 10);
        cancel = Button("取消操作", () => { Cancel(); return Task.CompletedTask; }, true);
        package.AddView(cancel, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(package, 8);
        package.AddView(activity.Text("取消会停止工具箱等待；设备若已开始安装，可能仍会继续。请在设备上确认最终结果。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        AddPanel(panels, package, false);
        column.AddView(panels, new LinearLayout.LayoutParams(-1, -2));

        networkSection = activity.Column(0);
        activity.AddSpace(networkSection, 24);
        resultsTitle = activity.Text("", Resource.Style.TextAppearance_Material3_TitleLarge);
        networkSection.AddView(resultsTitle);
        activity.AddSpace(networkSection, 8);
        networkSection.AddView(activity.Text("搜索结果需要手动选择。在线不等于已开启 ADB；未发现调试服务也可能是网络阻止了自动发现。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        subnetPicker = new Spinner(activity.UiContext);
        subnetPicker.SetMinimumHeight(activity.Dp(56));
        BindSubnets();
        subnetPicker.ItemSelected += (_, args) => { if (!IsBusy) subnetIndex = args.Position; };
        networkSection.AddView(subnetPicker, new LinearLayout.LayoutParams(-1, -2));
        wirelessRows = activity.Column(0);
        networkRows = activity.Column(0);
        networkSection.AddView(wirelessRows, new LinearLayout.LayoutParams(-1, -2));
        networkSection.AddView(networkRows, new LinearLayout.LayoutParams(-1, -2));
        column.AddView(networkSection, new LinearLayout.LayoutParams(-1, -2));
        RenderWireless();
        RenderNetwork();
        View = activity.Scroll(column);
        UpdateControls();
    }

    private MaterialCardView AddPanel(LinearLayout panels, LinearLayout child, bool first)
    {
        var card = new MaterialCardView(activity.UiContext);
        card.AddView(child);
        panels.AddView(card, activity.WideLayout
            ? new LinearLayout.LayoutParams(0, -2, 1) { MarginEnd = first ? activity.Dp(16) : 0 }
            : new LinearLayout.LayoutParams(-1, -2) { BottomMargin = first ? activity.Dp(16) : 0 });
        return card;
    }

    private MaterialButton Button(string text, Func<Task> action, bool outlined = false)
    {
        var button = outlined
            ? new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle) { Text = text }
            : new MaterialButton(activity.UiContext) { Text = text };
        button.SetMinimumHeight(activity.Dp(56));
        button.Click += async (_, _) => { if (!disposed) await action(); };
        return button;
    }

    private TextInputEditText AddInput(LinearLayout column, string hint, string value, InputTypes type, Action<string> changed)
    {
        var box = new TextInputLayout(activity.UiContext) { Hint = hint };
        var edit = new TextInputEditText(activity.UiContext) { InputType = type, Text = value };
        edit.SetSingleLine(true);
        edit.SetMinimumHeight(activity.Dp(56));
        edit.TextChanged += (_, _) => changed(edit.Text ?? "");
        box.AddView(edit, new LinearLayout.LayoutParams(-1, -2));
        column.AddView(box, new LinearLayout.LayoutParams(-1, -2) { BottomMargin = activity.Dp(8) });
        return edit;
    }

    private async Task DiscoverAsync() => await RunAsync("无线调试搜索", async token =>
    {
        showNetworkResults = false;
        wireless.Clear(); RenderWireless(); UpdateControls();
        wireless.AddRange(await installer.DiscoverAsync(token));
        RenderWireless();
        statusText = wireless.Count == 0
            ? "没有发现无线调试服务。请打开设备的无线调试，或手动填写IP和端口。"
            : $"发现 {wireless.Count} 个调试服务，请选择要连接或配对的设备。";
    });

    private async Task ScanNetworkAsync()
    {
        var previous = subnets.ElementAtOrDefault(subnetIndex);
        subnets = ReadSubnets();
        var matching = previous is null ? -1 : subnets.ToList().FindIndex(item => SameHost(item.Address, previous.Address)
            && item.PrefixLength == previous.PrefixLength && item.InterfaceIndex == previous.InterfaceIndex);
        if (matching < 0 && previous is { InterfaceIndex: > 0 })
            matching = subnets.ToList().FindIndex(item => item.InterfaceIndex == previous.InterfaceIndex && item.IsIpv6 == previous.IsIpv6);
        subnetIndex = Math.Max(0, matching);
        BindSubnets();
        if (subnets.Count == 0) { activity.ShowError("当前没有可搜索的局域网，请连接Wi-Fi或有线网络后重试。"); return; }
        if ((previous is not null && matching < 0) || (!showNetworkResults && subnets.Count > 1))
        {
            showNetworkResults = true;
            statusText = previous is not null && matching < 0 ? "之前选择的网络已变化，请重新选择当前网络后搜索。"
                : "当前有多个网络地址，请在搜索结果上方选择网络，再点击“局域网设备”搜索。";
            UpdateControls();
            return;
        }
        var subnet = subnets[subnetIndex];
        await RunAsync("局域网设备搜索", async token =>
        {
            showNetworkResults = true;
            networkDevices.Clear();
            wireless.Clear();
            RenderWireless(); RenderNetwork(); UpdateControls();
            var discoveryFailed = false;
            string? ipv6Notice = null;
            NetworkSearchProgress? ipv4Progress = null, ipv6Progress = null;
            var devices = new Progress<NetworkDevice>(device =>
            {
                if (!disposed) MergeNetworkDevice(device);
            });
            void ReportSearchProgress(bool isIpv6, NetworkSearchProgress value)
            {
                if (disposed) return;
                if (isIpv6) ipv6Progress = value; else ipv4Progress = value;
                var total = (ipv4Progress?.Total ?? 0) + (ipv6Progress?.Total ?? 0);
                var count = (ipv4Progress?.Checked ?? 0) + (ipv6Progress?.Checked ?? 0);
                progressIndeterminate = total == 0;
                progressValue = total == 0 ? 0 : Math.Clamp((int)(100L * count / total), 0, 100);
                var parts = new List<string>();
                if (ipv4Progress is not null) parts.Add($"IPv4 已检查 {ipv4Progress.Checked}/{ipv4Progress.Total}");
                if (ipv6Progress is not null) parts.Add($"IPv6 已确认 {ipv6Progress.Checked}/{ipv6Progress.Total}");
                statusText = string.Join("；", parts) + $"，发现 {networkDevices.Count} 个在线地址。";
                UpdateControls();
            }
            async Task RefreshServicesAsync()
            {
                try
                {
                    var endpoints = await installer.DiscoverAsync(token);
                    wireless.AddRange(endpoints);
                    RenderWireless(); RenderNetwork(); UpdateControls();
                }
                catch (OperationCanceledException) when (token.IsCancellationRequested) { throw; }
                catch (Exception) { discoveryFailed = true; }
            }
            async Task DiscoverIpv6Async(Task servicesReady)
            {
                await servicesReady;
                token.ThrowIfCancellationRequested();
                var currentServices = wireless.ToArray();
                WifiManager.MulticastLock? multicast = null;
                var search = new Ipv6DeviceSearch();
                try
                {
                    var wifi = activity.ApplicationContext!.GetSystemService(Context.WifiService) as WifiManager;
                    multicast = wifi?.CreateMulticastLock("deepal-ipv6-device-search");
                    multicast?.SetReferenceCounted(false);
                    multicast?.Acquire();
                    var found = await search.SearchAsync(subnet, currentServices, devices,
                        new Progress<NetworkSearchProgress>(value => ReportSearchProgress(true, value)), token);
                    foreach (var device in found) if (!disposed) MergeNetworkDevice(device);
                    ipv6Notice = search.LastNotice;
                }
                catch (OperationCanceledException) when (token.IsCancellationRequested) { throw; }
                catch (Exception) { ipv6Notice = "IPv6设备发现未能完成，已保留其它在线地址结果。"; }
                finally
                {
                    if (multicast?.IsHeld == true) multicast.Release();
                    multicast?.Dispose();
                }
            }
            var serviceRefresh = RefreshServicesAsync();
            await Task.WhenAll(
                subnet.IsIpv6 ? Task.CompletedTask : NetworkDeviceSearch.ScanAsync(subnet, devices,
                    new Progress<NetworkSearchProgress>(value => ReportSearchProgress(false, value)), token),
                serviceRefresh, DiscoverIpv6Async(serviceRefresh));
            RenderNetwork();
            statusText = $"搜索完成，发现 {networkDevices.Count} 个在线地址。请选择目标；已发现的调试服务可直接选择对应端口。" +
                (discoveryFailed ? "\n无线调试服务搜索未能完成，已保留在线设备结果，也可以手动填写连接端口。" : "") +
                (string.IsNullOrWhiteSpace(ipv6Notice) ? "" : "\n" + ipv6Notice);
        });
    }

    private async Task ConnectAsync()
    {
        if (pairingSelected) return;
        var endpoint = ConnectionEndpoint();
        if (endpoint is null) { activity.ShowError("请填写正确的设备IP和连接端口。"); return; }
        var requestedMode = mode;
        await RunAsync("连接设备", async token =>
        {
            await installer.ConnectAsync(endpoint, requestedMode, token);
            statusText = input is null ? $"已连接 {endpoint.Address}。请选择 APK 后开始安装。"
                : $"已连接 {endpoint.Address}。确认安装包后点击安装。";
        });
    }

    private void ShowPairingDialog()
    {
        var endpoint = PairingEndpoint();
        if (IsBusy || endpoint is null || mode != AdbConnectionMode.Standard) return;
        var column = activity.Column(20);
        column.AddView(activity.Text($"配对设备 {endpoint.Address}\n请保留设备上的配对码窗口。", Resource.Style.TextAppearance_Material3_BodyLarge));
        var code = AddInput(column, "6位配对码", "", InputTypes.ClassNumber, _ => { });
        var dialog = new MaterialAlertDialogBuilder(activity.UiContext).SetTitle("无线调试配对")!
            .SetView(column)!.SetNegativeButton("取消", (_, _) => { code.Text = ""; })!
            .SetPositiveButton("配对", async (_, _) =>
            {
                var value = code.Text?.Trim() ?? "";
                code.Text = "";
                await RunAsync("无线调试配对", async token =>
                {
                    activeSecret = value;
                    var result = await installer.PairAsync(endpoint, value, token);
                    pairedHost = endpoint.Host; pairedGuid = result.DeviceGuid;
                    wireless.Clear();
                    showNetworkResults = false;
                    try { wireless.AddRange(await installer.DiscoverAsync(token)); }
                    catch (OperationCanceledException) when (token.IsCancellationRequested)
                    {
                        statusText = "配对已完成，已取消连接端口搜索。请手动选择或填写这台设备的连接端口。";
                        RenderWireless();
                        return;
                    }
                    catch (Exception)
                    {
                        statusText = "配对已完成，但自动搜索未能完成。请刷新，或手动填写这台设备显示的连接端口。";
                        RenderWireless();
                        return;
                    }
                    RenderWireless();
                    var matches = wireless.Count(IsPairedConnection);
                    statusText = matches > 0
                        ? "配对成功。请选择标注“刚配对设备”的连接端口，再连接设备。"
                        : "配对成功，尚未找到可确认属于这台设备的连接端口。请刷新，或手动填写该设备显示的连接端口。";
                });
            })!.Create();
        dialog.Show();
        activity.FitDialogWindow(dialog);
    }

    private async Task ChooseAsync() => await RunAsync("读取APK", async token =>
    {
        var selected = await activity.ChooseApkAsync(token);
        if (selected is null) { statusText = "已取消选择，当前安装包保持不变。"; return; }
        var accepted = false;
        try
        {
            var info = await apkService.InspectAsync(selected.Value.Path, token);
            token.ThrowIfCancellationRequested();
            var old = input;
            var oldRequest = installRequest;
            var oldOwned = ownsInput;
            input = selected;
            installRequest = null;
            ownsInput = true;
            fileText = $"{selected.Value.Name}\n{info.PackageName}\n版本 {info.VersionName} · {info.FileSize / 1048576d:0.0} MB";
            accepted = true;
            if (oldRequest is not null) oldRequest.Dispose();
            else if (oldOwned && old is not null) DeleteInput(old.Value.Path);
            statusText = destination.Destination == ApkInstallDestination.Local ? "安装包已准备好。确认后点击“安装到本机”。"
                : TargetMatchesConnection() ? "安装包已准备好，请确认目标设备后点击安装。"
                : "安装包已准备好。请确认目标设备地址和连接端口，再点击“连接并安装”。";
        }
        finally { if (!accepted) DeleteInput(selected.Value.Path); }
    });

    private async Task InstallLocalAsync()
    {
        if (IsBusy || disposed || input is null || destination.Destination != ApkInstallDestination.Local) return;
        destination.Select(ApkInstallDestination.Local);
        var path = input.Value.Path;
        await RunAsync("本机安装", async token =>
        {
            var info = await apkService.InspectAsync(path, token);
            var state = await ReadInstallStateAsync(installContext, token);
            destination.Apply(state);
            if (!state.Ready) throw new InvalidOperationException(DescribeShizuku());
            if (state.Busy) throw new InvalidOperationException("上一项本机安装尚未结束，请等待完成后重试。");
            token.ThrowIfCancellationRequested();
            if (disposed || input?.Path != path || destination.Destination != ApkInstallDestination.Local)
                throw new InvalidOperationException("安装目标或 APK 已改变，请重新确认。");
            state = await BeginInstallAsync(installContext, path, token);
            destination.Apply(state);
            if (!state.Accepted || string.IsNullOrWhiteSpace(state.OperationId))
                throw new InvalidOperationException(state.Error ?? state.Status ?? "未能开始本机安装，请重试。");
            var result = await LocalInstallOperation.WaitAsync(state.OperationId, state,
                () => ReadInstallStateAsync(installContext),
                operationId => CancelInstallAsync(installContext, operationId), next =>
                {
                    destination.Apply(next);
                    if (disposed) return;
                    statusText = next.Status ?? "正在安装到本机…";
                    UpdateControls();
                }, token);
            if (!result.Succeeded)
            {
                var reason = string.IsNullOrWhiteSpace(result.Error) ? result.Status ?? "系统没有确认安装成功，请检查后重试。" : result.Error;
                var output = result.Output ?? "";
                if (output.Contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", StringComparison.Ordinal))
                    reason = "安装包与已安装版本的签名不一致，无法覆盖安装。请先备份数据，再自行决定是否卸载旧版。";
                else if (output.Contains("INSTALL_FAILED_VERSION_DOWNGRADE", StringComparison.Ordinal))
                    reason = "安装包版本低于已安装版本，无法覆盖安装。请选择较新版本。";
                if (!string.IsNullOrWhiteSpace(output)) reason += "\n\n系统返回：\n" + output[Math.Max(0, output.Length - 2000)..];
                throw new InvalidOperationException(reason);
            }
            statusText = $"本机已确认安装成功。\n{info.PackageName}";
        });
    }

    private async Task InstallAsync(bool connectFirst = false)
    {
        if (IsBusy || disposed || input is null || pairingSelected || destination.Destination != ApkInstallDestination.Adb) return;
        destination.Select(ApkInstallDestination.Adb);
        var endpoint = ConnectionEndpoint();
        if (endpoint is null) return;
        var requestedMode = mode;
        if (!connectFirst && !ConnectionMatches(endpoint, requestedMode)) return;
        var path = input.Value.Path;
        var selectedPassword = requestedMode == AdbConnectionMode.L06Compatible ? password : null;
        var selectedFlag = requestedMode == AdbConnectionMode.L06Compatible && applyFlag;
        await RunAsync(connectFirst ? "连接并安装" : "安装APK", async token =>
        {
            activeSecret = selectedPassword ?? "";
            try
            {
                if (connectFirst) await installer.ConnectAsync(endpoint, requestedMode, token);
                token.ThrowIfCancellationRequested();
                if (disposed || input is null || !string.Equals(input.Value.Path, path, StringComparison.Ordinal)
                    || destination.Destination != ApkInstallDestination.Adb || mode != requestedMode
                    || !TargetMatchesConnection() || !ConnectionMatches(endpoint, requestedMode))
                    throw new InvalidOperationException("安装包或目标设备已改变，请重新确认后安装。");
                var reporting = new Progress<AdbProgress>(value =>
                {
                    if (disposed || token.IsCancellationRequested || cancellation?.Token != token) return;
                    statusText = value.Message;
                    progressIndeterminate = value.Percent < 0;
                    progressValue = Math.Clamp(value.Percent, 0, 100);
                    UpdateControls();
                });
                var result = await installer.InstallAsync(path, selectedPassword, selectedFlag, reporting, token);
                token.ThrowIfCancellationRequested();
                if (disposed) return;
                statusText = $"设备已确认安装成功。\n{result.PackageName}\n设备：{result.DeviceAddress}";
            }
            finally { password = ""; if (!disposed) passwordInput.Text = ""; }
        });
    }

    private async Task RunAsync(string name, Func<CancellationToken, Task> action)
    {
        if (IsBusy || disposed) return;
        IsBusy = true; operationName = name;
        progressVisible = true; progressIndeterminate = true; progressValue = 0;
        statusText = name + "中…";
        var source = cancellation = new CancellationTokenSource();
        UpdateControls();
        try
        {
            runningTask = action(source.Token);
            await runningTask;
        }
        catch (OperationCanceledException)
        {
            statusText = name is "安装APK" or "连接并安装" or "本机安装" ? "已取消等待。设备若已开始安装，可能仍会继续，请在设备上确认结果。" : "已取消" + name + "。";
        }
        catch (Exception exception)
        {
            statusText = name + "未完成。";
            var message = string.IsNullOrEmpty(activeSecret) ? exception.Message : exception.Message.Replace(activeSecret, "******", StringComparison.Ordinal);
            if (exception is TimeoutException && name == "本机安装")
                message = "等待 Shizuku 安装超时，结果未确认。系统可能已完成安装，请先在应用列表确认，再重启 Shizuku 或重新打开工具箱。";
            else if (exception is TimeoutException && name == "请求 Shizuku 授权")
                message = "Shizuku 响应超时。请重新启动 Shizuku 后重新打开安装页。";
            if (name == "本机安装") statusText += "\n" + message;
            if (!disposed && !activity.IsDestroyed) activity.ShowError(message);
        }
        finally
        {
            activeSecret = "";
            runningTask = null; cancellation = null; source.Dispose();
            IsBusy = false; progressVisible = false;
            if (!disposed) UpdateControls();
            if (activity.IsFinishing || activity.IsDestroyed) Dispose();
        }
    }

    private void RenderWireless()
    {
        wirelessRows.RemoveAllViews();
        if (wireless.Count == 0)
            wirelessRows.AddView(activity.Text("尚无调试服务。点击“无线调试”开始搜索。", Resource.Style.TextAppearance_Material3_BodyLarge));
        foreach (var endpoint in wireless)
        {
            var suffix = IsPairedConnection(endpoint) ? " · 刚配对设备" : "";
            var row = Button(endpoint.DisplayName + "\n" + endpoint.KindLabel + suffix, () =>
            {
                SelectEndpoint(endpoint);
                return Task.CompletedTask;
            }, true);
            row.SetMinimumHeight(activity.Dp(72));
            wirelessRows.AddView(row, new LinearLayout.LayoutParams(-1, -2) { BottomMargin = activity.Dp(6) });
        }
    }

    private bool IsPairedConnection(AdbEndpoint endpoint)
    {
        if (endpoint.Kind != AdbServiceKind.TlsConnect || pairedHost is null || !SameHost(endpoint.Host, pairedHost)) return false;
        if (string.IsNullOrWhiteSpace(pairedGuid)) return true;
        var name = endpoint.Name;
        return name.Equals(pairedGuid, StringComparison.OrdinalIgnoreCase)
            || name.StartsWith(pairedGuid + "-", StringComparison.OrdinalIgnoreCase)
            || name.Equals("adb-" + pairedGuid, StringComparison.OrdinalIgnoreCase)
            || name.StartsWith("adb-" + pairedGuid + "-", StringComparison.OrdinalIgnoreCase);
    }

    private void RenderNetwork()
    {
        networkRows.RemoveAllViews();
        if (networkDevices.Count == 0)
            networkRows.AddView(activity.Text("尚无在线设备。请选择当前网段，再搜索局域网设备。", Resource.Style.TextAppearance_Material3_BodyLarge));
        foreach (var device in networkDevices) AddNetworkRow(device);
    }

    private void MergeNetworkDevice(NetworkDevice device)
    {
        if (!AdbIpAddress.TryNormalize(device.Address, out var address)) return;
        device = device with { Address = address };
        var index = networkDevices.FindIndex(item => SameHost(item.Address, address));
        if (index >= 0)
        {
            var current = networkDevices[index];
            var merged = current with
            {
                Name = string.IsNullOrWhiteSpace(current.Name) ? device.Name : current.Name,
                OpenPorts = current.OpenPorts.Concat(device.OpenPorts).Distinct().OrderBy(port => port).ToArray()
            };
            if (merged.Name == current.Name && merged.OpenPorts.SequenceEqual(current.OpenPorts)) return;
            networkDevices[index] = merged;
            RenderNetwork();
        }
        else
        {
            networkDevices.Add(device);
            AddNetworkRow(device);
        }
        UpdateControls();
    }

    private void AddNetworkRow(NetworkDevice device)
    {
        if (networkDevices.Count == 1) networkRows.RemoveAllViews();
        var services = wireless.Where(endpoint => SameHost(endpoint.Host, device.Address)).ToArray();
        var serviceName = services.Select(endpoint => endpoint.Name).FirstOrDefault(name => !string.IsNullOrWhiteSpace(name));
        var label = string.IsNullOrWhiteSpace(device.Name) && serviceName is not null ? $"{serviceName} · {device.Address}" : device.DisplayName;
        var serviceText = services.Length == 0 ? "在线 · 未发现调试服务"
            : "在线 · " + string.Join(" · ", services.Select(endpoint => $"{endpoint.KindLabel} {endpoint.Port}"));
        var row = Button(label + "\n" + serviceText, () =>
        {
            if (IsBusy) return Task.CompletedTask;
            if (services.Length == 1) SelectEndpoint(services[0]);
            else if (services.Length > 1)
            {
                var choices = services.Select(endpoint => $"{endpoint.KindLabel} · {endpoint.Address}")
                    .Append("手动填写连接端口").ToArray();
                var dialog = new MaterialAlertDialogBuilder(activity.UiContext).SetTitle(device.Address)!
                    .SetItems(choices, (_, args) =>
                    {
                        if (args.Which < services.Length) SelectEndpoint(services[args.Which]);
                        else SelectManualHost(device);
                    })!.SetNegativeButton("取消", (_, _) => { })!.Create();
                dialog.Show();
                activity.FitDialogWindow(dialog);
            }
            else SelectManualHost(device);
            return Task.CompletedTask;
        }, true);
        row.SetMinimumHeight(activity.Dp(72));
        networkRows.AddView(row, new LinearLayout.LayoutParams(-1, -2) { BottomMargin = activity.Dp(6) });
    }

    private void SelectEndpoint(AdbEndpoint endpoint)
    {
        if (IsBusy || disposed) return;
        settingTarget = true;
        try
        {
            if (endpoint.Kind == AdbServiceKind.Pairing)
            {
                pairingSelected = true;
                mode = AdbConnectionMode.Standard;
                modePicker.Check(modePicker.GetChildAt(0)!.Id);
                pairingHost = endpoint.Host; pairingPort = endpoint.Port.ToString();
                pairingHostInput.Text = pairingHost; pairingPortInput.Text = pairingPort;
                statusText = "已选择配对端口，已切换到标准 ADB。点击“输入配对码”，配对后再选择连接端口。";
            }
            else
            {
                pairingSelected = false;
                host = endpoint.Host; connectionPort = endpoint.Port.ToString();
                connectionKind = endpoint.Kind; connectionName = endpoint.Name;
                hostInput.Text = host; connectionPortInput.Text = connectionPort;
                statusText = input is null ? $"已选择 {endpoint.Address}，请点击“连接设备”。"
                    : $"已选择 {endpoint.Address}。确认安装包后，点击“连接并安装”。";
            }
        }
        finally { settingTarget = false; }
        UpdateControls();
    }

    private void SelectManualHost(NetworkDevice device)
    {
        if (IsBusy || disposed) return;
        settingTarget = true;
        try
        {
            host = device.Address; connectionKind = AdbServiceKind.Legacy; connectionName = device.Name; pairingSelected = false;
            hostInput.Text = host;
        }
        finally { settingTarget = false; }
        statusText = input is null ? $"已选择 {device.Address}。请填写该设备的 ADB 连接端口，再连接。"
            : $"已选择 {device.Address}。请填写该设备的 ADB 连接端口，再点击“连接并安装”。";
        UpdateControls();
    }

    private AdbEndpoint? ConnectionEndpoint() => MakeEndpoint(host, connectionPort, connectionKind, connectionName);
    private AdbEndpoint? PairingEndpoint() => MakeEndpoint(pairingHost, pairingPort, AdbServiceKind.Pairing, "");
    private static AdbEndpoint? MakeEndpoint(string host, string port, AdbServiceKind kind, string name)
        => AdbIpAddress.TryNormalize(host, out var address) && int.TryParse(port, out var number) && number is > 0 and <= 65535
            ? new AdbEndpoint(address, number, kind, name) : null;
    private static bool SameHost(string left, string right) => AdbIpAddress.SameHost(left, right);
    private string AddressHint()
    {
        var value = pairingSelected ? pairingHost : host;
        if (!string.IsNullOrWhiteSpace(value))
        {
            try { _ = AdbIpAddress.Normalize(value); }
            catch (ArgumentException error) { return error.Message; }
        }
        return "IPv6 本地地址请保留 % 后的网卡编号，例如 fe80::1%7。从列表选择会自动保留。";
    }
    private bool TargetMatchesConnection()
    {
        var target = ConnectionEndpoint();
        return !pairingSelected && target is not null && ConnectionMatches(target, mode);
    }

    private bool ConnectionMatches(AdbEndpoint target, AdbConnectionMode requestedMode)
    {
        var current = installer.ConnectedEndpoint;
        return installer.IsConnected && current is not null && requestedMode == installer.Mode
            && target.Kind == current.Kind && target.Port == current.Port && SameHost(target.Host, current.Host);
    }

    private void UpdateControls()
    {
        if (disposed || discover is null || passwordInput is null || cancel is null) return;
        var local = destination.Destination == ApkInstallDestination.Local;
        updatingDestination = true;
        try { destinationPicker.Check(local ? localDestination.Id : adbDestination.Id); }
        finally { updatingDestination = false; }
        localDestination.Enabled = adbDestination.Enabled = !IsBusy && !destination.State.Busy;
        shizukuInfo.Text = DescribeShizuku();
        authorizeShizuku.Visibility = destination.State.Ready ? ViewStates.Gone : ViewStates.Visible;
        authorizeShizuku.Enabled = !IsBusy && !destination.State.Busy;
        authorizeShizuku.Text = destination.State.Running ? "授权 Shizuku" : "检查 Shizuku";
        targetCard.Visibility = networkSection.Visibility = local ? ViewStates.Gone : ViewStates.Visible;
        discover.Enabled = scan.Enabled = choose.Enabled = !IsBusy;
        hostInput.Enabled = connectionPortInput.Enabled = pairingHostInput.Enabled = pairingPortInput.Enabled = !IsBusy;
        passwordInput.Enabled = flag.Enabled = !IsBusy;
        for (var i = 0; i < modePicker.ChildCount; i++) modePicker.GetChildAt(i)!.Enabled = !IsBusy;
        connect.Enabled = !IsBusy && !pairingSelected && ConnectionEndpoint() is not null;
        disconnect.Enabled = !IsBusy && installer.IsConnected;
        pair.Enabled = !IsBusy && mode == AdbConnectionMode.Standard && PairingEndpoint() is not null;
        install.Enabled = !IsBusy && input is not null && (local
            ? destination.State.Ready && !destination.State.Busy
            : !pairingSelected && ConnectionEndpoint() is not null);
        install.Text = local ? "安装到本机" : TargetMatchesConnection() ? "安装到已连接设备" : "连接并安装";
        choose.Text = input is null ? "选择 APK" : "更换 APK";
        fileInfo.Text = fileText;
        addressHint.Text = AddressHint();
        var current = installer.ConnectedEndpoint;
        connectionInfo.Text = current is null ? "尚未连接设备" : $"已连接：{current.Address} · {(installer.Mode == AdbConnectionMode.Standard ? "标准 ADB" : "L06 兼容")}" +
            (TargetMatchesConnection() ? "" : "\n当前选择与连接不同，请重新选择连接端口并连接。");
        status.Text = statusText;
        l06Options.Visibility = !local && mode == AdbConnectionMode.L06Compatible ? ViewStates.Visible : ViewStates.Gone;
        if (progress.Indeterminate != progressIndeterminate)
        {
            // Material forbids switching to indeterminate mode while the indicator is visible.
            progress.Visibility = ViewStates.Gone;
            progress.Indeterminate = progressIndeterminate;
        }
        progress.Visibility = progressVisible ? ViewStates.Visible : ViewStates.Gone;
        if (!progressIndeterminate) progress.Progress = progressValue;
        cancel.Visibility = IsBusy ? ViewStates.Visible : ViewStates.Gone;
        cancel.Enabled = IsBusy && cancellation?.IsCancellationRequested != true;
        resultsTitle.Text = showNetworkResults ? $"局域网设备（{networkDevices.Count}）" : $"无线调试服务（{wireless.Count}）";
        subnetPicker.Visibility = showNetworkResults ? ViewStates.Visible : ViewStates.Gone;
        subnetPicker.Enabled = !IsBusy && subnets.Count > 0;
        wirelessRows.Visibility = showNetworkResults ? ViewStates.Gone : ViewStates.Visible;
        networkRows.Visibility = showNetworkResults ? ViewStates.Visible : ViewStates.Gone;
        foreach (var rows in new[] { wirelessRows, networkRows })
            for (var i = 0; i < rows.ChildCount; i++) rows.GetChildAt(i)!.Enabled = !IsBusy;
    }

    private void BindSubnets()
    {
        subnetPicker.Adapter = new ArrayAdapter<string>(activity.UiContext, global::Android.Resource.Layout.SimpleSpinnerDropDownItem,
            subnets.Count == 0 ? ["当前没有可用局域网"] : subnets.Select(item => item.DisplayName).ToArray());
        subnetPicker.SetSelection(Math.Clamp(subnetIndex, 0, Math.Max(0, subnets.Count - 1)));
    }

    private IReadOnlyList<NetworkSubnet> ReadSubnets()
    {
        var manager = activity.GetSystemService(Context.ConnectivityService) as ConnectivityManager;
        if (manager is null) return [];
        var result = new List<NetworkSubnet>();
        foreach (var network in manager.GetAllNetworks())
        {
            var properties = manager.GetLinkProperties(network);
            if (properties?.LinkAddresses is null) continue;
            var interfaceName = properties.InterfaceName ?? "";
            var interfaceIndex = 0;
            try { if (interfaceName.Length > 0) interfaceIndex = Java.Net.NetworkInterface.GetByName(interfaceName)?.Index ?? 0; }
            catch (Java.Net.SocketException) { }
            foreach (var link in properties.LinkAddresses)
            {
                var address = link.Address?.HostAddress;
                if (address is null) continue;
                var index = interfaceIndex;
                if (link.Address is Java.Net.Inet6Address ipv6 && ipv6.IsLinkLocalAddress)
                {
                    var scope = ipv6.ScopeId > 0 ? ipv6.ScopeId : ipv6.ScopedInterface?.Index ?? 0;
                    if (scope > 0 && index > 0 && scope != index) continue;
                    if (index <= 0) index = scope;
                    if (scope > 0) address = address.Split('%')[0] + "%" + scope;
                }
                string normalized;
                try { normalized = AdbIpAddress.NormalizeForInterface(address, index); }
                catch (ArgumentException) { continue; }
                var ip = IPAddress.Parse(normalized);
                if (IPAddress.IsLoopback(ip) || ip.Equals(IPAddress.Any) || ip.Equals(IPAddress.IPv6Any) || ip.IsIPv6Multicast
                    || normalized.StartsWith("169.254.", StringComparison.Ordinal)) continue;
                if (ip.IsIPv6LinkLocal && (index <= 0 || ip.ScopeId != index)) continue;
                var name = interfaceName.Length == 0 ? "当前网络" : interfaceName;
                if (index > 0) name += $"（网卡 {index}）";
                result.Add(new NetworkSubnet(normalized, link.PrefixLength, name, index));
            }
        }
        return result.DistinctBy(item => (item.Address, item.PrefixLength, item.InterfaceIndex)).ToArray();
    }

    public void Cancel()
    {
        if (cancellation is null) return;
        cancellation.Cancel();
        statusText = operationName is "安装APK" or "连接并安装" or "本机安装" ? "正在取消等待…设备端已开始的安装可能继续。" : "正在取消…";
        UpdateControls();
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        stateCancellation.Cancel();
        permissionDialog?.Dismiss();
        cancellation?.Cancel();
        password = activeSecret = "";
        var selected = input; input = null;
        var ownedRequest = installRequest; installRequest = null;
        _ = FinishDisposeAsync(runningTask, ownsInput ? selected?.Path : null, ownedRequest);
    }

    private async Task FinishDisposeAsync(Task? pending, string? path, ApkInstallRequest? ownedRequest)
    {
        try { if (pending is not null) await pending; }
        catch (Exception) { }
        try { if (stateTask is not null) await stateTask; }
        catch (Exception) { }
        stateCancellation.Dispose();
        try { await installer.DisposeAsync(); }
        catch (Exception) { }
        if (ownedRequest is not null) ownedRequest.Dispose();
        else if (path is not null) DeleteInput(path);
    }

    private static void DeleteInput(string path)
    {
        try { File.Delete(path); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }
}
