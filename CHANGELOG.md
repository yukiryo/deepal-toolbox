# 更新日志

本文件记录用户可见变化、正式版本基线和交付指纹。正式安装包通过 GitHub Releases 分发，源码提交不保存大体积成品。

## [未发布]

### 变更

- 新开 `codex/kotlin-android-rewrite` 分支，完全舍弃 Windows 版本，只保留原生 Android 应用。
- 用 Kotlin、Jetpack Compose、Material 3 和 Android Gradle Plugin 重建应用外壳、六个工具入口、服务、偏好迁移和统一诊断日志。
- 删除旧 .NET for Android、C# Core、Java 桥接源码、旧测试、Windows 工程与双端构建脚本；按精简原则共用页面组件、服务通知和日志入口。
- 保留包名 `dev.deepal.toolbox`、官方 v2/v3 签名、圆形启动图标、DPI `runtime.dex`、Shizuku 外部依赖、HiddenApiBypass 与双 ABI `libadb.so`。

### 验证

- `:app:compileDebugKotlin`、`compileReleaseKotlin`、`:app:assembleDebug`、`:app:assembleRelease` 成功。
- 宿主单元测试 4/4 通过；release APK 静态核对包名/版本/SDK/图标/非 .NET/双 ABI/DPI DEX/v2/v3 签名通过。

### 尚未验收

- 没有模拟器或 L06 实车运行；隐藏窗口自动缩放、Shizuku 直接安装、ADB 远程配对、车机私有 HUD DSI、开机恢复和诊断不可写场景均未完成设备验收。

## [0.4.24] - 2026-11-18（历史版本）

历史 .NET for Android / Windows 双端版本；详细指纹与验收边界见已发布 Release 和项目外归档。历史结论不得自动沿用为 Kotlin 0.5.0 验收结果。
