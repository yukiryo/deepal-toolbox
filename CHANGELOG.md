# 更新日志

本文件记录用户可见变化、正式版本基线和交付指纹。正式安装包通过 GitHub Releases 分发，源码提交不保存大体积成品。

## [0.5.0] - 2026-11-18

### 变更

- 以 `Kotlin` 为主分支发布 0.5.0，完全舍弃 Windows 版本，只保留原生 Android 应用；历史 C# 版本保留在 `CSharp` 分支。
- 用 Kotlin、Jetpack Compose、Material 3 和 Android Gradle Plugin 重建应用外壳、六个工具入口、服务、偏好迁移和统一诊断日志。
- 删除旧 .NET for Android、C# Core、Java 桥接源码、旧测试、Windows 工程与双端构建脚本；按精简原则共用页面组件、服务通知和日志入口。
- 保留包名 `dev.deepal.toolbox`、官方 v2/v3 签名、圆形启动图标、DPI `runtime.dex`、Shizuku 外部依赖、HiddenApiBypass 与双 ABI `libadb.so`。

### 验证

- `:app:compileDebugKotlin`、`compileReleaseKotlin`、`:app:assembleDebug`、`:app:assembleRelease` 成功。
- 宿主单元测试 4/4 通过；release APK 静态核对包名/版本/SDK/图标/非 .NET/双 ABI/DPI DEX/v2/v3 签名通过。

### 尚未验收

- 没有模拟器或 L06 实车运行；隐藏窗口自动缩放、Shizuku 直接安装、ADB 远程配对、车机私有 HUD DSI、开机恢复和诊断不可写场景均未完成设备验收。

### 发布

- GitHub 私有仓库 `v0.5.0` 标签与 Release 已发布；4 个 Release 资产已下载并逐项核对 SHA256。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 16,205,896 字节 | `EA53F1D5BB26A7FF39ACE73B18766C0DA300F078402A3254B5598BFCFF8EEC82` |
| `深蓝工具箱-Android-对应源码.zip` | 5,663,598 字节 | `12E2821FECFEA534A6726F585F09154F597C19749FE2344F24B23AC2FB06812A` |
| `深蓝工具箱-使用说明.md` | 4,167 字节 | `F7D74A5E0F732065DA7D9F32B4AEE412BEE0DFC6EECA02D80A2F3CA61223DFB6` |

## [0.4.24] - 2026-11-18（历史版本）

历史 .NET for Android / Windows 双端版本；详细指纹与验收边界见已发布 Release 和项目外归档。历史结论不得自动沿用为 Kotlin 0.5.0 验收结果。
