# 保持后台权限流程宿主检查

本项目直接编译正式 Android 源码中的 `BackgroundPermissionFlow.cs`。只在 Android 系统权限状态与弹出授权窗口的边界使用替身，不替换权限顺序或取消逻辑。

从 `<REPO_ROOT>` 运行：

```powershell
$env:DOTNET_CLI_TELEMETRY_OPTOUT = '1'
$env:VSTEL_TELEMETRY_OPTOUT = '1'
.\work\tools\dotnet\dotnet.exe run --project .\work\background-permission-tests\BackgroundPermissionTests.csproj --configuration Release --no-launch-profile
```

覆盖通知先于电池申请、拒绝通知仍能申请电池豁免、重复请求/重复结果、取消后的迟到结果、已授权跳过、系统窗口启动异常后的状态与重试，以及通知系统调用发生前先设置等待状态。

RED 日志记录正式流程类尚未存在时的 CS2001 编译失败；GREEN 日志记录正式类实现后的 15 项行为检查。

这些检查验证应用内授权顺序，不能代替 Android/L06 的实际通知授权框、电池豁免框或厂商后台清理行为验收。
