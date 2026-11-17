using Android.Content;
using Android.Content.PM;
using Android.OS;
using Android.Provider;
using Android.Views;
using Android.Widget;
using Google.Android.Material.Button;
using Google.Android.Material.Card;
using Google.Android.Material.Dialog;
using Google.Android.Material.TextView;
using System.Runtime.Versioning;
using OperationCanceledException = System.OperationCanceledException;

namespace Deepal.Toolbox.Android.Modules;

internal sealed class ForceLandscapePage : IToolPage
{
    private const int NotificationPermissionRequest = 6111;
    private readonly MainActivity activity;
    private readonly CancellationTokenSource pollCancellation = new();
    private ForceLandscapeState state = new(false, false, null);
    private bool disposed, receivedState, selectionLoaded;
    private bool? pendingEnabled;
    private LandscapeScope selectedScope = LandscapeScope.Global;
    private LandscapeApp? selectedApp;
    private string? actionError, readError, operationText;
    private MaterialTextView stateText = null!, permissionText = null!, notificationText = null!;
    private MaterialTextView scopeText = null!, appText = null!, usageText = null!;
    private MaterialButton authorize = null!, toggle = null!, allowNotifications = null!;
    private MaterialButton chooseScope = null!, chooseApp = null!, authorizeUsage = null!;
    private LinearLayout appSelection = null!;

    public View View { get; private set; } = null!;
    public bool IsBusy { get; private set; }
    private Context ServiceContext => activity.ApplicationContext ?? activity;
    [SupportedOSPlatformGuard("android33.0")]
    private static bool NotificationPermissionRequired => OperatingSystem.IsAndroidVersionAtLeast(33);
    private bool NotificationsGranted => !NotificationPermissionRequired ||
        activity.CheckSelfPermission(global::Android.Manifest.Permission.PostNotifications) == Permission.Granted;
    private bool SelectionLocked => IsBusy || !receivedState || state.Enabled || state.Active;

    public ForceLandscapePage(MainActivity activity)
    {
        this.activity = activity;
        RefreshLayout();
        _ = PollStateAsync(pollCancellation.Token);
    }

    public void RefreshLayout()
    {
        if (disposed) return;
        ReadState();
        var column = activity.Column();
        column.AddView(activity.Text("强制锁定横屏", Resource.Style.TextAppearance_Material3_HeadlineMedium));
        activity.AddSpace(column, 8);
        column.AddView(activity.Text("选择全局保持横屏，或仅在指定应用前台时自动横屏。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        activity.AddSpace(column, 20);

        var scope = activity.Column(20);
        scope.AddView(activity.Text("生效范围", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(scope, 12);
        chooseScope = Button("全局", ChooseScopeAsync, outlined: true);
        scope.AddView(chooseScope, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(scope, 12);
        scopeText = activity.Text("", Resource.Style.TextAppearance_Material3_BodyMedium);
        scope.AddView(scopeText);
        appSelection = activity.Column(0);
        activity.AddSpace(appSelection, 16);
        appText = activity.Text("尚未选择应用。", Resource.Style.TextAppearance_Material3_BodyLarge);
        appSelection.AddView(appText);
        activity.AddSpace(appSelection, 12);
        chooseApp = Button("选择应用", ChooseAppAsync, outlined: true);
        appSelection.AddView(chooseApp, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(appSelection, 16);
        usageText = activity.Text("", Resource.Style.TextAppearance_Material3_BodyMedium);
        appSelection.AddView(usageText);
        activity.AddSpace(appSelection, 12);
        authorizeUsage = Button("允许使用情况访问", OpenUsageSettingsAsync, outlined: true);
        appSelection.AddView(authorizeUsage, new LinearLayout.LayoutParams(-1, -2));
        scope.AddView(appSelection, new LinearLayout.LayoutParams(-1, -2));
        AddCard(column, scope);
        activity.AddSpace(column, 20);

        var controls = activity.Column(20);
        controls.AddView(activity.Text("横屏锁定", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(controls, 12);
        stateText = activity.Text("正在读取状态。", Resource.Style.TextAppearance_Material3_BodyLarge);
        stateText.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        stateText.SetTextIsSelectable(true);
        controls.AddView(stateText);
        activity.AddSpace(controls, 12);
        permissionText = activity.Text("", Resource.Style.TextAppearance_Material3_BodyMedium);
        controls.AddView(permissionText);
        activity.AddSpace(controls, 12);
        authorize = Button("允许显示在其他应用上层", OpenOverlaySettingsAsync, outlined: true);
        controls.AddView(authorize, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(controls, 8);
        toggle = Button("开启横屏锁定", ToggleAsync);
        controls.AddView(toggle, new LinearLayout.LayoutParams(-1, -2));
        AddCard(column, controls);

        if (NotificationPermissionRequired)
        {
            activity.AddSpace(column, 20);
            var notifications = activity.Column(20);
            notifications.AddView(activity.Text("通知（可选）", Resource.Style.TextAppearance_Material3_TitleLarge));
            activity.AddSpace(notifications, 12);
            notificationText = activity.Text("", Resource.Style.TextAppearance_Material3_BodyMedium);
            notifications.AddView(notificationText);
            activity.AddSpace(notifications, 12);
            allowNotifications = Button("允许通知", RequestNotificationsAsync, outlined: true);
            notifications.AddView(allowNotifications, new LinearLayout.LayoutParams(-1, -2));
            AddCard(column, notifications);
        }

        activity.AddSpace(column, 20);
        column.AddView(activity.Text("无需 Shizuku 或 Root，不修改系统旋转设置。停止后，方向由系统设置和当前应用决定。部分系统、受保护页面或分屏可能不响应横屏请求。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        View = activity.Scroll(column);
        UpdateControls();
    }

    private MaterialButton Button(string text, Func<Task> action, bool outlined = false)
    {
        var button = outlined
            ? new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle) { Text = text }
            : new MaterialButton(activity.UiContext) { Text = text };
        button.SetMinimumHeight(activity.Dp(56));
        button.SetSingleLine(false);
        button.SetMaxLines(3);
        button.Click += async (_, _) =>
        {
            if (!disposed && !IsBusy) await action();
        };
        return button;
    }

    private void AddCard(LinearLayout column, LinearLayout child)
    {
        var card = new MaterialCardView(activity.UiContext);
        card.AddView(child);
        column.AddView(card, new LinearLayout.LayoutParams(-1, -2));
    }

    private void ReadState()
    {
        try
        {
            state = ForceLandscapeService.GetState(ServiceContext);
            receivedState = true;
            readError = null;
            if (!selectionLoaded)
            {
                selectedScope = state.Scope;
                var packageName = state.PackageName;
                var appLabel = state.AppLabel;
                selectedApp = string.IsNullOrWhiteSpace(packageName) ? null : new LandscapeApp(packageName,
                    string.IsNullOrWhiteSpace(appLabel) ? packageName : appLabel);
                selectionLoaded = true;
            }
            if (pendingEnabled.HasValue && OperationCompleted(pendingEnabled.Value))
            {
                pendingEnabled = null;
                actionError = null;
            }
        }
        catch (Exception)
        {
            receivedState = false;
            readError = "暂时无法读取横屏锁定状态，可先停止后重新打开此工具。";
        }
    }

    private async Task PollStateAsync(CancellationToken token)
    {
        while (!token.IsCancellationRequested)
        {
            try { await Task.Delay(1000, token); }
            catch (OperationCanceledException) { break; }
            if (disposed) break;
            ReadState();
            UpdateControls();
        }
    }

    private Task ChooseScopeAsync()
    {
        if (SelectionLocked) return Task.CompletedTask;
        string[] labels = ["全局", "指定应用"];
        AndroidX.AppCompat.App.AlertDialog? dialog = null;
        dialog = new MaterialAlertDialogBuilder(activity.UiContext).SetTitle("生效范围")!
            .SetSingleChoiceItems(labels, selectedScope == LandscapeScope.Global ? 0 : 1, (_, args) =>
            {
                dialog!.Dismiss();
                if (disposed || args.Which is < 0 or > 1) return;
                ReadState();
                if (SelectionLocked) { UpdateControls(); return; }
                SaveSelection(args.Which == 0 ? LandscapeScope.Global : LandscapeScope.SelectedApp, selectedApp);
            })!.SetNegativeButton("取消", (_, _) => { })!.Create();
        dialog.Show();
        activity.FitDialogWindow(dialog);
        return Task.CompletedTask;
    }

    private async Task ChooseAppAsync()
    {
        if (SelectionLocked) return;
        IsBusy = true;
        actionError = null;
        operationText = "正在读取应用列表。";
        UpdateControls();
        try
        {
            var context = ServiceContext;
            var apps = (await Task.Run(() => ForceLandscapeService.GetApps(context), pollCancellation.Token))
                .OrderBy(app => app.Label, StringComparer.CurrentCulture).ToArray();
            if (disposed) return;
            if (apps.Length == 0)
            {
                actionError = "没有找到可选择的应用。";
                return;
            }
            var dialog = new MaterialAlertDialogBuilder(activity.UiContext).SetTitle("选择应用")!
                .SetItems(apps.Select(app => $"{app.Label}\n{app.PackageName}").ToArray(), (_, args) =>
                {
                    if (disposed || args.Which < 0 || args.Which >= apps.Length) return;
                    ReadState();
                    if (SelectionLocked) { UpdateControls(); return; }
                    SaveSelection(LandscapeScope.SelectedApp, apps[args.Which]);
                })!.SetNegativeButton("取消", (_, _) => { })!.Show()!;
            activity.FitDialogWindow(dialog);
        }
        catch (OperationCanceledException) when (pollCancellation.IsCancellationRequested)
        {
        }
        catch (Exception)
        {
            actionError = "读取应用列表失败，请重试。";
        }
        finally
        {
            IsBusy = false;
            operationText = null;
            if (!disposed) UpdateControls();
        }
    }

    private void SaveSelection(LandscapeScope scope, LandscapeApp? app)
    {
        selectedScope = scope;
        selectedApp = app;
        selectionLoaded = true;
        actionError = null;
        try
        {
            ForceLandscapeService.ConfigureSelection(ServiceContext, scope, app);
            ReadState();
        }
        catch (Exception)
        {
            actionError = "当前选择尚未保存，请重新选择后重试。";
        }
        UpdateControls();
    }

    private Task OpenOverlaySettingsAsync() => OpenSettingsAsync(Settings.ActionManageOverlayPermission,
        "无法打开悬浮窗授权页面，请在系统设置中允许深蓝工具箱显示在其他应用上层。");

    private Task OpenUsageSettingsAsync() => OpenSettingsAsync(Settings.ActionUsageAccessSettings,
        "无法打开使用情况访问页面，请在系统设置中允许深蓝工具箱使用情况访问权限。");

    private Task OpenSettingsAsync(string action, string failureMessage)
    {
        actionError = null;
        try
        {
            var intent = new Intent(action,
                global::Android.Net.Uri.Parse("package:" + activity.PackageName));
            try { activity.StartActivity(intent); }
            catch (ActivityNotFoundException)
            {
                activity.StartActivity(new Intent(action));
            }
        }
        catch (Exception)
        {
            actionError = failureMessage;
        }
        ReadState();
        UpdateControls();
        return Task.CompletedTask;
    }

    private Task RequestNotificationsAsync()
    {
        actionError = null;
        try
        {
            if (NotificationPermissionRequired && !NotificationsGranted)
                activity.RequestPermissions([global::Android.Manifest.Permission.PostNotifications], NotificationPermissionRequest);
        }
        catch (Exception)
        {
            actionError = "暂时无法申请通知权限，仍可开启横屏锁定，并在此页面停止。";
        }
        UpdateControls();
        return Task.CompletedTask;
    }

    private Task ToggleAsync()
        => SetEnabledAsync(!(receivedState && (state.Enabled || state.Active || state.DesiredEnabled)));

    private bool OperationCompleted(bool enabled)
        => enabled ? state.Enabled : !state.Enabled && !state.Active && !state.DesiredEnabled;

    private async Task SetEnabledAsync(bool enabled)
    {
        if (disposed || IsBusy) return;
        actionError = null;
        if (enabled && !Settings.CanDrawOverlays(activity))
        {
            ReadState();
            actionError = "请先允许显示在其他应用上层，再开启横屏锁定。";
            UpdateControls();
            return;
        }
        if (enabled && selectedScope == LandscapeScope.SelectedApp)
        {
            ReadState();
            if (selectedApp is null || !state.UsageGranted)
            {
                actionError = selectedApp is null ? "请先选择要自动横屏的应用。" : "请先允许使用情况访问，再开启自动横屏。";
                UpdateControls();
                return;
            }
        }
        IsBusy = true;
        pendingEnabled = enabled;
        operationText = enabled ? "正在开启横屏服务。" : "正在停用并恢复。";
        UpdateControls();
        try
        {
            if (enabled) ForceLandscapeService.Start(ServiceContext, selectedScope, selectedApp);
            else ForceLandscapeService.Stop(ServiceContext);
            for (var attempt = 0; attempt < 20; attempt++)
            {
                await Task.Delay(150, pollCancellation.Token);
                ReadState();
                if (!receivedState || OperationCompleted(enabled) || !string.IsNullOrWhiteSpace(state.Error)) break;
            }
            if (receivedState && !OperationCompleted(enabled) && string.IsNullOrWhiteSpace(state.Error))
                actionError = enabled ? "正在等待服务开启，请稍后查看当前状态。" : "正在等待服务停止，请稍后查看当前状态。";
        }
        catch (OperationCanceledException) when (pollCancellation.IsCancellationRequested)
        {
        }
        catch (Exception)
        {
            pendingEnabled = null;
            actionError = enabled ? "未能开启横屏服务，请确认权限后重试。" : "未能停用横屏服务，请重试。";
        }
        finally
        {
            IsBusy = false;
            operationText = null;
            if (!disposed)
            {
                ReadState();
                UpdateControls();
            }
        }
    }

    private void UpdateControls()
    {
        if (disposed) return;
        var description = operationText ?? DescribeState();
        var error = readError ?? (string.IsNullOrWhiteSpace(state.Error) ? actionError : state.Error);
        stateText.Text = string.IsNullOrWhiteSpace(error) ? description : description + "\n" + error;
        chooseScope.Text = selectedScope == LandscapeScope.Global ? "全局" : "指定应用";
        chooseScope.Enabled = !SelectionLocked;
        scopeText.Text = (selectedScope == LandscapeScope.Global
            ? "开启后持续保持横屏，切换应用后继续生效。"
            : "仅在所选应用前台时横屏；离开或锁屏后交还方向，继续等待下次进入。") +
            (state.Enabled || state.Active ? "\n停用后可修改范围和目标应用。" : "");
        appSelection.Visibility = selectedScope == LandscapeScope.SelectedApp ? ViewStates.Visible : ViewStates.Gone;
        appText.Text = selectedApp is null ? "尚未选择应用。" : $"已选择：{selectedApp.Label}\n{selectedApp.PackageName}";
        chooseApp.Enabled = !SelectionLocked;
        usageText.Text = state.UsageGranted
            ? "已允许使用情况访问，用于识别所选应用是否在前台。"
            : "指定应用模式需要使用情况访问，用于识别应用的进入与离开。";
        authorizeUsage.Visibility = !state.UsageGranted ? ViewStates.Visible : ViewStates.Gone;
        authorizeUsage.Enabled = !IsBusy;
        permissionText.Text = state.OverlayGranted
            ? "已允许显示在其他应用上层。"
            : "需要先允许“显示在其他应用上层”。";
        authorize.Visibility = !state.OverlayGranted ? ViewStates.Visible : ViewStates.Gone;
        authorize.Enabled = !IsBusy;
        var running = state.Enabled || state.Active;
        var restorePending = state.DesiredEnabled && !running;
        toggle.Text = !receivedState || running ? "停用并恢复"
            : restorePending ? "取消恢复"
            : selectedScope == LandscapeScope.SelectedApp ? "开启自动横屏" : "开启横屏锁定";
        toggle.Enabled = !IsBusy && (!receivedState || running || restorePending ||
            (state.OverlayGranted && (selectedScope == LandscapeScope.Global || (state.UsageGranted && selectedApp is not null))));
        if (NotificationPermissionRequired)
        {
            var granted = NotificationsGranted;
            notificationText.Text = granted
                ? "已允许通知。服务运行时，可从通知栏停用并恢复。"
                : "允许通知后，可从通知栏停用。拒绝不影响开启；通知栏可能不显示入口，请回到此页面停用。";
            allowNotifications.Visibility = granted ? ViewStates.Gone : ViewStates.Visible;
            allowNotifications.Enabled = !IsBusy;
        }
    }

    private string DescribeState()
    {
        if (!receivedState) return "暂时无法确认横屏锁定状态。";
        if (state.DesiredEnabled && !state.Enabled && !state.Active)
            return "已保存开机恢复设置，但横屏服务当前未运行。请检查权限后重新开启。";
        if (state.Active && !state.Enabled) return "方向覆盖尚未移除，请点击“停用并恢复”重试。";
        var label = string.IsNullOrWhiteSpace(state.AppLabel) ? state.PackageName ?? "指定应用" : state.AppLabel;
        if (state.Active) return state.Scope == LandscapeScope.SelectedApp
            ? $"正在为 {label} 保持横屏。离开后会自动交还方向。"
            : "全局横屏已开启。切换应用和离开此页面后继续生效。";
        if (state.Enabled) return state.Scope == LandscapeScope.SelectedApp
            ? $"自动横屏监测已开启，等待 {label} 进入前台。"
            : "全局横屏服务已开启，正在等待系统应用方向请求。";
        return selectedScope == LandscapeScope.SelectedApp ? "自动横屏监测未开启。" : "横屏锁定未开启。";
    }

    public void Cancel() => Dispose();

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        pollCancellation.Cancel();
        pollCancellation.Dispose();
    }
}
