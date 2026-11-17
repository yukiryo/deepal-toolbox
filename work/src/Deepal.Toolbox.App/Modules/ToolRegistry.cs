using Deepal.Toolbox.App.Modules.SplitApk;
using Deepal.Toolbox.App.Modules.AdbInstall;

namespace Deepal.Toolbox.App.Modules;

/// <summary>当前发行版内置的真实工具。首页、菜单和路由统一使用这份注册表。</summary>
public sealed class ToolRegistry
{
    public IReadOnlyList<IToolModule> Tools { get; } = [new SplitApkModule(), new AdbInstallModule()];

    public IToolModule? Find(string id) => Tools.FirstOrDefault(tool => tool.Id == id);
}
