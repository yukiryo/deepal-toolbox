# Windows ADB 密钥路径核实

结论：独立 `-L` / `-P` 端口只隔离服务监听。`HOME`、`ANDROID_USER_HOME`、`ANDROID_SDK_HOME` 和 `ADB_VENDOR_KEYS` 不能让所核调用链停止使用 Windows 用户 `.android` 目录。未经修改的现有官方 CLI 没有查到可覆盖该路径的命令参数。

固定源码证据来自 AOSP `android-16.0.0_r1`，ADB 仓库提交 `ce023afef190b0cea7f8939e9dd5ee3ee79b137b`：

- `adb_utils.cpp:275-287`：Windows 分支使用 `SHGetFolderPathW(NULL, CSIDL_PROFILE, NULL, 0, path)`。非 Windows 分支才在 289 行读取 `HOME`。
- `adb_utils.cpp:310-319`：`adb_get_android_dir_path()` 直接调用 `adb_get_homedir_path()`，追加 `.android`，目录缺失时创建。该函数没有其他环境变量覆盖逻辑。
- `client/auth.cpp:205-225`：默认私钥路径是该目录下的 `adbkey`；不存在时调用 `generate_key()`。
- `client/auth.cpp:413-429`：`adb_auth_init()` 先加载或生成默认用户密钥；随后才读取 `ADB_VENDOR_KEYS` 并添加其他密钥。该变量不能替代或禁用默认用户密钥。
- `client/adb_wifi.cpp:97-98`：已配对记录路径同样来自 `adb_get_android_dir_path()`，文件名 `adb_known_hosts.pb`；配对成功后在 252-253 行写回记录。

原文快照保存在 `licenses/sources/windows-key-path-evidence/`；来源 URL 和 SHA-256 见 `deps.json`。

针对工作区现有 36.0.0 `adb.exe` 的只读 PE 字符串检查还确认：包含 `SHGetFolderPathW`、`ADB_VENDOR_KEYS`，不包含 `ANDROID_USER_HOME` 或 `ANDROID_SDK_HOME`。公开 AOSP 仓库未能解析 `platform-tools-36.0.0` 标签，因此这里没有声称该 Android16 源码就是现有 36.0.0 EXE 的精确构建输入；当前 main 与上述调用链一致。

因此，要满足“测试不写用户 `.android`”，本次不应启动 Windows 原生 ADB 服务或做 Windows CLI 配对测试。可先在 Android 的应用私有 `HOME` 中进行真配对验证；Windows 普通命令 wrapper、工作目录和环境变量不能改变上述结果。不要为隔离测试重定向、删除或替换系统用户 home。
