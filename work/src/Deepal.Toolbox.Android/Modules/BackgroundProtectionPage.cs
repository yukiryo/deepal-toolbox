using Android.Views;
using Android.Widget;
using Google.Android.Material.Button;
using Google.Android.Material.Card;
using Google.Android.Material.MaterialSwitch;
using Google.Android.Material.TextView;

namespace Deepal.Toolbox.Android.Modules;

internal sealed class BackgroundProtectionPage : IToolPage
{
    private readonly MainActivity activity;
    private readonly CancellationTokenSource cancellation = new();
    private MaterialSwitch toggle = null!;
    private MaterialTextView status = null!, permissions = null!;
    private MaterialButton requestPermissions = null!, notificationSettings = null!;
    private bool updating, disposed;
    public View View { get; private set; } = null!;
    public bool IsBusy => false;

    public BackgroundProtectionPage(MainActivity activity)
    {
        this.activity = activity;
        RefreshLayout();
        _ = PollAsync(cancellation.Token);
    }

    public void RefreshLayout()
    {
        if (disposed) return;
        var column = activity.Column();
        column.AddView(activity.Text("保持后台", Resource.Style.TextAppearance_Material3_HeadlineMedium));
        activity.AddSpace(column, 8);
        column.AddView(activity.Text("隐藏工具箱的后台卡片，减少正在使用的功能被划除或清理。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        activity.AddSpace(column, 20);
        var session = activity.Column(20);
        toggle = new MaterialSwitch(activity.UiContext) { Text = "保持后台", ContentDescription = "保持后台并隐藏后台卡片" };
        toggle.SetMinimumHeight(activity.Dp(56));
        toggle.CheckedChange += (_, args) =>
        {
            if (updating || disposed) return;
            if (!args.IsChecked) activity.CancelBackgroundPermissionRequest();
            var accepted = BackgroundProtection.SetEnabled(activity, args.IsChecked);
            Update();
            if (accepted && args.IsChecked) activity.RequestBackgroundPermissions();
        };
        session.AddView(toggle, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(session, 12);
        status = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        status.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        session.AddView(status);
        AddCard(column, session);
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
        notificationSettings = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle) { Text = "通知设置" };
        notificationSettings.SetMinimumHeight(activity.Dp(56));
        notificationSettings.Click += (_, _) => { if (!disposed) activity.OpenBackgroundNotificationSettings(); };
        authorization.AddView(notificationSettings, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(authorization, 12);
        authorization.AddView(activity.Text("请允许通知，并在电池优化提示中选择允许。车机另有后台管理时，请允许深蓝工具箱后台运行。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        AddCard(column, authorization);
        activity.AddSpace(column, 20);
        column.AddView(activity.Text("开启后仍可从应用图标或通知打开工具箱。关闭只取消后台保护，已开启的横屏和缩放可在各自页面停止。系统强制停止、重启或车机深度清理仍可能中断功能。",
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
            var state = BackgroundProtection.GetState(activity);
            updating = true;
            toggle.Checked = state.Enabled || state.Running;
            var currentStatus = state.Enabled && state.Running ? state.TaskHidden == true ? "正在保持后台，后台卡片已隐藏。" : "正在保持后台，等待更新后台卡片。"
                : state.Enabled ? "正在启动保持后台…"
                : state.Running ? "正在关闭保持后台…"
                : state.TaskHidden == false ? "保持后台已关闭，后台卡片正常显示。"
                : state.TaskHidden == true ? "保持后台已关闭，后台卡片暂未恢复，请重新打开工具箱。" : "保持后台已关闭。";
            status.Text = string.IsNullOrWhiteSpace(state.Error) ? currentStatus : currentStatus + "\n上次操作提示：" + state.Error;
            permissions.Text = $"电池优化：{(state.BatteryExempt ? "已允许不受限制" : "尚未允许，请申请后台权限")}\n" +
                $"运行通知：{(state.NotificationsGranted ? "已允许" : "尚未允许，可在通知设置中开启")}";
            requestPermissions.Enabled = !state.BatteryExempt || !state.NotificationsGranted;
            notificationSettings.Visibility = state.NotificationsGranted ? ViewStates.Gone : ViewStates.Visible;
        }
        catch (Exception) { status.Text = "后台状态读取失败，请重新打开此页面。"; }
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

    public void Cancel() => Dispose();
    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        cancellation.Cancel();
        cancellation.Dispose();
    }
}
