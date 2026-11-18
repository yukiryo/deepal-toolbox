using Android.Content;
using Android.Views;
using Google.Android.Material.Button;
using Google.Android.Material.Card;
using Google.Android.Material.MaterialSwitch;
using Google.Android.Material.TextView;

namespace Deepal.Toolbox.Android.Modules;

internal sealed class BackgroundBootPage : IToolPage
{
    private const string ShizukuPackage = "moe.shizuku.privileged.api";
    private readonly MainActivity activity;
    private readonly CancellationTokenSource cancellation = new();
    private MaterialSwitch backgroundToggle = null!, bootToggle = null!;
    private MaterialTextView backgroundStatus = null!, permissions = null!, recovery = null!;
    private MaterialTextView shizuku = null!, history = null!;
    private MaterialButton requestPermissions = null!, notificationSettings = null!;
    private MaterialButton openShizuku = null!, stopHost = null!;
    private bool updating, disposed;

    public BackgroundBootPage(MainActivity activity)
    {
        this.activity = activity;
        RefreshLayout();
        _ = PollAsync(cancellation.Token);
    }

    public View View { get; private set; } = null!;
    public bool IsBusy => false;

    public void RefreshLayout()
    {
        if (disposed) return;
        var column = activity.Column();
        column.AddView(activity.Text("后台与开机", Resource.Style.TextAppearance_Material3_HeadlineMedium));
        activity.AddSpace(column, 8);
        column.AddView(activity.Text("保持工具箱后台运行，并在车机启动或快速唤醒后恢复已开启的功能。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        activity.AddSpace(column, 20);

        var main = activity.Column(20);
        main.AddView(activity.Text("后台保护", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(main, 12);
        backgroundToggle = new MaterialSwitch(activity.UiContext)
            { Text = "保持后台", ContentDescription = "保持后台并隐藏后台卡片" };
        backgroundToggle.SetMinimumHeight(activity.Dp(56));
        backgroundToggle.CheckedChange += (_, args) =>
        {
            if (updating || disposed) return;
            if (!args.IsChecked) activity.CancelBackgroundPermissionRequest();
            var accepted = BackgroundProtection.SetEnabled(activity, args.IsChecked);
            Update();
            if (accepted && args.IsChecked) activity.RequestBackgroundPermissions();
        };
        main.AddView(backgroundToggle, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(main, 8);
        backgroundStatus = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        backgroundStatus.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        main.AddView(backgroundStatus);
        activity.AddSpace(main, 20);
        main.AddView(activity.Text("开机恢复", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(main, 12);
        bootToggle = new MaterialSwitch(activity.UiContext)
            { Text = "开机自动恢复", ContentDescription = "开机后恢复已开启功能并重连 Shizuku" };
        bootToggle.SetMinimumHeight(activity.Dp(56));
        bootToggle.CheckedChange += (_, args) =>
        {
            if (updating || disposed) return;
            if (!BootStart.SetStartOnBoot(activity, args.IsChecked))
                activity.ShowError("开机自启设置未能保存，请重试。");
            Update();
            if (args.IsChecked) activity.RequestBackgroundPermissions();
        };
        main.AddView(bootToggle, new LinearLayout.LayoutParams(-1, -2));
        AddCard(column, main);

        activity.AddSpace(column, 20);
        var recoveryCard = activity.Column(20);
        recoveryCard.AddView(activity.Text("将恢复的功能", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(recoveryCard, 12);
        recovery = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        recovery.SetTextIsSelectable(true);
        recoveryCard.AddView(recovery);
        AddCard(column, recoveryCard);

        activity.AddSpace(column, 20);
        var shizukuCard = activity.Column(20);
        shizukuCard.AddView(activity.Text("Shizuku 自动重连", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(shizukuCard, 12);
        shizuku = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        shizuku.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        shizuku.SetTextIsSelectable(true);
        shizukuCard.AddView(shizuku);
        activity.AddSpace(shizukuCard, 12);
        openShizuku = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle)
            { Text = "打开 Shizuku" };
        openShizuku.SetMinimumHeight(activity.Dp(56));
        openShizuku.Click += (_, _) => OpenShizuku();
        shizukuCard.AddView(openShizuku, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(shizukuCard, 8);
        stopHost = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle)
            { Text = "停止本次开机等待" };
        stopHost.SetMinimumHeight(activity.Dp(56));
        stopHost.Click += (_, _) =>
        {
            if (!disposed && !BootStart.StopCurrentRestoreHost(activity))
                activity.ShowError("本次开机等待服务暂未停止，请稍后重试。");
            Update();
        };
        shizukuCard.AddView(stopHost, new LinearLayout.LayoutParams(-1, -2));
        AddCard(column, shizukuCard);

        activity.AddSpace(column, 20);
        var authorization = activity.Column(20);
        authorization.AddView(activity.Text("后台权限", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(authorization, 12);
        permissions = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        authorization.AddView(permissions);
        activity.AddSpace(authorization, 12);
        requestPermissions = new MaterialButton(activity.UiContext) { Text = "申请后台权限" };
        requestPermissions.SetMinimumHeight(activity.Dp(56));
        requestPermissions.Click += (_, _) => { if (!disposed) activity.RequestBackgroundPermissions(); };
        authorization.AddView(requestPermissions, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(authorization, 8);
        notificationSettings = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle)
            { Text = "通知设置" };
        notificationSettings.SetMinimumHeight(activity.Dp(56));
        notificationSettings.Click += (_, _) => { if (!disposed) activity.OpenBackgroundNotificationSettings(); };
        authorization.AddView(notificationSettings, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(authorization, 8);
        var appSettings = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle)
            { Text = "打开系统应用设置" };
        appSettings.SetMinimumHeight(activity.Dp(56));
        appSettings.Click += (_, _) => { if (!disposed) activity.OpenAppSettings(); };
        authorization.AddView(appSettings, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(authorization, 12);
        authorization.AddView(activity.Text("请允许通知和电池优化；车机另有“自启动/后台运行”开关时，也请允许深蓝工具箱。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        AddCard(column, authorization);

        activity.AddSpace(column, 20);
        history = activity.Text("", Resource.Style.TextAppearance_Material3_BodyMedium);
        history.SetTextIsSelectable(true);
        column.AddView(history);
        activity.AddSpace(column, 12);
        column.AddView(activity.Text("工具箱会连接已经启动的 Shizuku，但不能代替它启动服务或重新授权。系统强制停止、厂商深度清理和车机自启动限制仍可能阻止恢复。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        View = activity.Scroll(column);
        Update();
    }

    private void AddCard(LinearLayout column, LinearLayout child)
    {
        var card = new MaterialCardView(activity.UiContext);
        card.AddView(child);
        column.AddView(card, new LinearLayout.LayoutParams(-1, -2));
    }

    private void Update()
    {
        if (disposed) return;
        try
        {
            var background = BackgroundProtection.GetState(activity);
            var boot = BootStart.GetState(activity);
            updating = true;
            backgroundToggle.Checked = background.Enabled || background.Running;
            var backgroundText = background.Enabled && background.Running
                ? background.TaskHidden == true ? "正在保持后台，后台卡片已隐藏。" : "正在保持后台，等待更新后台卡片。"
                : background.Enabled ? "正在启动保持后台…"
                : background.Running ? "正在关闭保持后台…"
                : background.TaskHidden == false ? "保持后台已关闭，后台卡片正常显示。" : "保持后台已关闭。";
            backgroundStatus.Text = string.IsNullOrWhiteSpace(background.Error)
                ? backgroundText : backgroundText + "\n" + background.Error;
            bootToggle.Checked = boot.StartOnBoot;
            recovery.Text =
                $"保持后台：{FeatureText(boot.StartOnBoot, boot.BackgroundRequested, "将恢复")}\n" +
                $"强制锁定横屏：{FeatureText(boot.StartOnBoot, boot.LandscapeRequested, "将恢复")}\n" +
                $"应用自动缩放：{FeatureText(boot.StartOnBoot, boot.AutoScaleRequested, "将恢复并连接 Shizuku")}\n" +
                $"HUD 歌词桥：{FeatureText(boot.StartOnBoot, boot.HudLyricsRequested, "将恢复")}";
            shizuku.Text = boot.LiveStatus
                ?? (boot.AutoScaleRequested
                    ? "开机后会等待 Shizuku 并自动重连。Shizuku 必须先运行。"
                    : "开启自动缩放后，这里会显示开机自动重连状态。");
            openShizuku.Visibility = boot.AutoScaleRequested ? ViewStates.Visible : ViewStates.Gone;
            stopHost.Visibility = boot.RestoreHostRunning ? ViewStates.Visible : ViewStates.Gone;
            permissions.Text = $"电池优化：{(background.BatteryExempt ? "已允许不受限制" : "尚未允许")}\n" +
                $"运行通知：{(background.NotificationsGranted ? "已允许" : "尚未允许")}";
            requestPermissions.Enabled = !background.BatteryExempt || !background.NotificationsGranted;
            notificationSettings.Visibility = background.NotificationsGranted ? ViewStates.Gone : ViewStates.Visible;
            var lines = new List<string>();
            if (!string.IsNullOrWhiteSpace(boot.LastReport)) lines.Add("最近开机恢复：" + boot.LastReport);
            if (!string.IsNullOrWhiteSpace(boot.LastBootSignal)) lines.Add("最近启动信号：" + boot.LastBootSignal);
            history.Text = lines.Count == 0 ? "尚未记录开机恢复结果。" : string.Join("\n\n", lines);
        }
        catch (Exception)
        {
            backgroundStatus.Text = "后台与开机状态读取失败，请重新打开此页面。";
        }
        finally { updating = false; }
    }

    private async Task PollAsync(CancellationToken token)
    {
        try
        {
            while (!token.IsCancellationRequested)
            {
                await Task.Delay(1000, token);
                Update();
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { }
    }

    private void OpenShizuku()
    {
        try
        {
            var intent = activity.PackageManager?.GetLaunchIntentForPackage(ShizukuPackage);
            if (intent is null)
            {
                activity.ShowError("未找到 Shizuku，请先安装 Shizuku。");
                return;
            }
            intent.AddFlags(ActivityFlags.NewTask);
            activity.StartActivity(intent);
        }
        catch (Exception)
        {
            activity.ShowError("无法打开 Shizuku，请在桌面启动它。");
        }
    }

    private static string FeatureText(bool startOnBoot, bool requested, string restoreText)
        => !requested ? "未开启" : startOnBoot ? restoreText : "已开启，开机自启关闭";

    public void Cancel() => Dispose();
    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        cancellation.Cancel();
        cancellation.Dispose();
    }
}
