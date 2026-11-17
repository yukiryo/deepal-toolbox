# 分应用横屏

Android0.4.10/code20，在0.4.7正式输入上增加指定单应用模式，并纳入用户最新透明背景/真正蓝圆前景图标修复（独立图标包预留0.4.9/code19）。Windows仍0.3.4、DPI组件仍0.3.3，安装/自动缩放Java服务版本16/12与JAR不变。初始DPI0、组件首次200%、侧栏继续保留。

## 入口与结构

原「强制锁定横屏」中选择全局或指定应用。用户显式开启前台监测服务；指定应用模式要求悬浮窗与Usage Access，全局仅要求悬浮窗。选择由独立SharedPreferences保存，Enabled不持久化，不自启。

- ForceLandscapePage：MD3范围、应用选择、权限和Enabled/Active分开状态；释放页面不停止服务。
- ForceLandscapeService：specialUse前台服务、通知停止、状态发布、750ms采样，保留原窗口owner与停止重试。
- LandscapeAndroidAccess：公开AppOps/UsageEvents与launcher查询，不初始化其它Shizuku模块。
- LandscapeForegroundTracker：1/2生命周期事件按完整批次归约、重叠去重、旧组件防护、900ms暂停宽限。
- LandscapeQueryWindow：短重叠查询、时钟回退epoch更新、长锁屏后保留5秒近事件，防漏掉下一次Tick之前的resume。
- LandscapeMonitor：监测Enabled与实际Active分离，进入/退出、锁屏、失权、未知查询及停用逻辑。
- 原LandscapeLockController/Ownership：实际窗口附着与失败清理所有权，沿用并回归。

仅使用公开API，不使用隐藏instanceId、无障碍、Root/Shizuku或WRITE_SETTINGS。事件只保留在会话内存，不记录完整使用历史。UsageEvents不是实时焦点窗口接口，通知抽屉不视作退出，不承诺分屏/多显示器焦点或全部OEM策略兼容。

## 构建与测试

本轮正式输入按 `work/per-app-landscape-verification/frozen-inputs.json` 冻结于 `work/publish/android-per-app-landscape-0.4.10/frozen-inputs`，不从旧0.4.1快照回退其它功能。构建入口为本轮 `build-frozen.ps1`，引用本机工具和受保护官方签名资料；公开源码包不包含这些工具或身份。公开包按逻辑路径 `src`、`adb-tools`、两Shizuku目录同级，准备.NET10/Android36/JDK21及自己的发行签名后构建Android项目。

宿主测试直接链接正式纯C#生产类：

```powershell
dotnet run --project per-app-landscape/tests/PerAppLandscapeTests.csproj -c Release
dotnet run --project per-app-landscape/query-tests/QueryWindowTests.csproj -c Release
dotnet run --project force-landscape/tests/ForceLandscapeTests.csproj -c Release
```

本轮逻辑40/40、查询窗口5/5、原窗口12/12通过。RED→GREEN日志随测试保存；它们不代替真实前台识别、横屏、权限及通知的设备验收。本轮API34新自有环境与实际范围见 `verification/per-app-landscape`（开发目录 `work/per-app-landscape-verification`）。其它模块设备验收未完成的历史边界继续保留，不随本轮测试被改成通过。

本轮不改变DPI DEX、系统旋转/密度设置或目标APK。系统设置不变测试段不穿插UiAutomation，因其在自动旋转关闭时的连接/断开会写USER_ROTATION；诊断保留在旧横屏证据中。新QA一律用新userdata、独立ADB端口、两个自有固定竖屏探针，排除私钥、SDK和原始设备记录。

最终静态210/210、42份生产编译指纹通过。API34设备核心进入/退出/重进、页面与通知停止等13项通过，计划19项中另6项未执行，runtime结果为incomplete；未用旧15/15补齐。宿主进程/端口与用户ADB身份清理核对通过，最后客体设置未读回/未确认恢复。详见随包新报告，不把宿主纯类/静态核对当全部设备兼容保证。包内src/README保留基底模块资料，当前版本与本功能以本页和新报告为准。
