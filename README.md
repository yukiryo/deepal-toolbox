<div align="center">

<img src="docs/images/logo.png" alt="深蓝L06工具箱" width="168">

# 深蓝L06工具箱

**为深蓝 L06 车机打造的原生 Android 实用工具箱**

应用自动缩放 · 强制锁定横屏 · 媒体增强（HUD 歌词 / 主页媒体卡片 / 氛围灯律动 / 桌面灵动岛）· APK 适配与安装

[![稳定版](https://img.shields.io/badge/稳定版-v2.6.0-1f6feb?style=flat-square)](https://github.com/yukiryo/deepal-toolbox/releases/latest)
[![预发布](https://img.shields.io/badge/预发布-暂无-f0a030?style=flat-square)](https://github.com/yukiryo/deepal-toolbox/releases)
[![Stars](https://img.shields.io/github/stars/yukiryo/deepal-toolbox?style=flat-square&label=Stars)](https://github.com/yukiryo/deepal-toolbox/stargazers)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.x-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](android/app/src/main/java)
[![Android](https://img.shields.io/badge/Android-8.0%20%2F%20API%2026+-3DDC84?style=flat-square&logo=android&logoColor=white)](android/app/build.gradle.kts)
[![Material 3](https://img.shields.io/badge/Material%203-1.12-757575?style=flat-square&logo=materialdesign&logoColor=white)](android/app/build.gradle.kts)
[![Issues](https://img.shields.io/github/issues/yukiryo/deepal-toolbox?style=flat-square&label=Issues)](https://github.com/yukiryo/deepal-toolbox/issues)

[功能一览](#功能一览) · [手机端伴侣](#手机端伴侣) · [截图](#界面截图) · [下载安装](#下载与安装) · [快速上手](#快速上手) · [常见问题](#常见问题) · [技术栈](#技术栈) · [开源协议](#开源协议与免责声明)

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
| 想随音乐律动换氛围灯颜色 | 实时底鼓节拍分析与专辑封面取色，支持系统混音或抗噪车内麦克风驱动氛围灯 |
| 应用不支持分屏、装到车机很麻烦 | 本地修改 APK 开分屏兼容 / 注入 DPI 组件；手机一键推送到车机 |

> 核心功能均在本地运行，不包含任何统计、广告或隐私采集组件；会联网的具体场景与数据范围见[本地隐私保护](#本地隐私保护)。

---

## 界面截图

<div align="center">

<img src="docs/screenshots/01-home.png" alt="工具箱首页" width="100%">

<sub>工具箱总览主页（默认「灵动磁贴盘」样式，可在关于页切换 4 套 M3E 布局）；左侧五项一级导航支持点击左上角图标收起为纯图标窄栏</sub>

<br><br>

<table>
<tr>
<td width="50%"><img src="docs/screenshots/02-media.png" alt="媒体增强"><br><sub><b>媒体增强</b>：HUD 歌词 / 主页卡片 / 灵动岛 / 氛围灯四项平级视图切换，纯平暗槽预览与效果颜色一键直选</sub></td>
<td width="50%"><img src="docs/screenshots/03-scale.png" alt="应用自动缩放"><br><sub><b>应用 · 自动缩放</b>：四分段标签收纳应用工具，独立分段卡片与右侧系统操作状态一目了然</sub></td>
</tr>
<tr>
<td width="50%"><img src="docs/screenshots/04-apk.png" alt="修改 APK"><br><sub><b>应用 · 修改 APK</b>：分屏兼容与应用内 DPI 注入，同心图标底板与双栏输出操作区</sub></td>
<td width="50%"><img src="docs/screenshots/05-background.png" alt="后台与开机"><br><sub><b>后台与开机</b>：顶部保护状态头卡与 9 瓣曲奇计数，左侧分组开关与右侧恢复清单清晰对齐</sub></td>
</tr>
</table>

<img src="docs/screenshots/06-about.png" alt="关于" width="100%">

<sub>关于页：内置 4 套「车机主页样式」带缩略图直选、折叠式执行方式配置、版本更新与脱敏诊断导出</sub>

</div>

> 截图说明：全部 10 张截图均实拍于 MuMu Android 15 模拟器**日间（浅色）模式**——车机 6 页采用 L06 规格（2560×1440 / 1280dpi，默认「灵动磁贴盘」主页样式），手机伴侣 4 页采用主流手机竖屏规格（1080×2400 / 420dpi）；HUD、主页媒体卡片与氛围灯效果需在实车验证。手机端的伴侣导航见[手机端伴侣](#手机端伴侣)。

---

## 功能一览

表中「可用」列为 **2.6.0 正式版**已发布的能力。仍在使用 1.4.0 的用户需先升级，才能使用标有「2.0 新增」的模块（见 [CHANGELOG](CHANGELOG.md)）。

| 模块 | 能做什么 | 可用 | 前提 |
| --- | --- | :---: | :---: |
| **应用自动缩放** | 分应用独立 25%～200% 缩放；前台自动应用、后台自动还原；档位吸附与阻尼手感；开机守护与重连恢复；自动清理已卸载应用规则 | ✅ | Android 14+ 与所选执行方式就绪 |
| **强制锁定横屏** | 按应用下发 Android 14 系统级方向与窗口缩放兼容规则，不改全局方向、不强杀应用；停用即逐项还原；零后台常驻 | ✅ | Android 14+ 与所选执行方式就绪 |
| **媒体增强 · HUD 歌词** | 自动识别主流播放器的歌名、歌手与进度；歌词源自动竞速或指定（网易云 / QQ / 酷狗 / LRCLIB，未命中自动回退）；按源隔离缓存；通过 TINNOVE / InCall DSI 协议推送 HUD | ✅ | 车机 HUD；读取媒体会话需通知使用权 |
| **媒体增强 · 桌面灵动岛** | 通过车机系统场景窗把歌曲信息推送到桌面顶栏胶囊，点击可拉起对应音乐应用；可显示歌名或实时歌词，播放器图标为各应用真实原版图标 | ✅ | 无需 Shizuku；读取媒体会话需通知使用权，发送顶栏通知需通知显示权限 |
| **媒体增强 · 主页媒体卡片** | 从 26 个车机主页卡片来源中选择空闲槽位并安装桥接；播放中把歌名、歌手、专辑、封面与播放状态发布到主页卡片，卡片控件操作回传工具箱 | ✅ | 需安装桥接包（走所选执行方式）；读取媒体会话需通知使用权 |
| **媒体增强 · 氛围灯律动** | 双通路实时音频分析（25fps 帧率、滑动峰谷自适应归一化、时域/FFT 并联底鼓检测与自适应曲风对比度），无需 ROOT；内置「实车暗槽光刃」实时效果预览（未开模拟演示、已开实时镜像）；极简 MD3 交互一键直选 4 种律动效果（动感跟拍 / 重低音爆闪 / 柔和流光 / 温和呼吸）与 3 种灯光颜色（顺滑变色 / 锁定原车色 / 专辑封面色）；完整内置 L06 原厂 256 色精确 RGB 表，专辑封面全色域匹配还原樱花粉、琥珀金、薄荷青、冰川蓝、薰衣草紫等中间色与纯白/冷暖白/暗黑幽邃靛蓝；「高级设置」默认折叠收纳系统混音 / 车内麦克风（110Hz 抗胎噪高通滤波）与 QQ 音乐接管；无音源温和呼吸、淡出恢复原色、通话与语音自动避让，关开原车氛围灯后自动静默待机并重连恢复 | ✅ | L06 氛围灯；需录音权限用于音频节拍采集；「专辑封面色」需通知使用权 |
| **修改 APK** | 本地离线解除分屏限制、注入应用内 DPI 悬浮球、重签名导出；统一中央目录校验、中文错误提示与脱敏诊断，原包保持不变 | ✅ | 无需额外权限 |
| **安装 APK** | 本机 ADB / Shizuku 安装、系统安装器、远端 ADB（IPv4/IPv6）搜索安装、应用内检测更新（优先更新清单与 Atom 备用通道，不依赖 API 限流）与真实速度测速多节点下载（下载慢自动切换节点、节点列表可在线刷新）；支持直接选择 QQ / 微信保存的 `.apk.1`、`.apk.2` 等安装包，也可在 QQ / 微信 / 文件管理里选择用工具箱打开并校验安装 | ✅ | 本机安装与自更新需所选执行方式就绪；系统安装器与远端 ADB 独立 |
| **全局执行方式**（2.0 新增） | 在「关于」页统一选择本机 ADB 或 Shizuku，缩放、横屏、安装、更新与开机恢复共同跟随；不再逐页切换、不静默回退 | ✅ | — |
| **手机一键装到车机**（2.0 新增） | 手机与车机同一 Wi-Fi 或热点时，手机离线取用自身安装包，自动发现车机、处理调试授权，一键推送并自动打开；伴侣「连接」页与「安装」页顶部均提供醒目直达入口，底部工作表展示 4 步进度，已连接车机时直接复用当前会话推送并保持不断开 | ✅ | 车机 ADB 可连接并允许调试，无需预装工具箱 |
| **手机端伴侣**（2.0 新增） | 手机竖屏自动进入伴侣形态，采用 Material 3 Expressive 视觉与紧致单色悬浮胶囊底栏（连接 / 安装 / 工具，选中展开文字、进入次级页或弹键盘时弹簧隐藏），保留原版「深蓝 L06」连接头图与互联插画，右上角 `i` 图标进入独立「更多」页；支持一键安装工具箱到车机（工作表承载多设备选择与 M3 进度条百分比）、搜索进度与失败提示、推送本机应用与分片 APK（含 QQ / 微信 `.apk.1` 等）、外部打开的安装包可选择安装到本机或车机、2×2 大触控磁贴工具页（传文件、截车机屏、管理车机应用、远程激活 Shizuku）、配置 GitHub 令牌与下载加速节点 | ✅ | 手机与车机同一 Wi-Fi 或热点，车机已开启调试授权 |
| **车机界面预览** | 在手机上离线体验 4 套车机 M3E 主页样式与六大车机工具示例操作，退出后清空本次模拟状态 | ✅ | 手机伴侣「更多」页，无需连接车机 |
| **后台与开机** | 前台常驻服务减少被系统清理；开机后等待执行方式就绪，自动恢复缩放、横屏与媒体增强 | ✅ | 通知显示权限；建议加入电池优化白名单 |
| **界面与引导** | Material 3 Expressive 纯平色阶与同心圆角、4 套可选车机主页样式（默认「灵动磁贴盘」，在关于页即时切换）、五项一级导航（点左上角图标展开/收起纯图标窄栏）、弹簧物理动效、弹窗防裁切限高保护、首次安装 3 步引导、夜间模式圆形波纹切换、100%～200% 界面大小调节 | ✅ | — |

- **1.4.0 差异**：1.4.0 中自动缩放与强制锁定横屏只支持 Shizuku，本机 ADB 仅用于「安装 APK」与应用内更新；2.0 起本机 ADB 成为与 Shizuku 并列的全局执行方式，并新增手机一键装到车机与手机端伴侣。

---

## 手机端伴侣

在**手机竖屏**打开工具箱，会自动进入「手机伴侣」形态；横屏、宽屏与车机形态则呈现 Material 3 Expressive 五项一级导航与总览主页（完整保留全部六大核心工具）。手机变成车机的遥控器：连上同一网络的车机后，装应用、传文件、截屏、管应用都在手机上完成，**车机不需要预装工具箱**。底部为「连接 / 安装 / 工具」紧致单色悬浮胶囊导航（选中项展开文字，进入次级页或弹出键盘时平滑收隐），右上角 `i` 图标进入独立「更多」页。

<div align="center">

<table>
<tr>
<td width="25%"><img src="docs/screenshots/07-phone-connect.png" alt="连接"><br><sub><b>连接</b>：原版「深蓝 L06」互联头图、一键安装快捷入口、手动输入与紧致悬浮底栏</sub></td>
<td width="25%"><img src="docs/screenshots/08-phone-install.png" alt="安装"><br><sub><b>安装</b>：32dp 一键安装工具箱主色卡、选择 APK 文件与本机应用推送</sub></td>
<td width="25%"><img src="docs/screenshots/09-phone-tools.png" alt="工具"><br><sub><b>工具</b>：2×2 大触控磁贴（传文件、截车机屏、应用管理、激活 Shizuku）</sub></td>
<td width="25%"><img src="docs/screenshots/10-phone-more.png" alt="更多"><br><sub><b>更多</b>：右上角 <code>i</code> 进入（底栏收隐）；4 套 M3E 车机界面预览、更新测速、令牌与诊断</sub></td>
</tr>
</table>

</div>

| 入口 | 能做什么 |
| --- | --- |
| **连接** | 搜索并查看进度和设备数，点选结果时沿用搜索时的网络。状态卡下方提供「一键安装工具箱到车机 → 去安装」醒目快捷卡，点击直达「安装」页顶部；也可展开手动输入车机地址（IPv4 / IPv6）与端口，或点最近设备重连 |
| **安装** | 顶部置顶「一键安装工具箱到车机」高亮主卡：未连接时点击在底部工作表内完成 4 步自动搜连、多设备选择与推送，已连接时直接复用当前连接直推并自动打开工具箱，装完不断开。下方支持选择 APK（支持分片与 QQ / 微信保存的 `.apk.1`、`.apk.2` 等）或从本机已装应用列表推送到车机安装；安装页与一键安装工作表带 M3 风格进度条与百分比；被车机拒绝时直接显示具体原因（如签名冲突、版本降级、空间不足），超时或断线显示准确网络原因并写入阶段诊断 |
| **工具** | 传送文件到车机（存到车机 `Download`，同名文件保留两份）；截取车机屏幕并保存到手机；查看、启动、停止与卸载车机应用；远程激活车机 Shizuku |
| **更多**（右上角 `i` 图标） | 离线「车机界面预览」开关；配置 GitHub 访问令牌 (PAT)、按真实下载速度测速下载加速节点（节点列表在线刷新、含自定义代理）、启动与定时检查更新开关；手动检查更新、导出脱敏诊断报告与开源声明；返回时回到进入前主标签 |

**离线体验**

点击右上角 `i` 图标进入「更多」，打开默认关闭的「车机界面预览」，点进任一示例试用。旋转手机会保留当前页面和示例设置。从子页返回会回到预览首页，再返回或点「退出预览」会清空示例并回到「更多」（按返回回到进入前的主标签）。预览只使用示例数据，不会读取你的安装包、安装应用或更改车机设置。

**连接真实车机的前提**

1. 手机与车机连到**同一 Wi-Fi**，或让车机连接手机的个人热点。
2. 车机侧开启调试授权：首次连接请在 **60 秒内**到车机屏幕点「允许调试」，建议勾选「一律允许」。
3. 车机不需要预装工具箱；手机端工具箱会读取自身安装包，直接推送到车机。

> 安装大文件时建议优先使用车机热点或稳定的 Wi-Fi，手机热点省电或降频可能导致短时断流。

> 切换 Wi-Fi 或热点后请重新搜索。手动输入 `fe80::` 开头的 IPv6 地址时，只有一个匹配的局域网即可自动补齐网卡标识。连接失败时请按提示核对网络和连接端口。应用重开后可点「最近设备」重连。

---

## 下载与安装

### 版本通道

| 通道 | 版本 | 说明 |
| --- | --- | --- |
| **正式版** | [v2.6.0](https://github.com/yukiryo/deepal-toolbox/releases/latest) | 应用内「检查更新」读取此通道 |
| **上一正式版** | [v2.5.2](https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.5.2) | 保留供参考，versionCode 更低，无法直接覆盖降级 |

### 安装步骤

1. 前往 [Releases](https://github.com/yukiryo/deepal-toolbox/releases) 下载对应版本的 `deepal-l06-toolbox-X.Y.Z.apk`。
2. 车机处于 **P 档、车辆静止** 状态下安装（首次需允许「安装未知来源应用」）。
3. 打开工具箱，按首次引导完成执行方式与权限检查（媒体增强相关功能会申请通知使用权，氛围灯律动需录音权限用于混音采集）。

### 关于执行方式

- 采用哪个执行方式：2.0 起在「关于」页统一选择 **本机 ADB（推荐）** 或 **Shizuku**，各工具页不再单独切换；本机 ADB 直连车机 5555 端口（也可自定义端口）。
- 自动缩放与强制锁定横屏需要所选执行方式就绪：本机 ADB 无需安装额外应用，Shizuku 需安装并授权。
- **其他设备（ADB）**：用于远端设备的搜索、配对与安装，连接独立于上面的执行方式。

> 2.0.0 使用与 1.4.0 **完全相同的包名与官方发行签名**，可以直接覆盖安装升级并保留全部配置；versionCode 更高，装好后无法再直接覆盖降级回 1.4.0。2.0.0 只提供一个常规安装包，不再附带 `-lab` 实验变体。

---

## 快速上手

1. **让它能干活**：安装并授权 Shizuku（2.0 系列也可在「关于」切换到本机 ADB）。
2. **修缩放与方向**：在「应用自动缩放」「强制锁定横屏」里添加目标应用，设定比例或启用横屏规则。
3. **把歌词送上 HUD**：在「媒体增强」打开「同步歌词到 HUD」，播放音乐即可看到逐句歌词；也可打开「桌面灵动岛」在顶栏胶囊显示歌名或歌词。
4. **装应用到车机**：在「安装 APK」页用所选执行方式安装；2.0 起还支持手机与车机连同一 Wi-Fi 后一键推送。
5. **用手机遥控车机**：手机竖屏进入伴侣界面，在「连接」搜索车机，到「安装」推送应用，在「工具」传文件、截屏、管理车机应用或激活 Shizuku，点击右上角 `i` 图标进入「更多」配置 GitHub 令牌与加速节点、导出诊断或离线预览车机工具（返回回到进入前的主标签）。
6. **让它活下来**：在「后台与开机」打开保持后台与开机自动恢复，授予通知显示权限，并把工具箱加入电池优化白名单。

完整操作说明见 [使用说明](outputs/深蓝L06工具箱-使用说明.md)。

---

## 项目统计

| 指标 | 数值 |
| --- | --- |
| 当前正式版 | `2.6.0` / versionCode 102（[Release](https://github.com/yukiryo/deepal-toolbox/releases/latest)） |
| 上一正式版 | `2.5.2` / versionCode 101（[Release](https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.5.2)） |
| 已发布版本 | 60 个 Release（含 Pre-release） |
| 代码规模 | 174 个 Kotlin 源文件，约 5.7 万行非空代码 |
| 单元测试 | 71 个测试文件（70 套测试类）、885 项 `@Test` |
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

测试、预发布和正式版的安装包统一使用 `dev.deepal.toolbox` 与原发行签名。需要安装时请从 [GitHub Releases](https://github.com/yukiryo/deepal-toolbox/releases) 下载。公开源码不含发行签名材料，可以用 Gradle Wrapper 编译代码并运行宿主测试。

```powershell
cd android
.\gradlew.bat :app:testReleaseUnitTest
```

> `构建.ps1` 依赖本机的构建缓存和发行配置。第三方依赖与预置资产说明见 [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES/README.md)。

---

## 常见问题

<details>
<summary><b>提示「GitHub 请求触发限流」怎么办？</b></summary>

2.3.0 起检查更新优先读取随正式版发布的更新清单（`update.json`）与 Atom 备用源，不经过 GitHub API 的匿名限额，正常情况下无需任何令牌。仅当两条通道都不可用、回退到 GitHub API 且当前出口 IP 与他人共享导致限流（HTTP 403/429）时，才需要进入左上角菜单 **「关于」→ 展开「GitHub 访问令牌（可选）」** 填入无需特殊仓库权限的只读 Personal Access Token。下载节点测速按真实 APK 下载速度计算并排序，下载中遇到持续过慢的节点会自动切换下一节点；节点列表会在线刷新（离线时沿用缓存或内置节点）。
</details>

<details>
<summary><b>遇到问题如何反馈？</b></summary>

进入 **「关于 → 诊断与反馈 → 导出诊断日志」** 生成已自动脱敏的诊断报告，附带车机版本与复现步骤，前往 [GitHub Issues](https://github.com/yukiryo/deepal-toolbox/issues) 提交。
</details>

<details>
<summary><b>找不到详细操作指引？</b></summary>

操作说明参阅 [使用说明](outputs/深蓝L06工具箱-使用说明.md)；执行方式与安装限制见上文「前提」与「下载与安装」。
</details>

<details>
<summary><b>2.0.0 能直接覆盖 1.4.0 吗？能回退吗？</b></summary>

2.0.0 与 1.4.0 **同包名、同签名**，可直接覆盖安装并保留配置，两者不能共存。装到 2.0.0 后无法直接覆盖降级回 1.4.0；卸载后重装会清除本地配置与数据，操作前请先评估。
</details>

<details>
<summary><b>需要 ROOT 吗？</b></summary>

不需要。工具箱通过车机本机 ADB 或用户自行安装的 Shizuku 执行系统级操作，氛围灯律动通过系统混音采集实现，均不要求 ROOT。
</details>

---

## 作者

<img src="docs/images/logo.png" alt="深蓝L06工具箱图标" width="56" align="left" hspace="12">

**雪凌Yukiryo** · Indie Developer

- GitHub：[@yukiryo](https://github.com/yukiryo)
- 仓库：[yukiryo/deepal-toolbox](https://github.com/yukiryo/deepal-toolbox)
- 反馈：[Issues](https://github.com/yukiryo/deepal-toolbox/issues) · 变更记录：[CHANGELOG](CHANGELOG.md)

<br clear="left">

---

## 开源协议与免责声明

### 开源协议（GNU GPL-3.0）

本项目主体源码基于 **[GNU General Public License v3.0](LICENSE)** 开源，欢迎在遵守 GPL-3.0 协议的前提下自由学习、编译、修改与再分发。第三方依赖、原生 `libadb.so` 来源与包内预置资产（`assets/runtime.dex`、`assets/bridge/template.apk`）说明见 **[THIRD_PARTY_NOTICES/README.md](THIRD_PARTY_NOTICES/README.md)**。

### 本地隐私保护

- 核心功能全部在本地运行，**不包含任何行为统计、广告推送或个人隐私采集组件**；诊断报告只在用户主动导出时生成，工具箱不会自行上传任何报告或统计。
- 联网场景仅限以下几项：查询歌词（按所选歌词源发送**歌名与歌手**，部分来源还会带上专辑名与歌曲时长用于匹配）、歌词源延迟测速、GitHub 版本检测（更新清单 / Atom / API）与安装包下载、在线节点列表刷新、下载加速节点测速。本机 ADB 只连接本机端口；使用远端 ADB 或手机一键安装时，会连接局域网内目标设备的 ADB 端口并传输安装包。
- 诊断日志在应用运行过程中于本地**限量轮转记录**（保留当前与上一份滚动文件）；用户可在「关于 → 诊断与反馈」主动导出为诊断报告，报告不上传，并对已识别的凭据、本机路径与应用包名等敏感字段做脱敏处理。

### 安全与车机免责

1. **行车安全第一**：车机属于车辆辅助与信息娱乐系统，所有应用安装、功能调试与界面配置**必须在车辆处于静止、挂入 P 档的安全状态下进行**，严禁在行驶过程中分心操作。
2. **使用免责**：第三方应用修改、系统参数调整及非官方软件安装存在一定的系统兼容性风险。因操作不当、车机系统版本更新或第三方软件自身问题引起的任何异常、数据丢失或设备故障，均由使用者自行承担，作者不承担任何连带责任。

<div align="center">

**[⬆ 回到顶部](#深蓝l06工具箱)**

</div>
