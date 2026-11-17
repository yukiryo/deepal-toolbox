# 本轮宿主回归记录

记录只陈述本轮已经执行的检查，不代表Android设备运行验证。

- 首次事务测试在生产骨架的`Session installer is not implemented`处失败；实现后`InstallSession`38项断言通过。
- 首次真实子进程管道测试在`Process stream runner is not implemented`处失败；实现后`PmProcessRunner`14项断言通过。
- 首次连接时钟测试在`only one bind is sent per operation`处失败；实现后`InstallJob`15项断言通过。
- 清理补充回归先在`cleanup also clears the official API's retained client connection record`处失败；修复为销毁本次远端服务后另行清除本地回调记录。官方API13.1.5的remove=true分支不会清除该本地记录。
- 生产桥接与服务检查包含官方`UserServiceRecord`真实destroy实现；官方源码会写interface token，因此保留生产服务的token校验，没有根据猜测移除它。
- 提交边界回归先在`an IOException before the real commit launch does not mark the session committed`处失败；修复为实际launcher返回后才标记commit已发出。`InstallSessionLaunch`使用真实自有Java子进程覆盖启动失败、runner入口取消和真正启动后取消，共16项断言。
- 不可中断Binder回归先在`a nonreturning old Binder call rejects retries instead of adding executors or queue entries`处失败；修复为全局固定、队列有界的IPC与cleanup执行器，并在前次调用未返回时拒绝新begin。测试分别阻塞绑定与清理调用，重复请求不增执行器或队列，最终由外部闸释放。

统一复跑入口为本目录`run.ps1`，包含生产事务、连接时钟、真实子进程以及生产桥接/服务边界检查。编译输出与临时自有文件只在`../build`；测试不会调用ADB或运行用户APK。
