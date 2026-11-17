# L06 兼容协议验证

只连接 `127.0.0.1` 的临时 TCP 监听端口；不启动系统 ADB、不执行参考 APK、不连接真实设备。使用 .NET 10 自带库，没有外部 NuGet 测试框架。

```powershell
& 'work\tools\dotnet\dotnet.exe' run --project 'work\adb-protocol-tests\AdbProtocolTests.csproj'
```

测试直接编译链接 `AdbModels.cs`、`L06AdbClient.cs`、`L06WireStream.cs`、`AdbHostKey.cs`，与产品共享原文件。可在命令后传测试名称片段单独运行，例如 `-- 'actual sync'`。

23 项控制台场景覆盖真实 Socket 帧：L06 常量/小端/校验/padding、Google ADB 主机密钥与预哈希 RSA 签名、明确的流确认、numeric/ASCII sync、密码授权命令证明、分段标记、临时 APK 字节、安装退出码、独立 Success 行、清理、EOF、超时、取消和 Dispose。慢响应超时场景实际等待 15 秒。

`red.log` 记录客户端未实现时的预期失败；`password-echo-red.log`/`password-echo-green.log` 记录延迟密码回显脱敏回归；`timeout-message-red.log` 记录超时文案回归；`final-results.log` 为最新完整结果。密钥组件独立 RED/GREEN 记录保留在 `key-check/`。

实现文件只负责显式选择的 L06 传统兼容连接。TLS 配对端口会明确拒绝；模拟普通 TLS 连接不被当作配对成功。真实 L06 的特定固件是否接受该兼容协议仍需实际设备验证，loopback 通过不等于实车通过。
