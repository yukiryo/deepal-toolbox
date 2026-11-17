# 直接系统安装的宿主验证

运行 `powershell -File work/shizuku-apk-install/tests-direct/run.ps1`。不需要或启动设备、ADB、模拟器或用户 APK。

`DirectInstallEngineTests` 执行生产纯 Java 协调器，只替代外部系统 Session 和流边界。它验证单操作、精确字节写入、只有匹配系统回调能成功、错误/缺失 session 或 status、旧操作回调、额外确认、取消/超时、create/open 迟到清理、提交与清理 Binder 挂起、固定工作线程上限，以及输入长度与 fsync 失败。宿主可控单调时间仅用于快速推进真实生产期限分支。

`DirectPlatformTests` 执行生产 Android 平台端口和四接口 JNI 桥，Android/Shizuku 由边界替身提供。原始返回 Binder 故意丢失父对象的代理身份；漏掉 package、installer、session 任意一层包装会被模拟系统拒绝。验证私有 FD 和 own-user/shell 参数、有限隐藏接口开放、系统回调、默认替换语义、拒绝其它用户/非法身份，以及 Android26/33 的四接口委托。

首个生产行为断言在实现前真实失败，记录在 `work/shizuku-install-connection-fix-verification/direct-engine-red.log`。本套验证不证明 ART 的隐藏接口兼容、L06 车机安装或系统实际结果回调；这些仍需要后续真实设备验收。

当前还单独执行可选日志库缺失、初始化抛异常和初始化永久挂起三种真实反射边界。日志投递使用固定单线程和有界队列，测试证明记录失败或阻塞不会改变安装结果、锁或独立时钟。协调器另测PENDING会话清理失败后拒绝新请求、防止当前进程内累积未清理session。

旧 `tests/run.ps1` 的178项单独保留，范围是原 UserService/pm 后端；不能将它们当成新直接安装后端的设备证据。`run-bridge.ps1` 显式排除三份直接后端源码，保留并行日志任务的原桥诊断修改。
