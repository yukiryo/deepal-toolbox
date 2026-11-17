using Microsoft.UI.Xaml.Controls;

namespace Deepal.Toolbox.App.Modules.AdbInstall;

public sealed class AdbInstallModule : IToolModule
{
    public string Id => "adb-install";
    public string Title => "ADB安装";
    public string Description => "搜索局域网设备，连接车机并安装APK。";
    public string Category => "设备工具";
    public string IconGlyph => "\uE896";
    public Page CreatePage(ToolContext context) => new AdbInstallPage(context);
}
