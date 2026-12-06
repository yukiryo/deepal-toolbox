# 第三方开源组件与预置资产说明

**深蓝L06工具箱 (Deepal L06 Toolbox)** 主体源码与自行编写的组件基于 **GNU GPL-3.0** 协议开源，完整协议全文见仓库根目录 [`LICENSE`](../LICENSE)。

以下列出本项目构建与打包过程中引入的第三方依赖、原生库与随包预置资产说明：

## 一、第三方依赖与原生组件

| 组件 | 用途 | 上游许可 | 本目录收录文件 |
|---|---|---|---|
| AndroidX / Material Components / Kotlin Coroutines / Okio 等构建依赖 | 原生 UI、协程并发与常规 Android 基础能力 | Apache License 2.0 | [`Apache-2.0.txt`](Apache-2.0.txt) |
| [Shizuku API](https://github.com/RikkaApps/Shizuku-API) (`13.1.5`) | 免 ROOT 系统权限桥接（应用缩放、强制横屏与静默安装） | MIT（部分构建材料含 Apache-2.0） | [`Shizuku-API-MIT-LICENSE.txt`](Shizuku-API-MIT-LICENSE.txt) |
| [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass) (`6.1`) | Android 隐藏 API 访问兼容层 | Apache License 2.0 | [`AndroidHiddenApiBypass-6.1-Apache-2.0-LICENSE.txt`](AndroidHiddenApiBypass-6.1-Apache-2.0-LICENSE.txt) |
| 双架构原生 `libadb.so` (`arm64-v8a` / `x86_64`) | 内置无线调试 CLI 传输能力，取自 [LADB](https://github.com/tytydraco/LADB) 固定提交 `e11b862cb4a984c6b3eccadf765b1e4dc2ab9cdd` 的预编译原生二进制 | Apache License 2.0（上游原生包另静态包含 `libusb`，属于 LGPL-2.1 边界） | [`LADB-native-Apache-2.0.txt`](LADB-native-Apache-2.0.txt)、[`Google-platform-tools-34.0.0-NOTICE.txt`](Google-platform-tools-34.0.0-NOTICE.txt) |

> **关于预编译 `libadb.so` 与 `libusb` 边界说明**：当前内嵌的 `libadb.so` 源自上游 LADB 仓库的预编译产物，经二进制检查其静态包含了 `libusb`（LGPL-2.1）实现。本目录保留对应的上游声明 `LADB-native-Apache-2.0.txt` 与 `Google-platform-tools-34.0.0-NOTICE.txt`，后续版本将评估替换为自行从源码可复现编译且移除 `libusb` 的无 USB 轻量原生构建。

---

## 二、随 APK 预置的功能资产说明

为了在车机端实现离线 APK 改造及车机主页媒体卡片兼容，安装包 `android/app/src/main/assets/` 内包含以下两项自研预置二进制资产（均未收集网络信息，对应源码与协议说明随公开仓库保留）：

1. **`assets/runtime.dex`（附带 `assets/runtime.sha256`）**：
   - 用途：本地修改第三方 APK 注入「应用内 DPI 调节悬浮球」时嵌入目标包的独立轻量运行时组件，完全在车机本地运行，与工具箱本体进程隔离。
2. **`assets/bridge/template.apk`（附带 `template.sha256` 与 `slots.json`）**：
   - 用途：用于「主页媒体卡片」功能的占位桥接模板包，内置固定包名 `dev.deepal.medicard.bridge.tpl` 与 Provider 标识 `dev.deepal.medicard.bridge`。
   - 机制：开启「主页媒体卡片」后，工具箱按车主选择的车机桌面空闲媒体槽位包名，在车机本地基于该模板修改清单包名并用本机调试身份重签安装，仅向车机桌面发布当前播放媒体会话，无界面入口（无 `launchable-activity`），并在每轮构建验证脚本中强制校验 `template.sha256` 一致性。
