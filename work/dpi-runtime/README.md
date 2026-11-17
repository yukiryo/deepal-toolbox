# APK 内 DPI 组件

当前组件仍为 **0.3.3**，随Windows0.3.4 / Android0.4.7 code17交付。首次无有效配置时，「整体页面缩放」默认为 **200%**；工具箱新默认初始DPI为 **0（跟随系统）**，因此以系统DPI乘200%，不再默认指定320 DPI。已保存的比例优先，旧两行配置仍按100%兼容。范围仍为100%–200%、步长1%，入口和设置窗口继续使用独立适中密度。

DPI 与缩放比例作为一组草稿，点「应用」才原子保存，点「取消」两项都不保存。当前DEX、双端版本与定向检查见 `work/dpi-default-200-verification`（公开源码包 `verification/dpi-default-200`）；旧 `dpi-scale-verification` 保留为0.3.2历史。

Core 对精确匹配已发布0.3.0 / 0.3.1 / 0.3.2指纹的组件原位升级，未知或篡改组件仍拒绝。更新工具箱后，需要重新勾选DPI工具修改并安装目标APK。保留目标应用原代码、原设置路径和Manifest v1合同。

这里的代码只构建一个独立 Java DEX 和自有验证 APK。它不替换目标 Application、不改写目标 DEX、不调用 ADB/wm、不修改系统密度、不申请悬浮窗或网络权限。

## 0.3.1 冻结交付物（历史）

本节是 0.3.1 发布时的记录，不描述当前工作目录中同名文件的大小或指纹；本轮证据以文首的 0.3.2 报告为准。

- `runtime.dex`：40,464 字节，SHA256 `57a5634e862ce62282ea08f66aa56484a15eb4448496f6b14eacaf977065e48c`，0.3.1 Material Design 3 界面。
- 当时 `work/src/Deepal.Toolbox.Core/Dpi/runtime.dex` 与上述 DEX 字节一致；同目录 `runtime.sha256` 保存相同的 SHA256。
- 当时 DEX 包含 46 个类，其中恰好 16 个为 `Bootstrap$P0..P15`；DEX 格式为 035，最低 API 21。该次界面改版没有改变 Manifest 合同。
- 已加入组件的 `fixture/probe.apk`：33,223 字节，SHA256 `80cb37b6ca78d679a7995775eabaab6b40d233853630800dc2e71470fc4f6d2d`。
- 未加入组件的 `fixture/original-probe.apk`：12,685 字节，SHA256 `0b190449b33a855f733ca035112069e3e2e121ac6007414a65129efb4bffa58b`；包名 `dev.deepal.dpi.probe`。供工具箱端到端修改验证使用。
- 未加入组件的 `fixture/control-probe.apk`：12,685 字节，SHA256 `df7819b96766c97eaaaaedc74488991bb503d0cdc27f4a516f55beabe2e489f4`；包名 `dev.deepal.dpi.control`。用于证明另一个应用不受影响。
- 原始 / 对照包只含同一份 `classes.dex`，SHA256 `80bab630000ef19212300c11053494188a13f150aafbc552775fb44288683cb4`；10 个 class_defs 全为 `fixture/`，没有运行时命名空间引用、组件 metadata 或 Provider，Application 和 4 个 Activity 的 `resizeableActivity=false`。

## Core / Manifest 合同（v1）

- 最低 Android API 21，DEX 035，Java 8 字节码。Core 决定是否在加入组件时将旧 APK 的 minSdk 提高到 21，并在 Changes 中列明。
- 独立附加为 `classesN.dex`，原应用 `classes.dex` / `classes2.dex` 等字节保持原样；只对精确识别的已发布组件 DEX 原位替换。
- 命名空间 `dev.deepal.apk.dpi.v1`；原 APK 中存在这个命名空间时必须先判断是否为同一版本、同一资源 SHA256 的组件。不能仅凭名字认定可以覆盖。
- Application 元数据：
  - `dev.deepal.apk.dpi.INITIAL_DPI`：整数，`0` 或 `80..1280`；Core 默认 `320`。缺失、类型不正确或无效值在运行时退回 `0`。
  - `dev.deepal.apk.dpi.RUNTIME_VERSION`：整数 `1`。
  - `dev.deepal.apk.dpi.RUNTIME_DEX`：本组件实际 DEX 条目路径。
- Provider 类全名 `dev.deepal.apk.dpi.v1.Bootstrap$P0` 到 `dev.deepal.apk.dpi.v1.Bootstrap$P15`。最多 16 个不同进程：application 有效主进程和所有 Activity 有效进程去重，每进程注册 1 个别名。P0 为 application 有效主进程。Activity alias 应解析目标 Activity 的进程。
- 每个 Provider：`android:exported="false"`、`android:directBootAware="false"`、`android:initOrder="2147483647"`。独立进程 Provider 设置相应 `android:process`；默认进程沿用 application 默认值。authority 建议 `${packageName}.deepal.dpi.pN`，Core 必须检查冲突。
- 不需要 manifest Activity / receiver / service / permission。
- Core 嵌入资源位置：`work/src/Deepal.Toolbox.Core/Dpi/runtime.dex`；SHA256 同目录 `runtime.sha256`。以最终文件内容为准。

## 行为

Provider 在原 Application 的 `attachBaseContext` 之后、`onCreate` 之前注册生命周期回调并修改该应用的 Resources。API 29+ 在 Activity `onCreate` 之前应用密度；21–28 在目标调用 `super.onCreate` 时尽早应用。创建、启动、恢复和配置变化后都会补应用。每个 Activity 另注册 ComponentCallbacks，在销毁时注销；现代 Android 的局部窗口配置变化也可由对应 Activity 回调接收。

修改逻辑复制现有 Configuration，仅调整 `densityDpi` 和匹配的 `screenWidthDp` / `screenHeightDp` / `smallestScreenWidthDp`，保留 locale、fontScale、uiMode、orientation、输入设备等字段。DisplayMetrics 复制后只改变逻辑 density / densityDpi / scaledDensity，保留像素和物理 xdpi / ydpi。不修改 `Resources.getSystem()`。有效密度为基准 DPI × 缩放百分比，始终从保存的基准或实际显示器密度计算，不在已缩放的资源上反复相乘；基准 1280 与 200% 可得到 2560，不用基准输入上限截断合成结果。

基准 `0` 表示从实际显示器读取系统基准；选择大于 100% 的缩放时仍应用合成密度。只有 `0 + 100%` 才是完全跟随系统；从未应用过本组件 override 的新进程在此模式下不干预原应用上下文。

每个正常 Activity 的 decor 内挂一个可拖动小 `DPI` 按钮，不增加全屏触摸容器；按钮范围以外的触摸由目标正常处理。0.3.1 的入口按 MD3 filled-tonal button 实现，视觉高 40dp、触区高 48dp。点击后打开按 MD3 规范实现的原生窗口，采用官方 baseline 浅深色角色、28dp 圆角、24dp 内容边距与两项文字操作。它没有链接官方 Material Components 库或依赖目标应用的 Material 资源。

窗口提供数值输入、`240/320/480` 和跟随系统的预设 chips，以及 100%–200%、步长 1% 的整体页面缩放滑杆和草稿百分比。预设与手输同步，所有草稿统一点“应用”才保存，“取消”不保存；错误在字段下方显示。大字体下字段按实际字体度量增高，chips 自动换行、操作可纵排，正文滚动时标题和操作保留。组件控制界面继续使用独立适中密度上下文，避免目标设到极端值后入口或窗口失去可用性。

Core 可识别精确匹配已交付 0.3.0 SHA256 `0e285b44858b39d475a4ac49e1c38be3fb8601007a388568ae85c09ed2c6b2fe`、0.3.1 SHA256 `57a5634e862ce62282ea08f66aa56484a15eb4448496f6b14eacaf977065e48c` 的旧组件，并原位替换为新版；未知或被修改的组件仍拒绝。设置文件与 Manifest 合同保持，升级后继续使用目标应用已经保存的 DPI，旧配置的缩放比例按 100% 读取。

两项一起保存到应用私有 noBackup 目录的 `deepal-dpi-v1/config`：文件锁加 AtomicFile，跨进程不依赖 SharedPreferences 缓存。当前格式为标记、基准 DPI、缩放百分比三行；旧两行格式兼容读取。其他 Activity / 进程恢复到前台时重新读取；需要应用的有效密度变化时，至多重建一次相应 Activity。保存后按当前有效密度判断是否重建，合成密度相同的不同设置不会额外重建，但仍会保存完整设置。组件不杀进程，不用无限重建循环。

启用密度覆盖时，配置变化会先使系统按系统密度刷新目标 Resources；目标自己处理 `onConfigurationChanged` 时，可能提前按系统密度重新创建 View。组件捕获事件发生时的旧 Activity / Screen 身份，稍后仅在同一实例仍存活时额外重建一次，使 View 像素尺寸也重新按所选基准与百分比创建。配置重建独立于保存设置的防重复值判断，连续第二次旋转仍可处理；pending 状态保留到实例销毁，重复通知不重复排队。系统已经销毁的旧实例和系统创建的替代实例不会由这个旧事件重建。`0 + 100%` 模式不为配置事件增加重建，`0 + 大于100%` 仍需应用缩放。

## 已知边界

- 这是公开 API 下的尽力兼容方案，不是任意 APK 全兼容保证。目标 Activity 的 `attachBaseContext` 比生命周期回调更早；API 21–28 的目标若在 `super.onCreate` 前读取尺寸或 inflate，组件无法保证截获。
- 有些应用、AppCompat 自定义 context、WebView、游戏/native renderer 或应用自己反复覆盖密度，会使用独立资源或缓存。它们可能部分页面不响应；不应对用户宣称已支持全部。
- API 33+ 且目标 targetSdk 33+ 的 Activity ComponentCallbacks 可以收到本 Activity 的局部配置事件；旧系统或旧 target 会回退为 application 回调，不能保证收到仍在前台的单个分屏窗口全部 bounds 变化。收到的非零配置事件会按上述规则重建；目标若不遵循正常 Activity 重建仍存在边界。
- 系统启动画面、IME、系统文件选择器、其他 package 的页面、独立 Dialog/PopupWindow 覆盖在 Activity 上时，不受本组件装饰层控制。
- 多进程配置在相应 Activity 下次恢复时同步，不主动操纵其他进程。Provider 数量上限为 16，超过应由 Core 明确拒绝。Direct Boot / isolated 服务等不纳入入口支持。
- 全局配置变化时，当前实现也可能重建仍存活的后台 Activity，使其下次显示时使用合成密度。这会产生相应生命周期回调；不保证目标自行保存的临时状态。当前运行范围以 0.3.2 报告为准。
- 重打包会更换签名，原应用的签名校验、加固和完整性验证可能拒绝启动，这与 DPI 实现本身独立。组件内部启动、生命周期和界面回调中的异常捕获避免将可选功能失败传播到原应用；VM/系统级失败仍不能承诺消除。

## 构建和自有验证

本机 D 盘开发工作区可使用根入口构建并同步 Core 的 DEX 与 SHA256：

```powershell
.\构建.ps1 -Target Dpi
```

公开源码包不含本机 JDK、Android SDK 或模拟器。独立构建时需向 `build.ps1` 显式传入 `-JavaDirectory` 与 `-AndroidSdkDirectory`；脚本使用 JDK 21 和 Android SDK 36 的 javac / D8 / aapt2。自行生成组件后，必须将 `runtime.dex` 和 `runtime.sha256` 两项一起同步到 Core。探针签名另用 zipalign / apksigner；fixture 使用独立测试签名，不能用于产品签名，也不随公开源码包收录。

`test-settings.ps1` 使用 `tests/DpiSettingsTest.java` 验证设置与兼容读取，可通过 `-JavaDirectory` 指定 JDK。`fixture/src/fixture/ScaleAccessibilityTest.java` 是自有探针的 Instrumentation 测试，不属于生产 runtime 源码；只能针对明确拥有的测试环境运行。

自有 fixture 包名 `dev.deepal.dpi.probe`，已签 `fixture/probe.apk`。它包含普通 Main / Second、独立 `:remote` 进程 Remote、自己处理配置变化的 Config，以及在 Application.onCreate 记录初始 DPI 的 ProbeApplication。日志标签 `DeepalDpiProbe`。不得把用户 APK 当测试代码运行。

必要行为回归：初始 320；输入 / 预设切换；100% / 150% / 200% 的实际文字与布局；跟随系统叠加缩放；两项应用 / 取消与重开持久；旧配置读取；普通页面 / 旋转 / 分屏；Config 页面旋转后资源值；Remote 进程与主进程切换后同步；极端基准与 200% 下入口仍可达；滑杆无障碍操作；按钮外正常触摸；错误输入不保存。静态检查只能确认编译、DEX 和签名，不能替代 Android 实机或自有模拟器行为验证；实际完成范围以本轮报告为准。

## 0.3.0 自有行为回归（历史）

以下是 0.3.0 的独立 QA 历史结果，不作为 0.3.1 或 0.3.2 的重新执行结论。测量同时检查 Configuration / DisplayMetrics、18sp TextView 的实际 `getTextSize()`、100dp 参照 View 的实际测量宽度，并用独立对照包检查系统与其他应用。0.3.1 界面专项历史结果在 `work/dpi-md3-verification`，其正式包检查在 `work/dpi-md3-release-verification`；本轮 0.3.2 记录在 `work/dpi-scale-verification`。

- 初始 320：文字 36px，参照 View 宽 200px；240：27px / 150px；480：54px / 300px。80 为 9px / 50px，1280 为 144px / 800px。极端值下组件入口 / 对话框仍可操作。
- `0` 恢复环境基准 240，并在重启后持久；非法 79 未保存；拖动后按钮之外的普通点击累计 0→3 成功。probe 设为 1280 时，对照包仍为 240 / 27px / 150px；组件全程没有修改系统 density。
- 旧实现曾发现 `configChanges` 页面旋转后资源为 480、已有 View 却为 240 的真实缺陷。当前修复后连续横→竖→横两次，最终均重新创建为 480 / 54px / 300px；局部窗口连续两次改为 1400px 和 2000px 宽，最终也均为 480 / 54px / 300px。
- 普通 Main 双旋转仅有框架本来需要的 2 次创建；`0` 模式 Config 双旋转额外创建数为 0；Remote 改 240、主进程 Second 改 480、再恢复旧 Remote 后正确同步 480，没有循环重建。

主要证据位于 `work/dpi-runtime-verification/`：`fixed-config-rotation-twice.log`、`fixed-config-resize.log`、`fixed-normal-recreation-count.json`、`fixed-zero-recreation-count.json`、`fixed-remote-resume-480.log`。静态结果及冻结 SHA 记录于本目录 `static-verification.json`。这些结果只证明自有 fixture 的上述路径，不扩大为任意第三方 APK 或未知 L06 固件的兼容保证。
