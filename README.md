<div align="center">

<img src="docs/images/logo.png" alt="深蓝L06工具箱" width="120">

# 深蓝L06工具箱

**为深蓝 L06 车机打造的原生 Android 实用工具箱**

应用自动缩放 · 强制锁定横屏 · 媒体增强（HUD 歌词 / 主页媒体卡片 / 氛围灯律动 / 桌面灵动岛）· APK 适配与安装

[![稳定版](https://img.shields.io/badge/稳定版-v1.4.0-1f6feb?style=flat-square)](https://github.com/yukiryo/deepal-toolbox/releases/latest)
[![预发布](https://img.shields.io/badge/预发布-2.0.0--alpha.4-f0a030?style=flat-square)](https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.0.0-alpha.4)
[![Stars](https://img.shields.io/github/stars/yukiryo/deepal-toolbox?style=flat-square&label=Stars)](https://github.com/yukiryo/deepal-toolbox/stargazers)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.x-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](android/app/src/main/java)
[![Android](https://img.shields.io/badge/Android-8.0%20%2F%20API%2026+-3DDC84?style=flat-square&logo=android&logoColor=white)](android/app/build.gradle.kts)
[![Material 3](https://img.shields.io/badge/Material%203-1.12-757575?style=flat-square&logo=materialdesign&logoColor=white)](android/app/build.gradle.kts)
[![Issues](https://img.shields.io/github/issues/yukiryo/deepal-toolbox?style=flat-square&label=Issues)](https://github.com/yukiryo/deepal-toolbox/issues)

[功能一览](#功能一览) · [截图](#界面截图) · [下载安装](#下载与安装) · [快速上手](#快速上手) · [常见问题](#常见问题) · [技术栈](#技术栈) · [开源协议](#开源协议与免责声明)

</div>

---

## 项目简介

深蓝L06工具箱（包名 `dev.deepal.toolbox`）是专为**深蓝 L06（WUTONG C518）车机**打造的原生 Android 工具箱，使用 Kotlin 与 Material 3 开发，运行轻量、界面贴合车机横屏大屏。

它集中解决车机日常使用中的几类痛点：

| 痛点 | 工具箱的做法 |
| --- | --- |
| 手机 / 平板应用在车机大屏上字太小或太大 | 分应用独立设置 25%～200% 缩放，进出前台自动生效与还原 |
| 第三方应用在车机横屏下方向颠倒、左右黑边 | 按应用下发 Android 14 系统级方向与窗口兼容规则，零后台常驻 |
| 导航、HUD 上看不到正在播放的歌词 | 把歌名、歌手、逐句歌词同步到车机 HUD 与桌面灵动岛 |
| 车机主页媒体卡片没有自己的播放器 | 占一个空闲卡片槽位，把正在播放的内容发布到主页卡片 |
| 想随音乐律动换氛围灯颜色 | 系统混音实时采集节奏，驱动氛围灯渐变呼吸 |
| 应用不支持分屏、装到车机很麻烦 | 本地修改 APK 开分屏兼容 / 注入 DPI 组件；手机一键推送到车机 |

> 核心功能均在本地运行，不包含任何统计、广告或隐私采集组件；会联网的具体场景与数据范围见[本地隐私保护](#本地隐私保护)。

---

## 界面截图

<div align="center">

<img src="docs/screenshots/01-home.png" alt="工具箱首页" width="100%">

<sub>工具箱首页：六大工具一屏直达，左侧一体化侧边栏</sub>

<br><br>

<table>
<tr>
<td width="50%"><img src="docs/screenshots/02-media.png" alt="媒体增强"><br><sub><b>媒体增强</b>：HUD 歌词开关、歌词源并发测速、正在播放</sub></td>
<td width="50%"><img src="docs/screenshots/03-scale.png" alt="应用自动缩放"><br><sub><b>应用自动缩放</b>：按应用添加规则，右侧显示执行方式与监测服务状态</sub></td>
</tr>
<tr>
<td width="50%"><img src="docs/screenshots/04-apk.png" alt="修改 APK"><br><sub><b>修改 APK</b>：分屏兼容 / 应用内 DPI 工具，本地重签名</sub></td>
<td width="50%"><img src="docs/screenshots/05-background.png" alt="后台与开机"><br><sub><b>后台与开机</b>：后台保活与开机自动恢复清单</sub></td>
</tr>
</table>

<img src="docs/screenshots/06-about.png" alt="关于" width="100%">

<sub>关于页：全局执行方式单选、下载加速节点、诊断与反馈入口</sub>

</div>

> 截图为 MuMu 模拟器按车机规格（2560×1440 / 1280dpi）拍摄的 **2.0.0-alpha.4 深色界面**，用于展示界面布局；HUD、主页媒体卡片与氛围灯效果需在实车验证。

---

## 功能一览

表中「稳定版」「2.0」两列标出能力可用的通道：**稳定版**为 [v1.4.0](https://github.com/yukiryo/deepal-toolbox/releases/latest) 已发布能力；**2.0** 为 2.0 系列预发布能力，目前最新为 [2.0.0-alpha.4](https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.0.0-alpha.4)（见 [CHANGELOG](CHANGELOG.md)）。

| 模块 | 能做什么 | 稳定版 | 2.0 | 前提 |
| --- | --- | :---: | :---: | :---: |
| **应用自动缩放** | 分应用独立 25%～200% 缩放；前台自动应用、后台自动还原；档位吸附与阻尼手感；开机守护与重连恢复；自动清理已卸载应用规则 | ✅（Shizuku） | ✅（本机 ADB / Shizuku） | Android 14+ 与所选执行方式就绪 |
| **强制锁定横屏** | 按应用下发 Android 14 系统级方向与窗口缩放兼容规则，不改全局方向、不强杀应用；停用即逐项还原；零后台常驻 | ✅（Shizuku） | ✅（本机 ADB / Shizuku） | Android 14+ 与所选执行方式就绪 |
| **媒体增强 · HUD 歌词** | 自动识别主流播放器的歌名、歌手与进度；歌词源自动竞速或指定（网易云 / QQ / 酷狗 / LRCLIB，未命中自动回退）；按源隔离缓存；通过 TINNOVE / InCall DSI 协议推送 HUD | ✅ | ✅ | 车机 HUD；读取媒体会话需通知使用权 |
| **媒体增强 · 桌面灵动岛** | 通过车机系统场景窗把歌曲信息推送到桌面顶栏胶囊，点击可拉起对应音乐应用；可显示歌名或实时歌词，播放器图标为各应用真实原版图标 | ✅ | ✅ | 无需 Shizuku；读取媒体会话需通知使用权，发送顶栏通知需通知显示权限 |
| **媒体增强 · 主页媒体卡片** | 从 26 个车机主页卡片来源中选择空闲槽位并安装桥接；播放中把歌名、歌手、专辑、封面与播放状态发布到主页卡片，卡片控件操作回传工具箱 | ✅ | ✅ | 需安装桥接包（走所选执行方式）；读取媒体会话需通知使用权 |
| **媒体增强 · 氛围灯律动** | 系统混音实时采集节奏（无需 ROOT）；6 套渐变风格、5 种亮度方式、3 种换色过渡；无音源温和呼吸、淡出恢复原色、通话避让 | ✅ | ✅ | L06 氛围灯；需录音权限用于混音采集 |
| **修改 APK** | 本地离线解除分屏限制、注入应用内 DPI 悬浮球、重签名导出；原包保持不变 | ✅ | ✅ | 无需额外权限 |
| **安装 APK** | 本机 ADB / Shizuku 安装、系统安装器、远端 ADB（IPv4/IPv6）搜索安装、应用内检测更新与多节点加速下载 | ✅ | ✅ | 本机安装与自更新需所选执行方式就绪；系统安装器与远端 ADB 独立 |
| **全局执行方式** | 在「关于」页统一选择本机 ADB 或 Shizuku，缩放、横屏、安装、更新与开机恢复共同跟随；不再逐页切换、不静默回退 | ❌ | ✅ alpha.2 | — |
| **手机一键装到车机** | 手机与车机同一 Wi-Fi 或热点时，手机离线取用自身安装包，自动发现车机、处理调试授权，一键推送并自动打开 | ❌ | ✅ alpha.3 | 手机装 alpha.3 及以上；车机 ADB 可连接并允许调试，无需预装工具箱 |
| **手机端伴侣** | 手机竖屏打开即进入伴侣形态（连接 / 安装 / 更多三页）：输入地址或搜索同一网络连接车机、最近设备一键重连与断开；列出本机已装应用并支持按名称或包名筛选、推送单个或分片 APK 到车机安装；推送文件到车机、截取车机屏幕存到手机、查看与卸载车机应用、远程激活车机 Shizuku、导出诊断报告 | ❌ | ✅ alpha.4 | 手机与车机同一 Wi-Fi 或热点；车机已开启调试授权 |
| **后台与开机** | 前台常驻服务减少被系统清理；开机后等待执行方式就绪，自动恢复缩放、横屏与媒体增强 | ✅ | ✅ | 通知显示权限；建议加入电池优化白名单 |
| **界面与引导** | 首次安装 3 步引导、夜间模式圆形波纹切换、一体化侧边栏、100%～200% 界面大小调节 | ✅ | ✅ | — |

- **稳定版前提**：v1.4.0 中自动缩放与强制锁定横屏依赖 Shizuku；本机 ADB 在稳定版只用于「安装 APK」与「应用内更新」。
- **2.0 前提**：`2.0.0-alpha.2` 起把本机 ADB 扩展为与 Shizuku 并列的全局执行方式；手机一键装到车机自 `2.0.0-alpha.3` 起提供，手机端伴侣三页界面自 `2.0.0-alpha.4` 起提供，最新预发布为 `2.0.0-alpha.4`。

---

## 下载与安装

### 版本通道

| 通道 | 版本 | 说明 |
| --- | --- | --- |
| **稳定版** | [v1.4.0](https://github.com/yukiryo/deepal-toolbox/releases/latest) | 应用内「检查更新」默认读取此通道 |
| **预发布** | [2.0.0-alpha.4](https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.0.0-alpha.4) | 标记为 Pre-release，需手动从 Releases 下载；使用说明见 [试用指南](PRERELEASE.md) |

### 安装步骤

1. 前往 [Releases](https://github.com/yukiryo/deepal-toolbox/releases) 下载对应版本的 `deepal-l06-toolbox-X.Y.Z.apk`。
2. 车机处于 **P 档、车辆静止** 状态下安装（首次需允许「安装未知来源应用」）。
3. 打开工具箱，按首次引导完成执行方式与权限检查（媒体增强相关功能会申请通知使用权，氛围灯律动需录音权限用于混音采集）。

### 关于执行方式

- **稳定版 v1.4.0**：自动缩放与强制锁定横屏需要安装并授权 **Shizuku**；「安装 APK」页可在 Shizuku 与「本机 ADB」之间切换，本机 ADB 直连车机 5555 端口（也可自定义端口）。
- **2.0 系列**（alpha.2 起）：在「关于」页统一选择全局执行方式（本机 ADB 或 Shizuku），各工具页不再单独切换。
- **其他设备（ADB）**：用于远端设备的搜索、配对与安装，连接独立于上面的执行方式。

> 2.0 系列的常规 APK 与正式版使用**完全相同的包名与官方发行签名**，可直接覆盖安装升级并保留全部配置；高 versionCode 不能直接覆盖降级。预发布同时附带的 `-lab.apk` 是独立包名 `dev.deepal.toolbox.lab`、使用测试签名的实验包，可与正式版共存，**不可**用于覆盖升级。下载时请按文件名区分两者。

---

## 快速上手

1. **让它能干活**：安装并授权 Shizuku（2.0 系列也可在「关于」切换到本机 ADB）。
2. **修缩放与方向**：在「应用自动缩放」「强制锁定横屏」里添加目标应用，设定比例或启用横屏规则。
3. **把歌词送上 HUD**：在「媒体增强」打开「同步歌词到 HUD」，播放音乐即可看到逐句歌词；也可打开「桌面灵动岛」在顶栏胶囊显示歌名或歌词。
4. **装应用到车机**：在「安装 APK」页用所选执行方式安装；`2.0.0-alpha.3` 起还支持手机与车机连同一 Wi-Fi 后一键推送。
5. **用手机遥控车机**：`2.0.0-alpha.4` 起在手机竖屏打开工具箱即进入伴侣界面，可连接/搜索车机、推送 APK 与文件、截取车机屏幕、管理车机应用。
6. **让它活下来**：在「后台与开机」打开保持后台与开机自动恢复，授予通知显示权限，并把工具箱加入电池优化白名单。

完整操作说明见 [稳定版使用说明](outputs/深蓝L06工具箱-使用说明.md) 与 [2.0 试用指南](PRERELEASE.md)。

---

## 项目统计

| 指标 | 数值 |
| --- | --- |
| 当前稳定版 | `1.4.0`（[Release](https://github.com/yukiryo/deepal-toolbox/releases/latest)） |
| 最新预发布 | `2.0.0-alpha.4` / versionCode 81（[Release](https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.0.0-alpha.4)） |
| 已发布版本 | 40 个 Release（含 Pre-release） |
| 代码规模 | 144 个 Kotlin 源文件，约 4.4 万行非空代码 |
| 单元测试 | 60 个测试文件、671 项 `@Test` |
| 支持系统 | Android 8.0（API 26）及以上，targetSdk 36 |
| 开源协议 | GNU GPL-3.0 |

<div align="center">

<a href="https://github.com/yukiryo/deepal-toolbox">
  <img src="https://github-readme-stats.vercel.app/api/pin/?username=yukiryo&repo=deepal-toolbox&theme=transparent&hide_border=true&locale=cn&description_lines_count=3" alt="GitHub 仓库概况" height="150">
</a>
<a href="https://github.com/yukiryo/deepal-toolbox">
  <img src="https://github-readme-stats.vercel.app/api/top-langs/?username=yukiryo&layout=compact&theme=transparent&hide_border=true&locale=cn&langs_count=6" alt="主要语言构成" height="150">
</a>

</div>

> 上方卡片由 [github-readme-stats](https://github.com/anuraghazra/github-readme-stats) 实时生成，数据来自 GitHub 账户。

---

## 技术栈

| 类别 | 选型 |
| --- | --- |
| 语言 | Kotlin |
| UI | Android Views + Material Components 3（`com.google.android.material:1.12.0`） |
| 架构 | Activity + 前台服务 + Lifecycle，协程并发 |
| 系统集成 | 本机 ADB（`libadb`）、Shizuku API 13.1.5、HiddenApiBypass |
| 车机对接 | TINNOVE / InCall DSI 协议（HUD）、车机主页媒体卡片桥、桌面场景窗、氛围灯系统接口 |
| 构建 | Gradle Kotlin DSL，compileSdk 36 / minSdk 26 |

### 构建

仓库根目录的 `构建.ps1` 是本机发布脚本，依赖仓库外的构建缓存目录，外部克隆不能直接运行。从公开源码构建请使用 Gradle Wrapper：

```powershell
cd android
.\gradlew.bat :app:assembleDebug
```

> 正式发布包需要官方发行签名，签名材料不入库；第三方依赖与预置资产说明见 [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES/README.md)。

---

## 常见问题

<details>
<summary><b>提示「GitHub 请求触发限流」怎么办？</b></summary>

正常情况下无需任何令牌即可直接检查与下载更新。若车机或当前出口 IP 与他人共享导致 GitHub 匿名 API 限流（HTTP 403/429），可进入左上角菜单 **「关于」→ 展开「GitHub 访问令牌（可选）」**，填入无需特殊仓库权限的只读 Personal Access Token 即可恢复配额。
</details>

<details>
<summary><b>遇到问题如何反馈？</b></summary>

进入 **「关于 → 诊断与反馈 → 导出诊断日志」** 生成已自动脱敏的诊断报告，附带车机版本与复现步骤，前往 [GitHub Issues](https://github.com/yukiryo/deepal-toolbox/issues) 提交。
</details>

<details>
<summary><b>找不到详细操作指引？</b></summary>

稳定版操作参阅 [稳定版使用说明](outputs/深蓝L06工具箱-使用说明.md)；2.0 系列的执行方式与安装限制参阅 [试用指南](PRERELEASE.md)。
</details>

<details>
<summary><b>预发布版和正式版能共存吗？能回退吗？</b></summary>

2.0 系列的常规预发布包与正式版**同包名、同签名**，可直接覆盖安装并保留配置，但**不能共存**；附带的 `-lab.apk` 是独立包名，可与正式版共存。versionCode 更高的版本无法直接覆盖降级回低编号正式版；卸载后重装正式版会清除本地配置与数据，操作前请先评估。
</details>

<details>
<summary><b>需要 ROOT 吗？</b></summary>

不需要。工具箱通过车机本机 ADB 或用户自行安装的 Shizuku 执行系统级操作，氛围灯律动通过系统混音采集实现，均不要求 ROOT。
</details>

---

## 作者

**雪凌Yukiryo** · Indie Developer

- GitHub：[@yukiryo](https://github.com/yukiryo)
- 仓库：[yukiryo/deepal-toolbox](https://github.com/yukiryo/deepal-toolbox)
- 反馈：[Issues](https://github.com/yukiryo/deepal-toolbox/issues) · 变更记录：[CHANGELOG](CHANGELOG.md)

---

## 开源协议与免责声明

### 开源协议（GNU GPL-3.0）

本项目主体源码基于 **[GNU General Public License v3.0](LICENSE)** 开源，欢迎在遵守 GPL-3.0 协议的前提下自由学习、编译、修改与再分发。第三方依赖、原生 `libadb.so` 来源与包内预置资产（`assets/runtime.dex`、`assets/bridge/template.apk`）说明见 **[THIRD_PARTY_NOTICES/README.md](THIRD_PARTY_NOTICES/README.md)**。

### 本地隐私保护

- 核心功能全部在本地运行，**不包含任何行为统计、广告推送或个人隐私采集组件**；诊断报告只在用户主动导出时生成，工具箱不会自行上传任何报告或统计。
- 联网场景仅限以下几项：查询歌词（按所选歌词源发送**歌名与歌手**，部分来源还会带上专辑名与歌曲时长用于匹配）、歌词源延迟测速、GitHub 版本检测与安装包下载、下载加速节点测速。本机 ADB 只连接本机端口；使用远端 ADB 或手机一键安装时，会连接局域网内目标设备的 ADB 端口并传输安装包。
- 诊断日志在应用运行过程中于本地**限量轮转记录**（保留当前与上一份滚动文件）；用户可在「关于 → 诊断与反馈」主动导出为诊断报告，报告不上传，并对已识别的凭据、本机路径等敏感字段做脱敏处理。

### 安全与车机免责

1. **行车安全第一**：车机属于车辆辅助与信息娱乐系统，所有应用安装、功能调试与界面配置**必须在车辆处于静止、挂入 P 档的安全状态下进行**，严禁在行驶过程中分心操作。
2. **使用免责**：第三方应用修改、系统参数调整及非官方软件安装存在一定的系统兼容性风险。因操作不当、车机系统版本更新或第三方软件自身问题引起的任何异常、数据丢失或设备故障，均由使用者自行承担，作者不承担任何连带责任。

<div align="center">

**[⬆ 回到顶部](#深蓝l06工具箱)**

</div>
