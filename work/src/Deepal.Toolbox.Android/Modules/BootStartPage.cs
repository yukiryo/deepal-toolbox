using Android.Content;
using Android.Content.PM;
using Android.Views;
using Google.Android.Material.Button;
using Google.Android.Material.Card;
using Google.Android.Material.MaterialSwitch;
using Google.Android.Material.TextView;

namespace Deepal.Toolbox.Android.Modules;

internal sealed class BootStartPage : IToolPage
{
    private const string ShizukuPackage = "moe.shizuku.privileged.api";
    private readonly MainActivity activity;
    private readonly CancellationTokenSource cancellation = new();
    private MaterialSwitch toggle = null!;
    private MaterialTextView status = null!, features = null!, shizuku = null!, last = null!;
    private MaterialButton openShizuku = null!, stopHost = null!;
    private bool updating, disposed;
    private long stateRevision;

    public View View { get; private set; } = null!;
    public bool IsBusy => false;

    public BootStartPage(MainActivity activity)
    {
        this.activity = activity;
        RefreshLayout();
        _ = PollAsync(cancellation.Token);
    }

    public void RefreshLayout()
    {
        if (disposed) return;
        var column = activity.Column();
        column.AddView(activity.Text("开机自启", Resource.Style.TextAppearance_Material3_HeadlineMedium));
        activity.AddSpace(column, 8);
        column.AddView(activity.Text("开机后恢复已经开启的保持后台、横屏和自动缩放，并自动重连 Shizuku。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        activity.AddSpace(column, 20);

        var main = activity.Column(20);
        toggle = new MaterialSwitch(activity.UiContext) { Text = "开机自动恢复", ContentDescription = "开机自动恢复已开启功能" };
        toggle.SetMinimumHeight(activity.Dp(56));
        toggle.CheckedChange += (_, args) =>
        {
            if (updating || disposed) return;
            Interlocked.Increment(ref stateRevision);
            if (!BootStart.SetStartOnBoot(activity, args.IsChecked))
                activity.ShowError("开机自启设置未能保存，请重试。");
            Update();
        };
        main.AddView(toggle, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(main, 12);
        status = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        status.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        main.AddView(status);
        AddCard(column, main);

        activity.AddSpace(column, 20);
        var recovery = activity.Column(20);
        recovery.AddView(activity.Text("开机后恢复", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(recovery, 12);
        features = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        features.SetTextIsSelectable(true);
        recovery.AddView(features);
        AddCard(column, recovery);

        activity.AddSpace(column, 20);
        var shizukuCard = activity.Column(20);
        shizukuCard.AddView(activity.Text("Shizuku 自动重连", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(shizukuCard, 12);
        shizuku = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        shizuku.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        shizukuCard.AddView(shizuku);
        activity.AddSpace(shizukuCard, 12);
        openShizuku = new MaterialButton(activity.UiContext) { Text = "打开 Shizuku" };
        openShizuku.SetMinimumHeight(activity.Dp(56));
        openShizuku.Click += (_, _) => OpenShizuku();
        shizukuCard.AddView(openShizuku, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(shizukuCard, 8);
        stopHost = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle)
            { Text = "停止本次开机等待" };
        stopHost.SetMinimumHeight(activity.Dp(56));
        stopHost.Click += (_, _) =>
        {
            Interlocked.Increment(ref stateRevision);
            if (!disposed && !BootStart.StopCurrentRestoreHost(activity))
                activity.ShowError("本次开机等待服务暂未停止，请稍后重试。");
            Update();
        };
        shizukuCard.AddView(stopHost, new LinearLayout.LayoutParams(-1, -2));
        AddCard(column, shizukuCard);

        activity.AddSpace(column, 20);
        var system = activity.Column(20);
        system.AddView(activity.Text("系统设置", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(system, 12);
        system.AddView(activity.Text("部分车机需要在应用设置中允许“自启动”或“后台运行”。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        activity.AddSpace(system, 12);
        var settings = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle)
            { Text = "打开应用设置" };
        settings.SetMinimumHeight(activity.Dp(56));
        settings.Click += (_, _) => activity.OpenAppSettings();
        system.AddView(settings, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(system, 12);
        last = activity.Text("", Resource.Style.TextAppearance_Material3_BodyMedium);
        last.SetTextIsSelectable(true);
        system.AddView(last);
        AddCard(column, system);

        activity.AddSpace(column, 20);
        column.AddView(activity.Text("工具箱会等待并自动连接已经启动的 Shizuku，但不能替你启动 Shizuku 服务或重新授权。Root 设备可在 Shizuku 设置中开启自启动；无线 ADB 激活通常需要重新启动。系统强制停止、厂商清理和车机深度清理仍可能阻止自启。",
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
            var state = BootStart.GetState(activity);
            updating = true;
            toggle.Checked = state.StartOnBoot;
            ApplyStatus(state);
            features.Text =
                $"保持后台：{FeatureText(state.StartOnBoot, state.BackgroundRequested, "将恢复")}\n" +
                $"强制锁定横屏：{FeatureText(state.StartOnBoot, state.LandscapeRequested, "将恢复")}\n" +
                $"应用自动缩放：{FeatureText(state.StartOnBoot, state.AutoScaleRequested, "将自动连接 Shizuku")}";
            shizuku.Text = state.LiveStatus
                ?? (state.AutoScaleRequested
                    ? "开机后会等待 Shizuku 并自动重连。Shizuku 必须先运行，工具箱不能替代它启动。"
                    : "开启自动缩放后，这里会显示开机自动重连状态。");
            openShizuku.Visibility = state.AutoScaleRequested ? ViewStates.Visible : ViewStates.Gone;
            stopHost.Visibility = state.RestoreHostRunning ? ViewStates.Visible : ViewStates.Gone;
            last.Text = string.IsNullOrWhiteSpace(state.LastReport)
                ? "尚未记录开机恢复结果。"
                : "最近一次开机恢复：" + state.LastReport;
        }
        catch (Exception)
        {
            status.Text = "暂时无法读取开机自启状态，请重新打开此页面。";
        }
        finally { updating = false; }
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

    private async Task PollAsync(CancellationToken token)
    {
        while (!token.IsCancellationRequested)
        {
            try
            {
                await Task.Delay(2000, token);
                var revision = Volatile.Read(ref stateRevision);
                var state = await Task.Run(() => BootStart.GetState(activity), token);
                if (!disposed && revision == Volatile.Read(ref stateRevision)) Apply(state);
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { break; }
            catch (Exception)
            {
                if (!disposed) status.Text = "开机状态暂时读取失败，稍后会自动重试。";
            }
        }
    }

    private void Apply(BootStartUiState state)
    {
        updating = true;
        try
        {
            toggle.Checked = state.StartOnBoot;
            ApplyStatus(state);
            features.Text =
                $"保持后台：{FeatureText(state.StartOnBoot, state.BackgroundRequested, "将恢复")}\n" +
                $"强制锁定横屏：{FeatureText(state.StartOnBoot, state.LandscapeRequested, "将恢复")}\n" +
                $"应用自动缩放：{FeatureText(state.StartOnBoot, state.AutoScaleRequested, "将自动连接 Shizuku")}";
            shizuku.Text = state.LiveStatus
                ?? (state.AutoScaleRequested
                    ? "开机后会等待 Shizuku 并自动重连。Shizuku 必须先运行，工具箱不能替代它启动。"
                    : "开启自动缩放后，这里会显示开机自动重连状态。");
            openShizuku.Visibility = state.AutoScaleRequested ? ViewStates.Visible : ViewStates.Gone;
            stopHost.Visibility = state.RestoreHostRunning ? ViewStates.Visible : ViewStates.Gone;
            last.Text = string.IsNullOrWhiteSpace(state.LastReport)
                ? "尚未记录开机恢复结果。"
                : "最近一次开机恢复：" + state.LastReport;
        }
        finally { updating = false; }
    }

    private void ApplyStatus(BootStartUiState state)
    {
        status.Text = state.StartOnBoot
            ? state.RestoreHostRunning ? "已开启。本次开机正在恢复或等待 Shizuku。" : "已开启。重启后会按下方设置恢复。"
            : "已关闭。本次开机自动恢复已停止，各功能自己的开关保持不变。";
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
