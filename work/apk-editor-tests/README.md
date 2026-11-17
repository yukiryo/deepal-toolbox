# APK 修改核心回归

测试只读写自有安装包夹具，不安装或运行 APK，不连接设备。项目直接编译当前 `work/src/Deepal.Toolbox.Core` 源码到独立目录，避免与双端产品构建共用 Core 的中间文件。

先运行 `generate-fixtures.ps1`：使用工作区已有 Android AAPT2 / API 36，将自有清单编译为真实二进制 AXML。然后运行 `dotnet run --project work/apk-editor-tests`。`Fixtures/base.dex` 由自有简单 Activity 经 JDK / D8 生成；不会重用用户 APK 的代码。

## 合同

- `ApkModificationOptions(bool EnableSplit = true, int? Dpi = null)`：null 不加入 DPI 组件；0 加入组件并跟系统；80–1280 指定初始密度。
- 新 `ApkService.ModifyAsync(input, output, options, progress, cancellationToken)` 返回 `ApkModificationResult`，与旧结果相同的路径、包名、实际变更和签名指纹字段。
- 旧 `BuildAsync` 保持仅分屏语义、原方法签名、旧结果类型和 SDK 行为。
- DPI 组件只新增独立 `classes.dex` / `classes2.dex` / …，原 DEX、资源和包名不变。输入 minSdk 小于 21 时只在 DPI 启用时提升到 21，并保持原有效 targetSdk、列出实际变更。
- 支持零 DEX 的纯 NativeActivity APK；若其显式声明 `hasCode=false`，加入组件时设为 true 并列出代码加载变更，保留原 Application 类名和原生程序。仅分屏时保持原标记。
- runtime namespace 为 `dev.deepal.apk.dpi.v1`，provider 为 `Bootstrap$P0` 到 `Bootstrap$P15`，每个应用主进程及 Activity 有效进程一个，最多 16 个。仅支持应用私有进程；共享 UID、外部共享进程和可识别的加固壳不自动注入。
- 三项应用级 metadata：`dev.deepal.apk.dpi.INITIAL_DPI`、`RUNTIME_VERSION`、`RUNTIME_DEX`。完整 marker、已知版本、canonical DEX 路径和内置 runtime SHA256 一致才承认已有组件；其它保留名称冲突均拒绝。
- provider 明确 `exported=false`、`directBootAware=false`、`initOrder=2147483647`，authority 为原包名加 `.deepal.dpi.pN`；不注册 Activity、服务、接收器或新增权限。
- 签名新增独立方法名 `RewriteAndSignWithPayloadsAsync`，保留旧反射调用。所有新增路径校验；新增和明确替换的语义分开；替换前仍验证原成员 CRC。

## 已确认的 Android 资源 ID

来源：工作区 Android 36 SDK `data/res/values/public-final.xml`，不是推测数字。

| 属性 | 资源 ID |
| --- | --- |
| name | `0x01010003` |
| sharedUserId | `0x0101000b` |
| hasCode | `0x0101000c` |
| exported | `0x01010010` |
| process | `0x01010011` |
| authorities | `0x01010018` |
| initOrder | `0x0101001a` |
| value | `0x01010024` |
| minSdkVersion | `0x0101020c` |
| targetSdkVersion | `0x01010270` |
| directBootAware | `0x01010505` |

初始 RED：`red.log` 为 1/25，通过项是旧 BuildAsync 基线；新增操作均因 API 缺失失败。扩充签名 payload 用例后的 RED 见 `red-payload.log`。

最终当前回归：`green.log` 为 45/45；原 Core 端到端 `legacy-core.log` 为 12/12；原 AXML UTF8/UTF16/未知块/幂等检查 `legacy-manifest.log` 全通过；ZIP 兼容 `legacy-zip.log` 为 17/17；原签名服务 `legacy-signing.log` 四组全通过。两次额外红绿证据分别为：`red-mapping.log` 的 42/44 → 修复后 44/44，`red-native.log` 的 44/45 → 最终 45/45。

独立 AAPT2 已实际解析生成结果，验证 provider 的 Android 资源 ID、非导出标记、进程、authority、初始化顺序、directBootAware 和初始 DPI 的强类型编码；测试本身也调用 AAPT2 断言这些实际输出，以及 NativeActivity 的 hasCode=true。此验证不等同于 Android 上的运行时效果测试。

保守限制：DPI 注入支持标准 DEX 035/037/038/039/040，单个原 DEX 最多 256MB；不支持 DEX 041 容器、compact DEX、共享 UID/外部共享页面进程、超 16 个有效进程、未知版本或被修改的组件，以及能识别的加固壳。自绘/游戏引擎、应用自己的资源覆盖和早于 provider 初始化使用的资源仍需实测。

测试产物在各次运行独立目录；其中临时签名密钥仅供测试，不属于交付源码。
