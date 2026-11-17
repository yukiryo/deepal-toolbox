using Deepal.Toolbox.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Deepal.Toolbox.App.Modules;

/// <summary>内置模块契约。新增功能实现此接口，再向 ToolRegistry 注册即可。</summary>
public interface IToolModule
{
    string Id { get; }
    string Title { get; }
    string Description { get; }
    string Category { get; }
    string IconGlyph { get; }
    Page CreatePage(ToolContext context);
}

public sealed record ToolContext(Window Window, Action<bool> SetBusy,
    Func<ApkInstallRequest, CancellationToken, Task> OpenApkInstallAsync);

/// <summary>接管成功后拥有安装副本；失败时仍由调用方释放。</summary>
public interface IApkInstallTarget
{
    Task AcceptApkInstallAsync(ApkInstallRequest request, CancellationToken cancellationToken = default);
}
