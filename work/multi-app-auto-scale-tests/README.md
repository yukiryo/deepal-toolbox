# 多应用自动缩放 C# 定向检查

从 `<REPO_ROOT>` 执行：

```powershell
.\work\multi-app-auto-scale-tests\run.ps1
```

独立 `net10.0` 控制台直接链接生产 `AutoScaleModels.cs`，只在本测试目录写入 `bin/obj`。没有 Android/Core 项目引用，不启动 Android、ADB 或用户应用。

19 个场景覆盖新旧状态解析、显式空列表、独立比例、实际 active 元数据、非法/不完整状态、旧应用查询格式、独立编辑草稿、新增默认100%、取消不修改、仅更新目标项，以及真实 JNI JSON 内容。测试通过公共模型结果断言；反射适配只用于让最初缺少多应用类型和属性的旧源码也能实际执行 RED，而不是以编译失败代替测试失败。

RED、GREEN 及实际输入指纹位于 `work/multi-app-auto-scale-verification/csharp`。这些是模型与草稿的真实宿主行为测试，不代表 Android UI、Shizuku 设备事务或 L06 实车验收。页面与 JNI 接线由根任务继续进行完整 Android 编译和发行核对。
