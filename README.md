# 深蓝工具箱

深蓝工具箱现在是一个**只面向 Android 的原生 Kotlin 应用**，用于深蓝 L06 车机。Windows 版本已在本分支完全舍弃。

当前正式基线：**Android 0.5.4（versionCode 39）/ APK 内 DPI 组件 0.3.3**。源码位于 `android/`，使用 Kotlin、原生 Android View、Material 3 和 Android Gradle Plugin；自动缩放与 HUD 歌词桥使用独立运行库；最终 APK 不再包含 .NET / Mono 运行时。`Kotlin` 为主分支，`CSharp` 保留历史 C# 版本。

0.5.4 新增 HUD 歌词替代显示设置：纯音乐和未匹配歌词时，可分别选择默认提示、当前歌名或自定义文字；同时扩展歌词搜索来源并改善歌名、歌手和版本匹配。0.5.3 已修复 HUD 长期停在“正在匹配同步歌词”和开机自动缩放不生效的问题。

| 工具 | 作用 |
| --- | --- |
| 修改 APK | 为应用加入分屏兼容或应用内 DPI 工具 |
| 安装 APK | Shizuku / 系统安装器 / ADB 状态入口 |
| 应用自动缩放 | 多应用独立 25%～200% 比例，Shizuku 任务窗口缩放 |
| 强制锁定横屏 | 全局或指定应用前台横屏覆盖 |
| HUD 歌词桥 | 标准媒体会话、多来源同步歌词、两种替代显示设置与 TINNOVE/InCall DSI |
| 后台与开机 | 保持后台、通知、电池优化与开机恢复 |

详细使用步骤见 **[深蓝工具箱-使用说明](outputs/深蓝工具箱-使用说明.md)**；长期维护结论和验收边界见 **[发布记录](docs/发布记录.md)**。

## 版本管理

- GitHub 私有仓库：[yukiryo/deepal-toolbox](https://github.com/yukiryo/deepal-toolbox)。
- 用户可见变化与版本基线：[CHANGELOG.md](CHANGELOG.md)。
- 提交、标签和 Release 流程：[GitHub 版本管理](docs/GitHub版本管理.md)。
- Git 只跟踪源码、必要组件和文档；APK、源码 ZIP 通过 GitHub Releases 分发，Android 发行签名不会上传。
- 每个正式 Android 发行必须递增 `versionCode`，保留包名和官方 v2/v3 签名；标签一经推送不改写。

## 目录

- `android/`：Kotlin 原生 Android View 应用、Gradle 工程、必要依赖、HUD 运行库源码与宿主测试。
- `work/tools/android-app-signing/`：私密发行签名，不进入 Git。
- `outputs/`：本机正式交付目录。
- `构建.ps1`：Android、测试和清理入口。
- `scripts/verify-android.ps1`：最终 APK 静态核对。
- `docs/`：长期维护说明、发布记录和版本管理规则。
- `<BUILD_CACHE>`：项目外 Gradle、JDK、Android SDK 和依赖缓存。

## 构建

```powershell
.\构建.ps1 -Target Android -Configuration debug
.\构建.ps1 -Target Android -Configuration release
.\构建.ps1 -Target Tests
.\构建.ps1 -Target Clean
```

构建结束后清理 `android/app/build`，不把中间产物当成品。正式 APK 除保留在 `outputs` 外，还必须复制到 `<DELIVERY_DIR>` 并核对 SHA256。Z 盘只保留当前最新版工具箱 APK；清理范围仅限本项目的旧版本和重复别名，不擅自动用户的其它文件。

## 版本边界

- 编译通过、静态检查、宿主测试、模拟器运行和 L06 实车通过必须分开记录。
- 当前 0.5.4 已完成 HUD 运行库宿主测试 28/28、工具箱宿主单元测试 7/7、release 构建、APK 静态核对、DEX 关键路径核对和宿主联网取词冒烟；没有模拟器或 L06 实车运行验收。
- 自动缩放真实窗口效果、HUD 真实联网匹配与 DSI 显示、Shizuku 直接安装、ADB 远程配对和开机后 Shizuku 时序仍需按实车结果单独记录，不沿用历史结论。
