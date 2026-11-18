using Android.Views;
using Google.Android.Material.Button;
using Google.Android.Material.Card;
using Google.Android.Material.MaterialSwitch;
using Google.Android.Material.TextView;

namespace Deepal.Toolbox.Android.Modules;

internal sealed class HudLyricsPage : IToolPage
{
    private readonly MainActivity activity;
    private readonly CancellationTokenSource cancellation = new();
    private MaterialSwitch toggle = null!;
    private MaterialTextView status = null!, nowPlaying = null!, lyric = null!, connection = null!;
    private MaterialTextView permission = null!, error = null!;
    private MaterialButton openAccess = null!;
    private bool updating, disposed;
    private long lastEnsureAt;
    private string lastAccessTransition = "";

    public View View { get; private set; } = null!;
    public bool IsBusy => false;

    public HudLyricsPage(MainActivity activity)
    {
        this.activity = activity;
        RefreshLayout();
        _ = PollAsync(cancellation.Token);
    }

    public void RefreshLayout()
    {
        if (disposed) return;
        var column = activity.Column();
        column.AddView(activity.Text("HUD 歌词桥", Resource.Style.TextAppearance_Material3_HeadlineMedium));
        activity.AddSpace(column, 8);
        column.AddView(activity.Text("读取正在播放的音乐，把同步歌词送到车机 HUD。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        activity.AddSpace(column, 20);

        var main = activity.Column(20);
        toggle = new MaterialSwitch(activity.UiContext)
            { Text = "同步歌词到 HUD", ContentDescription = "开启或关闭 HUD 歌词桥" };
        toggle.SetMinimumHeight(activity.Dp(56));
        toggle.CheckedChange += (_, args) =>
        {
            if (updating || disposed) return;
            try
            {
                var state = HudLyricsBridge.SetEnabled(activity, args.IsChecked);
                Apply(state);
            }
            catch (Exception)
            {
                activity.ShowError("HUD 歌词桥设置未能保存，请重试。");
                Update();
            }
        };
        main.AddView(toggle, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(main, 12);
        status = activity.Text("", Resource.Style.TextAppearance_Material3_TitleMedium);
        status.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        main.AddView(status);
        AddCard(column, main);

        activity.AddSpace(column, 20);
        var current = activity.Column(20);
        current.AddView(activity.Text("正在播放", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(current, 12);
        nowPlaying = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        nowPlaying.SetTextIsSelectable(true);
        current.AddView(nowPlaying);
        activity.AddSpace(current, 12);
        lyric = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        lyric.SetTextIsSelectable(true);
        current.AddView(lyric);
        activity.AddSpace(current, 12);
        connection = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        connection.SetTextIsSelectable(true);
        current.AddView(connection);
        AddCard(column, current);

        activity.AddSpace(column, 20);
        var access = activity.Column(20);
        access.AddView(activity.Text("媒体读取权限", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(access, 12);
        permission = activity.Text("", Resource.Style.TextAppearance_Material3_BodyLarge);
        access.AddView(permission);
        activity.AddSpace(access, 12);
        openAccess = new MaterialButton(activity.UiContext) { Text = "允许读取正在播放的音乐" };
        openAccess.SetMinimumHeight(activity.Dp(56));
        openAccess.Click += (_, _) =>
        {
            if (disposed) return;
            try { HudLyricsBridge.OpenAccessSettings(activity); }
            catch (Exception) { activity.ShowError("未能打开媒体读取权限页面，请在系统设置中进入通知使用权。"); }
        };
        access.AddView(openAccess, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(access, 12);
        access.AddView(activity.Text("在系统列表中找到“深蓝工具箱”，打开通知使用权。工具箱只读取媒体标题、歌手、专辑、播放状态和进度，不读取通知正文。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        AddCard(column, access);

        activity.AddSpace(column, 16);
        error = activity.Text("", Resource.Style.TextAppearance_Material3_BodyMedium);
        error.SetTextIsSelectable(true);
        column.AddView(error);
        activity.AddSpace(column, 16);
        column.AddView(activity.Text(
            "支持使用系统媒体控制、并公开歌名、歌手和播放进度的大多数播放器。播放器不公开媒体信息、歌曲没有同步歌词或无法联网匹配时，HUD 不会显示歌词。歌词通过 LRCLIB 匹配并缓存在本机。车机定制 QQ 音乐已有原生 HUD 歌词，工具箱不会重复接管。",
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
        try { Apply(HudLyricsBridge.GetState(activity)); }
        catch (Exception) { status.Text = "HUD 歌词桥状态暂时读取失败。"; }
    }

    private void Apply(HudLyricsState state)
    {
        if (disposed) return;
        updating = true;
        try
        {
            toggle.Checked = state.Enabled;
            status.Text = StatusText(state);
            var title = state.SongTitle;
            if (!string.IsNullOrWhiteSpace(title))
            {
                var app = string.IsNullOrWhiteSpace(state.AppLabel) ? state.PackageName : state.AppLabel;
                nowPlaying.Text = "歌名：" + title +
                    (string.IsNullOrWhiteSpace(state.Artist) ? "" : "\n歌手：" + state.Artist) +
                    (string.IsNullOrWhiteSpace(app) ? "" : "\n播放器：" + app);
            }
            else nowPlaying.Text = "尚未检测到正在播放的音乐。";

            lyric.Text = LyricText(state);
            connection.Text = ConnectionText(state);
            permission.Text = state.NotificationAccess
                ? "已允许读取系统媒体会话。"
                : state.Enabled ? "尚未允许。开启后需要在这里完成一次系统授权。" : "尚未允许。";
            openAccess.Visibility = state.NotificationAccess ? ViewStates.Gone : ViewStates.Visible;
            error.Text = string.IsNullOrWhiteSpace(state.LastError) ? "" : state.LastError;
            error.Visibility = string.IsNullOrWhiteSpace(state.LastError) ? ViewStates.Gone : ViewStates.Visible;

            var accessKey = state.NotificationAccess ? "granted" : "missing";
            if (accessKey != lastAccessTransition)
            {
                lastAccessTransition = accessKey;
                lastEnsureAt = 0;
            }
        }
        finally { updating = false; }
    }

    private static string StatusText(HudLyricsState state)
    {
        if (!state.Enabled) return "已关闭。";
        if (!state.NotificationAccess) return "已开启，等待媒体读取权限。";
        if (!state.Running) return "正在启动 HUD 歌词桥…";
        if (state.LyricState == "native") return "车机 QQ 音乐正在使用原生 HUD 歌词。";
        if (state.LyricState == "waiting") return "等待音乐播放。";
        if (string.IsNullOrWhiteSpace(state.SongTitle)) return "正在读取正在播放的音乐…";
        if (state.LyricState == "searching") return "正在匹配同步歌词…";
        if (state.LyricState == "missing") return "歌曲已识别，但没有可用的同步歌词。";
        if (state.LyricState == "error" || state.LyricState == "blocked")
            return "歌词暂不可用。";
        return state.FocusGranted ? "歌词已发送到 HUD。" : "歌词已匹配，正在申请 HUD 显示。";
    }

    private static string LyricText(HudLyricsState state)
    {
        if (!string.IsNullOrWhiteSpace(state.CurrentLyric))
        {
            var text = "当前歌词：" + state.CurrentLyric;
            if (!string.IsNullOrWhiteSpace(state.NextLyric)) text += "\n下一句：" + state.NextLyric;
            if (!string.IsNullOrWhiteSpace(state.Next2Lyric)) text += "\n下下句：" + state.Next2Lyric;
            text += "\n歌词来源：" + (state.Cached ? "本机缓存" : "在线匹配");
            return text;
        }
        return state.LyricState switch
        {
            "searching" => "正在在线匹配同步歌词…",
            "missing" => "没有找到同步歌词。",
            "native" => "车机定制 QQ 音乐会自行显示歌词。",
            "blocked" => "需要媒体读取权限。",
            "error" => "歌词匹配暂时失败。",
            _ => "播放音乐后会在这里显示当前三句歌词。"
        };
    }

    private static string ConnectionText(HudLyricsState state)
    {
        if (!state.Enabled) return "仪表通道：未启动";
        if (!state.Running) return "仪表通道：等待启动";
        if (!state.DsiConnected) return "仪表通道：正在连接";
        return state.FocusGranted
            ? "仪表通道：已连接并取得 HUD 焦点"
            : "仪表通道：已连接，等待 HUD 焦点";
    }

    private async Task PollAsync(CancellationToken token)
    {
        while (!token.IsCancellationRequested)
        {
            try
            {
                await Task.Delay(1000, token);
                if (disposed) break;
                var state = HudLyricsBridge.GetState(activity);
                Apply(state);
                var now = Environment.TickCount64;
                if (state.Enabled && state.NotificationAccess && !state.Running &&
                    now - lastEnsureAt >= 4000)
                {
                    lastEnsureAt = now;
                    var ensured = HudLyricsBridge.Ensure(activity);
                    Apply(ensured);
                }
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { break; }
            catch (Exception)
            {
                if (!disposed) status.Text = "HUD 歌词桥状态暂时读取失败，稍后会自动重试。";
            }
        }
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
