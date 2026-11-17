# ADB 门面只读审查回归

```powershell
& 'work\tools\dotnet\dotnet.exe' run --project 'work\adb-facade-tests\AdbFacadeTests.csproj'
```

通过假的 `IAdbCommandClient` 和 `IAdbDiscovery` 验证真实 `AdbInstaller`，只读取已有小型 APK 夹具。不启动 ADB、不访问5037、不扫描局域网、不执行配对。

场景：配对与当前安装目标独立；配对端口不能连接；get-state与install固定 `-s` 目标和正确参数；Success子串不成功；非零退出码不成功；连接后验证状态取消/失败时清理刚建立的连接。

`review-results.log` 是修复前结果：5/7，取消及unauthorized路径留下连接。根任务增加独立3秒清理token和目标disconnect后，`review-results-green.log` 为7/7通过。

Windows配对GUID候选选择、页面生命周期和原生进程参数仅作源码审查，未运行Windows原生ADB，也未将这些控制台测试表述为真实车机或Windows UI验收。
