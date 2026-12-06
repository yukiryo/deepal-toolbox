# 更新日志

本项目的所有显著变更都将记录在此文件中。

本文件格式基于 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，并且本项目遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [未发布]

## [0.8.0] - 2026-12-05

### 新增

- **无线 ADB 设备搜索与安装**：查找无线调试服务，选择设备后配对、连接并安装 APK。
- **L06 兼容认证**：设备实际提示 shell 密码时，输入框留空使用内置默认值，或输入本次使用的值；认证成功前不上传 APK。

### 修复

- 修复无线 ADB 认证与大数据传输兼容问题；取消安装时等待旧连接结束，避免旧任务继续传输。

## [0.7.4] - 2026-12-04

### 变更

- 整理「媒体增强」页的氛围灯音乐律动设置分组，让名称与当前选项显示更清楚。

## [0.7.3] - 2026-12-03

### 新增

- 工具箱自身支持在深蓝 L06 车机上进入分屏。

## [0.7.2] - 2026-12-03

### 修复

- 修复「修改 APK」的分屏兼容设置，确保改造包写入实际需要的分屏配置；不支持拆分安装包。

## [0.7.1] - 2026-12-03

### 修复

- 修复「媒体增强」中的状态胶囊文字偏位与轻微裁切，并统一卡片标题和状态位置。

## [0.7.0] - 2026-12-02

### 新增

- **氛围灯音乐律动**：提供多种色彩风格、亮度方式和过渡方式，可随音乐变化，并在暂停、通话或让位时平滑恢复。
- 氛围灯控制需要录音权限来读取实时音频节奏；不录音保存，也不上传音频。

### 变更

- 原「HUD 歌词桥」页面整合为「媒体增强」，集中管理歌词、主页媒体卡片和氛围灯功能。
- 非车机设备以预览模式展示氛围灯效果。

## [0.6.3] - 2026-12-01

### 变更

- 工具页在宽屏下使用左右窗格布局，各自独立滚动；窄屏自动改为上下排布。
- 改进应用选择和更新弹窗，搜索结果较少时收紧列表高度，大字缩放下保留操作按钮。

## [0.6.2] - 2026-12-01

### 修复

- 修复主页媒体卡片的播放控制按钮无法转发的问题。
- 暂停播放时继续更新卡片状态，避免卡片过早消失。

## [0.6.1] - 2026-12-01

### 修复

- 修复主页媒体卡片的播放控制转发和点击卡片打开当前播放器的问题。

## [0.6.0] - 2026-12-01

### 新增

- **主页媒体卡片**：把当前播放信息显示在车机主页卡片，并支持从卡片控制播放；可选择空闲来源，原生播放器使用卡片时自动让位。
- 「修改 APK」恢复本地签名与改包名能力，可在设备上生成改造包。

### 修复

- 减少歌词页面无变化时的重复刷新，改善来源选择弹窗的显示高度。

## [0.5.19] - 2026-11-27

### 新增

- HUD 歌词桥新增歌词来源选择、来源测速、失败回退和刷新按钮，断网时尽量保留现有歌词。

## [0.5.18] - 2026-11-26

### 修复

- 自动缩放和强制横屏会清理已卸载应用对应的规则；指定应用列表清空时自动停用。

## [0.5.17] - 2026-11-22

### 变更

- 合并侧栏品牌和首页入口，仅在内容超出屏幕时允许滚动。
- 夜间模式切换增加平滑动画。

## [0.5.16] - 2026-11-22

### 修复

- 改善检查更新和下载链接解析在网络超时、断连时的重试与错误提示。

## [0.5.15] - 2026-11-22

### 新增

- 顶栏新增夜间模式按钮，支持跟随系统、浅色和深色三种模式，并记住选择。

## [0.5.14] - 2026-11-22

### 新增

- 强制横屏支持同时选择多个应用；服务运行时可直接更新目标应用，列表清空后自动停用。

## [0.5.13] - 2026-11-21

### 变更

- 应用自动缩放和 HUD 歌词桥深度整合进工具箱原生模块，减少运行依赖并提升稳定性。

## [0.5.12] - 2026-11-21

### 新增

- 改善歌词来源并发匹配与缓存，歌曲变化时更快响应。
- 内置 APK 安装器；应用内更新会优先尝试 Shizuku 安装，并在不可用时回到系统安装界面。
- 歌词匹配期间不再向 HUD 显示占位内容。

## [0.5.11] - 2026-11-20

### 修复

- 关于页访问令牌默认隐藏，并可通过按钮切换显示。

## [0.5.10] - 2026-11-20

### 新增

- 为页面切换、按钮、卡片、选项抽屉和弹窗加入统一的 Material 3 动效。

### 修复

- 改善高 DPI 屏幕上的提示条与更新弹窗显示。
- 优化界面大小选择、首页卡片与工具页排版。

## [0.5.8] - 2026-11-19

### 变更

- 优化侧栏图标、文字间距和顶栏界面大小按钮。

## [0.5.7] - 2026-11-19

### 新增

- 应用选择支持按应用名或包名搜索。
- 歌词显示选项和横屏范围改为页内展开选择；支持纯音乐或未匹配歌词时隐藏内容，并在蓝牙播放时让位。

### 变更

- 统一 Material 3 页面样式，改善应用选择、弹窗、图标加载和触控布局。

### 修复

- 修复开机恢复、后台保护、横屏锁定和 APK 大文件处理中的稳定性问题。

## [0.5.5] - 2026-11-19

### 变更

- 调整歌词来源优先级，并并发查询多个来源以减少等待。

## [0.5.4] - 2026-11-19

### 新增

- HUD 歌词桥增加纯音乐、未匹配歌词的显示选项，并接入多个歌词来源。

### 变更

- 整理原生 Android 版的界面、导航、工具入口与诊断日志导出。

### 修复

- 改善歌词匹配结果、替代文字和 HUD 显示状态的同步。
- 修复 APK 修改页与应用选择的崩溃问题，恢复自动缩放和 HUD 歌词桥运行功能。
- 修复歌词匹配卡住和开机后自动缩放未恢复的问题，增加重试与状态恢复。

## [0.5.0] - 2026-11-18

### 变更

- 发布原生 Kotlin Android 版本，包含六个工具入口和统一诊断日志。

### 移除

- 停止维护并移除 Windows 桌面版本，改为仅交付原生 Android 应用。

## [0.4.24] - 2026-11-18

### 变更

- 「保持后台」与「开机自启」合并为「后台与开机」统一入口。

### 修复

- 修复开机后自动缩放仍需手动点「启用」的问题，支持按上次启用意图恢复并自动等待重连 Shizuku。

## [0.4.23] - 2026-11-18

### 新增

- Windows 与 Android 双端关于页新增作者卡片、GitHub 主页入口、作者简介与个人使用声明。

## [0.4.22] - 2026-11-18

### 新增

- Android 新增「开机自启」独立模块，支持设备重启后恢复已开启的「保持后台」「强制锁定横屏」和「应用自动缩放」，并支持在自动缩放开启时自动等待与重连 Shizuku（Windows 版保持 0.4.17 不变）。

## [0.4.21] - 2026-11-18

### 变更

- Android 自动缩放滑块轨道新增 25%、50%、100%、150%、200% 五个可点击圆点，支持轻触反馈、拖动避让与常用比例短暂停顿（Windows 版保持 0.4.17 不变）。

[未发布]: https://github.com/yukiryo/deepal-toolbox/compare/v0.8.0...HEAD
[0.8.0]: https://github.com/yukiryo/deepal-toolbox/compare/v0.7.4...v0.8.0
[0.7.4]: https://github.com/yukiryo/deepal-toolbox/compare/v0.7.3...v0.7.4
[0.7.3]: https://github.com/yukiryo/deepal-toolbox/compare/v0.7.2...v0.7.3
[0.7.2]: https://github.com/yukiryo/deepal-toolbox/compare/v0.7.1...v0.7.2
[0.7.1]: https://github.com/yukiryo/deepal-toolbox/compare/v0.7.0...v0.7.1
[0.7.0]: https://github.com/yukiryo/deepal-toolbox/compare/v0.6.3...v0.7.0
[0.6.3]: https://github.com/yukiryo/deepal-toolbox/compare/v0.6.2...v0.6.3
[0.6.2]: https://github.com/yukiryo/deepal-toolbox/compare/v0.6.1...v0.6.2
[0.6.1]: https://github.com/yukiryo/deepal-toolbox/compare/v0.6.0...v0.6.1
[0.6.0]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.19...v0.6.0
[0.5.19]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.18...v0.5.19
[0.5.18]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.17...v0.5.18
[0.5.17]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.16...v0.5.17
[0.5.16]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.15...v0.5.16
[0.5.15]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.14...v0.5.15
[0.5.14]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.13...v0.5.14
[0.5.13]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.12...v0.5.13
[0.5.12]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.11...v0.5.12
[0.5.11]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.10...v0.5.11
[0.5.10]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.8...v0.5.10
[0.5.8]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.7...v0.5.8
[0.5.7]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.5...v0.5.7
[0.5.5]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.4...v0.5.5
[0.5.4]: https://github.com/yukiryo/deepal-toolbox/compare/v0.5.0...v0.5.4
[0.5.0]: https://github.com/yukiryo/deepal-toolbox/compare/v0.4.24...v0.5.0
[0.4.24]: https://github.com/yukiryo/deepal-toolbox/compare/v0.4.23...v0.4.24
[0.4.23]: https://github.com/yukiryo/deepal-toolbox/compare/v0.4.22...v0.4.23
[0.4.22]: https://github.com/yukiryo/deepal-toolbox/compare/v0.4.21...v0.4.22
[0.4.21]: https://github.com/yukiryo/deepal-toolbox/releases/tag/v0.4.21
