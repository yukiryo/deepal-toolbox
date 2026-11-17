# Shizuku 任务窗口自动缩放运行库

本目录是深蓝工具箱 Android 自动缩放模块的 Java 运行部分。仅 Android 14+、Shizuku 服务 v13+；工具箱接入官方 Shizuku API 13.1.5 UserService，以 shell/root 身份按已保存列表中每个应用的独立比例，调整当前前台任务的 requested density / screen dp。没有全局 `wm density`、显示屏密度回退、目标 APK 修改或广播控制入口。

## 本地构建与测试

从 `<REPO_ROOT>` 执行：

```powershell
.\work\shizuku-auto-scale\tests\run.ps1 -JavaDirectory .\work\tools\jdk-21
.\work\shizuku-auto-scale\tests\run-connection.ps1 -JavaDirectory .\work\tools\jdk-21
.\work\shizuku-auto-scale\tests\run-bridge-connection.ps1 -JavaDirectory .\work\tools\jdk-21
.\work\shizuku-auto-scale\tests\run-bridge-connection.ps1 -JavaDirectory .\work\tools\jdk-21 -Diagnostics
.\work\shizuku-auto-scale\tests\run-multi-app.ps1 -JavaDirectory .\work\tools\jdk-21
.\work\shizuku-auto-scale\tests\run-task-discovery.ps1 -JavaDirectory .\work\tools\jdk-21
.\work\shizuku-auto-scale\build.ps1 -JavaDirectory .\work\tools\jdk-21 -AndroidSdkDirectory .\work\tools\android-sdk
```

使用 Android 36 的 android.jar，生成 Java 8 字节码 `autoscale-bridge.jar`。build 校验 `dependencies.json` 的全部固定 SHA256，只清理本目录的 `build\classes`，拒绝链接目录。jar 时间戳固定，使用同一 JDK/输入可重复得到相同文件。`tests\red-*.txt` 保留测试先失败的证据，`tests\green-host.txt` 为最后一次 host 断言结果。host 测试不等于 Android / 车机运行验收。

0.4.2 连接修复的当前日志在 `work\shizuku-connection-verification`：原有77项任务/恢复断言保持；新增37项纯 Java 单调时钟/连接生命周期断言及7场景27项真实生产 bridge 断言。后者仅替换 Android/Shizuku 外部边界，直接执行生产 bridge，覆盖无回调、bind 阻塞期间页面超时、只解绑回调的重试、过期回调、linkToDeath失败、旧服务版本、失权后的缓存隔离。`red-production-bridge.txt` 来自0.4.1源码包中原 bridge 的实际失败，`green-production-bridge.txt` 为修复后结果。测试替身只位于 tests，不进入生产 jar。

## Android 接线

将 `autoscale-bridge.jar` 和 `deps\api-13.1.5.aar`、`provider-13.1.5.aar`、`aidl-13.1.5.aar`、`shared-13.1.5.aar` 加为不生成 C# binding 的 AndroidLibrary。`annotation-1.3.0.jar` 仅用于 Java 编译；应用已用的 AndroidX annotation 依赖即可提供相应类型。依赖均来自 Maven Central / Google Maven，URL、大小、SHA256、许可在 `dependencies.json`。Shizuku 使用 MIT；AndroidX 与 AOSP schema 参考使用 Apache-2.0。

Manifest 合并官方 `rikka.shizuku.ShizukuProvider`，authority 为实际 applicationId + `.shizuku`，`exported=true`、`enabled=true`、`multiprocess=false`、保护权限 `android.permission.INTERACT_ACROSS_USERS_FULL`。声明 `moe.shizuku.manager.permission.API_V23`，queries 包含 `moe.shizuku.privileged.api` 和 ACTION_MAIN / CATEGORY_LAUNCHER。`AutoScaleUserService` 是纯 Binder 类，无 Android `<service>` 项。

JNI ABI 是 `dev.deepal.toolbox.autoscale.AutoScaleBridge` 的六个静态方法；原五个入口保留：

```java
String state(android.content.Context context);
String apps(android.content.Context context);
void requestPermission(android.app.Activity activity);
String configure(android.content.Context context, String packageName, String appLabel, int scalePercent, boolean enabled);
String configureRules(android.content.Context context, String rulesJson, boolean enabled);
String restore(android.content.Context context);
```

`configure` / `restore` 返回即时状态；后台连接、任务探测和恢复异步进行，页面应轮询 `state`，不能把方法返回当作已生效。`state` 包含 plan 所列字段；`active` 只有连接、授权、当前配置 revision 已确认且实际 requested 值校验通过时为 true。`enabled` 是用户请求/服务确认的监测状态；`pendingRestore` 代表已知或无法排除的未完成恢复。断连时绝不沿用缓存的 `active=true`。授权弹窗只由显式 `requestPermission` 触发。

`configureRules` 接收 JSON 数组，各项 `{packageName,appLabel,scalePercent}`，每个包名唯一，比例为25～200的整数，缺省100%。整份列表、启用状态与revision在同一锁内保存/读取；旧 `configure` 是单项兼容入口。没有新列表键时把原单应用无损迁移为一项；新键存在时以其为准，已保存的空数组不会重新迁移旧标量。空列表强制停用并恢复；停用保留列表。`state.rules` 表示已保存设置，旧标量对应列表第一项；`activePackageName/activeAppLabel/activeScalePercent` 只在当前连接、当前revision、实际事务均确认后表示正在缩放的应用，不能把第一项名称当作当前应用。设置读取失败返回明确error；无法读取时不会伪造空数组。

新 revision 等待确认且运行库已就绪时，state 显示“正在应用设置”或“正在停用并恢复”，不会把已结束旧 revision 的冲突错误当作新操作失败。初始化错误、尚未完成的恢复错误与本地参数校验错误继续保留。

独立监测服务采用一次35秒的连接期限，覆盖官方30秒启动超时；不会每12秒无限重复 bind。即使连接 worker 被 bind 调用阻塞，页面 `state` 也会按单调时钟给出超时失败，提示重新启动 Shizuku 后点击“重新连接监测服务”。一轮超时后，迟到 Binder 回调保持忽略；显式重试开启新一轮。Shizuku 服务 API 1–12 会明确要求 v13+；暂时无法读取版本时明确报错，不把未知版本冒充过旧，也不盲目启动 Context 构造器。

既有 `requestPermission(Activity)` ABI 在尚未授权时仍请求授权；已经授权且监测服务未连接时改为安全重连：调用官方 `unbindUserService(..., false)` 只解除本客户端回调，再用新的 ServiceConnection / generation 接回或启动服务。重连不主动 destroy daemon、不清 journal，也不写全局 DPI；后端原有启动恢复优先机制保持。旧连接/死亡回调不能清空新 Binder。新轮和失联都会清空服务快照，ACK/active 还必须匹配当前连接 generation，避免重新授权/重连瞬间显示上轮 active。已建立 Binder 真正死亡后允许自动开启一次新轮；启动失败或超时必须显式重试，不循环启动失败进程。

## 恢复与运行边界

UserService 是 daemon，页面切换不停止它。启用期间每250ms只查询第一个focused task和锁屏状态；完整身份读取仍查询全部任务以便恢复后台旧任务。TaskInfo 的有效配置、窗口 bounds、token 不变时跳过完整 WM dump，也不写系统配置。取消原先首次候选返回和900ms固定稳定门槛，配置启用会立即安排检查；第一份合法任务快照尚无有效布局基准时保留监测，下轮再试，不把未就绪冒充已应用。密度导致重建期间前台信息短暂缺失仍有1800ms宽限；明确切到另一列表应用（包括同taskId跨包）先恢复旧事务，再按另一应用比例写入；恢复失败立即停用，不能继续缩放新目标。100%只恢复旧事务，保持当前窗口基准。切到列表外、返回桌面、锁屏和禁用均请求恢复。关闭或等待补恢复时降为1200ms，避免失败时高频全量dump。工具箱进程或 Shizuku Binder 死亡会触发恢复；若服务来不及运行，持久 journal 由下一次连接优先处理。

250ms是检查间隔，不是总生效耗时承诺。首次读原始override、journal文件/目录同步、事务前即时焦点/锁屏/任务身份复核、写入后回读全部保留；系统创建和重建窗口也需要时间。没有引入TaskStackListener、无障碍或新的权限。目标应用关闭/切换时任务token短暂缺失属于可重试过渡：保留用户开关和恢复记录，回到目标或下轮读取成功后再恢复/重应用，不再把整个自动缩放写成关闭；重试降为1200ms，避免高频全量dump。最新host证据在 `work/auto-scale-self-stop-fix-verification`，只替换Android/Shizuku I/O，执行真实生产bridge、monitor和恢复事务；不是L06实车性能或兼容验收。

直接强杀监测服务后，不承诺后台固定时间内自动重连或立即恢复。若未连接成功，回到模块按页面提示重新启动 Shizuku，点击“重新连接监测服务”，再使用“停用并恢复”；没有为此新增后台框架或权限。35秒期限限制服务建立阶段，既有已连接 IPC 和后端窗口事务机制未扩展。

真实原始值来自 Android 14 `dumpsys window --proto` 的以下路径：`TaskProto.task_fragment(31)` → `TaskFragmentProto.window_container(1)` → `WindowContainerProto.configuration_container(1)` → **`ConfigurationContainerProto.override_configuration(1)`**。`full_configuration(2)` 只用于密度与稳定 screen dp 的基准，`merged_override_configuration(3)` 不用于恢复。requested 数据缺失、层级不符、重复 task id、未知 child 变体、截断或超大 dump 均拒绝写入。原始 density / widthDp / heightDp / smallestDp 的 0 值保留继承语义；其他配置字段不在事务掩码中。

写入前将原值、拟写值、系统容器 hash、task id、user、display、realActivity、boot id 原子保存并同步到磁盘。以协议验证过的 task token 写入后，再读 requested 原值确认。恢复仅在原值已存在或当前四项精确等于本工具拟写值时进行；已知第三方修改会保存 `last-conflict.json` 并放弃所有权、停止监测，用户可以重新启用。无法读取/身份不明确则保留待恢复。同容器移屏会在确认当前值仍归本工具所有时恢复原始 override，然后停止监测；已结束/换容器/新启动系统只清理旧记录，不触碰新任务。

shell journal 位于 `/data/local/tmp/deepal-autoscale-<应用UID>/journal.json`，目录 0700 / 文件 0600；使用同目录 `.new` 文件写入与文件 fsync、能传播提交失败的 `Os.rename`、父目录 fsync，以及清理 tombstone。任一提交步骤失败时拒绝后续任务写入；未提交的 `.new` 不会当作恢复记录。旧版 AtomicFile 的 `.bak` 若存在，用同样能传播失败的 rename 恢复兼容。它不放在应用 Activity 生命周期内，不打进公开源码包。公开 Binder 仅接受本工具 UID；官方 destroy 事务另外接受本服务执行 UID / root，恢复后退出。服务版本更新必须保留 journal 兼容或明确实现迁移。

本次目标应用切换修订的 `UserServiceArgs.version` 为 Android versionCode **26**（诊断日志同值）；0.4.2连接修复为历史12，0.4.13诊断版为历史23，多应用版为历史24。每次发布含运行库改动的应用时，必须将该值同步到应用的新 versionCode，让 Shizuku 销毁旧 daemon 并加载新 APK 的类；不能只更新 APK 却继续复用旧 classloader。journal 的 schemaVersion 独立于该服务版本，本次仍为 1，保持已有恢复记录兼容。

缩放范围 25%–200%，密度按 `round(基准density × 百分比 / 100)`，结果限制 72–2560，超出时明确拒绝。宽、高、smallest 三项分别由原始 `full.screen*Dp × 基准density / 目标density` 取整计算，保留系统栏稳定区域和 smallest 的基准语义；appBounds 只用于窗口变化观测与诊断，不直接当作稳定 dp 区域。旋转、分屏或配置变化后先恢复，再按新窗口基准重算。100% 不写覆盖值，保持该窗口原始状态。目标应用自绘、资源缓存、厂商隐藏接口差异与进程中断都需要真实设备验收，不能从编译/host 测试推导兼容承诺。

## 自有 QA 诊断

生产只提供上述 JNI 状态和应用 UI；没有测试广播、导出服务、远程命令入口。设备运行数值可从自有 probe 的 Resources/Configuration、其任务 requested proto 与显示屏基线交叉核对。host 测试构建包含一个仅供自有 dump 的诊断工具：

```powershell
.\work\tools\jdk-21\bin\java.exe -cp .\work\shizuku-auto-scale\build\host-tests dev.deepal.toolbox.autoscale.WmDumpInspector <自有WM-proto文件> <自有probe-taskId>
```

它只打印指定任务的系统 hash、身份、四项 requested 值、有效密度与 appBounds 像素；不会安装到产品中。dump 原文、journal 和第三方应用信息应留在隔离 QA 目录，不进发行源码包。

官方实现参考：

- https://github.com/RikkaApps/Shizuku-API
- https://github.com/RikkaApps/Shizuku-API/blob/master/server-shared/src/main/java/rikka/shizuku/server/UserService.java
- https://github.com/RikkaApps/Shizuku-API/blob/master/server-shared/src/main/java/rikka/shizuku/server/UserServiceRecord.java
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android-14.0.0_r1/core/proto/android/server/windowmanagerservice.proto
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android-14.0.0_r1/services/core/java/com/android/server/wm/ConfigurationContainer.java
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android-14.0.0_r1/core/java/android/window/WindowContainerTransaction.java
