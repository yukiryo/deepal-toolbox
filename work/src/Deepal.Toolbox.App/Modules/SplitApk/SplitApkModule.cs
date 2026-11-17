using Microsoft.UI.Xaml.Controls;

namespace Deepal.Toolbox.App.Modules.SplitApk;

public sealed class SplitApkModule : IToolModule
{
    public string Id => "split-apk";
    public string Title => "修改 APK";
    public string Description => "分屏适配、加入应用内 DPI 调节工具，原 APK 保留。";
    public string Category => "应用工具";
    public string IconGlyph => "\uE8A9";
    public Page CreatePage(ToolContext context) => new SplitApkPage(context);
}
