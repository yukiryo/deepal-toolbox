# 固定 ADB 依赖

这里仅收录原生依赖、来源记录、许可和源码材料，没有修改工具箱产品源码。

- `android/arm64-v8a/libadb.so`、`android/x86_64/libadb.so`：ADB 34.0.0，来自 LADB 固定提交 `e11b862cb4a984c6b3eccadf765b1e4dc2ab9cdd` 的原生程序目录。没有复制 LADB App 业务代码。文件虽以 `.so` 命名，实际应作为 CLI 进程执行，不应 `dlopen` 或通过 JNI 加载。
- `windows/`：从本工作区已有 Google platform-tools 36.0.0 复制 `adb.exe` 和三个 DLL，附原版 `NOTICE.txt`、`source.properties`。原路径及复制前后 SHA-256 记录在 `deps.json`。
- `licenses/`：保留上游原文许可、Google 34/36 的完整聚合 NOTICE、对应 AOSP 原始源码及来源缺口。不能把整个原生 ADB 程序只标成 Apache-2.0。
- `deps.json`：逐文件 URL、固定提交、版本、大小、SHA-256 和尚未解决的来源缺口。

Android 包装须将两个 ABI 文件作为原生程序打入 APK，保证 `extractNativeLibs=true`，安装后从 `ApplicationInfo.NativeLibraryDir` 执行。LADB 相同提交使用 `minSdk 26` 与 `useLegacyPackaging=true`；这只是上游包装证据，仍须在本产品的 API 26 / ARM64 / x86_64 环境进行实际启动、配对及安装验证。

运行时只依赖系统 `libm.so`、`libdl.so`、`libc.so`。Android 子进程的 `HOME` 与 `TMPDIR` 应指向应用自己的现存目录。Windows 的密钥和已配对记录无法靠同名环境变量隔离，详见 `windows-key-path-evidence.md`。

测试使用独立回环服务端口，关闭本机模拟器自动搜索和 mDNS 自动连接，只连接明确指定的测试目标。不要对默认 5037 执行停止或重启操作。本次依赖收录没有启动 ADB 服务或连接设备。

发布前必须检查 `licenses/SOURCE-GAPS.md`。目前还没有证据证明这些供应商预编译文件的完整对应源码、修改和重新链接材料已经齐全，因此此目录可用于集成验证，不能以现有材料宣称已完成静态 LGPL 分发义务。
