# 许可与来源记录

`LADB-native-Apache-2.0.txt` 是 LADB 固定提交的 `app/src/main/jniLibs/LICENSE` 原文。LADB App 主许可不在本次使用范围内，没有复制其业务代码。

`Google-platform-tools-34.0.0-NOTICE.txt` 从 Google 固定版本的 Windows ZIP 中原样提取；`Google-platform-tools-36.0.0-NOTICE.txt` 从本工作区已有官方 36.0.0 包原样复制。这些是上游完整聚合 NOTICE，包含比本次采用文件更多的组件；它们不是针对 Android 供应商构建的精确链接清单。下载 ZIP 的来源、指纹及保留方式记录在 `../deps.json`。

`aosp-34/` 收录对应 `platform-tools-34.0.0` 标签解析出的固定提交许可原文。收录对象包括 ADB 主体之外的 libusb、libsepol、libselinux、BoringSSL、Openscreen、mDNSResponder、Brotli、LZ4、Zstd、Protobuf、Abseil、PCRE2、zlib 和 C++ runtime；逐项结果与下载失败记录见清单。

以下是收录材料的许可，不能据此推断所选 LADB 34.0.0 的完整链接清单。实际双 ABI ELF 已证实包含 libusb 实现；libselinux / libsepol 的链接目前没有实证，相关材料仅作上游参考保存。详见 `LADB-34.0.0-native-evidence.md`。

主要许可边界：

| 材料 | 上游许可 |
|---|---|
| ADB / Android 主体、构建材料、Abseil | Apache-2.0 |
| libusb（LADB34 已证实包含实现） | LGPL-2.1，必须另外核实静态链接对应源码及重新链接材料 |
| libsepol（仅保存参考材料，未证实是 LADB34 依赖） | 上游材料为 LGPL-2.1，不将其套为 LADB34 的已确认许可义务 |
| BoringSSL | ISC、OpenSSL / SSLeay、MIT 及其文件内附加版权文字 |
| Openscreen、Protobuf、Zstd、PCRE2 | BSD 系列，以各上游原文为准 |
| Brotli | MIT |
| LZ4 | BSD-2-Clause |
| zlib | zlib 许可 |
| libselinux（仅保存参考材料，未证实是 LADB34 依赖） | 上游材料为 Public Domain 及原文免责 |
| C++ runtime、Windows DLL 及其他聚合组件 | 按 Google NOTICE 与各上游许可原文保留 |

`sources/` 用于保存 AOSP 34 原始源码、预编译供应商来源说明，以及核实 Windows 密钥路径所需的 Apache-2.0 官方源码快照。AOSP 原版源码不是供应商二进制完整对应源码的证明。若归档端点不可用，`SOURCE-GAPS.md` 和 `../deps.json` 会记录缺口及原始仓库 URL。

完整来源闭环目前仍有缺口，详见 `SOURCE-GAPS.md`。不要删除版权文字，也不要将“下载到了上游原版源码”写成“已经满足所有 LGPL 义务”。
