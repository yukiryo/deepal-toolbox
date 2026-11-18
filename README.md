# 深蓝工具箱

深蓝工具箱是给深蓝 L06 使用的 Windows / Android 工具集。Windows 负责修改 APK 和 ADB 安装；Android 额外提供应用自动缩放、强制锁定横屏、保持后台、安装 APK 和诊断日志导出。

当前正式基线：**Windows 0.4.17 / Android 0.4.22（code32）/ APK 内 DPI 组件 0.3.3**。0.4.22 新增 Android 开机自启；Windows 不变。

| 平台 | 主要功能 |
| --- | --- |
| Windows | 修改 APK、ADB 安装 |
| Android | 修改 APK、安装 APK、应用自动缩放、强制锁定横屏、保持后台、开机自启 |
| APK 内 DPI | 在目标应用内调节 DPI 和整体页面缩放 |

详细使用步骤见 **[深蓝工具箱-使用说明](outputs/深蓝工具箱-使用说明.md)**；长期维护结论和验收边界见 **[发布记录](docs/发布记录.md)**。

## 版本管理

- GitHub 私有仓库：[yukiryo/deepal-toolbox](https://github.com/yukiryo/deepal-toolbox)。
- 最新正式发布：[深蓝工具箱 0.4.22](https://github.com/yukiryo/deepal-toolbox/releases/tag/v0.4.22)。
- 用户可见变化与版本基线：[CHANGELOG.md](CHANGELOG.md)。
- 提交、标签和 Release 流程：[GitHub 版本管理](docs/GitHub版本管理.md)。
- Git 只跟踪源码、必要组件和文档；EXE、APK、源码 ZIP 通过 GitHub Releases 分发，Android 发行签名不会上传。

## 目录

- `work/src/`：Windows、Android 和共享 Core 的正式源码与测试。
- `work/adb-tools/`：双端内置 ADB 原生组件和许可。
- `work/shizuku-*/`、`work/dpi-runtime/`：Java 桥接、DPI 组件源码和必要依赖。
- `work/tools/android-app-signing/`：私密发行签名，不进入公开源码。
- `outputs/`：当前 Windows EXE、Android APK、Android 源码 ZIP、使用说明和 SHA256，共 5 个文件；本机保留正式成品，Git 只跟踪说明和 SHA256，安装包进入 GitHub Releases。
- `构建.ps1`：Windows/Android/Dpi/Tests/Preview 构建入口。
- `docs/`：长期维护说明、发布记录和 GitHub 版本管理规则。

仓库只长期保留源码、成品说明和必要文档。冻结构建、验证目录、模拟器、原始日志和一次性调查材料不进入工作区。
.NET、JDK、Android SDK 和 NuGet 缓存放在项目外的 `<BUILD_CACHE>`，避免把约 6 GB 构建环境算进项目目录。

## 构建

```powershell
.\构建.ps1 -Target Windows
.\构建.ps1 -Target Android
.\构建.ps1 -Target Dpi
.\构建.ps1 -Target Tests
.\构建.ps1 -Target Preview
```

构建依赖项目外的本地 .NET、JDK 和 Android SDK 环境；这些工具和 NuGet 缓存放放在 `<BUILD_CACHE>`。构建结束后清理 `bin`、`obj`、Java `build` 和 `work/publish`，不把中间产物当成品。

正式 APK 除保留在 `outputs` 外，还必须复制到 `<DELIVERY_DIR>` 并核对 SHA256。Z 盘只保留当前最新版工具箱 APK；清理范围仅限本项目的旧版本和重复别名，不擅自动用户的其它文件。

## 版本边界

- 每个正式 Android 发行必须递增 `versionCode`，不能覆盖当前通用成品或共享源码。
- 标签一经推送不改写；需要修正时发布更高版本。
- 实车验收、模拟器运行、宿主测试和编译通过必须分开记录，不能互相代替。
- 0.4.22 的开机恢复、Shizuku 等待和目标应用接管仍未验收；0.4.21 的轨道圆点点击、拖动阻尼、轻触反馈、车机字体、窄屏布局和实车保存仍未验收。
