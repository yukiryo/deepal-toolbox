# Shizuku 本机 APK 安装

这是 Android 工具箱的独立本机安装后端。它复用现有官方 Shizuku API 13.1.5 依赖与授权，使用独立、非 daemon 的 `InstallerUserService`；不会读取、启动、配置或停止自动缩放服务。当前安装服务版本为16，协议描述符仍为v1，随Android0.4.6/code16交付并保留0.4.5侧栏。

## JNI 接口

固定类名：`dev/deepal/toolbox/installer/ApkInstallBridge`。

| 静态方法 | JNI 签名 | 含义 |
| --- | --- | --- |
| `state(Context)` | `(Landroid/content/Context;)Ljava/lang/String;` | 读取 Shizuku 与本次安装状态；不会绑定服务 |
| `requestPermission(Activity)` | `(Landroid/app/Activity;)V` | 请求官方 Shizuku 授权，requestCode为6204；已授权时不启动服务 |
| `begin(Context, String)` | `(Landroid/content/Context;Ljava/lang/String;)Ljava/lang/String;` | 从本次应用私有缓存里的普通、非空`.apk`文件开始一次异步安装 |
| `cancel(Context, String)` | `(Landroid/content/Context;Ljava/lang/String;)Ljava/lang/String;` | 对匹配的operationId请求取消，等待清理后才释放busy |

`state`、`begin`、`cancel`共用平面JSON：

```json
{
  "installed": true,
  "running": true,
  "granted": true,
  "supported": true,
  "busy": false,
  "operationId": "",
  "phase": "idle",
  "status": "准备安装到本机",
  "error": "",
  "exitCode": null,
  "output": "",
  "cleanupComplete": true,
  "accepted": true,
  "packageName": ""
}
```

`phase`为`idle/connecting/installing/succeeded/failed/cancelled`；结束结果在短暂清理期间也可能已写入phase，此时仍以`busy=true`表示当前请求持有安装槽位。`accepted=false`表示这次begin或cancel被拒绝，不会替换已有请求。`exitCode`为实际已读到的命令退出状态，无法确认时为null；最终成功必须同时有commit的exit0及独立完整行`Success`。`packageName`目前为空，由调用方已有APK检查结果展示包名。

JNI调用本身不等待安装；宿主应在后台调用并按需轮询状态。桥接的Binder工作线程、连接计时器、清理线程彼此独立。IPC与清理各使用全局固定1线程及长度2的有界队列。前次同步调用尚未返回时，新的begin会明确拒绝，提示稍后重试或重启Shizuku/工具箱；不会不断创建后台线程或无限排队。每个请求只发一次bind，35秒未连接即结束；安装阶段限120秒，随后清理最多再等5秒。没有自动重试、卸载、降级或改签名。

## 文件与安装事务

1. 应用进程校验canonical路径位于自身cache，打开只读PFD，再用fstat确认普通文件及精确长度。
2. PFD通过Binder传入独立服务，服务再次核验普通文件、长度、所属应用UID及userId。用户无法从界面指定安装用户；userId由应用`Process.myUid()/100000`得出，并与官方Context构造器提供的应用UID复核。
3. 服务工作线程使用参数数组执行以下固定命令。用户路径不进入命令，APK只通过stdin传入：

```text
/system/bin/cmd package install-create -r --user <own-user-id> -S <size>
/system/bin/cmd package install-write -S <size> <numeric-session-id> base.apk -
/system/bin/cmd package install-commit <numeric-session-id>
```

只有exit0且精确解析到唯一、非负32位十进制sessionId后才允许写入；write必须确认`Success: streamed <size> bytes`；commit必须exit0且独立行`Success`。stdout与stderr同时排空，分别最多保留16KiB；超限输出不能用于成功确认。实际`Failure [...]`保留给宿主。

直接调用`cmd package`与Android14的`pm`脚本最终进入同一个PackageManagerShellCommand，同时省去shell包装进程，便于直接持有和清理实际命令进程。

提交前失败或取消会对已知session执行`cmd package install-abandon <id>`。“提交已发出”以真实launcher成功启动commit进程为准；在runner入口取消或启动进程失败，仍会放弃尚未提交的已知会话。进程、PFD及管道都进入有界清理；未确认的清理会显示`cleanupComplete=false`及说明。提交进程真正启动后发生超时或断连，不能保证已经提交的安装被撤销，必须向用户保留“可能已完成，请检查应用列表”的结论。已读回的安装成功优先于刚到达的取消请求。

服务使用每请求唯一tag，防止旧回调操作新请求。结束时仅移除该tag对应的安装服务，并清理官方API保留的本地回调记录；不会作用于自动缩放服务。官方destroy事务的token与caller检查保持，实际官方调用契约由宿主测试执行验证。

## 构建与窄边界检查

从`<REPO_ROOT>`执行：

```powershell
.\work\shizuku-apk-install\tests\run.ps1
.\work\shizuku-apk-install\build.ps1
```

成品是本目录的`apk-install-bridge.jar`。构建复用`../shizuku-auto-scale/deps`中已锁定SHA256的官方依赖，不新增网络下载。`build.ps1`只在核对完整绝对路径和目录类型后清理本目录的`build/classes`，以固定ZIP时间生成独立jar。

测试直接编译生产Java源。事务测试替换OS命令边界；管道测试启动并回收自有Java子进程，验证stdin长度、stdout/stderr排空、真实exit、阻塞管道取消及超时；桥接测试仅替换Android/官方Shizuku边界，执行生产`ApkInstallBridge`和`InstallerUserService`。官方server的`UserServiceRecord.java.reference`被按原SHA复制到本目录build后编译，用其真实destroy实现触发生产服务清理；不是按源码字符串判断。

这些宿主检查不等于车机或用户APK实测。实际Android运行与发行验证由本轮独立验证目录记录；不要用旧缩放或横屏矩阵代替本模块的新结果。

官方语义核对来源：

- `work/shizuku-connection-verification/sdk-contract/api-source/rikka/shizuku/Shizuku.java`，公共UserService API；`newProcess`为private，不使用反射调用。
- `work/shizuku-auto-scale/deps/UserServiceRecord.java.reference`，destroy会写入`service.getInterfaceDescriptor()` token并发出16777115事务。
- [AOSP Android14 PackageManagerShellCommand](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/services/core/java/com/android/server/pm/PackageManagerShellCommand.java)，核对create/write/commit及abandon的实际输出与提交回调。
- [AOSP Android14 pm.sh](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/cmds/pm/pm.sh)，脚本内容为`cmd package "$@"`，后端直接调用其目标命令。
