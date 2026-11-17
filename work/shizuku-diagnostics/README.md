# 安卓统一诊断组件

`dev.deepal.toolbox.diagnostics.ToolboxDiagnostics` 为自动缩放、本机 APK 安装和工具箱提供同一份私有事件日志。生产入口为 `toolbox-diagnostics.jar`，不包含测试、Android 替身或 Shizuku 依赖类。

```java
ToolboxDiagnostics.init(context);
ToolboxDiagnostics.event("autoscale", "connect-timeout", "permission=granted");
ToolboxDiagnostics.error("installer", "install-failure", exception);
String txtPath = ToolboxDiagnostics.export(context); // 后台调用，返回 cache 内 UTF-8 TXT 路径
```

- `init/event/error` 不向业务调用方抛异常。初始化和文件读写由一个日志线程处理，队列最多 64 条，拥堵后丢弃新任务；不让日志写盘拖住服务绑定、业务时钟或安装。错误保留最多 8 层原因，每层一个有界栈帧，优先保留 `Caused by`。
- 私有 `files/toolbox-diagnostics` 中最多两个事件文件，每份 128 KiB，每条（含换行）不超过 4 KiB，重开仍能读到最近事件。未调用 `init` 的事件可能丢弃。
- `export` 先输出设备/Android/应用及 Shizuku 版本、运行权限，再输出可归属本工具的系统启动异常，最后附最近本地事件。完整报告不超过 192 KiB。私有缓存中固定一个导出文件，再次导出覆盖该缓存文件；界面保存副本由 Android 层负责。
- 自动记录本身不读取系统日志。只有显式导出、主 Shizuku Binder 可用、已经授权且服务 API 恰为 13 时，才调用官方 AIDL `IShizukuService.Stub.asInterface(Shizuku.getBinder()).newProcess(...)`。没有反射私有 `Shizuku.newProcess`，没有新增 UserService/launcher，也不调用绑定、安装、缩放、授权请求或设置写入。

固定只读命令使用 `/system/bin/logcat -d -v threadtime -t 600 -b main -b system`，并限制为 Shizuku 启动器、UserServiceManager 与 AndroidRuntime 标签。stdout 最多读取 256 KiB，stderr 最多 4 KiB；原始 logcat 只在内存中筛选，不写入文件。到达读取上限时会明确说明可能缺少较新的记录，不承诺读取完整系统日志。

筛选以 `dev.deepal.toolbox`、现有 `autoscale/installer` 服务与独立 Starter 进程上下文为依据。共享 Manager PID 不作为全局放行条件；保留本工具异常块的类型、`Caused by` 和相关系统栈帧，排除其它包的启动与崩溃块。输出优先选择最近的完整异常块，块内保留原顺序。官方现有原始源码已核对 `ShizukuServiceStarter` 标签和小写 `starting service` / `unable to start service` 消息。

所有包信息/权限查询、AIDL 进程创建、PFD 获取、stdout/stderr 读取和远程清理共用约 6 秒期限。本地日志读取另最多等待 200 ms。远程采集最多一组，线程上限为一个控制、两个读取、一个清理；本地日志另有一个线程。无法强制中断的 Binder/文件调用若仍未返回，会继续占用该组，后续导出立即显示 `busy` 并保留本地导出能力，避免反复创建卡住的线程。迟到的远程进程/PFD 仍登记清理；清理也可能被系统阻塞，报告会说明期限或繁忙状态。

密码、JSON 引号凭据、命令行 token（等号/空格参数）、Basic/Bearer 凭据、URI、签名/ADB/其它私有绝对路径、长密钥和疑似 APK 内容默认遮盖。日志调用方仍应只传阶段、短操作 ID、状态与异常，不主动传文件内容、用户账号、APK 路径或 URI。组件不收集设备序列号、不联网、不上传。

## 构建和针对性检查

```powershell
.\build.ps1
.\tests\run.ps1
.\tests\run-api.ps1
```

构建使用项目已有 JDK21/SDK36，Java release 8，以及兄弟目录 `shizuku-auto-scale/deps` 中已固定 SHA256 的官方 `api/provider/aidl/shared-13.1.5.aar` 和仅编译使用的 `annotation-1.3.0.jar`。不下载新依赖。构建先编译真实 Android/AIDL 接口，再以固定 ZIP 时间生成 canonical JAR；输入指纹在 `build/build-inputs.json`。SDK 文档标明旧进程接口计划在 API14 移除，所以 API14 及以后会给出本地日志与可读说明。

针对性 JVM 检查包括轮转/重启读取、异常归属/跨包隔离、敏感内容遮盖、UTF-8/字节限额、创建/描述符/读取/清理阻塞、真实 facade 导出、失权/无服务/未来 API、日志盘阻塞、171 KiB 报告、真实 6 秒远程超时和迟到资源清理。替身只覆盖 Android/官方 Binder 边界，文件和筛选、限额、并发/超时、报告生成运行真实生产实现。测试数据显式放在本目录 `build` 下，不扫描或清理系统临时目录。

这是诊断能力，不等于已修复或已确认 L06 车机底层启动根因。此轮不操作 ADB、设备或模拟器；既有设备运行验收边界保持。
