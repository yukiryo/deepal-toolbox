# 深蓝工具箱源码

当前正式版本：Windows `0.4.17`，Android `0.4.17 / code27`，APK 内 DPI 组件 `0.3.3`。两端版本号已统一；Android 源码与成品未改动。

当前版本、成品指纹和验收边界以 `docs\发布记录.md` 为准。本文件只说明源码结构和构建方式。

## 项目结构

- `Deepal.Toolbox.Core`：双端共享核心，包括 APK 修改、DPI 注入、签名、ADB、网络发现和业务模型。
- `Deepal.Toolbox.App`：Windows WinUI 3 / Fluent 2 界面。
- `Deepal.Toolbox.Android`：Android .NET / Material 3 工具箱界面和服务。
- `Deepal.Toolbox.Tests`：与 UI 解耦的 APK 修改和核心测试。

Android 构建还依赖同级目录：

- `..\adb-tools`：双端 ADB 原生组件和许可。
- `..\shizuku-auto-scale`：自动缩放 Java 桥接和依赖。
- `..\shizuku-apk-install`：Shizuku 直接安装 Java 桥接和依赖。
- `..\shizuku-diagnostics`：统一诊断日志 Java 桥接。
- `..\dpi-runtime`：注入目标 APK 的 DPI 组件源码与运行时。

不能只复制 `src` 就构建 Android；`adb-tools`、Java 桥接 JAR 和依赖必须与 `src` 保持当前目录关系。

## 构建

项目根目录：

```powershell
.\构建.ps1 -Target Windows
.\构建.ps1 -Target Android
.\构建.ps1 -Target Dpi
.\构建.ps1 -Target Tests
.\构建.ps1 -Target Preview
```

构建环境和 NuGet 缓存位于项目外 `<BUILD_CACHE>`。Android 签名使用 `work\tools\android-app-signing` 私密资料；不得把密钥、密码或签名配置写入公开源码包。

Windows 正式发布参数：

```powershell
dotnet publish .\Deepal.Toolbox.App\Deepal.Toolbox.App.csproj -c Release -o .\publish\windows
```

Android 根构建会先编译三个 Java 桥接，再执行正式签名构建。DPI 构建后会更新：

- `Deepal.Toolbox.Core\Dpi\runtime.dex`
- `Deepal.Toolbox.Core\Dpi\runtime.sha256`

## 产品语义

- 工具箱“界面大小”只缩放工具箱自身 UI。
- “应用内 DPI”会把组件加入目标 APK，安装后在目标应用内调节，不改系统 DPI。
- “应用自动缩放”通过 Shizuku 调整目标应用前台任务窗口，不改目标 APK。
- “强制锁定横屏”通过前台服务和方向覆盖窗口实现，不写系统旋转设置。

三者互不替代，也不能和修改 APK 中的 DPI 组件混写。

## Android 图标

用户固定要求：所有版本采用圆形设计，蓝底白色工具箱标识，透明边角。

- 普通图标和 `roundIcon` 必须正圆。
- API26+ 主自适应图标使用透明背景 `#00000000`，蓝色正圆绘制在前景。
- 发布前从最终 APK 核对主 `icon`/`roundIcon`，检查方形、圆角方形、圆形遮罩下圆外透明。

## 测试

- `构建.ps1 -Target Tests` 会生成 APK 编辑器夹具并运行核心测试。
- `..\adb-protocol-tests`、`..\network-discovery-tests`、`..\ipv6-*` 等为独立宿主测试。
- `..\multi-app-auto-scale-tests`、`..\background-*`、`..\diagnostic-export-tests` 覆盖对应业务模型。

测试不应隐式运行真实网络扫描、配对、安装或用户设备操作。

## 已知边界

- 0.4.17 新滑块的实车触摸、吸附手感和保存未验收。
- 系统强制停止、Shizuku 被杀或厂商深度清理仍可能中断后台功能。
- 内置 ADB 34 的 ELF 不支持 16KB 内存页，Android 16 兼容仍有依赖限制。
- 修改 APK 不会自动更新已安装目标应用；需要重新修改并安装。
