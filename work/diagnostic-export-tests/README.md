# 诊断日志导出：宿主工作流验证

从 `<REPO_ROOT>` 运行：

```powershell
.\work\tools\dotnet\dotnet.exe run --project .\work\diagnostic-export-tests\DiagnosticExportTests.csproj --configuration Release
```

此项目直接编译生产 `DiagnosticExportWorkflow.cs`，不使用 Android、设备、ADB 或模拟器。文件输入/输出使用本目录 `runs/<唯一ID>` 的真实 UTF-8 文件；外部文件保存器入口使用最窄的开流函数替身，实际后台开流、复制、关闭、超时和所有权仍运行生产代码。成功清理前会验证绝对路径在明确测试根内；失败目录保留。

当前 11/11 通过，记录为 `green.txt`：

- 取消保存不返回成功，也不删除已收集日志。
- 保存后的 UTF-8 字节一致，输出流确实关闭；开流 IO 失败明确落入保存失败。
- 无文件选择器时返回显式复制回退所需的日志文件。
- 同一实例重复点击不启动第二次收集；收集超时后 UI busy 解除，未完成底层任务仍占用收集槽。
- 页面生命周期取消后，迟到的收集结果不能打开选择器。
- Activity 重建后，另一 workflow 实例也不能绕过旧 JNI 或旧开流任务；底层结束后可重新操作。
- 旧文档回调不能完成新请求；并发选择器不能覆盖旧 TCS，启动失败释放其槽。
- 剪贴板文本最多 65,536 个字符，截断标记算在限制内，不切开 UTF-16 代理项。

`red.txt` 是无实现占位时的 0/10 失败证据；`red-process-lease.txt` 是第一次实例隔离实现的 9/11：跨 Activity 的 JNI 与 IO 所有权两项失败。随后将诊断专用 lease 和未结束任务槽改为进程级，保持 UI busy 为每实例，得到最终 11/11。

这些测试没有证明 Android 文件选择器、车机剪贴板或 Java/JNI 的实际运行兼容。JNI接口的最终类/签名、Android C# 编译、正式签名及最终包内接线由整合任务单独核验。本模块没有重跑既有安装/缩放/横屏完整矩阵。
