# 深蓝工具箱

当前正式基线：**Windows 0.4.17 / Android 0.4.21（code31）/ APK 内 DPI 组件 0.3.3**。本次更新 Android 自动缩放滑块轨道圆点及其拖动避让，Windows 不变。

新对话或换 agent 时，先读 **[项目交接.md](项目交接.md)**，再读 **[维护说明](docs/维护说明.md)** 和 **[发布记录](docs/发布记录.md)**。

## 版本管理

- GitHub 私有仓库：[yukiryo/deepal-toolbox](https://github.com/yukiryo/deepal-toolbox)。
- 最新正式发布：[深蓝工具箱 0.4.21](https://github.com/yukiryo/deepal-toolbox/releases/tag/v0.4.21)。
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
- `docs/`：长期维护说明与发布记录。

项目按用户要求只长期保留源码、成品和必要文档。冻结构建、验证目录、模拟器、原始日志和一次性调查材料不再留在工作区。
.NET、JDK、Android SDK 和 NuGet 缓存放在项目外的 `<BUILD_CACHE>`，避免把约 6 GB 构建环境算进项目目录。

## 构建

```powershell
.\构建.ps1 -Target Windows
.\构建.ps1 -Target Android
.\构建.ps1 -Target Dpi
.\构建.ps1 -Target Tests
.\构建.ps1 -Target Preview
```

正式 APK 除保留在 `outputs` 外，还必须复制到 `<DELIVERY_DIR>` 并核对 SHA256。Z 盘只保留当前最新版工具箱 APK；清理范围仅限本项目的旧版本和重复别名，不擅自动用户的其它文件。
