using Android.Views;

namespace Deepal.Toolbox.Android.Modules;

internal sealed record ToolDefinition(string Id, string Title, string Description, int Icon,
    Func<MainActivity, IToolPage> CreatePage);

internal interface IToolPage : IDisposable
{
    View View { get; }
    bool IsBusy { get; }
    void RefreshLayout();
    void Cancel();
}

internal static class ToolRegistry
{
    public static IReadOnlyList<ToolDefinition> All { get; } =
    [
        new("split-apk", "修改APK", "为应用加入分屏兼容或应用内 DPI 工具", Resource.Drawable.ic_split,
            activity => new SplitApkPage(activity)),
        new("auto-scale", "应用自动缩放", "为多个应用分别设置缩放比例，打开时自动生效", Resource.Drawable.ic_text_size,
            activity => new AutoScalePage(activity)),
        new("force-landscape", "强制锁定横屏", "开启后持续保持横屏，可随时停止", Resource.Drawable.ic_landscape,
            activity => new ForceLandscapePage(activity)),
        new("hud-lyrics", "HUD 歌词桥", "把正在播放的音乐同步歌词送到车机 HUD", Resource.Drawable.ic_hud_lyrics,
            activity => new HudLyricsPage(activity)),
        new("adb-install", "安装 APK", "Shizuku 本机安装，或通过 ADB 安装到其他设备", Resource.Drawable.ic_adb_install,
            activity => new AdbInstallPage(activity)),
        new("background-boot", "后台与开机", "保持后台，并在开机或快速唤醒后恢复已开启功能", Resource.Drawable.ic_background,
            activity => new BackgroundBootPage(activity))
    ];
}
