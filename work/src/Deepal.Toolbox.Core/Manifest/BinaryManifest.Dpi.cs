namespace Deepal.Toolbox.Core.Manifest;

internal sealed record DpiManifestState(string PackageName, int MinSdk, int TargetSdk,
    IReadOnlyList<string> Processes, string? RuntimeDex, int? InitialDpi);

public static partial class BinaryManifest
{
    internal const string DpiMetadataPrefix = "dev.deepal.apk.dpi.";
    internal const string DpiProviderPrefix = "dev.deepal.apk.dpi.v1.Bootstrap$P";
    private const string InitialDpiKey = DpiMetadataPrefix + "INITIAL_DPI";
    private const string RuntimeVersionKey = DpiMetadataPrefix + "RUNTIME_VERSION";
    private const string RuntimeDexKey = DpiMetadataPrefix + "RUNTIME_DEX";
    // Verified against Android SDK 36 data/res/values/public-final.xml.
    private const uint HasCodeId = 0x0101000c, ExportedId = 0x01010010, ProcessId = 0x01010011,
        AuthoritiesId = 0x01010018, InitOrderId = 0x0101001a,
        MinSdkId = 0x0101020c, TargetSdkId = 0x01010270, DirectBootAwareId = 0x01010505;

    internal static DpiManifestState ReadDpiState(byte[] bytes) => DescribeDpi(Document.Parse(bytes));

    internal static ManifestPatchResult ConfigureDpi(byte[] bytes, int dpi, string dexPath)
    {
        if (dpi != 0 && dpi is < 80 or > 1280) throw new ArgumentOutOfRangeException(nameof(dpi));
        var doc = Document.Parse(bytes);
        var state = DescribeDpi(doc);
        var info = Describe(doc);
        var root = doc.Nodes.Single(x => x.Name == "manifest" && x.Parent == null);
        var app = root.Children.Single(x => x.Name == "application");
        var androidIndex = doc.FindString(AndroidNs);
        if (androidIndex < 0 || !doc.HasAndroidNamespace)
            throw Bad("清单缺少标准 Android 命名空间，无法安全加入 DPI 组件。");
        var ns = (uint)androidIndex;
        var name = doc.ResourceString("name", NameId);
        var value = doc.ResourceString("value", ValueId);
        var changes = new List<string>();

        if (app.Attribute("hasCode", AndroidNs) is { } hasCode && !IsTrue(hasCode))
        {
            // Pure NativeActivity packages often disable Java code loading explicitly.
            app.SetAttribute(ns, doc.ResourceString("hasCode", HasCodeId), 0x12, uint.MaxValue);
            changes.Add("为独立 DPI 组件启用应用代码加载，保留原 Application 类名和原生程序");
        }

        if (state.MinSdk < 21)
        {
            var sdk = root.Children.SingleOrDefault(x => x.Name == "uses-sdk");
            var min = doc.ResourceString("minSdkVersion", MinSdkId);
            var target = doc.ResourceString("targetSdkVersion", TargetSdkId);
            if (sdk == null)
                AddElement(doc, root, "uses-sdk", ns,
                    [(min, (byte)0x10, 21u), (target, (byte)0x10, (uint)state.TargetSdk)], app);
            else
            {
                // Android defaults targetSdk to minSdk. Preserve that original effective target.
                if (sdk.Attribute("targetSdkVersion", AndroidNs) == null)
                    sdk.SetAttribute(ns, target, 0x10, (uint)state.TargetSdk);
                sdk.SetAttribute(ns, min, 0x10, 21);
            }
            changes.Add($"DPI 组件需要 Android 5.0+：最低版本由 API {state.MinSdk} 提升为 API 21");
        }

        if (state.RuntimeDex != null)
        {
            if (!string.Equals(state.RuntimeDex, dexPath, StringComparison.Ordinal))
                throw Bad("已有 DPI 组件的 DEX 路径与安装包不一致，已停止修改。");
            if (state.InitialDpi != dpi)
            {
                app.Children.Single(x => x.Name == "meta-data" &&
                    x.Attribute("name", AndroidNs)?.Text == InitialDpiKey).SetAttribute(ns, value, 0x10, (uint)dpi);
                changes.Add(dpi == 0 ? "DPI 组件初始设置改为跟随系统" : $"DPI 组件初始密度改为 {dpi}");
            }
        }
        else
        {
            AddElement(doc, app, "meta-data", ns,
                [(name, (byte)3, doc.String(InitialDpiKey)), (value, (byte)0x10, (uint)dpi)]);
            AddElement(doc, app, "meta-data", ns,
                [(name, (byte)3, doc.String(RuntimeVersionKey)), (value, (byte)0x10, 1u)]);
            AddElement(doc, app, "meta-data", ns,
                [(name, (byte)3, doc.String(RuntimeDexKey)), (value, (byte)3, doc.String(dexPath))]);
            var exported = doc.ResourceString("exported", ExportedId);
            var process = doc.ResourceString("process", ProcessId);
            var authorities = doc.ResourceString("authorities", AuthoritiesId);
            var order = doc.ResourceString("initOrder", InitOrderId);
            var directBoot = doc.ResourceString("directBootAware", DirectBootAwareId);
            for (var i = 0; i < state.Processes.Count; i++)
            {
                var effectiveProcess = state.Processes[i];
                var rawProcess = effectiveProcess.StartsWith(state.PackageName + ":", StringComparison.Ordinal)
                    ? effectiveProcess[state.PackageName.Length..] : effectiveProcess;
                AddElement(doc, app, "provider", ns,
                [
                    (name, (byte)3, doc.String(DpiProviderPrefix + i)),
                    (exported, (byte)0x12, 0u),
                    (process, (byte)3, doc.String(rawProcess)),
                    (authorities, (byte)3, doc.String(state.PackageName + ".deepal.dpi.p" + i)),
                    (order, (byte)0x10, (uint)int.MaxValue),
                    (directBoot, (byte)0x12, 0u),
                ]);
            }
            changes.Add(dpi == 0 ? "加入应用内 DPI 调节组件，初始跟随系统" : $"加入应用内 DPI 调节组件，初始密度 {dpi}");
            changes.Add($"为 {state.Processes.Count} 个应用私有进程注册 DPI 引导组件");
        }
        if (changes.Count == 0) return new(bytes.ToArray(), Array.Empty<string>());
        var result = doc.Serialize();
        var verified = ReadDpiState(result);
        var after = Read(result);
        if (verified.RuntimeDex != dexPath || verified.InitialDpi != dpi ||
            verified.PackageName != state.PackageName || verified.TargetSdk != state.TargetSdk ||
            verified.MinSdk != Math.Max(21, state.MinSdk) || after.ActivityCount != info.ActivityCount ||
            after.ConfiguredActivityCount != info.ConfiguredActivityCount)
            throw Bad("DPI 清单修改后的独立检查未通过，已停止制作。");
        return new(result, changes.AsReadOnly());
    }

    private static void ValidateDpiAttributeIdentities(Document doc)
    {
        // Android obtains these attributes by framework resource ID. Require our
        // name/namespace lookup to describe the same value before making DPI changes.
        (string Name, uint Id)[] identities =
        [
            ("name", NameId), ("value", ValueId), ("sharedUserId", 0x0101000b),
            ("hasCode", HasCodeId), ("process", ProcessId), ("authorities", AuthoritiesId),
            ("exported", ExportedId), ("initOrder", InitOrderId), ("directBootAware", DirectBootAwareId),
            ("minSdkVersion", MinSdkId), ("targetSdkVersion", TargetSdkId), ("resizeableActivity", ResizableId),
        ];
        foreach (var attribute in doc.Nodes.SelectMany(node => node.Attributes))
        {
            var byName = identities.FirstOrDefault(pair => pair.Name == attribute.Name);
            var byId = identities.FirstOrDefault(pair => pair.Id == attribute.ResourceId);
            if (attribute.Namespace == AndroidNs && byName.Name != null && attribute.ResourceId != byName.Id ||
                byId.Name != null && (attribute.Namespace != AndroidNs || attribute.Name != byId.Name))
                throw Bad("清单中的 Android 属性名称、命名空间与资源 ID 不一致，无法安全加入 DPI 组件。");
        }
    }

    private static DpiManifestState DescribeDpi(Document doc)
    {
        ValidateDpiAttributeIdentities(doc);
        var info = Describe(doc);
        if (info.IsSplitApk) throw Bad("DPI 组件仅支持完整独立 APK，不能直接修改拆分安装包。");
        if (info.ActivityCount == 0) throw Bad("安装包没有 Activity 页面，无法提供应用内 DPI 调节入口。");
        var root = doc.Nodes.Single(x => x.Parent == null);
        var app = root.Children.Single(x => x.Name == "application");
        if (!string.IsNullOrWhiteSpace(root.Attribute("sharedUserId", AndroidNs)?.Text))
            throw Bad("此 APK 使用共享系统身份，无法安全加入独立 DPI 组件。");
        var appClass = app.Attribute("name", AndroidNs)?.Text;
        if (appClass is "com.stub.StubApp" or "com.qihoo.util.StubApp" or
            "com.secneo.apkwrapper.ApplicationWrapper" or "com.tencent.StubShell.TxAppEntry" or
            "com.ijiami.JMApplication" or "s.h.e.l.l.S")
            throw Bad("检测到已知加固壳，无法保证 DPI 组件安全启动，请使用未加固的原始 APK。");

        string mainProcess = EffectiveProcess(app, info.PackageName, info.PackageName);
        var processes = new List<string> { mainProcess };
        processes.AddRange(app.Children.Where(x => x.Name == "activity")
            .Select(x => EffectiveProcess(x, mainProcess, info.PackageName))
            .Where(x => x != mainProcess).Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal));
        if (processes.Count > 16) throw Bad("此 APK 的页面分布在超过 16 个进程中，暂不支持加入 DPI 组件。");

        var markers = doc.Nodes.Where(x => x.Name == "meta-data" &&
            x.Attribute("name", AndroidNs)?.Text.StartsWith(DpiMetadataPrefix, StringComparison.Ordinal) == true).ToList();
        var providers = app.Children.Where(x => x.Name == "provider").ToList();
        var reservedProviders = providers.Where(x =>
            x.Attribute("name", AndroidNs)?.Text.StartsWith(DpiMetadataPrefix, StringComparison.Ordinal) == true ||
            ProviderAuthorities(x).Any(a => a.StartsWith(info.PackageName + ".deepal.dpi.", StringComparison.Ordinal))).ToList();
        string? runtimeDex = null;
        int? initialDpi = null;
        if (markers.Count > 0)
        {
            if (markers.Count != 3 || markers.Any(x => x.Parent != app || x.Attributes.Count != 2 || x.Children.Count != 0 ||
                    !Mapped(x, "name", NameId) || !Mapped(x, "value", ValueId)) ||
                markers.Count(x => x.Attribute("name", AndroidNs)?.Text == InitialDpiKey) != 1 ||
                markers.Count(x => x.Attribute("name", AndroidNs)?.Text == RuntimeVersionKey) != 1 ||
                markers.Count(x => x.Attribute("name", AndroidNs)?.Text == RuntimeDexKey) != 1)
                throw Bad("APK 含有无法识别的 DPI 组件标记，已停止修改。");
            var version = Marker(RuntimeVersionKey);
            var initial = Marker(InitialDpiKey);
            var path = Marker(RuntimeDexKey);
            if (version is not { Type: 0x10 or 0x11, Data: 1 } ||
                initial is not { Type: 0x10 or 0x11 } || initial.Data != 0 && initial.Data is < 80 or > 1280 ||
                path is not { Type: 3 } || string.IsNullOrEmpty(path.Text))
                throw Bad("APK 的 DPI 组件版本或配置不受支持，不能覆盖未知组件。");
            initialDpi = (int)initial.Data;
            runtimeDex = path.Text;
            if (reservedProviders.Count != processes.Count)
                throw Bad("已有 DPI 组件的进程引导配置不完整，已停止修改。");
            for (var i = 0; i < processes.Count; i++)
            {
                var owned = reservedProviders.Where(x => x.Attribute("name", AndroidNs)?.Text == DpiProviderPrefix + i).ToList();
                if (owned.Count != 1 || owned[0].Attributes.Count != 6 || owned[0].Children.Count != 0 ||
                    !Mapped(owned[0], "name", NameId) || !Mapped(owned[0], "exported", ExportedId) ||
                    !Mapped(owned[0], "process", ProcessId) || !Mapped(owned[0], "authorities", AuthoritiesId) ||
                    !Mapped(owned[0], "initOrder", InitOrderId) || !Mapped(owned[0], "directBootAware", DirectBootAwareId) ||
                    owned[0].Attribute("exported", AndroidNs) is not { Type: 0x12, Data: 0 } ||
                    owned[0].Attribute("directBootAware", AndroidNs) is not { Type: 0x12, Data: 0 } ||
                    owned[0].Attribute("initOrder", AndroidNs) is not { Type: 0x10 or 0x11, Data: int.MaxValue } ||
                    owned[0].Attribute("authorities", AndroidNs) is not { Type: 3 } authority ||
                    authority.Text != info.PackageName + ".deepal.dpi.p" + i ||
                    EffectiveProcess(owned[0], mainProcess, info.PackageName) != processes[i])
                    throw Bad("已有 DPI 引导组件存在冲突或被修改，无法安全重复制作。");
                if (providers.Except(owned).Any(p => ProviderAuthorities(p).Contains(authority.Text, StringComparer.Ordinal)))
                    throw Bad("DPI 引导组件的 authority 与原应用冲突，已停止修改。");
            }
        }
        else if (reservedProviders.Count > 0)
            throw Bad("APK 已占用 DPI 组件类名或 authority，但缺少有效的组件标记。");

        // Component names in our namespace are reserved; only the fully verified providers are ours.
        if (doc.Nodes.Except(reservedProviders).Any(x => x.Name != "meta-data" &&
            x.Attribute("name", AndroidNs)?.Text.StartsWith(DpiMetadataPrefix, StringComparison.Ordinal) == true))
            throw Bad("APK 已占用 DPI 组件命名空间，无法安全加入组件。");
        return new(info.PackageName, info.MinSdk, info.TargetSdk, processes.AsReadOnly(), runtimeDex, initialDpi);

        Attr? Marker(string key) => markers.Single(x => x.Attribute("name", AndroidNs)?.Text == key).Attribute("value", AndroidNs);
    }

    private static IEnumerable<string> ProviderAuthorities(Node node) =>
        (node.Attribute("authorities", AndroidNs)?.Text ?? "").Split(';', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);

    private static bool Mapped(Node node, string name, uint expectedId) =>
        node.Attribute(name, AndroidNs)?.ResourceId == expectedId;

    private static string EffectiveProcess(Node node, string inherited, string packageName)
    {
        var attribute = node.Attribute("process", AndroidNs);
        if (attribute != null && attribute.Type != 3)
            throw Bad("APK 的进程名称使用资源引用，无法安全判断 DPI 组件的作用范围。");
        var raw = attribute?.Text;
        var effective = string.IsNullOrEmpty(raw) ? inherited : raw[0] == ':' ? packageName + raw : raw;
        if (effective != packageName && !effective.StartsWith(packageName + ":", StringComparison.Ordinal))
            throw Bad("APK 使用外部共享进程，无法安全加入仅作用于本应用的 DPI 组件。");
        return effective;
    }

    private static Node AddElement(Document doc, Node parent, string tag, uint ns,
        IReadOnlyList<(uint Name, byte Type, uint Data)> attributes, Node? before = null)
    {
        var name = doc.String(tag);
        var sorted = attributes.OrderBy(x => doc.ResourceId(x.Name)).ToList();
        var start = new byte[36 + sorted.Count * 20];
        W16(start, 0, 0x0102); W16(start, 2, 16); W32(start, 4, (uint)start.Length);
        W32(start, 8, parent.LineNumber); W32(start, 12, Missing); W32(start, 16, Missing); W32(start, 20, name);
        W16(start, 24, 20); W16(start, 26, 20); W16(start, 28, (ushort)sorted.Count);
        for (var i = 0; i < sorted.Count; i++) WriteAttr(start, 36 + i * 20, ns, sorted[i].Name, sorted[i].Type, sorted[i].Data);
        var end = new byte[24];
        W16(end, 0, 0x0103); W16(end, 2, 16); W32(end, 4, 24);
        W32(end, 8, parent.LineNumber); W32(end, 12, Missing); W32(end, 16, Missing); W32(end, 20, name);
        var node = new Node { Document = doc, Chunk = start, EndChunk = end, Name = tag, Parent = parent };
        node.ReadAttributes();
        var chunkIndex = doc.Chunks.IndexOf(before?.Chunk ?? parent.EndChunk);
        if (chunkIndex < 0) throw Bad("清单父节点没有正确闭合，无法加入组件。");
        doc.Chunks.InsertRange(chunkIndex, [start, end]);
        if (before == null) parent.Children.Add(node);
        else parent.Children.Insert(parent.Children.IndexOf(before), node);
        doc.Nodes.Add(node);
        return node;
    }
}
