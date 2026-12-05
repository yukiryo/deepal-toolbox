# 更新日志

本文件记录用户可见变化、正式版本基线和交付指纹。正式安装包通过 GitHub Releases 分发，源码提交不保存大体积成品。

## [0.8.0] - 2026-12-05

### 新增
- **无线 ADB 设备搜索与安装**：扫描当前或全部已连接的 Wi-Fi/以太网中公布的 IPv4/IPv6 ADB 服务，手动选择目标后支持无线调试配对、连接和远程 APK 安装。
- **L06 shell 默认验证**：所选 L06 设备实际提示 shell 密码时，输入框留空使用工具内置默认值，手动输入则采用本次输入；通过授权验证前不上传 APK。

### 修复
- 修正 ADB RSA AUTH 签名与 Android RSA 公钥编码，按对端 maxdata 限制传输分帧。
- 取消远程安装时中断本机 ADB 子进程或 L06 socket，待旧任务退出后才释放安装互斥，避免旧会话继续上传或覆盖新连接。

### 验证
- 全量宿主测试 31 套，271/271 通过，0 失败、0 错误、0 跳过。
- Release APK `10,941,920` 字节，SHA256 `8CE3A2F5520451647435A1B32EF9D5B229D41A20D646678DE8EA585058CE9B72`，官方 v2/v3 签名及 APK 静态核对通过。
- MuMu Android 15 已安装并启动候选，基础无崩溃检查完成；发布后通过保留的 0.7.4 旧版继续验收更新弹窗交互。

## [0.7.4] - 2026-12-04

### 变更
- **整理「媒体增强」页氛围灯音乐律动卡片**：开启开关、灯光效果和播放控制分组；律动风格、亮度方式、换色过渡的名称与当前选项分开显示，点击当前值仍在原位置展开。

### 验证
- 宿主测试 29 套，210/210 通过。
- Release 构建及 APK 静态核对通过。APK 为 0.7.4 / code68，10,875,644 字节，SHA256 `31D7F26ED45F95923239634F41C00AB6442AB50C328D3DE15B7CD1D5C331D51A`。
- 氛围灯设置切换/恢复诊断事件已导出并通过脱敏检查。
- MuMu 文件保存器导出的诊断日志已回读，包含 0.7.4 的风格切换和恢复事件。
- MuMu Android 15 按 L06 规格 2560×1440@1280dpi 检查，200% 下卡片分组、滚动与 6 项风格抽屉可用，FATAL EXCEPTION 为 0 条，测后显示参数已复位。
- L06 实车尚未复核本次布局变化。

### 发布
- GitHub Release `v0.7.4` 已发布，含 APK、对应源码 ZIP、使用说明和 SHA256.txt。

## [0.7.3] - 2026-12-03

### 新增
- **深蓝工具箱自身新增 L06 车机分屏支持**（`android/app/src/main/AndroidManifest.xml`）：
  - 在 `<application>` 与 `MainActivity` 中补全 `android:resizeableActivity="true"`，并在 `MainActivity` 下加入 `<meta-data android:name="META_DATA_MULTI_WINDOW_MODE" android:value="1" />`，配合现有 `PanePolicy` 响应式布局，使工具箱自身也可在深蓝 L06 上进入导航分屏。

### 变更
- 应用版本提升至 `0.7.3 / versionCode 67`。

### 已验证与未验收边界
- **宿主测试**：全工程 Kotlin JUnit `29` 套共 **210/210** 全部通过（`.\构建.ps1 -Target Tests`，`failures=0`、`errors=0`、`skipped=0`）。
- **宿主编译与静态核对**：`.\构建.ps1 -Target Android -Configuration release`（含 `:app:lintVitalRelease`）与 `scripts\verify-android.ps1` 全绿，并通过 `aapt2 dump xmltree` 确认 `resizeableActivity=true` 与 `META_DATA_MULTI_WINDOW_MODE=1` 已编入正式包；APK `10,875,864` 字节，SHA256 `332E254BE014562DF38D643240C5AD75A70DEE11CB522495B943D9497224802B`，`versionCode=67`、`versionName=0.7.3`，官方 v2/v3 签名 `CN=Deepal Toolbox`。
- **L06 实车界定**：工具箱自身分屏效果、`0.7.2` 改包分屏兼容效果与 `0.7.1` 状态徽标居中显示效果待 L06 实车复核。

## [0.7.2] - 2026-12-03

### 修复
- **修复「修改 APK → 分屏兼容」未实际写入清单声明的问题**（`apk/BinaryManifest.kt`、`apk/ApkModifier.kt`）：
  - 对照 `CSharp` 原版补齐二进制 AXML 节点与属性编辑能力（`BinaryManifest.enableL06Split`）：开启「分屏兼容」时为 `<application>` 与所有直属 `<activity>` 写入 `android:resizeableActivity="true"`，并为每个 `<activity>` 补充 `<meta-data android:name="META_DATA_MULTI_WINDOW_MODE" android:value="1" />`（已有同名项且非资源引用时更新为 `1`）；自动拦截拆分安装包（Split APK）。
  - `ApkModifier` 在重签后回读输出清单，校验包名、Activity 数量及已配置分屏兼容的 Activity 数量，并输出 `ToolboxDiagnostics` 脱敏日志。

### 变更
- 应用版本提升至 `0.7.2 / versionCode 66`。

### 已验证与未验收边界
- **宿主测试**：全工程 Kotlin JUnit `29` 套共 **210/210** 全部通过（`.\构建.ps1 -Target Tests`，`failures=0`、`errors=0`、`skipped=0`，含新增 `BinaryManifestTest.enableL06SplitAddsResizableAndMetadataIdempotently`）。
- **宿主编译与静态核对**：`.\构建.ps1 -Target Android -Configuration release`（含 `:app:lintVitalRelease`）与 `scripts\verify-android.ps1` 全绿；APK `10,875,788` 字节，SHA256 `A8E77C94094244CB4991312EC5F3216F053C5DCC4A8F47D6FAD12D0A145328CB`，`versionCode=66`、`versionName=0.7.2`，官方 v2/v3 签名 `CN=Deepal Toolbox`。
- **L06 实车界定**：本次修改后的「分屏兼容」改包效果与 `0.7.1` 状态胶囊居中显示效果均待 L06 实车复核。

## [0.7.1] - 2026-12-03

### 修复
- **修复全站状态胶囊（「跟拍中」等三字徽标）偶发偏左/偏右及边缘轻微裁切的问题**（`ui/ViewKit.kt`）：
  - `statusBadge` 显式关闭 `LabelMedium` 自带拉丁字距（`letterSpacing = 0f`）与系统字体额外上下留白（`includeFontPadding = false`），锁定单行居中（`isSingleLine = true`、`maxLines = 1`、`TEXT_ALIGNMENT_CENTER`），并将水平内边距调至 `14dp`、最小高度设为 `28dp`，确保 Android 14 与车机中文字体完整居中不切边。
  - `updateBadge` 在胶囊文字内容发生变化时主动触发 `requestLayout() / invalidate()`，并跳过抢在重新测量前沿旧中心点执行的 `0.93f` 缩放微弹，保留颜色平滑过渡同时避免换字瞬间视觉偏位。
- **统一「媒体增强」页卡片标题栏排布**（`ambient/AmbientRhythmPanel.kt`、`mediacard/MediaCardPanel.kt`、`ui/ViewKit.kt`）：
  - `addCardHeader` 扩展支持自定义标题字号（默认仍为 `TitleLarge`，传 `TitleMedium` 时兼容区块卡片）；「氛围灯音乐律动」与「主页媒体卡片」改为复用 `addCardHeader`，实现标题靠左弹性占宽、状态胶囊靠右留距 `12dp` 对齐，避免高缩放或窄宽下挤压胶囊。

### 变更
- 应用版本提升至 `0.7.1 / versionCode 65`。

### 已验证与未验收边界
- **宿主测试**：全工程 Kotlin JUnit `29` 套共 **209/209** 全部通过（`.\构建.ps1 -Target Tests`，`failures=0`、`errors=0`、`skipped=0`，含 `LayoutPanelGuardTest` 通过）。
- **宿主编译与静态核对**：`.\构建.ps1 -Target Android -Configuration release`（含 `:app:lintVitalRelease`）与 `scripts\verify-android.ps1` 全绿；APK `10,867,140` 字节，SHA256 `838242F814F7AB6FCF3B504D8204E17AB044E3044690892485AFCDBBAA23063F`，`versionCode=65`、`versionName=0.7.1`，官方 v2/v3 签名 `CN=Deepal Toolbox`。
- **模拟器实测**：MuMu 第 2 实例（`HBN-AL00 / Android 15 API 35 / 2560×1440@1280dpi`，独立 ADB `5041`）自动验收（`.\构建.ps1 -Target Verify`）`12/12` 全绿、0 致命异常；另在 `100%`、`150%`、`200%` 三档界面缩放下实测「媒体增强」页标题栏与状态胶囊（「待启动」「运行中」三字胶囊），逐帧放大审图确认水平/垂直居中、左右留白对称、无裁切且 `FATAL EXCEPTION` 0 条；测后已复位 `1080x1920@280dpi` 并关闭 `5041` 服务。
- **L06 实车界定**：0.7.0 实车已验证氛围灯律动节奏、避让与还原表现符合预期；**`0.7.1` 修复后的徽标居中显示效果待 L06 实车复核**。

## [0.7.0] - 2026-12-02

### 新增
- **「媒体增强」页新增「氛围灯音乐律动」**（`dev.deepal.toolbox.ambient`）：
  - **采集与风格**：通过系统混音 `Visualizer(0)` 采集节奏（无需 ROOT），内置 `6` 套相邻色渐变风格（1.原厂均衡、2.动感重低音、3.柔和流光、4.同系邻色、5.情绪缓流、6.原色纯拍），风格内换色保证相邻色平滑过渡不跨色跳变。
  - **亮度与换色分离**：提供 `5` 种亮度方式，默认 **「音量随动闪」**（随音量大小快起快收闪烁），另支持 **「重音爆闪」**、**「柔和跟拍」**、**「温和慢呼吸」** 与 **「恒定亮度」**；换色过渡提供 **「平滑流光」**（默认）、**「波谷换色」** 与 **「关闭」**，两者完全解耦。
  - **兜底与还原**：检测到无音源或播放暂停持续 `1.8` 秒后自动切入温和慢呼吸并缓慢相邻换色；关闭开关、切歌让位或服务销毁时执行 `500ms` 淡出并恢复开启前读取到的原始车机氛围灯状态。
  - **避让与控制**：提供独立 **「接管 QQ 音乐」** 开关（默认关闭，开启前检测到车机原生 QQ 音乐 `com.tinnove.qqmusic` 播放时主动让位）；通话/语音模式（`MODE_IN_CALL` / `MODE_IN_COMMUNICATION` / `MODE_RINGTONE`）强制让位；支持开机自动恢复（`BootRestoreService`）、未授权录音权限时的内嵌快捷授权与系统设置跳转，以及非车机硬件环境自动进入 **「预览模式」**；全链路写入 `ToolboxDiagnostics` 的 `ambient` 脱敏日志。

### 变更
- 原 **「HUD 歌词桥」** 工具页整合更名为 **「媒体增强」**（`HudLyricsPage`、`MainActivity` 与 `MediaCardService` 提示文案同步），同页按分组顺排「同步到 HUD / 歌词来源 / 歌词显示 / 主页媒体卡片 / 氛围灯音乐律动 / 媒体读取权限」。
- 新增音频律动所需权限 `RECORD_AUDIO`、`MODIFY_AUDIO_SETTINGS` 与前台服务 `ambient.AmbientRhythmService`（`specialUse`），配置独立保存在 `ambient-rhythm-v1`。
- 应用版本提升至 `0.7.0 / versionCode 64`。

### 修复
- 修复 `scripts\verify-emulator.ps1` 在多设备并存场景下调用 `adb` 未传 `-s <serial>` 的问题（`Invoke-Adb` 改为 `Invoke-DeviceAdb`）。

### 已验证与未验收边界
- **宿主测试**：全工程 Kotlin JUnit `29` 套共 **209/209** 全部通过（`.\构建.ps1 -Target Tests`，`failures=0`、`errors=0`、`skipped=0`；新增 `AmbientRhythmEngineTest` 5 项、`AmbientRhythmPolicyTest` 4 项、`AmbientRhythmSettingsTest` 2 项）。
- **宿主编译与静态核对**：`.\构建.ps1 -Target Android -Configuration release`（含 `:app:lintVitalRelease`）与 `scripts\verify-android.ps1` 全部通过；APK `10,867,196` 字节，SHA256 `EC890B407B07544CD848D1946D1EFB976D9E6B755FEC2F1BE371826D2A16BD9E`，`versionCode=64`、`versionName=0.7.0`，官方 v2/v3 签名 `CN=Deepal Toolbox`（SHA-256 `361c01c0b0899958b81aaea42ee2c69aa165d5355638a28d195bad71ba350aa0`）。
- **模拟器实测**：MuMu 第 2 实例（`HBN-AL00 / Android 15 API 35 / 2560×1440@1280dpi`，独立 ADB `5041`）自动验收（`.\构建.ps1 -Target Verify`）退出码 `0`（12/12 全绿，0 条 `FATAL EXCEPTION`）；人工审阅首页、关于与侧栏、媒体增强页顶、氛围灯未授权「需授权」态、氛围灯开启「预览模式」态 5 组 UI 画面及左右窗格独立滚动通过；亮度方式展开 5 选项列表与后台恢复页未单独补拍截图；测后已复位 `1080x1920@280dpi` 并关闭 `5041` 服务。
- **L06 实车未测**：车机 C518 Binder 氛围灯真实写入、实车灯效视觉观感、QQ 音乐避让与接管、通话避让、`500ms` 淡出恢复原始颜色与车机重启后自动恢复等，均待 L06 实车补验。

## [0.6.3] - 2026-12-01

按 Material Design 3（M3）规范将全部 7 个工具与设置页升级为两窗格自适应布局，消除双列不等高造成的大面积空白，并同步修复两个历史弹窗高度问题。

### 变更

- **全站 7 个页面改用修正版 M3 两窗格（Supporting Pane）**：
  - 在车机等宽屏场景（可用宽 ≥ 840dp）自动分左右两窗格：左侧主操作区为弹性宽度且独立滚动，中间固定 **24dp** 舒适间隔，右侧支持窗格固定 **360dp** 宽、铺满可视高度且自身独立滚动（窄屏 < 840dp 自动退回单层上下堆叠）。
  - 彻底去掉支持窗格内部和「应用自动缩放 / 强制锁定横屏」应用列表里的「卡中卡」，改用卡片内自然区块和 1dp 分隔线排布，消除左右高低不齐导致的半屏空洞与 0dp 贴缝感；首页 6 张工具入口卡片保持不变。
- **「HUD 歌词桥」页保持同页分组顺排**：保留 0.6.2 已验收的「主页媒体卡片」与刷新防抖能力，左侧按序放置同步开关、歌词来源、歌词显示、主页媒体卡片与媒体读取权限，右侧满高常驻显示运行状态、正在播放歌词与匹配说明。
- 版本号由 `0.6.2 / code62` 升为 `0.6.3 / code63`；包名 `dev.deepal.toolbox` 与官方 v2/v3 发行签名不变，可直接覆盖升级。

### 修复

- **「选择应用」弹窗过滤后仍留大片空白**：改为随搜索匹配条数实时重新计算弹窗列表高度（支持过滤到 0 条时收缩为紧凑高度）。
- **版本更新弹窗在短说明或 200% 缩放下排版失衡**：说明卡片与弹窗主体改用纯 dp 计算封顶滚动，短更新说明不再虚高空旷，车机 200% 大字缩放下不再裁切底部按钮。

### 验收边界

- 宿主单元测试 26 套 **198/198** 全部通过（新增 `PanePolicyTest` 6 项、`LayoutPanelGuardTest` 3 项，更新 `AppPickerTest` 11 项）；release 编译（含 `lintVitalRelease`）与 `verify-android.ps1` 静态核对通过。
- MuMu 模拟器（Android 15，L06 规格 `2560×1440@1280dpi`，独立 ADB 端口 `5041`）已实测：自动验收退出码 `0` 全绿、logcat 0 致命异常；实测「强制锁定横屏」「应用自动缩放」「HUD 歌词桥」三页两窗格间距 `49~50px ≈ 24.5dp`、支持窗格宽 `721px ≈ 360.5dp` 且高度 `1242px` 满高贴底；「选择应用」弹窗 11 条→0 条实时收缩、HUD 左窗格独立滚动展示「主页媒体卡片」及关于页均通过人工审图。
- **实车未测**：L06 实车多档界面缩放切换、触控分别滑动左右窗格手感、实车更新弹窗与诊断导出真实落盘仍待实车补验。

## [0.6.2] - 2026-12-01

修复「主页媒体卡片」按钮无效的真正根因，并让卡片在暂停后保持稳定。

### 修复

- **卡片上的播放 / 暂停 / 上一首 / 下一首仍然无效**：桥在 Provider 的 Binder 线程（没有 Looper）里首次创建 MediaSession 并注册回调，系统在单参数 `setCallback()` 内部创建 Handler 时抛异常，异常被吞掉，会话从此没有回调——卡片能正常显示，但所有按钮都被静默丢弃。现在桥改用主线程 Handler 注册回调，四个按钮恢复转发。0.6.1 修好的回传填充（fill-in）通道本身是通的。
- **暂停约 10 秒后卡片会话消失**：工具箱在暂停态只在状态变化时发布一次，桥 10 秒收不到心跳会停用会话。现在暂停态每 5 秒补发一次心跳（播放态仍每秒）；桥停用会话时不再释放 MediaSession，只停用并清空内容，车机桌面缓存的会话引用在停止播放后依然有效。

### 变更

- 重建桥模板（`android/app/src/main/assets/bridge/template.apk`，SHA256 `36e25b190f40b846a424012b381af0138bb5692b6a5806aedf2d900e45acc47e`），会话停止发布后保留、可复用同一 token。
- 版本号由 `0.6.1 / code61` 升为 `0.6.2 / code62`；包名 `dev.deepal.toolbox` 与官方 v2/v3 发行签名不变，可直接覆盖升级。

### 验收边界

- 宿主单元测试 24 套 189/189 通过；release 构建与 APK 静态核对通过（内嵌模板与 `template.sha256` 一致，模板包名、authority、组件均正确）。
- MuMu 模拟器（2560×1440@1280dpi）已实测：四个按钮全链路通过；暂停 15 秒后卡片会话仍在且可继续播放；停止播放 15 秒后恢复播放，旧会话引用仍可控制。
- **实车未测**：桌面缓存的会话引用、暂停/恢复与按钮转发仍需在 L06 上确认。

## [0.6.1] - 2026-12-01

修复实车反馈的两个「主页媒体卡片」问题。

### 修复

- **卡片上的播放 / 暂停 / 上一首 / 下一首按钮全部无效**：工具箱给桥的控制回传通道自带了一个固定动作，系统合并桥发来的按钮动作时会把动作和内容一并丢弃，工具箱永远收不到点击。现在回传通道只固定目标服务、不再带动作，按钮可以正常转发给真正在放的播放器。
- **点卡片提示「打开喜马拉雅失败」**：车机桌面打开喜马拉雅卡片时会写死启动 `com.ximalaya.ting.app.ui.player.view.PlayerActivity`，桥里没有这个组件。桥模板新增同名隐形跳板，按最近一次发布时记录的跳转目标打开真正在放的 App；桥进程被系统回收后也能从持久化记录里恢复目标。

### 验收边界

- 宿主单元测试 24 套 189/189 通过，release 构建与 APK 静态核对通过（内嵌桥模板 SHA256 一致、模板包名 / authority / 无启动图标均正确）。
- **实车未测**：按钮回传与点卡片跳转需在 L06 上确认。

## [0.6.0] - 2026-12-01

首个带「主页媒体卡片」的对外版本。0.5.20–0.5.24 是同一批功能的内部构建（未在 GitHub 发布），已全部并入本版。

### 新增

- **主页「正在播放」卡片支持车机不认识的播放器**（汽水音乐、洛雪音乐、哔哩哔哩、本地播放器等）：
  - 车机主页那张卡片只认 launcher 里写死的 32 个包名。工具箱在「HUD 歌词桥」页新增「主页媒体卡片」区块，从当前空闲的 26 个来源槽位里挑一个，由工具箱按所选包名重打包并安装一个极小的「桥」，卡片就会以该来源的身份显示任意播放器。
  - 卡片上显示封面、歌名、歌手、进度与播放状态；播放 / 暂停 / 上一首 / 下一首会转发给真正在放的播放器；点卡片默认打开正在播放的那个 App（也可指定固定目标）。
  - 酷狗、网易云、QQ 音乐、蓝牙、车机媒体中心自己在放时，桥自动让位，不与原生抢卡片；开关默认关闭，关闭时行为与旧版一致。
  - 桥在工具箱里一键安装/卸载，不新增任何权限，界面全部在工具箱内。

### 修复

- **「修改 APK」的本地重签名恢复可用**：旧实现把签名外包给环境变量指向的外部程序，Android 上不可能成功，导致改包后签不了名、装不上。现在内置本机签名身份（沿用旧密钥文件与目录，之前改过的包仍可覆盖升级）并支持二进制清单读写与改包名。
- **HUD 歌词桥页面每秒抖动**：状态刷新改为按关键字段比对，进度推进不再重绘文字、不触发动画；读屏软件不再每秒播报。
- **「卡片来源」弹窗在车机上只露两行**：高度改用应用自己的 dp 空间计算，车机上一屏可见约 7 行并可继续滚动。

### 变更

- 「卡片来源」从页面内展开改成弹窗内滚动列表，26 个槽位全部补成应用名（云听、听见广播、帆书、懒人畅听、口袋故事、儿歌多多等），已占用来源置灰；标题与包名相同时不再重复显示包名。
- 版本号由 `0.5.19 / code54` 直接升为 `0.6.0 / code60`（功能量决定小版本进位）；包名 `dev.deepal.toolbox` 与官方 v2/v3 发行签名不变，可直接覆盖升级，原有偏好与设置全部保留。

### 验收边界

- 模拟器（MuMu 第 2 实例，2560x1440@1280dpi）已验：装包启动无崩溃、面板与弹窗渲染、以 `com.ximalaya.ting.android.car` 身份发布的 MediaSession 能被系统媒体栈接受（PLAYING/PAUSED/停止）。
- **实车未验**：卡片是否显示、按钮回传、点卡片跳转、换槽位卸载、开机恢复都需在 L06 上确认。

## [0.5.24] - 2026-12-01

> 内部构建，未对外发布，已并入 0.6.0。

### 变更

- **「卡片来源」弹窗的标题全部换成应用名称**：26 个槽位里原来有 14 个直接拿包名当标题（如 `com.edog.car`），弹窗里上下两行是同一串字，看不出对应哪个应用。现在按联网查证结果补全为应用名：
  - `com.edog.car` → 云听、`cn.cbct.seefmcar` → 听见广播、`com.qiwu.watch` → 晓悟互动小说、`io.dushu.car` → 帆书（原樊登读书）、`com.leting.car` → 乐听头条、`com.sohu.newsclient` → 搜狐新闻、`bubei.tingshu.hd` → 懒人畅听、`com.hhdd.kadahd` → KaDa阅读HD、`com.koudaistory.car.changan` → 口袋故事、`com.mampod.ergedd.car` → 儿歌点点、`com.qinlin.ahaschool` → ahakid启蒙、`com.duoduo.child.storyhd` → 儿歌多多HD、`com.qiwu.story` → 晓悟故事、`com.sohu.newsautoplatform` → 搜狐新闻（车机版）。
  - 其中 `com.qiwu.story` 与 `com.sohu.newsautoplatform` 没有公开的应用商店页面，名称按包名与厂商产品线推断，已在交付说明里标注。
  - 顺带修正两个原有名称：`cn.kuwo.tingshucar` 由「酷我听书」改为「酷我畅听」，`com.lizhi.smartlife.lzbk.car` 由「荔枝」改为「荔枝播客」。
- 「卡片来源」弹窗的行在标题与包名相同时不再重复显示第二行包名，作为兜底保护。
- 新增宿主测试断言：26 个槽位标题不能为空、不能等于包名。
- 版本号由 `0.5.23 / code58` 升为 `0.5.24 / code59`；包名 `dev.deepal.toolbox` 与官方 v2/v3 发行签名不变，可直接覆盖升级，原有偏好与设置都会保留。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 24 套共 189/189 全部通过（`MediaCardAssetsTest` 新增 1 项槽位标题守卫）。
- `:app:assembleRelease`（含 `lintVitalRelease`）零报错；`scripts\verify-android.ps1` 全部通过（`versionCode=59`、`versionName=0.5.24`、minSdk 26/targetSdk 36、桥模板 SHA256 与 26 槽位、Manifest `<queries>` 覆盖、v2/v3 官方签名 `CN=Deepal Toolbox`）；APK 大小与 SHA256 见 `outputs/SHA256.txt` 与 `docs\发布记录.md`。
- 未验收边界：本轮未跑实车；「卡片来源」弹窗在车机上的显示效果沿用 0.5.23 的规格验证，新名称只是文本变化。

## [0.5.23] - 2026-12-01

> 内部构建，未对外发布，已并入 0.6.0。

### 修复

- **「卡片来源」弹窗在车机上只露出两行**：列表高度上限原先直接套用应用选择弹窗的 `computeListHeightDp(windowHeightDp)`，而 `configuration.screenHeightDp` 在 2560x1440@1280dpi 的车机上返回 180（未按界面缩放归一），算出 120dp 下限，弹窗里只能看到两个来源。
  - 现在改用应用自己的 dp 空间计算窗口高度（`displayMetrics.heightPixels / density`，车机约 720dp），并按「窗口高度减标题/摘要/按钮」取余量后夹在 160–420dp：车机上一屏可见约 7 行并可继续滚动，矮窗口也不会超出屏幕。
- 版本号由 `0.5.22 / code57` 升为 `0.5.23 / code58`；包名与官方 v2/v3 发行签名不变，可直接覆盖升级。

## [0.5.22] - 2026-12-01

> 内部构建，未对外发布，已并入 0.6.0。

### 修复

- **HUD 歌词桥页每秒刷新不再抖字，快速滑动不会被打断**：
  - 实车反馈「HUD 歌词桥」页每秒刷新会让文字动画抖动、快速滑动被抢走焦点。现在新增纯逻辑 `ui/PageRefreshPolicy`：把每次轮询的状态拆成「曲目/播放态/匹配状态/其余关键文本/高频进度」几项做差，关键字段没变就完全不碰任何文本；只有切歌、播放态变化（暂停/恢复）、匹配状态变化才允许动画，歌词换句只直接赋值不动画，进度这类高频字段也只直接赋值。
  - `tools/HudLyricsPage` 的 1 秒轮询保留，但文字统一走 `applyText()`：允许动画时用 `setTextAnimated`，其余一律用已有的 `setTextImmediate` 直接赋值（不复制实现）；测速摘要、刷新/测速按钮文案也只在真正变化时才写；歌词显示设置里的自定义输入框不再每秒重设文本。
  - `mediacard/MediaCardPanel` 的状态行同样按快照判断，只在切歌、播放态或错误状态变化时更新，`accessibilityLiveRegion` 不再每秒触发，避免读屏刷屏。

### 变更

- **「主页媒体卡片」的「卡片来源」从页面内展开改成弹窗里滚动选择**：
  - 页面里原来用 `ExpandableOptionView` 就地展开 26 个槽位，太长也容易误触。现在改成一行只读展示（卡片来源 + 状态）+ 一个「选择」按钮，点开弹窗在可滚动列表里挑。
  - 弹窗每行显示 `来源名称`、`包名`（次要色）和状态徽标 `可用` / `已占用` / `当前已选`；已被车机真实应用占用的来源置灰不可点，选中后立即关闭弹窗并刷新页面。
  - 列表可用在前、已占用在后，同类按原文稳定排序；高度上限复用应用选择弹窗的 dp 算法，并用只认 dp 的封顶 `ScrollView`（`ui/ViewKit` 新增 `Context.cappedScroll`）承载，竖屏、横屏和车机高 DPI 下都不会超出屏幕，也不会只剩一条。
- 版本号由 `0.5.21 / code56` 升为 `0.5.22 / code57`；包名 `dev.deepal.toolbox` 与官方 v2/v3 发行签名不变，可直接覆盖升级，原有自动缩放规则、横屏应用列表、夜间模式、HUD 与媒体卡片偏好都会保留。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 24 套共 188/188 全部通过：新增 `PageRefreshPolicyTest`（7 项：仅进度变不更新文本、切歌与暂停/恢复允许动画、歌词换句只更新不动画、匹配状态变化允许动画、首次渲染不动画、无变化不做事）与 `MediaCardSlotPickerTest`（3 项：可用在前且稳定排序、徽标与可选性、不同窗口高度下的列表高度上限）。
- `:app:assembleRelease`（含 `lintVitalRelease`）零报错；`scripts\verify-android.ps1` 全部通过（`versionCode=57`、`versionName=0.5.22`、minSdk 26/targetSdk 36、正圆透明底图标、不含 Mono 运行库、桥模板 SHA256 与 26 槽位、Manifest `<queries>` 覆盖、v2/v3 官方签名 `CN=Deepal Toolbox`）；APK 大小 `10,819,532` 字节，SHA256 `E911416FBB930BBB7C6113B653068C2EA9E23F61397FDA050A9D15CD45EFB9B9`。
- 未验收边界：本轮按要求**未运行 MuMu 模拟器、未跑实车**（任务禁止操作 ADB/MuMu/实车），弹窗滚动高度、去抖后的手感与真实车机上的滑动表现仍需实车补验。

## [0.5.21] - 2026-11-30

> 内部构建，未对外发布，已并入 0.6.0。

### 修复

- **修好实车点「安装」后提示「安装完成，但系统未找到卡片来源，请重试」**：
  - 根因是包可见性限制：工具箱 `targetSdk=36`，`AndroidManifest.xml` 的 `<queries>` 只登记了 Shizuku 与一条 `MAIN/LAUNCHER`，装完的 26 个槽位包名用 `getPackageInfo` 查不到，于是把“已经装好”判成“没找到”（同一原因还会把已占用的槽位误判成可用）。现在 `<queries>` 显式列出全部 26 个槽位包与桥模板包 `dev.deepal.medicard.bridge.tpl`，不申请全量包可见性权限。
  - 新增 `mediacard/MediaCardPackageQuery`：用 Shizuku 的 shell 身份跑 `pm path <包名>` 复核安装结果、`pm uninstall --user 0` 执行卸载；新增 `mediacard/MediaCardInstallPolicy`：把安装/卸载判定抽成纯逻辑，Shizuku 回调已确认完成就直接算装好，不再依赖 `getPackageInfo`（版本号查不到只记“未知”），未确认时才最多等 90 秒，仍不确认才报「未检测到安装完成，请确认系统安装界面后重试」。
  - `MediaCardSlots.isInstalled` 改为“先看 PackageManager，看不见再用 `pm path` 复核”，不再把已经装好的槽位误判为可用；批量扫槽位占用改用只问 PackageManager 的 `visibleInstalled`，避免逐个起 shell 进程。
  - 安装、卸载诊断事件（`mediacard/install`、`mediacard/uninstall`）新增字段：使用通道（shizuku/pm）、`pm path` 结果、`getPackageInfo` 结果、是否因包可见性失败；失败文案改成能直接照做的下一步（「确认系统安装界面」/「到应用详情页手动卸载」）。

### 新增

- **「主页媒体卡片」改成一屏两态**：未安装时只显示卡片来源下拉（仅未被占用的槽位）+「安装」；装好后直接显示「已安装：<来源>（<包名>）」+「卸载」，下拉与安装按钮收起并提示「已安装 X，先卸载才能换」。安装成功立刻刷新成已安装状态，不需要重开页面；卸载优先用 Shizuku 的 `pm uninstall --user 0` 并确认包已消失后才清设置，没有 Shizuku 时打开该包的应用详情页让用户手动卸载、返回后自动刷新；开关是开着的会一并停掉前台服务。
- **点卡片默认跳转到“正在播放的那个 App”**：跳转目标默认值改为空字符串（= 跟随当前接管源），删除固定酷狗默认值；`MediaCardPublisher` 每次发布按“手动设置优先、否则用当前播放来源的包名”传给桥，并在诊断里记录跳转目标与来源包名是否一致；跳转目标的 AppPicker 增加第一项「自动：跟随正在播放」，面板状态行会提示跳转目标应用不可用。

### 变更

- 版本号由 `0.5.20 / code55` 升为 `0.5.21 / code56`；包名 `dev.deepal.toolbox` 与官方 v2/v3 发行签名不变，可直接覆盖升级，原有自动缩放规则、横屏应用列表、夜间模式、HUD 与媒体卡片偏好都会保留。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 22 套共 178/178 全部通过：新增 `MediaCardInstallPolicyTest`（7 项，覆盖“PackageManager 看不见但 `pm path` 有 → 已安装”“Shizuku 已确认完成时不再查包信息”），`MediaCardPayloadTest` 5→6 项（跟随播放来源的跳转目标），`MediaCardAssetsTest` 3→4 项（新增 Manifest `<queries>` 必须覆盖 26 个槽位包与桥模板的守卫）。
- `:app:assembleRelease`（含 `lintVitalRelease`）零报错；`scripts\verify-android.ps1` 全部通过（`versionCode=56`、`versionName=0.5.21`、minSdk 26/targetSdk 36、正圆透明底图标、不含 Mono 运行库、双 ABI `libadb.so`、`assets/runtime.dex`、桥模板 SHA256 与 26 槽位、**新增 Manifest `<queries>` 覆盖校验**、v2/v3 官方签名 `CN=Deepal Toolbox`）；最终 APK DEX 含 `MediaCardPackageQuery`、`MediaCardInstallPolicy`、`MediaCardUninstallResult` 与 `moe.shizuku.server.IShizukuService`。
- 未验收边界：本轮 `0.5.21` **实车未测，也未运行 MuMu 模拟器**；安装判定修复、卸载交互、`pm path`/`pm uninstall` 的 Shizuku shell 通道与“跟随正在播放”跳转都需要实车补验。

## [0.5.20] - 2026-11-30

> 内部构建，未对外发布，已并入 0.6.0。

### 新增

- **「HUD 歌词桥」页新增「主页媒体卡片」：把正在播放的音乐送到车机主页卡片**：
  - 新增 `mediacard/` 模块九个文件：`MediaCardSlots.kt`（26 个实车卡片来源槽位，已被真实应用占用的槽位自动不可选）、`MediaCardSettings.kt`（`mediacard-v1` 偏好：开关、来源、跳转目标、已装包名与版本、最近状态）、`MediaCardInstaller.kt`（校验内置模板 → 改包名 → Shizuku 静默安装、不可用时回退系统安装界面 → 写回实际包名与版本；换来源先卸载旧桥，卸载失败保持原设置）、`MediaCardBridge.kt`（固定 `content://dev.deepal.medicard.bridge` 通道的 `publish` / `stop` / `status`，卡片上的播放/暂停/上一首/下一首经 PendingIntent 回传到工具箱）、`MediaCardPayload.kt`（媒体会话→卡片数据的纯逻辑映射）、`MediaCardPublisher.kt`（按「正在播放 + 最近进度更新时间」近似音频焦点选源；播放中每秒发布一次，暂停、停止各发一次；封面缩到最长边 512、JPEG 80，超过 200 KB 再降质）、`MediaCardYield.kt`（车机原生播放器、喜马拉雅、海贝等自己占着卡片时主动让位）、`MediaCardService.kt`（`specialUse` 前台服务）、`MediaCardPanel.kt`（总开关、卡片来源下拉、安装/更换、点卡片跳转和一行状态）。
  - `HudLyricsPage.kt` 在右栏挂载这块面板；`BootRestoreService.kt` 开机时按开关、已安装来源和媒体读取权限恢复服务；`AndroidManifest.xml` 只登记一个 `specialUse` 前台服务，**没有新增任何权限**。
  - APK 内嵌桥模板 `assets/bridge/template.apk` 与校验值 `template.sha256`（安装前必比对）及 `slots.json` 26 个槽位清单；`scripts\verify-android.ps1` 增加模板包名、Provider authority、无启动图标与槽位一致核对。
  - 安装、改包名、发布、让位、停止与异常全部写入 `ToolboxDiagnostics` 的 `mediacard` 域，日志不记录封面内容和私钥。
  - 补充 `MediaCardSlotsTest`（3 项）、`MediaCardPayloadTest`（5 项）、`MediaCardYieldTest`（6 项）、`MediaCardAssetsTest`（3 项）宿主单元测试。

### 修复

- **「修改 APK」恢复在本机真正完成的重新签名，不再依赖外部签名程序**：
  - 旧实现读取环境变量 `DEEPAL_APKSIGNER` 调用电脑上的签名程序，在 Android 上不可能成功，导致改造包无法安装。现在改为应用内自带签名：`apk/LocalSigningKey.kt`（自签 RSA 证书与私钥，只保存在应用私有目录）、`apk/Der.kt`（最小 DER 编码，不依赖 BouncyCastle 或 JDK 内部 API）、`apk/ApkSigningService.kt`（重写并重签单个 APK：无关文件按原压缩方式复制不重压、移除旧 v1 签名、写入 v1 JAR 与 v2 签名块）、`apk/BinaryManifest.kt`（读写二进制清单 AXML，改完再解析校验）。
  - 重整 `apk/ApkModifier.kt` 的重打包链路，新增 `ApkModifier.repackage` 统一完成改包名与重签，「主页媒体卡片」直接复用同一条链路。
  - 补充 `BinaryManifestTest`（5 项）、`LocalSigningKeyTest`（4 项）、`ApkSigningServiceTest`（4 项）、`ApkRepackageTest`（2 项）宿主单元测试。

### 变更

- 版本号由 `0.5.19 / code54` 升为 `0.5.20 / code55`；包名 `dev.deepal.toolbox` 和官方 v2/v3 发行签名不变，可直接覆盖升级，原有自动缩放规则、横屏应用列表、夜间模式与 HUD 偏好都会保留。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 21 套共 169/169 全部通过（`HudLyricsBridgeTest` 32、`AutoScaleRuntimeTest` 18、`HudDisplayOptionsTest` 12、`UpdateManagerTest` 12、`ApkInstallerTest` 11、`AppPickerTest` 11、`PreferencesRuleTest` 10、`MotionPolicyTest` 8、`ScalePolicyTest` 7、`MediaCardYieldTest` 6、`LandscapePolicyTest` 5、`BinaryManifestTest` 5、`MediaCardPayloadTest` 5、`GitHubProxyTest` 4、`HudLyricsPagePolicyTest` 4、`ApkSigningServiceTest` 4、`LocalSigningKeyTest` 4、`MediaCardSlotsTest` 3、`MediaCardAssetsTest` 3、`DiagnosticsTest` 3、`ApkRepackageTest` 2）。
- `:app:assembleRelease` 零报错；`scripts\verify-android.ps1` 与 APK 内容/DEX 核对全部通过（`dev.deepal.toolbox`、`versionCode=55`、`versionName=0.5.20`、minSdk 26 / targetSdk 36、正圆透明底自适应主图标与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、内嵌桥模板与 `template.sha256` 一致、`slots.json` 26 槽位、官方 v2/v3 签名 `CN=Deepal Toolbox`、DEX 包含 `MediaCardService`、`MediaCardBridge`、`MediaCardInstaller`、`MediaCardPanel`）。
- 未验收边界：本轮 `0.5.20` **实车未测**，也未运行 MuMu 模拟器实测；主页媒体卡片的真实槽位安装与车机卡片点亮、卡片控件回传、音频焦点近似选源、主动让位、换来源卸载、系统安装界面等待确认、开机恢复，以及 0.5.19 起的 HUD 歌词来源选择/测速/刷新等实机表现均待实车验证。

## [0.5.19] - 2026-11-27

### 新增与优化

- **「HUD 歌词桥」新增歌词来源选择、延迟测速与全链路防卡住刷新（含断网保底）**：
  - `HudDisplayOptions.kt` / `HudLyricsSettings.kt` / `HudLyricsBridge.kt` / `HudGateway.kt`：新增公开契约 `HudLyricSources`（支持 `auto`「自动选择（推荐）」及 `netease`「网易云音乐」、`qq`「QQ 音乐」、`kugou`「酷狗音乐」、`lrclib`「LRCLIB」），新增 `preferredSource` 与 `sourceLatencies` 持久化读写及 `setPreferredSource`、`refresh`、`testSourceLatencies` 公开接口，并全部接入 `ToolboxDiagnostics`（`hud-lyrics` 模块 `preferred_source` / `refresh` / `speed_test` 阶段）脱敏日志。
  - `CatalogLyrics.kt` / `LyricProvider.kt`：补齐 `lrclib -> "LRCLIB"` 标签并暴露浏览器 UA；新增 `probeLatencies` 对 4 个在线歌词源并发执行轻量 HTTP GET 延迟探测，重构 `fetch` 为基于 `providerStages` 的分阶段优先与自动回退（指定单源未命中同步歌词、超时或报错时自动回退其余来源兜底），各单一来源按源 `cacheKey` 隔离内存与本地缓存，回退命中的歌词不污染原选定来源的磁盘缓存文件。
  - `DsiController.kt` / `HudLyricEngine.kt` / `HudLyricsService.kt`：新增 `forceReconnect()`、`update(..., forceSend = true)`、`onPreferredSourceChanged`、`refreshNow()` 与 `shouldPreserveFallbackLyrics`；切源后立即按新来源重新匹配当前曲目；刷新时一键重注册媒体会话监听、重置重连车机 HUD 通道与焦点、重读最新播放进度恢复滚动并跳过缓存重搜，若弱网/断网导致重搜失败且当前曲目刷新前已有可用歌词，自动保留已有缓存歌词保底显示。
  - `HudLyricsPage.kt`：在右栏顶部新增「歌词来源」卡片（进页静默自动并发测速一次、支持手动点击「测速」、防 1 秒轮询重建闪烁、以及「歌词来源」「纯音乐显示」「未匹配显示」三下拉框展开互斥），在左栏「正在播放」右上角新增紧凑「刷新」按钮，并抽离纯逻辑策略 `HudLyricsPagePolicy`。
  - 补充 `HudDisplayOptionsTest`（+4，共 12 项）、`HudLyricsBridgeTest`（+5，共 32 项）与 `HudLyricsPagePolicyTest`（新增 4 项）宿主单元测试。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 13 套共 137/137 全部通过（`HudLyricsBridgeTest` 32、`AutoScaleRuntimeTest` 18、`UpdateManagerTest` 12、`HudDisplayOptionsTest` 12、`ApkInstallerTest` 11、`AppPickerTest` 11、`PreferencesRuleTest` 10、`MotionPolicyTest` 8、`ScalePolicyTest` 7、`LandscapePolicyTest` 5、`GitHubProxyTest` 4、`HudLyricsPagePolicyTest` 4、`DiagnosticsTest` 3）。
- `:app:lintVitalRelease`、`:app:assembleRelease` 零报错；`scripts\verify-android.ps1` 与包内容/DEX 核对全部通过（`dev.deepal.toolbox`、`versionCode=54`、`versionName=0.5.19`、minSdk 26 / targetSdk 36、正圆透明底自适应主图标与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`、DEX 包含 `HudLyricSources`、`probeLatencies`、`providerStages`、`forceReconnect`、`refreshNow`、`HudLyricsPagePolicy`）。
- 正式包大小 `10,721,067` 字节，SHA256 `CC3DA91674A04F1C90CF883B8BEEA86DF7F43B062485B365EF9B8C654017ED44`，已同步至 `outputs\深蓝工具箱-Android.apk` 与 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮 `0.5.19` 尚未运行 MuMu 模拟器实测（独立 ADB `5041` 下无在线设备）或深蓝 L06 实车验收；HUD 歌词桥来源选择与三下拉框互斥、真实公网并发测速、切源重匹配、点击「刷新」重连 HUD 焦点及断网保底，以及既有 0.5.18 自动清理已卸载应用与空列表停用、0.5.17 侧栏合并/按需滚动与日夜切换动画、0.5.16 更新直连重试、0.5.15 夜间模式持久化等真机/实车表现均待实机/实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,721,067 字节 | `CC3DA91674A04F1C90CF883B8BEEA86DF7F43B062485B365EF9B8C654017ED44` |
| `深蓝工具箱-使用说明.md` | 12,579 字节 | `570DA116547D48A91D154B9434257C3C580AC2A35186A3DA57723F533529DBD9` |
| `深蓝工具箱-Android-对应源码.zip` | 见 outputs/SHA256.txt | 见 outputs/SHA256.txt |

## [0.5.18] - 2026-11-26

### 修复与优化

- **「应用自动缩放」与「强制锁定横屏」自动移除已卸载应用并展示普通提示条**：
  - 修复自动缩放列表中存在已卸载应用时，点击「添加应用」、调整缩放比例或启用开关会因 `getApplicationInfo` 抛出 `NameNotFoundException` 而阻断保存的问题。
  - `AutoScaleRules.kt` / `AutoScaleBridge.kt` / `AutoScaleController.kt`：新增纯逻辑过滤函数 `pruneInstalledRules` 与公开清理入口 `AutoScaleController.pruneUninstalledRules(context)`；改造 `configureRules`、`setRule`、`removeRule`、`setEnabled` 自动剔除已卸载旧规则（保留仍已安装但暂时被停用或无启动入口的规则），当列表变空时自动停用并同步调用 `ToolboxPreferences.setAutoScaleDesired(context, false)` 清除开机恢复意图（`setEnabled(true)` 清理后变空时提示 `原已保存的应用均已卸载，请重新添加应用`）；严格守住防误删红线，不在 1.2 秒后台轮询 `AutoScaleBridge.refresh()` 与 `BootRestoreService` 中自动删规则。
  - `ForceLandscapeService.kt`：在 `LandscapePolicy` 新增同构纯逻辑函数 `pruneInstalledApps` 及运行态决策 `resolvePruneOutcome`，并在 `ForceLandscapeService.Companion` 新增 `pruneUninstalledSelection(context)`；发现已卸载应用时保持 `scope` 写回保留列表，指定应用模式（`scope == 1`）下列表清空时自动停用服务、非空且运行中时热更新目标包集合。
  - `AppPickerDialog.kt` / `AutoScalePage.kt` / `ForceLandscapePage.kt`：新增纯函数 `formatPrunedAppsNotice(labels, autoStoppedNote)`；在页面进入、恢复前台（`RESUMED`）以及点击「添加应用」「选择应用」「启用/开启」时自动清理已卸载记录并同步刷新列表，移除时通过 `activity.showMessage` 展示一次普通提示条（空列表停用时附带 `列表为空，已自动停用`），同步写入 `ToolboxDiagnostics`（`autoscale` / `landscape` 模块 `prune_uninstalled` 与 `prune_notice`）脱敏日志。
  - 补充 `AutoScaleRuntimeTest`（+3，共 18 项）、`AppPickerTest`（+3，共 11 项）与 `LandscapePolicyTest`（+2，共 5 项）宿主单元测试。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 12 套共 124/124 全部通过（`HudLyricsBridgeTest` 27、`AutoScaleRuntimeTest` 18、`UpdateManagerTest` 12、`ApkInstallerTest` 11、`AppPickerTest` 11、`PreferencesRuleTest` 10、`HudDisplayOptionsTest` 8、`MotionPolicyTest` 8、`ScalePolicyTest` 7、`LandscapePolicyTest` 5、`GitHubProxyTest` 4、`DiagnosticsTest` 3）。
- `:app:lintVitalRelease`、`:app:assembleRelease` 零报错；`scripts\verify-android.ps1` 与包内容/DEX 核对全部通过（`dev.deepal.toolbox`、`versionCode=53`、`versionName=0.5.18`、minSdk 26 / targetSdk 36、正圆透明底自适应主图标与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`、DEX 包含 `pruneUninstalledRules`、`pruneUninstalledSelection`、`formatPrunedAppsNotice`、`pruneInstalledRules`、`pruneInstalledApps`）。
- 正式包大小 `10,702,735` 字节，SHA256 `6ED0A1A2B68BAEC2B66E54DE5819D13FD1164F85372D6BBA6018E707A7436871`，已同步至 `outputs\深蓝工具箱-Android.apk` 与 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮 `0.5.18` 尚未运行 MuMu 模拟器实测（独立 ADB `5041` 下无在线设备）或深蓝 L06 实车验收；真实卸载应用后进入或切回前台的自动移除、普通提示条展示、列表清空自动停用、横屏运行中热更新、导出诊断日志以及既有 0.5.17 侧栏合并/按需滚动与日夜切换动画、0.5.16 更新直连重试、0.5.15 夜间模式持久化等真机/实车表现均待实机/实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,702,735 字节 | `6ED0A1A2B68BAEC2B66E54DE5819D13FD1164F85372D6BBA6018E707A7436871` |
| `深蓝工具箱-使用说明.md` | 11,002 字节 | `42DF43549A644D72051F9DEE3778CF6DB085F71FFD3889B6985EDC581C255228` |
| `深蓝工具箱-Android-对应源码.zip` | 见 outputs/SHA256.txt | 见 outputs/SHA256.txt |

## [0.5.17] - 2026-11-22

### 新增与优化

- **合并左侧边栏首页入口、按需锁定滑动并优化日夜切换动画**：
  - `Motion.kt`：`MotionPolicy` 新增 `DURATION_THEME_REVEAL_MS = 420L`、`DURATION_THEME_ICON_MS = 280L`、`shouldAllowSidebarScroll(contentHeightPx, viewportHeightPx)` 及 `circularRevealMaxRadius(widthPx, heightPx, centerX, centerY)`；`ToolboxMotion` 新增 `THEME_REVEAL` 插值器。
  - `ViewKit.kt`：新增 `ConditionalScrollView`（基于 `isFillViewport = true` 与 `MotionPolicy.shouldAllowSidebarScroll`，仅在侧栏内容高度严格超出可视高度时允许纵向触摸/滚轮滚动并开启滚动条与 `OVER_SCROLL_IF_CONTENT_SCROLLS`；能完全显示时彻底禁滑、`OVER_SCROLL_NEVER` 并阻止触控拦截与拉伸变形）。
  - `MainActivity.kt`：移除重复的 `HOME_DESTINATION` 独立菜单行及双 `NavigationView`，改由 `ConditionalScrollView` 承载统一侧栏；将顶部「深蓝工具箱」品牌展示与「工具箱」首页入口合并为 `createMergedBrandNavItem()`（`40dp` 圆形图标 + `深蓝工具箱` + `工具箱首页 · v...`，点击返回首页并在首页选中时亮起 `deepal_secondary_container` 胶囊高亮态），下方衔接 6 个工具条目及弹性留白吸底的「关于」入口；点击按钮翻转明暗前截取当前 `snackbarHost` 快照并记录按钮位置与系统栏颜色，重建新壳层后在底层垫入旧图并对新界面执行以切换按钮为圆心的 `ViewAnimationUtils.createCircularReveal` 圆形波纹扩散（支持快速连点安全取消与 `Bitmap.recycle()`，异常自动回退 Crossfade），同步驱动按钮旋转弹性变身与系统栏底色/反色平滑渐变；系统外部触发昼夜改变时同样提供快照交叉淡入；明暗未翻转时原地执行按钮微缩旋出/旋正弹性切换动画。
  - `MotionPolicyTest.kt`：新增 `sidebarScrollEnabledOnlyWhenContentExceedsViewport` 与 `circularRevealMaxRadiusCoversFarthestCorner` 2 项单元测试（共 8 项）。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 12 套共 116/116 全部通过（`HudLyricsBridgeTest` 27、`AutoScaleRuntimeTest` 15、`UpdateManagerTest` 12、`ApkInstallerTest` 11、`PreferencesRuleTest` 10、`AppPickerTest` 8、`HudDisplayOptionsTest` 8、`MotionPolicyTest` 8、`ScalePolicyTest` 7、`GitHubProxyTest` 4、`DiagnosticsTest` 3、`LandscapePolicyTest` 3）。
- `:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警；`scripts\verify-android.ps1` 与包内容/DEX 核对全部通过（`dev.deepal.toolbox`、`versionCode=52`、`versionName=0.5.17`、minSdk 26 / targetSdk 36、正圆透明底自适应主图标与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`、DEX 包含 `ConditionalScrollView`、`shouldAllowSidebarScroll`、`circularRevealMaxRadius`、`createMergedBrandNavItem`、`captureThemeSnapshot`、`startThemeTransition`、`startSystemBarTransition`）。
- 正式包大小 `10,692,927` 字节，SHA256 `AA7331B319291E75C98C9D3E89CD323C1B5DB2E6C485C62B5D397AB4C3FC8FE9`，已同步至 `outputs\深蓝工具箱-Android.apk` 与 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮 `0.5.17` 尚未运行 MuMu 模拟器实测或深蓝 L06 实车验收；合并后的左侧边栏品牌/首页入口高亮与点击、侧栏内容能完全显示时禁滑与超屏（如 200% 大字或窄屏）滚动表现、日夜模式切换圆形波纹扩散/系统栏渐变/快速连点与图标弹性切换动画，以及既有更新直连重试、夜间模式持久化和横屏多选热更新等真机/实车表现均待实机/实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,692,927 字节 | `AA7331B319291E75C98C9D3E89CD323C1B5DB2E6C485C62B5D397AB4C3FC8FE9` |
| `深蓝工具箱-使用说明.md` | 10,754 字节 | `CFA034F74AC50D4341A73C7FF90BEB5B645DE1573DA0BF1A30027D028B016851` |
| `深蓝工具箱-Android-对应源码.zip` | 6,086,442 字节 | `D93B8100ED16C4EDF943953003A96AFE5B66257FEB74CAC1AC6727A2C30617CF` |

## [0.5.16] - 2026-11-22

### 修复与优化

- **优化应用内检查更新与下载链接解析的直连超时与自动重试**：
  - 鉴于本仓库为 GitHub 私有仓库、检查更新需携带用户 PAT 且内置 5 个公共下载节点不支持 GitHub API，确认采用「方案三：仅优化检查更新直连超时与自动重试」，确保 PAT 绝不外发第三方节点。
  - `UpdateManager.kt` 新增纯 Kotlin 策略对象 `UpdateCheckPolicy`（默认 `DEFAULT_MAX_ATTEMPTS = 3`，即首次 + 最多 2 次自动重试；渐进连接/读取超时 `12s/15s` → `15s/20s` → `20s/25s`；重试退避 `400ms` → `800ms`），明确区分可重试网络异常（`SocketTimeoutException`、`UnknownHostException`、`ConnectException`、`SSLException`、`EOFException`、`SocketException`、`IOException`）及瞬态 HTTP 状态（`408`/`429`/`5xx`）与不可重试终态（`401`/`403`/`404`、APK 资源缺失、`CancellationException`）。
  - `checkUpdate` 与 `resolveDownloadUrl` 统一复用 `runWithRetry` 自动重试并禁用 HTTP 缓存、每次尝试独立释放连接，细化中文超时/断连报错提示（含尝试次数）及 `ToolboxDiagnostics` 脱敏重试/成功/失败日志（绝不记录 PAT 或 S3 临时直链）。
  - `UpdateManagerTest.kt` 新增 5 项单元测试（共 12 项），覆盖渐进超时/退避参数、错误与 HTTP 状态分类、中文报错与重试日志及 `DiagnosticRedactor` 脱敏、瞬态超时重试恢复、终态/非可重试异常/取消立即停止。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 12 套共 114/114 全部通过（`HudLyricsBridgeTest` 27、`AutoScaleRuntimeTest` 15、`UpdateManagerTest` 12、`ApkInstallerTest` 11、`PreferencesRuleTest` 10、`AppPickerTest` 8、`HudDisplayOptionsTest` 8、`ScalePolicyTest` 7、`MotionPolicyTest` 6、`GitHubProxyTest` 4、`DiagnosticsTest` 3、`LandscapePolicyTest` 3）。
- `:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警；`scripts\verify-android.ps1` 与包内容/DEX 核对全部通过（`dev.deepal.toolbox`、`versionCode=51`、`versionName=0.5.16`、minSdk 26 / targetSdk 36、正圆透明底自适应主图标 `ic_launcher_background=#00000000` 与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`、DEX 包含 `UpdateCheckPolicy`、`RetryAttemptSpec`、`RetryStep`、`RetryOutcome`、`describeFailureReason`、`isRetryableHttpStatus`、`UpdateManager.runWithRetry`）。
- 正式包大小 `10,685,575` 字节，SHA256 `7D184315DF66990F182F8FC1074FEDB13899E1A2F35AA3588E1000949DDD6002`，已同步至 `outputs\深蓝工具箱-Android.apk` 与 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮 `0.5.16` 尚未运行 MuMu 模拟器实测或深蓝 L06 实车验收；检查更新与 S3 下载链接解析在真实弱网、超时自动重试恢复、`408`/`429`/`5xx` 或断连重试提示以及真机安装升级与运行期导出日志尚未实测（同步保留 0.5.15 夜间模式、0.5.14 横屏多选热更新及既有自动缩放/HUD/安装/改包实车待验证边界）。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,685,575 字节 | `7D184315DF66990F182F8FC1074FEDB13899E1A2F35AA3588E1000949DDD6002` |
| `深蓝工具箱-使用说明.md` | 9,912 字节 | `0105781F900D7A10745489572F71B9E6B8018F2322C7DEDB2AFD2BA3B86EA1C3` |
| `深蓝工具箱-Android-对应源码.zip` | 6,078,418 字节 | `DA760D9EBD31ED20BB2B2FB83A4DC2B2389C9E44FCE823ED95E794BE152EA47C` |

## [0.5.15] - 2026-11-22

### 新增与变更

- **顶部工具栏右上角新增「夜间模式」一键切换按钮（默认跟随系统）**：
  - `Preferences.kt` 新增纯 Kotlin 策略对象 `NightModePolicy`（`MODE_SYSTEM = 0`、`MODE_LIGHT = 1`、`MODE_DARK = 2`），提供合法值归一 `normalize`、自适应三态循环 `nextMode`（处于「跟随系统」时按系统当前明暗即刻切换相反主题）、`appCompatNightMode` 映射与中文标签 `label`；`ToolboxSettingsSnapshot` 与 `ToolboxPreferences` 复用 `display` 偏好文件新增 `nightMode` 持久化读写。
  - `ToolboxApplication.kt` 在 Direct Boot 未解锁阶段安全设置为跟随系统，解锁后第一时间同步读取 `snapshot.nightMode` 并向 `environment` 启动诊断事件追加 `夜间模式=${snapshot.nightMode}`。
  - `MainActivity.kt` 在右上角 `DISPLAY_MENU_ID`（“界面大小”）左侧新增 `NIGHT_MODE_MENU_ID = 201`，配套新增 `ic_theme_auto.xml`、`ic_theme_light.xml`、`ic_theme_dark.xml` 三套 24dp 正圆对称矢量图标；通过 `applicationContext.resources.configuration.uiMode` 判别真实系统夜色状态，防重入协调 `onConfigurationChanged` 与 `rebuildShell(crossfade = true)`，保持包装上下文 `uiMode` 并在 `updateSystemBars` 显式同步状态栏/导航栏底色与文字反色，重建后弹出模式提示条并写入 `display / night_mode` 与 `display / shell` 脱敏诊断日志。
  - `PreferencesRuleTest.kt` 新增 3 项 `NightModePolicy` 单元测试（覆盖 `normalize`、系统日/夜态完整三态循环与非法值回落、AppCompat 常量与中文标签映射）。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 12 套共 109/109 全部通过（`HudLyricsBridgeTest` 27、`AutoScaleRuntimeTest` 15、`ApkInstallerTest` 11、`PreferencesRuleTest` 10、`AppPickerTest` 8、`HudDisplayOptionsTest` 8、`ScalePolicyTest` 7、`UpdateManagerTest` 7、`MotionPolicyTest` 6、`GitHubProxyTest` 4、`DiagnosticsTest` 3、`LandscapePolicyTest` 3）。
- `:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警；`scripts\verify-android.ps1` 与资源/DEX 核对全部通过（`versionCode=50`、`versionName=0.5.15`、正圆透明底自适应主图标与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`、包含 `ic_theme_auto`/`ic_theme_light`/`ic_theme_dark` 资源及 DEX 中的 `NightModePolicy` 与相关方法）。
- 正式包大小 `10,676,235` 字节，SHA256 `7B1CFDBC1C4518BC5B912B3906A7067FB2C9B0760500F16BD742906AA4E9DB7D`，已同步至 `outputs\深蓝工具箱-Android.apk` 与 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮探测本机 MuMu 模拟器实例均未启动（`is_android_started: false`，独立 ADB `5041` 无在线设备），因此尚未进行模拟器实测及深蓝 L06 实车运行验收；夜间模式按钮位置观感、三态切换与提示条、状态栏/导航栏反色、跨页与重启持久化、运行期诊断日志及既有横屏多选/自动缩放/HUD/安装/改包实车项均待实机/实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,676,235 字节 | `7B1CFDBC1C4518BC5B912B3906A7067FB2C9B0760500F16BD742906AA4E9DB7D` |
| `深蓝工具箱-使用说明.md` | 9,096 字节 | `A38A4122A43F4111A09D2406440AAEBFB204B52D4415FDEE2B48830308A43C15` |
| `深蓝工具箱-Android-对应源码.zip` | 6,071,241 字节 | `234CA36D6075BA888CD88F706F69C764F93E605756936710E0A7165AD7EA84BE` |

## [0.5.14] - 2026-11-22

### 新增与变更

- **「强制锁定横屏」支持多选目标应用与运行中即时热更新**：
  - `AppPickerDialog` 新增多选模式（`createMulti`、`AppMultiSelectionState`）：支持同时勾选多个应用、在关键词搜索与清空关键词期间保留已选状态，按原列表顺序输出；状态摘要实时显示已选个数（`共 N 个应用 · 已选 M 个` / `找到 K 个匹配 · 已选 M 个`），确定按钮实时更新 `确定（M）`；列表高度根据窗口可用高度自适应（`computeListHeightDp`），兼容 `200%` 缩放下不裁切底部操作按钮。
  - `ForceLandscapePage` 新增已选应用卡片列表及单个「移除」按钮，并在服务运行期间支持直接增减应用或切换「全局 / 指定应用」范围即时热更新；当指定应用列表清空为 0 个时自动停用横屏服务并给出提示。
  - `ForceLandscapeService` 与 `LandscapePolicy` 将单应用包名切换为包名集合匹配，运行中收到配置变更即刻更新前台通知计数（`buildStatusNotification`）与检测集合，并写入 `hot_reload`、`config_updated`、`auto_stop` 等脱敏诊断日志事件。
  - `ToolboxPreferences` 与 `BootRestoreService` 改用 `appsJson` 数组持久化多选列表并清除旧单选 `package`/`label` 键（不保留旧单选格式），开机恢复同步支持多应用列表与空列表跳过（`landscape_restore`、`landscape_restore_skipped`）。
  - 补充 `AppPickerTest`（+3）、`LandscapePolicyTest`（+1）与 `PreferencesRuleTest`（+3）宿主单元测试。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 12 套共 106/106 全部通过（`HudLyricsBridgeTest` 27、`AutoScaleRuntimeTest` 15、`ApkInstallerTest` 11、`AppPickerTest` 8、`HudDisplayOptionsTest` 8、`PreferencesRuleTest` 7、`ScalePolicyTest` 7、`UpdateManagerTest` 7、`MotionPolicyTest` 6、`GitHubProxyTest` 4、`DiagnosticsTest` 3、`LandscapePolicyTest` 3）。
- `:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警；`scripts\verify-android.ps1` 与资源/DEX 核对全部通过（`versionCode=49`、`versionName=0.5.14`、正圆透明底自适应主图标与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`、`classes.dex` 包含新增多选与热更新类及方法）。
- 正式包大小 `10,671,507` 字节，SHA256 `D503475985205A0DC5A49D1D9A7CF5425C7CA2647D8FD2FB2FEAD6A86A58D517`，已同步至 `outputs\深蓝工具箱-Android.apk` 与 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮探测本机 MuMu 模拟器实例均未启动（`is_android_started: false`，独立 ADB `5041` 无在线设备），因此尚未进行模拟器实测及深蓝 L06 实车运行验收；多选弹窗搜索交互、`200%` 缩放防裁切视觉、运行中增减/切换范围即时热更新、清空列表自动停用、多应用开机恢复、诊断日志实机导出及既有自动缩放/HUD/安装/改包实车项均待实机/实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,671,507 字节 | `D503475985205A0DC5A49D1D9A7CF5425C7CA2647D8FD2FB2FEAD6A86A58D517` |
| `深蓝工具箱-使用说明.md` | 8,875 字节 | `0679CEA8A9E0CCCA67BA9114D9304BCC70764D3FBD2881373BB23EAA4E553258` |
| `深蓝工具箱-Android-对应源码.zip` | 6,065,762 字节 | `C26C20E60F2C5D27CCE42B6C2D6481CA1401214D8FB35EF740493F723601FA83` |

## [0.5.13] - 2026-11-21

### 优化与变更

- **全项目彻底迁移为 100% 原生 Kotlin（功能零改变）**：
  - 将应用自动缩放模块（`dev.deepal.toolbox.autoscale` 共 12 个类：`AndroidTaskPort`、`AutoScaleBridge`、`AutoScaleRules`、`AutoScaleUserService`、`ConnectionState`、`DurableFile`、`RetryableTaskException`、`ScalePolicy`、`SettingsSnapshot`、`StateFeedback`、`TransactionEngine`、`WmProto`）与 HUD 歌词桥模块（`dev.deepal.toolbox.hud` 共 16 个类：`CatalogLyrics`、`DsiController`、`DsiMediaPayload`、`HudDiagnostics`、`HudDisplaySettings`、`HudLyricEngine`、`HudLyricsBridge`、`HudLyricsNotificationListenerService`、`HudLyricsService`、`HudLyricsSettings`、`HudTrack`、`InCallDsiClient`、`LrcLyrics`、`LyricProvider`、`LyricSearch`、`RequestCancel`）从旧 Java 运行库完整迁移为 `android/app/src/main/java` 下的原生 Kotlin 源码。
  - 移除 `android/deps/autoscale/autoscale-bridge.jar`、`android/deps/hud/hud-lyrics-bridge.jar`、`android/deps/hud` 独立 Java 构建目录及 `android/deps/shizuku` 下的历史 `.java.reference`/`.proto` 参考文件，全工程由 Android Gradle Plugin 统一编译。
  - 严格保持原有功能、偏好存储格式（`shizuku-auto-scale-v3`、`hud-lyrics-v1`）、状态 JSON 字段、Shizuku UserService `version(38)` 与 `WindowOrganizer` 缩放协议、TINNOVE/InCall DSI Binder 仪表协议、国内三源并发竞速与 LRCLIB 兜底、匹配期 HUD 隐藏以及 `ToolboxDiagnostics` 统一脱敏诊断日志完全不变。
  - 将原自动缩放与 HUD 运行库测试完整迁移并入 Gradle JUnit 宿主单元测试（新增 `AutoScaleRuntimeTest` 15 项、`HudLyricsBridgeTest` 27 项）。

### 验证

- 全工程 Kotlin JUnit 宿主单元测试 12 套共 99/99 全部通过（`AutoScaleRuntimeTest` 15 项、`HudLyricsBridgeTest` 27 项、`ApkInstallerTest` 11 项、`HudDisplayOptionsTest` 8 项、`ScalePolicyTest` 7 项、`UpdateManagerTest` 7 项、`MotionPolicyTest` 6 项、`AppPickerTest` 5 项、`GitHubProxyTest` 4 项、`PreferencesRuleTest` 4 项、`DiagnosticsTest` 3 项、`LandscapePolicyTest` 2 项）。
- `:app:testDebugUnitTest`、`:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警；`scripts\verify-android.ps1` 与 APK 资源/DEX 核对全部通过（`versionCode=48`、`versionName=0.5.13`、正圆透明底自适应主图标与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`、`classes.dex` 完整包含 `autoscale` 与 `hud` 全部 36 个顶层类）。
- 正式包大小 `10,661,107` 字节，SHA256 `E37895E59FEF93E04D4CF0CC2F194FB3D24A069A724484569C5EEB4F66C2EDAF`，已同步至 `outputs\深蓝工具箱-Android.apk` 与 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮最终正式包尚未在模拟器或深蓝 L06 实车运行验收；自动缩放真实任务窗口调整与 Shizuku 重连、车机私有 HUD DSI 歌词显示与切歌显隐时序、内置 Shizuku 直装与自更新进程重启、ADB 远程实车安装、强制锁定横屏、开机恢复与诊断日志实机导出仍需实机/实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,661,107 字节 | `E37895E59FEF93E04D4CF0CC2F194FB3D24A069A724484569C5EEB4F66C2EDAF` |
| `深蓝工具箱-使用说明.md` | 13,011 字节 | `B9463208A8D41BBFB818DB4B75371B8F6E1A6A240C58EBC111081C85FD96290C` |
| `深蓝工具箱-Android-对应源码.zip` | 6,222,934 字节 | `52B93E6519E498145070ECF024FF719C090C78CB7F7FAA0532A779B8A22610DE` |

## [0.5.12] - 2026-11-21

### 优化与变更

- **HUD 歌词匹配极速优化**：
  - 国内三大歌词源（网易云音乐、QQ 音乐、酷狗音乐）由按顺序串行等待升级为 `ExecutorCompletionService` 并发竞速，最快有效命中即刻返回并立刻取消其余请求（总国内预算 3.5 秒，LRCLIB 仅在国内源均无有效结果时限时 5 秒兜底），消除慢源队头阻塞。
  - 新增 `RequestCancel` 连接级即时断开取消与协调任务中断机制：快速切歌、蓝牙避让、停播或权限丢失时立刻中止旧 HTTP 请求并释放线程，避免旧任务排队阻塞新曲目。
  - 酷狗新增直搜两步链路省去一次网络往返；全部请求启用 HTTP Keep-Alive 连接复用；新增 48 曲内存 LRU 缓存（重复/切回 0ms 瞬时命中）与 60 秒负缓存；命中后先回调 HUD 再异步落盘缓存，避开闪存 `fsync` 延迟。
  - `HudLyricEngine` 注册 `MediaSessionManager` 与 `MediaController` 监听，切歌与播放状态变化实时响应，不再等待 500ms 轮询周期。
- **内置 APK 安装器打通，应用内更新优先本机直装**：
  - `ApkInstaller` 接入真实 Shizuku `PackageInstaller` 直装会话：通过官方 Shizuku 服务获取系统安装器，创建会话、流式写入并 `fsync` 安装包、提交系统安装；使用显式 `PendingIntent` 与非导出 `DirectInstallResultReceiver` 回收安装结果，全程不依赖伪造回调或隐藏 `IIntentSender` 桩。
  - 更新弹窗（`UpdateDialog`）下载完成后按 Shizuku 状态自动选路：已授权时直接内置安装；Shizuku 运行但未授权时先申请授权，允许后继续内置安装、拒绝则回退系统安装界面；Shizuku 未安装或未启动时回退系统安装界面。
  - 系统安装界面在本机打不开时，自动把已下载的更新包载入「安装 APK」页，避免车机限制导致更新流程中断；同一弹窗内安装失败可直接「重试安装」，无需重新下载。
  - 安装结果区分处理：仅通道不可用、待人工确认、被系统策略阻断等场景自动回退系统安装界面；签名/组件冲突、无效包、存储不足等确定性失败直接显示系统原因，不做无意义回退。
  - 「安装 APK」页接入内置安装的实时阶段进度（创建会话、写入百分比、提交与系统回调），Shizuku 授权完成后自动刷新状态，并展示精确失败原因。
- **正在匹配时不显示在 HUD（消除占位显示）**：
  - 新增 `HudDisplaySettings.shouldDisplayOnHud` 统一判定：当 `lyricState` 为 `searching`（或空窗口、避让、设为不显示）时主动调用 `DsiController.idle()` 清屏隐藏并释放焦点，绝不向车机发送空占位 `SongBean`；待有效歌词匹配完成后立即推送显示。
  - 修正切歌时 `hudVisible` 写入早于 `syncHudOutput()` 导致的瞬时状态错位；更新 `HudLyricsPage` 与 `HudStatusPolicy`，清晰区分“匹配期间 HUD 暂不显示”与仪表连接状态，并展示缓存命中或实测匹配耗时。
- **统一可导出脱敏诊断日志**：
  - 新增 `HudDiagnostics` 与 `HudLyricsBridge.setDiagnosticsSink`，在 `ToolboxApplication`、`BootRestoreService` 与 `HudGateway` 接入统一 `ToolboxDiagnostics`，完整记录匹配起止、命中来源、缓存状态、耗时毫秒、各源摘要、HUD 显隐原因及 DSI 连接/焦点/清屏事件，严禁记录曲目名、歌词、URL 或私有路径。

### 验证

- HUD 运行库宿主测试 3 套共 54/54 通过（`LyricCatalogTests` 39、`LrcAndTrackTests` 7、`HudDisplaySettingsTests` 8）。
- 工具箱 Kotlin 单元测试 10 套共 57/57 通过（`HudDisplayOptionsTest` 8 项；新增 `ApkInstallerTest` 11 项覆盖直装成功、待确认/阻断回退、冲突不回退、提交后超时不清理、取消清理、并发拒绝、系统安装器缺失、结果接收器令牌校验与脱敏日志；`UpdateManagerTest` 新增更新安装选路与回退反馈用例，共 7 项）。
- 宿主联网基准 11 首常见中/外文、Live、无时长、无歌手及文件名风格曲目 11/11 准确命中（冷启动首曲 856ms，预热后 37ms～51ms、无歌手兜底 248ms；仅代表宿主网络验证，不代表 L06 实车结果）。
- `:app:testDebugUnitTest`、`:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警；`scripts\verify-android.ps1` 与 APK 资源/DEX 核对全部通过（`versionCode=47`、`versionName=0.5.12`、正圆透明底自适应主图标与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`、`classes.dex` 含 `RequestCancel`、`HudDiagnostics`、`shouldDisplayOnHud`、`setDiagnosticsSink`、`HudStatusPolicy`、`cancelActive`、`DirectInstallCoordinator`、`DirectInstallResultReceiver`、`DirectInstallStatusPolicy`、`UpdateInstallPolicy`、`AndroidShizukuInstallPort`）。
- 正式包大小 `10,629,607` 字节，SHA256 `E4B36F16E404CA9E09B7B116D7803AE15903E120554CD25E787E8B9D10F219EE`，已同步至 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮最终包尚未在模拟器或深蓝 L06 实车运行验收；内置 Shizuku 直装在 L06 上的真实 `PackageInstaller` 会话、自更新提交后进程终止与重启表现、系统安装界面受限时的内置安装页兜底、切歌时车机 HUD 清屏隐藏与上屏时序、L06 车机蜂窝网络下匹配延迟、连续切歌焦点稳定性、诊断日志实机导出，以及自动缩放、ADB 远程安装、强制横屏、开机恢复仍需实机/实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,629,607 字节 | `E4B36F16E404CA9E09B7B116D7803AE15903E120554CD25E787E8B9D10F219EE` |
| `深蓝工具箱-使用说明.md` | 12,581 字节 | `61A2E514A3A31DF6272804CD24BC0BFF49D7ACC09BAEFA947E4A93149D817B51` |
| `深蓝工具箱-Android-对应源码.zip` | 6,390,282 字节 | `33544F04C2E5E9655E3D3E85D4EAA20C8C3E6293717539BFF8BA77C5B6E2CF36` |

## [0.5.11] - 2026-11-20

### 修复

- **关于页 GitHub 访问令牌（PAT）默认隐藏**：
  - 修复 `AboutPage.kt` 中 `setSingleLine(true)` 写在密码输入类型之后覆盖 `PasswordTransformationMethod` 导致的 PAT 默认明文显示问题；调整为先设单行、再设密码输入类型并显式应用 `PasswordTransformationMethod`，默认密文隐藏。
  - 接入标准 `TextInputLayout` 尾图标点击监听，点击右侧图标可在隐藏/明文间切换并保留光标位置；同时启用 `IME_FLAG_NO_PERSONALIZED_LEARNING` 与禁用自动填充，防止输入法记忆或弹出敏感令牌。
  - 新增 `TokenDisplayPolicy` 纯逻辑策略，接入 `ToolboxDiagnostics` 脱敏诊断日志（记录初始化与手动切换状态，绝不记录令牌内容），并在 `UpdateManagerTest` 中新增 2 项宿主单元测试。

### 验证

- 宿主单元测试 9 个测试套件共 40/40 通过（`UpdateManagerTest` 新增 2 项 `TokenDisplayPolicy` 用例）。
- `:app:testDebugUnitTest`、`:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警；`scripts\verify-android.ps1` 与 APK 资源/DEX 核对全部通过（`versionCode=46`、`versionName=0.5.11`、正圆透明底自适应主图标与正圆 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`、`classes.dex` 含 `TokenDisplayPolicy`）。
- 正式包大小 `10,584,203` 字节，SHA256 `A47DBE10AFDD0C399ECC1B582E2D3C515F5CAAA3E263AE5C6A5A522526234004`，已同步至 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮最终包尚未在模拟器或深蓝 L06 实车运行验收；关于页 PAT 真实密文显隐切换、日志导出记录、车机端动画流畅度、Shizuku 自动缩放、ADB 远程实车安装、车机 HUD DSI、悬浮窗横屏、开机恢复与实车更新下载安装仍需实机/实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,584,203 字节 | `A47DBE10AFDD0C399ECC1B582E2D3C515F5CAAA3E263AE5C6A5A522526234004` |
| `深蓝工具箱-使用说明.md` | 9,941 字节 | `E74056E96C847DF072E065E13585758018A8B6A8C7EEE8914FC94C588A90A2CC` |
| `深蓝工具箱-Android-对应源码.zip` | 6,185,526 字节 | `1BA8B06308EE4F16630E8654E9A3F95EA0CEB035341AA3E981D1C79E5E0AC27A` |

## [0.5.10] - 2026-11-20

### 变更

- **全应用 Material Design 3 优雅动效体系**：
  - 新增 `ui/Motion.kt` 动效策略与 `res/anim` MD3 强调减速/加速缓动资源，统一管理全应用过渡节奏，自动遵循系统动画倍率与关闭设置，并接入动效配置、侧边栏伸缩及异常回退诊断日志。
  - **导航与壳层**：实现主页/工具页/同级页方向感知转场、页面卡片错峰渐显与顶部标题微抬过渡；宽屏侧边栏支持宽度/透明度/位移平滑伸缩且连点安全可逆，窄屏抽屉加入轻微视差；顶部菜单与界面大小按钮增加触控微弹；切换界面大小时平滑缩放淡入；底部提示条改用平滑滑入滑出；全局弹窗统一 MD3 缩放微移淡入/淡出窗口动效。
  - **组件与业务页**：全站按钮、分段按钮、首页与关于页卡片及弹窗条目接入弹性按压回弹反馈（打断进场动画时自动恢复完全可见）；状态徽章支持背景与前景色彩平滑插值与微弹；展开式选项抽屉加入图标旋转与选项错峰滑出；自动缩放滑块点击预设或锚点平滑滑动并配合数值微弹；应用选择弹窗图标异步淡入与空态平滑过渡；更新弹窗进度条平滑步进并防高频进度文字闪烁；全部六个工具页与关于页区块显隐与状态文本全面接入平滑过渡（HUD 歌词页支持歌名与歌词竖向轻滑切换）。
  - 新增 `MotionPolicyTest` 6 项宿主单元测试覆盖方向解析、倍率缩放、错峰上限、触发守卫、抽屉视差与高频文本更新合并窗口。

### 验证

- 宿主单元测试 9 个测试套件共 38/38 通过（新增 `MotionPolicyTest` 6 项）。
- `:app:testDebugUnitTest`、`:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警；`scripts\verify-android.ps1` 与 APK 资源核对全部通过（`versionCode=45`、`versionName=0.5.10`、正圆透明底自适应主图标与 `roundIcon`、双 ABI `libadb.so` + `assets/runtime.dex`、不含 Mono 运行库、官方 v2/v3 签名 `CN=Deepal Toolbox`）。
- 正式包大小 `10,584,059` 字节，SHA256 `FB65F9D0D92BE9509AECBACEED62CFAB954A7961107B8CC1685ECC7726952A70`，已同步至 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮最终包尚未在模拟器或深蓝 L06 实车运行验收；车机端动画流畅度、Shizuku 自动缩放、ADB 远程实车安装、车机 HUD DSI、悬浮窗横屏、开机恢复与实车更新下载安装仍需实机/实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,584,059 字节 | `FB65F9D0D92BE9509AECBACEED62CFAB954A7961107B8CC1685ECC7726952A70` |
| `深蓝工具箱-使用说明.md` | 9,570 字节 | `CFE952F5CF8494BD8453DD2ECB923D0287A682F631025820D24FA2A8B4350895` |
| `深蓝工具箱-Android-对应源码.zip` | 6,332,864 字节 | `F60A470D2345F3D06812292E7AD2E0C28E6FB76CEC1AC229C881B0EB6179784B` |

## [0.5.9] - 2026-11-20

### 变更

- **L06 高 DPI（`2560×1440 / 1280 dpi`）提示条与弹窗修复**：
  - 主界面引入基于缩放上下文 `uiContext` 的 `CoordinatorLayout` 宿主并显式使用 `uiContext` 创建底部 `Snackbar`，彻底修复车机 `1280 dpi` 下提示条按系统原始 8 倍密度巨大化遮屏的问题，并补充高 DPI 显示参数去重诊断日志。
  - 更新弹窗（`UpdateDialog`）复用 `MainActivity.fitDialogWindow`（上限 `560dp`）以在高 DPI 车机下保持系统栏隐藏，同时移除弹窗内直接调用的系统 `Toast`，改为应用内缩放提示条或弹窗内联反馈，并补充更新弹窗与失败链路诊断日志。
- **MD3 视觉与排版精修**：
  - 「界面大小」弹窗升级为 MD3 双列选中卡片网格（窄屏自动回落单列），在 200% 大字模式下无需滑动即可一屏直选「自动」与全部比例。
  - 精简首页 3 条副标题并优化卡片垂直留白，使 L06 默认 150% 下三行六卡完整展示于一屏且行高一致。
  - 「关于」页 PAT 占位提示精简为「GitHub 访问令牌 (PAT)」消除截断，代理节点区副标题改为独立测速状态并在下拉列表中实时标注各节点延迟。
  - 「安装 APK」切至「其他设备（ADB）」时隐藏无关的 Shizuku 状态与按钮并切换徽章为「ADB 远程」；「后台与开机」卡片增加 MD3 分隔线；消除自动缩放与 HUD 歌词页两处单字折行。
- **测试规范文档化**：
  - 在 `AGENTS.md`、`docs/维护说明.md` 与 `项目交接.md` 中明确可使用本机 MuMu Android 15 模拟器模拟 L06 `2560×1440 / 1280 dpi` 实测的规范与验收边界。

### 验证

- 宿主单元测试 8 个测试套件共 32/32 通过（新增 4 项 `DisplayScalePolicy` 单元测试）。
- `:app:testDebugUnitTest`、`:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警；`scripts\verify-android.ps1` 静态核对全部通过（`versionCode=44`、`versionName=0.5.9`、正圆透明底自适应图标、官方 v2/v3 签名 `CN=Deepal Toolbox`）。
- MuMu Android 15 模拟器（模拟 L06 `2560×1440 / 1280 dpi`）原地升级覆盖安装 `0.5.9` 成功并逐页复测上述修复项通过，全程无崩溃；测后已恢复模拟器默认显示参数。
- 正式包大小 `10,574,539` 字节，SHA256 `F44E3C797E3FB755849548D36F6E21A914232F2BC35240BADB693F08C5EFABD0`，已同步至 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：尚未在深蓝 L06 实车运行验收；Shizuku 自动缩放、ADB 远程实车安装、车机 HUD DSI、悬浮窗横屏、开机恢复与实车更新下载安装仍需实车验证。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,574,539 字节 | `F44E3C797E3FB755849548D36F6E21A914232F2BC35240BADB693F08C5EFABD0` |
| `深蓝工具箱-使用说明.md` | 8,934 字节 | `4EC0C89DE96CC1E2A80CFD2F270D1934E6D7366C0A5803A13D9F979E9B6AA60E` |
| `深蓝工具箱-Android-对应源码.zip` | 6,325,468 字节 | `1C80B04A61B753420EE50B3D0C267CABC9965761B5438287F6A8D32DF81F63FC` |

## [0.5.8] - 2026-11-19

### 变更

- **侧边导航栏边距与对齐优化**：
  - 将侧边导航栏 `Widget.Deepal.NavigationView` 的胶囊选中指示器左右外边距从 `12dp` 提升至 `16dp`，菜单项水平内边距从 `16dp` 调整为 `32dp`（使胶囊左缘与图标之间保留标准 `16dp` 内边距，彻底解决图标紧贴胶囊左边缘与屏幕左边缘的问题），图标与文字间距设为 `16dp`。
  - 将侧栏头部水平内边距调整为 `24dp`、顶部工具栏补充左右内边距，使顶部菜单图标、侧栏头部圆形徽章与下方所有菜单项图标保持同一垂直中轴线（`44dp`）对齐。
- **顶部工具栏界面调节按钮精简**：
  - 右上角「界面大小」操作入口移除比例文字（去掉 `SHOW_AS_ACTION_WITH_TEXT`），仅保留图标按钮显示，并在点击打开调节弹窗时写入请求与生效比例诊断日志。

### 验证

- 工具箱宿主单元测试 8 个测试套件共 28/28 通过。
- `:app:testDebugUnitTest`、`:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警通过。
- APK 静态核对通过：包名 `dev.deepal.toolbox`、`versionCode=43`、`versionName=0.5.8`、minSdk 26、targetSdk 36、正圆透明底自适应图标、不含 Mono 运行库、双 ABI `libadb.so` + `assets/runtime.dex`、官方 v2/v3 发行签名（`CN=Deepal Toolbox`）。
- 正式包大小 `10,562,226` 字节，SHA256 `BA86E54E3D216D0BC1A525D3837F70DBCE637592B53E75863F77B784CEAEF017`，已同步至 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮仅完成宿主构建、单元测试与 APK 静态核对，未在模拟器或 L06 实车运行验收。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,562,226 字节 | `BA86E54E3D216D0BC1A525D3837F70DBCE637592B53E75863F77B784CEAEF017` |
| `深蓝工具箱-使用说明.md` | 8,376 字节 | `F055BA12298D2F2944C272EEBFCA5C59C61F7A4F9E793ED7C5C2CD0D93F70337` |
| `深蓝工具箱-Android-对应源码.zip` | 6,160,478 字节 | `CEC548B83716C48D361B2177163A187D9C49739B916F56798EABCC435E963539` |

## [0.5.7] - 2026-11-19

### 变更

- **C# 迁移遗留问题与稳定性修复**：
  - 修复 Direct Boot（设备未解锁收到 `LOCKED_BOOT_COMPLETED`）时 `ToolboxApplication` 与 `BootRestoreService` 访问加密存储导致的崩溃，改为等待解锁后再恢复；补齐开机恢复通知栏“打开 Shizuku”快捷动作及 `BootRestoreService.isRunning` 状态追踪。
  - 修复 `MainActivity.ensureBackgroundProtection` 每次打开应用都会强制改写并开启「保持后台」的回归，改为仅在用户已开启时恢复；补齐隐藏/恢复最近任务卡片（`setExcludeFromRecents`）与切回前台时自动恢复 HUD 歌词桥和电池优化权限申请链路。
  - 修复 `ForceLandscapeService` 在息屏或锁屏时未撤销方向覆盖窗口的迁移遗留，抽象可单测的 `LandscapePolicy`；统一通知状态检查为 `NotificationManagerCompat.areNotificationsEnabled()`。
  - 修复 `ApkModifier` 对成品包全量 `readBytes()` 校验可能引发的大包 OOM 及成功路径不清理临时文件的问题，改为 64 KiB 流式 SHA-256 与 `finally` 自动回收；补充 `ApkInstaller` 与 `UpdateManager` 临时包清理；将诊断日志保存移至后台 IO 线程并补齐文件选择器缺失兜底；对 `ShizukuGateway` 和 `AdbGateway` 诊断事件做状态去重。
- **MD3 视觉、交互与车机体验全面升级**：
  - 完善 Material Design 3 浅/深色完整色调令牌（`surfaceContainerLowest`～`Highest`、语义状态容器色）、28dp 圆角对话框主题、Tonal 按钮样式、侧边导航栏 MD3 胶囊选中指示器与顶部/侧栏精致分隔线。
  - 修复 `ViewKit.scroll` 在固定侧栏场景下宽度测算偏差，改为自适应 `MaxWidthFrameLayout`；修复弹窗宽度适配未按「界面大小」缩放上下文计算的问题。
  - 首页卡片增加运行状态徽章与双列等高布局；`AppPickerDialog` 升级为 `ViewHolder` 复用并支持异步加载真实应用图标；`ExpandableOptionView` 补齐圆角水波纹与强调缓动动画；`UpdateDialog` 重构分层按钮避免窄屏/200% 缩放挤压；`AutoScalePage` 增加常用比例选中态、48dp 车机触控热区与拖拽防打断保护；`AboutPage` 独立成页，测速后即时刷新节点列表并补充无浏览器兜底。
- **代码重构与清理**：
  - 将关于页拆分为独立 `AboutPage.kt`，统一 `AdBInstallPage.kt` 命名为 `AdbInstallPage.kt`，收敛重复的面板/前台服务样板代码，删除未使用的旧版图标资源和 `minSdk 26` 以下死分支；修正 `构建.ps1` 在 Windows 环境变量含孤立引号时的测试执行稳定性。

### 验证

- 工具箱宿主单元测试 8 个测试套件共 28/28 通过（含新增 `LandscapePolicyTest`、`AppPickerTest`、`DiagnosticsTest`、`GitHubProxyTest`、`HudDisplayOptionsTest`、`PreferencesRuleTest`、`ScalePolicyTest`、`UpdateManagerTest`）。
- `:app:testDebugUnitTest`、`:app:lintVitalRelease`、`:app:assembleRelease` 零报错零告警通过。
- APK 静态核对通过：包名 `dev.deepal.toolbox`、`versionCode=42`、`versionName=0.5.7`、minSdk 26、targetSdk 36、正圆透明底自适应图标（`ic_launcher_background=#00000000` + `ic_launcher_foreground` + `ic_launcher_round`）、不含 Mono 运行库、双 ABI `libadb.so` + `assets/runtime.dex`、官方 v2/v3 发行签名（`CN=Deepal Toolbox`）。
- 正式包大小 `10,562,098` 字节，SHA256 `21E7879B0D93C1003FDF58B6FC7AC0F873F035437BAA84D9AC966B991C712A6E`，已同步至 `<DELIVERY_DIR>\深蓝工具箱-Android.apk` 并核对哈希一致。
- 未验收边界：本轮仅完成宿主构建、单元测试与 APK 静态核对，未在模拟器或 L06 实车运行验收。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,562,098 字节 | `21E7879B0D93C1003FDF58B6FC7AC0F873F035437BAA84D9AC966B991C712A6E` |
| `深蓝工具箱-使用说明.md` | 8,029 字节 | `77350422AA8E336CCCBEFF61636602CA92E79A916E6516982A8A3E49217AE0E9` |
| `深蓝工具箱-Android-对应源码.zip` | 6,159,182 字节 | `717A4749A927C1F9ECE185853C842C2F8CA99C5245727A13A56CE0E22AEF0A21` |

## [0.5.6] - 2026-11-19

### 变更

- 歌词显示选项（纯音乐时显示、未匹配到歌词时显示）与强制锁定横屏生效范围按钮升级为 MD3 展开式抽屉（ExpandableOptionView）：点击按钮向下平滑展开选项，带状态勾选与文字高亮；选择“自定义”时直接在下方展示输入框并自动聚焦软键盘。
- 应用自动缩放的“添加应用”与强制锁定横屏的“选择应用”优化为带实时搜索框的 MD3 弹窗列表（AppPickerDialog），支持按应用名与包名即时过滤搜索，避免大列表查找困难。
- HUD 歌词桥为纯音乐和未匹配歌词新增「不显示」选项，选中后隐藏歌词区域（`lyricStatus=0`），不向 HUD 发送多余替代文字。
- HUD 歌词桥新增蓝牙播放主动避让：识别到蓝牙音乐播放时主动释放仪表焦点与通道（`dsi.idle()`），防止与深蓝车机原生蓝牙音乐显示发生冲突；界面同步显示蓝牙播放状态。
- 整个工具箱的选项按钮统一按照展开式抽屉规范交互，保持界面的轻量与简洁，杜绝整屏弹窗干扰。

### 验证

- HUD 运行库宿主测试 31/31 通过（新增 MODE_OFF 空串输出与模式规范化断言）。
- 工具箱宿主单元测试 9/9 通过（包含 AppPickerTest 与 HudDisplayOptionsTest）。
- `:app:testDebugUnitTest`、`:app:lintVitalRelease`、`:app:assembleRelease` 成功。
- APK 静态核对通过：包名 `dev.deepal.toolbox`、`versionCode=41`、`versionName=0.5.6`、minSdk 26、targetSdk 36、圆形主图标、非 .NET、v2/v3 官方签名。
- 正式包大小 `10,744,329` 字节，SHA256 `DE1D023F2838320A792B2F4A414FC2E9467E6CF26F2B34D7DAB931959A02993D`。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,744,329 字节 | `DE1D023F2838320A792B2F4A414FC2E9467E6CF26F2B34D7DAB931959A02993D` |
| `深蓝工具箱-使用说明.md` | 6,913 字节 | `7BCAF5DB2DCD374741BAD4B37B8E94528E4C9F72E1E5D9EAB0AFD1F87F38B25E` |
| `深蓝工具箱-Android-对应源码.zip` | 6,290,173 字节 | `82877F9CFFFFF962FE67BCA10FAE5CC48D71EB0F876A5612861FD41095D0D503` |

## [0.5.5] - 2026-11-19

### 变更

- HUD 歌词来源顺序调整为：网易云音乐 → QQ 音乐 → 酷狗音乐 → LRCLIB。国内平台有可用同步歌词时直接采用，LRCLIB 只作为最后兜底。
- 四个来源会并发查询但严格按上述顺序采用结果，避免为了等待国内平台而串行阻塞；高优先级来源超时后才会查看下一来源。

### 验证

- HUD 运行库宿主测试 29/29 通过；新增“国内平台排在 LRCLIB 之前”的顺序回归断言。
- 工具箱宿主单元测试 7/7 通过。
- `:app:testDebugUnitTest`、`:app:lintVitalRelease`、`:app:assembleRelease` 成功。
- 宿主联网验证：《晴天》返回 QQ 音乐歌词，《苹果香》返回网易云音乐歌词，均未使用 LRCLIB；国内来源有结果时顺序生效。
- APK 静态核对通过：包名 `dev.deepal.toolbox`、`versionCode=40`、`versionName=0.5.5`、minSdk 26、targetSdk 36、圆形主图标、非 .NET、v2/v3 官方签名。
- 最终 APK DEX 核对到 `CatalogLyrics`、`LyricSearch` 和 `LyricProvider.providerOrder()`。
- 正式包大小 `10,705,353` 字节，SHA256 `9908F6D584C82EEA426C5850BE7132119E5A47207A05CC694483205584437F44`。

### 尚未验收

- 本轮没有模拟器或 L06 实车运行；国内平台优先顺序在车机网络环境、通知使用权和 TINNOVE/InCall DSI 下的实际效果未验收。
- 自定义替代文字、纯音乐识别和车机输入法交互边界继续沿用 0.5.4 的未验收说明。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,705,353 字节 | `9908F6D584C82EEA426C5850BE7132119E5A47207A05CC694483205584437F44` |
| `深蓝工具箱-使用说明.md` | 5,910 字节 | `D4E5D87D46034E50EDD21C5061FE80353A5E5F401E2DD4D9F58C9648516A420A` |
| `深蓝工具箱-Android-对应源码.zip` | 以 `outputs/SHA256.txt` 为准 | 以 `outputs/SHA256.txt` 为准 |

## [0.5.4] - 2026-11-19

### 新增

- HUD 歌词桥新增「歌词显示」设置：
  - 纯音乐时显示内容：`纯音乐，请欣赏`、`歌名`或`自定义`。
  - 未匹配到歌词时显示内容：`未匹配到歌词`、`歌名`或`自定义`。
  - 自定义内容最多 80 个字符，自动清理换行和控制字符；保存后下一轮 HUD 刷新立即生效。
  - 设置保存在原有 HUD 偏好中，关闭服务、重启工具箱或开机恢复后继续使用。
- 扩展歌词匹配来源：LRCLIB 之外增加网易云音乐、QQ 音乐和酷狗音乐搜索；改进文件名清理、歌手拆分、版本噪声过滤和时长校验，降低现场版、伴奏或错误版本误匹配。

### 修复

- LRCLIB 明确标记为纯音乐时使用独立的 `instrumental` 状态，不再被后续搜索覆盖成普通“未匹配”；HUD 按纯音乐设置显示替代内容。
- 未匹配、匹配失败和纯音乐状态会把歌词提示正确带入工具箱页面；HUD 状态变化时同步更新显示设置摘要。
- 修复同一首歌的替代显示文字改变后不立即重发 HUD 的问题：运行库现在同时比较当前、下一句和下下句内容，而不只比较歌词行号。

### 诊断

- 用户修改纯音乐或未匹配显示设置时记录模块、阶段、模式、是否自定义和保存结果；不记录自定义文字内容。
- HUD 状态日志增加两种显示模式和是否存在自定义文字，便于排查设置未生效。

### 验证

- HUD 运行库宿主测试 28/28 通过：歌词目录与匹配 15 项、歌词窗口与曲目身份 7 项、替代显示策略 6 项。
- 工具箱宿主单元测试 7/7 通过，其中新增 HUD 显示选项、自定义清理和非法模式回退测试。
- `:app:compileReleaseKotlin`、`:app:lintVitalRelease`、`:app:assembleRelease` 成功；release lint vital 通过。
- APK 静态核对通过：包名 `dev.deepal.toolbox`、`versionCode=39`、`versionName=0.5.4`、minSdk 26、targetSdk 36、圆形主图标、非 .NET、v2/v3 官方签名。
- 最终 APK DEX 核对到 `HudDisplaySettings`、`setPureMusicDisplay`、`setUnmatchedDisplay`、`LyricSearch`、`CatalogLyrics` 和 `LyricProvider`。
- 宿主联网冒烟通过：LRCLIB 对《苹果香》只返回非同步歌词时，运行库回退到网易云音乐并取得逐句 LRC，结果为 `ready`；《晴天》《光年之外》《夜曲》的 QQ 音乐和/或酷狗音乐通道返回可解析歌词。该结果只证明宿主网络和解析链路，不代表 L06 实车 DSI 已通过。
- 正式包大小 `10,705,097` 字节，SHA256 `B876F3B4DE4513BE8BBA7D0054226BBEF60BD00DBC2EFE595737A4B77677BFDD`。

### 尚未验收

- 本轮没有模拟器或 L06 实车运行；HUD 替代文字在车机的实际字体、宽度、换行和截断效果未验收。
- 纯音乐识别依赖歌词服务返回 `instrumental` 标记；未标记的无人声曲目仍可能进入“未匹配”分支。
- L06 车机网络环境下的多来源匹配、通知使用权、TINNOVE/InCall DSI 显示和停车状态下的触摸设置仍需实车验证。
- 自定义输入在车机输入法、旋转和 200% 界面大小下的实际交互未验收。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,705,097 字节 | `B876F3B4DE4513BE8BBA7D0054226BBEF60BD00DBC2EFE595737A4B77677BFDD` |
| `深蓝工具箱-使用说明.md` | 6,157 字节 | `7C35DC75BC8E4DB8732C3E08A78EC172A8B2393F86957AF0B7F00B0165B5E674` |
| `深蓝工具箱-Android-对应源码.zip` | 以 `outputs/SHA256.txt` 为准 | 以 `outputs/SHA256.txt` 为准 |

## [0.5.3] - 2026-11-19

### 修复

- 修复 HUD 歌词只显示歌名、长期停在“正在匹配同步歌词”：媒体元数据首次上报时通常还没有时长，稍后才补上真实时长；旧回调按含时长分桶的歌词键校验，时长变化后把已返回的匹配结果丢弃，`searching` 状态又不会重试。现在按稳定的“歌名+歌手”身份接收结果，时长桶变化时自动重发请求，搜索超过 20 秒自动重试；匹配失败或只有非同步歌词时向 HUD 发送明确提示。
- 修复开机自动恢复只打开工具箱主页、自动缩放不生效、必须手动“停用并重新启用”：
  - 自动缩放守护服务在工具箱进程或 Shizuku 死亡后会保留原 revision；旧逻辑重连时认为 revision 相同而忽略配置，服务保持 `enabled=false`。现在停止状态下的同一 revision 会重新应用。
  - 开机恢复会重新写入已保存规则的启用意图，最多等待 Shizuku 5 分钟，每 3 秒检查并在确认后自动启用；不启动工具箱界面。
  - 临时失去 Shizuku 不再清除用户的启用偏好；应用启动、后台保护和开机恢复都会重新应用。
  - `AutoScaleUserService` 版本提升到 38，强制 Shizuku 销毁旧 daemon 并加载新运行库。
- 诊断日志补充 HUD 歌词提示 `lyricsMessage`，以及开机等待、状态变化、重新写入启用意图、成功和超时记录。

### 验证

- HUD 运行库宿主测试 8/8 通过；新增“时长从 0 变为真实值后曲目身份不变”的回归断言。
- `:app:compileDebugKotlin`、`:app:compileReleaseKotlin`、`:app:assembleDebug`、`:app:assembleRelease`、`:app:testDebugUnitTest` 成功；release lint vital 通过。
- APK 静态核对包名、`versionCode=38`、`versionName=0.5.3`、minSdk 26、targetSdk 36、圆形图标、非 .NET、双 ABI、DPI DEX 和 v2/v3 官方签名通过。
- 最终 APK DEX 核对到 `service_version=38`、`acknowledged`、`HudLyricEngine.hudWindow`、`DeepalToolbox/0.5.3`、`autoscale_wait_state` 和重新写入启用意图路径。
- 正式包大小 `10,691,045` 字节，SHA256 `9C76C5CA5718D4A211E5862496D826CC99D865B61FE1B20C8663EB47E4D2278E`。

### 尚未验收

- 本轮没有模拟器或 L06 实车运行；HUD 的真实 LRCLIB 联网匹配、车机 TINNOVE/InCall DSI 显示、通知使用权、开机后 Shizuku 实际启动时序和自动缩放真实窗口效果仍需实车验证。
- 车机系统可能在开机后自动拉起应用主页；该行为属于车机自启动设置，按用户要求未添加界面守卫，需在车机设置中关闭深蓝工具箱的界面自启动。
- 系统强制停止、Shizuku 被杀、任务管理器停止或厂商深度清理仍可能中断功能。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,691,045 字节 | `9C76C5CA5718D4A211E5862496D826CC99D865B61FE1B20C8663EB47E4D2278E` |
| `深蓝工具箱-Android-对应源码.zip` | 6,200,856 字节 | `EF796386E8D049C16DBA668BF872D81B7DC01983F7CF1C3D73FF7C6764072CEB` |
| `深蓝工具箱-使用说明.md` | 5,825 字节 | `D783CEE7EF38F7A0BED295B72FC2DC57DF369CC55E3CD02C0DB5A02DA3FC654E` |

## [0.5.2] - 2026-11-19

### 修复

- 修复点击「修改APK」直接闪退：DPI 输入框不再重复挂载到两个父容器；工具页创建异常会写入诊断并提示，而不是直接退出。
- 修复自动缩放无法添加应用：选择应用后先关闭添加对话框，再保存规则，避免保存操作被仍打开的对话框拦截。
- 恢复真正的自动缩放运行库：通过 Shizuku UserService 调整前台任务的 requested density / screen dp，不再只保存启用意图；同时修正开机恢复意图写入错误偏好键的问题。
- 恢复 HUD 歌词桥运行库：读取标准媒体会话、匹配同步歌词并通过 TINNOVE/InCall DSI 发送到车机；页面显示实际歌名、歌手、歌词和仪表连接状态，不再固定停留在「正在读取正在播放的音乐」。
- 增加未捕获异常诊断；后台保护服务在 HUD 开启时采样状态并在服务未运行时尝试拉起。

### 验证

- `:app:compileDebugKotlin`、`:app:compileReleaseKotlin`、`:app:assembleDebug`、`:app:assembleRelease`、`:app:testDebugUnitTest` 成功。
- release lint vital 通过；APK 静态核对包名、`versionCode=37`、`versionName=0.5.2`、minSdk 26、targetSdk 36、圆形图标、非 .NET、双 ABI、DPI DEX 和 v2/v3 官方签名通过。
- 从最终 APK DEX 核对到自动缩放和 HUD 运行库的关键类。

### 尚未验收

- 本轮没有模拟器或 L06 实车运行；自动缩放、HUD DSI 和修改 APK 的修复尚未在设备上复测。
- 开机恢复、Shizuku 断线重连、系统强制停止和厂商深度清理仍保留既有边界。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,688,137 字节 | `21A844EF0FA36614EF0643A83941C95AE01DC734E825DA300D57E78022AE4472` |
| `深蓝工具箱-使用说明.md` | 4,838 字节 | `2D109E35A649E91120CF3FE76EEB2A15C1C57549FA2BEC8B361FE43B1C587646` |

## [0.5.1] - 2026-11-18

### 变更

- 按历史 C# 版本的界面基准，恢复旧版 Material 3 原生界面结构、导航、卡片、按钮、文案、界面大小对话框与作者卡片；底层仍为纯 Kotlin 原生 Android。
- 六个工具页恢复旧版可见布局和交互入口；远程 ADB、隐藏窗口缩放、车机 HUD DSI 等未接入能力仍明确标记，不伪造成功。
- 诊断日志导出改为包含版本、环境、界面标识和可读事件的同一份纯文本；导航、界面大小、权限、文件选择和关键操作写入统一日志。

### 验证

- `:app:compileDebugKotlin`、`:app:compileReleaseKotlin`、`:app:assembleDebug`、`:app:assembleRelease`、`:app:testDebugUnitTest` 成功。
- release APK 静态核对包名、`versionCode=36`、`versionName=0.5.1`、minSdk 26、targetSdk 36、主图标、非 .NET、v2/v3 官方签名通过。

### 尚未验收

- 没有模拟器或 L06 实车运行；旧版界面在车机窄屏、深色、大字体、200% 显示和触摸交互下仍需实车确认。
- 隐藏窗口自动缩放、Shizuku 直接安装、ADB 远程配对、车机私有 HUD DSI、开机恢复和诊断不可写场景均未完成设备验收。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 10,643,073 字节 | `E3BE34AA75222BE89DB8376E70E3B5F04E17C22B5F711AC29E582EB6F06A69A1` |
| `深蓝工具箱-Android-对应源码.zip` | 6,098,214 字节 | `9066F76CA6E088A1B03AFADF61C326FC21F5F0C303FECC5DEB3D7C65C9981206` |
| `深蓝工具箱-使用说明.md` | 4,628 字节 | `0581D1AD25B401EDF06E53C1CA5CB2B4B46F2816747D51870F5E2E4691FADED9` |

## [0.5.0] - 2026-11-18

### 变更

- 以 `Kotlin` 为主分支发布 0.5.0，完全舍弃 Windows 版本，只保留原生 Android 应用；历史 C# 版本保留在 `CSharp` 分支。
- 用 Kotlin、Jetpack Compose、Material 3 和 Android Gradle Plugin 重建应用外壳、六个工具入口、服务、偏好迁移和统一诊断日志。
- 删除旧 .NET for Android、C# Core、Java 桥接源码、旧测试、Windows 工程与双端构建脚本；按精简原则共用页面组件、服务通知和日志入口。
- 保留包名 `dev.deepal.toolbox`、官方 v2/v3 签名、圆形启动图标、DPI `runtime.dex`、Shizuku 外部依赖、HiddenApiBypass 与双 ABI `libadb.so`。

### 验证

- `:app:compileDebugKotlin`、`compileReleaseKotlin`、`:app:assembleDebug`、`:app:assembleRelease` 成功。
- 宿主单元测试 4/4 通过；release APK 静态核对包名/版本/SDK/图标/非 .NET/双 ABI/DPI DEX/v2/v3 签名通过。

### 尚未验收

- 没有模拟器或 L06 实车运行；隐藏窗口自动缩放、Shizuku 直接安装、ADB 远程配对、车机私有 HUD DSI、开机恢复和诊断不可写场景均未完成设备验收。

### 发布

- GitHub 私有仓库 `v0.5.0` 标签与 Release 已发布；4 个 Release 资产已下载并逐项核对 SHA256。

### 交付指纹

| 文件 | 大小 | SHA256 |
| --- | ---: | --- |
| `深蓝工具箱-Android.apk` | 16,205,896 字节 | `EA53F1D5BB26A7FF39ACE73B18766C0DA300F078402A3254B5598BFCFF8EEC82` |
| `深蓝工具箱-Android-对应源码.zip` | 5,663,598 字节 | `12E2821FECFEA534A6726F585F09154F597C19749FE2344F24B23AC2FB06812A` |
| `深蓝工具箱-使用说明.md` | 4,167 字节 | `F7D74A5E0F732065DA7D9F32B4AEE412BEE0DFC6EECA02D80A2F3CA61223DFB6` |

## [0.4.24] - 2026-11-18（历史版本）

历史 .NET for Android / Windows 双端版本；详细指纹与验收边界见已发布 Release 和项目外归档。历史结论不得自动沿用为 Kotlin 0.5.0 验收结果。
