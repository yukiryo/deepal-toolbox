# APK ZIP 兼容回归

运行 `dotnet run --project apk-zip-compat-tests`（在源码包根目录）。仅生成并读写自有合成 ZIP，不扫描网络、不运行或安装 APK。

17 项检查覆盖样本同型的 `0x0314/0x030a` 版本声明、仅一处高字节、合法数据描述符、重写后两处版本规范化及再次处理；同时确认加密、实际 ZIP64、特殊压缩、头部不一致、错误 CRC 和数据越界继续拒绝。ZIP 格式特性版本仍按低字节保守限制到 2.0。

证据从原先 14/17，经过版本兼容修复后 16/17，补齐数据描述符情况下的本地 ZIP64 大小哨兵检查后为 17/17。第二阶段的失败证明本地 ZIP64 检查没有被其他错误提前代替。

真实文件验证入口：

```powershell
dotnet run --project apk-zip-compat-tests -- sample "原.apk" "新.apk" "report.json"
```

此入口通过真实 `ApkService` 制作分屏包并核对全部页面配置、包身份和原文件哈希，使用当前设备已有的工具箱签名身份。输出必须不存在；不覆盖输入。程序只处理文件，不安装 APK。

真实 `netease.apk` 未收入源码包。独立的逐成员解压内容、原压缩数据、清单和对齐检查在 `verification/apk-zip-compat/verify-payload.py`，官方签名检查使用 Android apksig；相关验证结果单独收录。
