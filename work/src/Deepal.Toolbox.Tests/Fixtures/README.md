# 独立 APK 夹具

这些很小的无代码 APK 使用 Android 官方 AAPT2 / API 36 正常编译，用于回归检查拆分包声明，不安装或执行。

- `requiredsplit.apk`：manifest 根包含 `android:isSplitRequired="true"`。
- `requiredsplittypes.apk`：manifest 根包含非空 `android:requiredSplitTypes`。
- `required-play-splits.apk`：Play 的 `splits.required` 为 true，必须拒绝。
- `standalone-metadata.apk`：Play 的 `splits.required` 为 false，并保留 splits XML 资源 metadata；这是合法的独立包，应当接受。

前三份不能当成完整独立 APK 制作。测试先观察原实现错误接受前两份、误拒最后一份，再修正判断；没有把“文件名包含 split”作为判断依据。
