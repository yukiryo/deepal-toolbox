using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.Compression;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using Deepal.Toolbox.Core;
using Deepal.Toolbox.Core.Manifest;
using Deepal.Toolbox.Core.Signing;

var root = Path.Combine(AppContext.BaseDirectory, "runs", Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(root);
var service = new ApkService(Path.Combine(root, "keys"));
var failures = new List<string>();
int tests = 0;
var assembly = typeof(ApkService).Assembly;
var optionsType = assembly.GetType("Deepal.Toolbox.Core.ApkModificationOptions");
var modify = typeof(ApkService).GetMethod("ModifyAsync");

await Test("DPI API performs a real APK modification", async () =>
{
    string input = Fixture("base"), output = Output("first");
    string before = Hash(input);
    await Modify(input, output, false, 320);
    Check(File.Exists(output), "modified output is missing");
    Check(Hash(input) == before, "input APK changed");
    using var original = ZipFile.OpenRead(input);
    using var result = ZipFile.OpenRead(output);
    Check(result.GetEntry("classes.dex") != null, "runtime DEX was not added");
    byte[] manifest = Read(result.GetEntry("AndroidManifest.xml")!);
    var info = BinaryManifest.Read(manifest);
    Check(info.PackageName == "fixture.editor" && info.MinSdk == 21 && info.TargetSdk == 28, "package or SDK contract changed");
    Check(info.ConfiguredActivityCount == 0, "DPI-only unexpectedly enabled split");
    foreach (var entry in original.Entries.Where(e => e.FullName != "AndroidManifest.xml"))
        Check(Read(result.GetEntry(entry.FullName)!).SequenceEqual(Read(entry)), "original payload changed: " + entry.FullName);
    Check(ManifestString(manifest, "dev.deepal.apk.dpi.INITIAL_DPI"), "initial DPI metadata missing");
    Check(ManifestString(manifest, "dev.deepal.apk.dpi.v1.Bootstrap$P1"), "remote-process bootstrap missing");
    string dump = await DumpManifest(output);
    Check(dump.Contains("exported(0x01010010)=false") && dump.Contains("initOrder(0x0101001a)=2147483647") &&
        dump.Contains("directBootAware(0x01010505)=false") && dump.Contains("value(0x01010024)=320"), "Android AAPT2 cannot independently read the runtime contract");
});
await Test("existing BuildAsync remains split-only and preserves minSdk", async () =>
{
    var result = await service.BuildAsync(Fixture("base"), Output("legacy"));
    var info = await service.InspectAsync(result.OutputPath);
    using var zip = ZipFile.OpenRead(result.OutputPath);
    Check(info.IsConfigured && info.MinSdk == 16 && zip.GetEntry("classes.dex") == null, "legacy split behavior changed");
});
await Test("split and DPI can be combined", async () =>
{
    var result = await Modify(Fixture("base"), Output("both"), true, 0);
    var info = await service.InspectAsync(Property(result, "OutputPath"));
    Check(info.IsConfigured && info.MinSdk == 21, "combined options not applied");
    Check(((IReadOnlyList<string>)result.GetType().GetProperty("Changes")!.GetValue(result)!).Any(c => c.Contains("21")), "SDK increase was not reported");
});
await Test("minimum SDK increase preserves an implicit target SDK", async () =>
{
    var result = await Modify(Fixture("target-implicit"), Output("implicit"), false, 320);
    var info = await service.InspectAsync(Property(result, "OutputPath"));
    Check(info.MinSdk == 21 && info.TargetSdk == 16, "implicit target SDK was silently raised");
});
await Test("missing SDK node is inserted before application while preserving effective target", async () =>
{
    string output = Output("no-sdk");
    await Modify(Fixture("no-sdk"), output, false, 320);
    var info = await service.InspectAsync(output);
    Check(info.MinSdk == 21 && info.TargetSdk == 1, "missing SDK defaults were not preserved");
});
await Test("sixteen effective processes receive all sixteen independent provider classes", async () =>
{
    string output = Output("max-processes");
    await Modify(Fixture("max-processes"), output, false, 320);
    using var zip = ZipFile.OpenRead(output);
    byte[] manifest = Read(zip.GetEntry("AndroidManifest.xml")!);
    Check(ManifestString(manifest, "dev.deepal.apk.dpi.v1.Bootstrap$P15"), "sixteenth process bootstrap missing");
    await Modify(output, Output("max-repeat"), false, 320);
});
await Test("pure NativeActivity APK gains Java-code loading for its separate DPI runtime", async () =>
{
    string output = Output("native");
    var result = await Modify(Fixture("native-no-code"), output, false, 320);
    using var zip = ZipFile.OpenRead(output);
    Check(zip.GetEntry("classes.dex") != null, "native APK did not receive its first DEX");
    Check(((IReadOnlyList<string>)result.GetType().GetProperty("Changes")!.GetValue(result)!).Any(c => c.Contains("代码加载")), "code-loading flag change was not reported");
    Check((await DumpManifest(output)).Contains("hasCode(0x0101000c)=true"), "Android still sees Java code loading disabled");
    await Modify(output, Output("native-repeat"), false, 320);
});
foreach (int dpi in new[] { -1, 1, 79, 1281, int.MaxValue })
    await Test("reject invalid DPI " + dpi, async () => await Reject<ArgumentOutOfRangeException>(() => Modify(Fixture("base"), Output("invalid"), true, dpi)));
foreach (int dpi in new[] { 0, 80, 1280 })
    await Test("accept DPI boundary " + dpi, async () => await Modify(Fixture("base"), Output("boundary"), false, dpi));
await Test("empty modification does not produce a signed copy", async () =>
    await Reject<ArgumentException>(() => Modify(Fixture("base"), Output("empty"), false, null)));
foreach (string name in new[] { "shared-uid", "shared-process", "authority-conflict", "unknown-runtime", "hardened", "too-many-processes" })
    await Test("reject unsafe DPI integration " + name, async () =>
    {
        string destination = Output("rejected");
        await Reject<InvalidDataException>(() => Modify(Fixture(name), destination, false, 320));
        Check(!File.Exists(destination), "failed modification left output");
    });
foreach (var (name, id, raw, dangerous) in new[]
{
    ("shared-process", 0x01010011u, "fixture.editor", "com.other.shared"),
    ("shared-uid", 0x0101000bu, " ", "android.uid.system"),
})
    await Test("typed Android string controls DPI safety despite spoofed raw value " + name, async () =>
    {
        string input = Output("raw-mismatch"), output = Output("rejected-raw");
        Repack(Fixture(name), input, (entry, bytes) => entry == "AndroidManifest.xml" ? TamperAttribute(bytes, id, raw) : bytes);
        Check((await DumpManifest(input)).Contains(dangerous), "independent Android reader lost the actual unsafe value");
        await Reject<InvalidDataException>(() => Modify(input, output, false, 320));
        Check(!File.Exists(output), "raw string spoofing left a signed output");
    });
foreach (var (name, id, alias) in new[]
{
    ("shared-process", 0x01010011u, "versionName"),
    ("shared-uid", 0x0101000bu, "label"),
})
    await Test("Android attribute resource identity cannot hide unsafe DPI integration " + name, async () =>
    {
        string input = Output("resource-alias"), output = Output("rejected-alias");
        Repack(Fixture(name), input, (entry, bytes) => entry == "AndroidManifest.xml" ? TamperAttribute(bytes, id, alias, true) : bytes);
        Check((await DumpManifest(input)).Contains($"{alias}(0x{id:x8})"), "independent Android reader lost the remapped resource identity");
        await Reject<InvalidDataException>(() => Modify(input, output, false, 320));
        Check(!File.Exists(output), "resource identity spoofing left a signed output");
    });
await Test("known runtime is reused without adding a second DEX", async () =>
{
    string first = Output("repeat1"), second = Output("repeat2");
    await Modify(Fixture("base"), first, true, 320);
    await Modify(first, second, true, 320);
    using var one = ZipFile.OpenRead(first);
    using var two = ZipFile.OpenRead(second);
    Check(two.Entries.Count(e => e.FullName.EndsWith(".dex")) == 1, "runtime duplicated");
    Check(Read(one.GetEntry("AndroidManifest.xml")!).SequenceEqual(Read(two.GetEntry("AndroidManifest.xml")!)), "identical settings rewrote the manifest");
    Check(Read(one.GetEntry("classes.dex")!).SequenceEqual(Read(two.GetEntry("classes.dex")!)), "known runtime bytes changed");
});
await Test("runtime is appended after real original DEX without changing original raw bytes", async () =>
{
    string input = Output("real-dex-input"), output = Output("real-dex-output");
    byte[] dex = await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "base.dex"));
    AddMember(Fixture("base"), input, "classes.dex", dex);
    string before = Hash(input);
    await Modify(input, output, false, 320);
    using var result = ZipFile.OpenRead(output);
    Check(result.GetEntry("classes2.dex") != null && result.GetEntry("classes3.dex") == null, "runtime DEX is not canonical append");
    Check(Read(result.GetEntry("classes.dex")!).SequenceEqual(dex), "original DEX content changed");
    Check(Raw(input, "classes.dex").SequenceEqual(Raw(output, "classes.dex")), "original DEX compressed payload changed");
    Check(before == Hash(input), "original input changed");
});
await Test("known runtime can change its initial DPI", async () =>
{
    string first = Output("default1"), second = Output("default2");
    await Modify(Fixture("base"), first, false, 320);
    await Modify(first, second, false, 640);
    using var one = ZipFile.OpenRead(first);
    using var two = ZipFile.OpenRead(second);
    Check(!Read(one.GetEntry("AndroidManifest.xml")!).SequenceEqual(Read(two.GetEntry("AndroidManifest.xml")!)), "initial DPI did not change");
    Check(Read(one.GetEntry("classes.dex")!).SequenceEqual(Read(two.GetEntry("classes.dex")!)), "changing initial DPI replaced the runtime");
});
await Test("tampered recognized runtime is rejected", async () =>
{
    string first = Output("tamper1"), input = Output("tamper2");
    await Modify(Fixture("base"), first, false, 320);
    Repack(first, input, (name, bytes) => name == "classes.dex" ? bytes.Concat(new byte[] { 0 }).ToArray() : bytes);
    await Reject<InvalidDataException>(() => Modify(input, Output("tamper-result"), false, 320));
});
await Test("released 0.3.0 runtime upgrades in place while preserving original app code", async () =>
{
    string original = Output("upgrade-original"), current = Output("upgrade-current");
    byte[] appDex = await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "base.dex"));
    byte[] oldRuntime = await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "runtime-0.3.0.dex"));
    Check(Convert.ToHexString(SHA256.HashData(oldRuntime)).Equals("0E285B44858B39D475A4AC49E1C38BE3FB8601007A388568AE85C09ED2C6B2FE", StringComparison.Ordinal), "released runtime fixture changed");
    AddMember(Fixture("base"), original, "classes.dex", appDex);
    await Modify(original, current, false, 320);
    string old = Output("upgrade-old"), output = Output("upgrade-output");
    Repack(current, old, (name, bytes) => name == "classes2.dex" ? oldRuntime : bytes);
    object modified = await Modify(old, output, false, 320);
    using var before = ZipFile.OpenRead(current);
    using var after = ZipFile.OpenRead(output);
    Check(Read(before.GetEntry("classes2.dex")!).SequenceEqual(Read(after.GetEntry("classes2.dex")!)), "old component was not replaced by the current MD3 runtime");
    Check(after.GetEntry("classes3.dex") == null && Read(after.GetEntry("classes.dex")!).SequenceEqual(appDex), "upgrading duplicated the runtime or changed app code");
    Check(Raw(old, "classes.dex").SequenceEqual(Raw(output, "classes.dex")), "upgrading rewrote original compressed code");
    Check(Read(before.GetEntry("AndroidManifest.xml")!).SequenceEqual(Read(after.GetEntry("AndroidManifest.xml")!)), "unchanged settings rewrote the manifest during upgrade");
    Check(((IReadOnlyList<string>)modified.GetType().GetProperty("Changes")!.GetValue(modified)!).Any(c => c.Contains("更新")), "runtime upgrade was not disclosed in Changes");
});
await Test("released first-DEX component upgrades with combined options", async () =>
{
    string current = Output("upgrade-first"), old = Output("upgrade-first-old"), output = Output("upgrade-first-result");
    await Modify(Fixture("base"), current, false, 0);
    byte[] oldRuntime = await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "runtime-0.3.0.dex"));
    Repack(current, old, (name, bytes) => name == "classes.dex" ? oldRuntime : bytes);
    await Modify(old, output, true, 480);
    using var before = ZipFile.OpenRead(current);
    using var after = ZipFile.OpenRead(output);
    Check(Read(before.GetEntry("classes.dex")!).SequenceEqual(Read(after.GetEntry("classes.dex")!)) && after.GetEntry("classes2.dex") == null, "first-DEX upgrade did not replace in place");
    Check((await service.InspectAsync(output)).IsConfigured && (await DumpManifest(output)).Contains("value(0x01010024)=480"), "combined upgrade lost requested options");
});
await Test("modified released runtime remains unsafe to upgrade", async () =>
{
    string current = Output("upgrade-unsafe"), old = Output("upgrade-unsafe-old");
    await Modify(Fixture("base"), current, false, 320);
    byte[] oldRuntime = await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "runtime-0.3.0.dex"));
    Repack(current, old, (name, bytes) => name == "classes.dex" ? oldRuntime.Concat(new byte[] { 0 }).ToArray() : bytes);
    await Reject<InvalidDataException>(() => Modify(old, Output("upgrade-unsafe-result"), false, 320));
});
await Test("released 0.3.1 second-DEX runtime upgrades in place and preserves app payloads and manifest", async () =>
{
    string appCode = Output("upgrade-031-app-code"), original = Output("upgrade-031-original"), current = Output("upgrade-031-current");
    byte[] appDex = await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "base.dex"));
    byte[] oldRuntime = await Released031Runtime();
    AddMember(Fixture("base"), appCode, "classes.dex", appDex);
    AddMember(appCode, original, "assets/upgrade-031-preserve.txt", Encoding.UTF8.GetBytes(string.Concat(Enumerable.Repeat("original app asset 0123456789\n", 64))));
    await Modify(original, current, false, 320);
    string old = Output("upgrade-031-old"), output = Output("upgrade-031-result");
    Repack(current, old, (name, bytes) => name == "classes2.dex" ? oldRuntime : bytes);
    string inputHash = Hash(old);
    object modified = await Modify(old, output, false, 320);
    using var expected = ZipFile.OpenRead(current);
    using var before = ZipFile.OpenRead(old);
    using var after = ZipFile.OpenRead(output);
    byte[] currentRuntime = Read(expected.GetEntry("classes2.dex")!);
    Check(!currentRuntime.SequenceEqual(oldRuntime), "0.3.1 upgrade regression requires a newly built runtime");
    Check(after.Entries.Count(e => e.FullName.EndsWith(".dex", StringComparison.Ordinal)) == 2 &&
        Read(after.GetEntry("classes2.dex")!).SequenceEqual(currentRuntime), "0.3.1 second-DEX component was not replaced in place by the current runtime");
    Check(Read(after.GetEntry("classes.dex")!).SequenceEqual(appDex), "0.3.1 upgrade changed original app code");
    Check(Read(before.GetEntry("AndroidManifest.xml")!).SequenceEqual(Read(after.GetEntry("AndroidManifest.xml")!)), "unchanged 0.3.1 settings rewrote the manifest during upgrade");
    foreach (var entry in before.Entries.Where(e => e.FullName != "AndroidManifest.xml" && e.FullName != "classes2.dex" && !e.FullName.StartsWith("META-INF/", StringComparison.Ordinal)))
    {
        Check(Read(after.GetEntry(entry.FullName)!).SequenceEqual(Read(entry)), "0.3.1 upgrade changed original payload: " + entry.FullName);
        Check(Raw(old, entry.FullName).SequenceEqual(Raw(output, entry.FullName)), "0.3.1 upgrade rewrote original compressed payload: " + entry.FullName);
    }
    Check(Hash(old) == inputHash, "0.3.1 upgrade changed its input APK");
    Check(((IReadOnlyList<string>)modified.GetType().GetProperty("Changes")!.GetValue(modified)!).Any(c => c.Contains("更新")), "0.3.1 runtime upgrade was not disclosed in Changes");
});
await Test("released 0.3.1 first-DEX runtime upgrades while enabling split and changing initial DPI", async () =>
{
    string current = Output("upgrade-031-first"), old = Output("upgrade-031-first-old"), output = Output("upgrade-031-first-result");
    await Modify(Fixture("base"), current, false, 0);
    byte[] oldRuntime = await Released031Runtime();
    Repack(current, old, (name, bytes) => name == "classes.dex" ? oldRuntime : bytes);
    Check(!(await service.InspectAsync(old)).IsConfigured, "0.3.1 combined upgrade fixture already has split enabled");
    object modified = await Modify(old, output, true, 480);
    using var expected = ZipFile.OpenRead(current);
    using var before = ZipFile.OpenRead(old);
    using var after = ZipFile.OpenRead(output);
    Check(!Read(expected.GetEntry("classes.dex")!).SequenceEqual(oldRuntime), "0.3.1 upgrade regression requires a newly built runtime");
    Check(after.Entries.Count(e => e.FullName.EndsWith(".dex", StringComparison.Ordinal)) == 1 &&
        Read(after.GetEntry("classes.dex")!).SequenceEqual(Read(expected.GetEntry("classes.dex")!)), "0.3.1 first-DEX upgrade did not replace the component in place");
    Check(!Read(before.GetEntry("AndroidManifest.xml")!).SequenceEqual(Read(after.GetEntry("AndroidManifest.xml")!)), "0.3.1 combined upgrade did not change requested manifest options");
    var info = await service.InspectAsync(output);
    Check(info.IsConfigured && info.PackageName == "fixture.editor" && info.MinSdk == 21 && info.TargetSdk == 28 &&
        (await DumpManifest(output)).Contains("value(0x01010024)=480"), "0.3.1 combined upgrade lost requested options or original package/SDK contract");
    Check(((IReadOnlyList<string>)modified.GetType().GetProperty("Changes")!.GetValue(modified)!).Any(c => c.Contains("更新")), "0.3.1 combined runtime upgrade was not disclosed in Changes");
});
await Test("same-length tampering of released 0.3.1 runtime is rejected without output", async () =>
{
    string current = Output("upgrade-031-unsafe"), old = Output("upgrade-031-unsafe-old"), output = Output("upgrade-031-unsafe-result");
    await Modify(Fixture("base"), current, false, 320);
    byte[] oldRuntime = await Released031Runtime();
    byte[] tamperedRuntime = oldRuntime.ToArray();
    tamperedRuntime[^1] ^= 1;
    Repack(current, old, (name, bytes) => name == "classes.dex" ? tamperedRuntime : bytes);
    string inputHash = Hash(old);
    await Reject<InvalidDataException>(() => Modify(old, output, false, 320));
    Check(!File.Exists(output), "tampered 0.3.1 component left a signed output");
    Check(Hash(old) == inputHash, "rejecting a tampered 0.3.1 component changed its input APK");
});
await Test("released 0.3.2 second-DEX runtime upgrades in place and preserves app payloads and manifest", async () =>
{
    string appCode = Output("upgrade-032-app-code"), original = Output("upgrade-032-original"), current = Output("upgrade-032-current");
    byte[] appDex = await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "base.dex"));
    byte[] oldRuntime = await Released032Runtime();
    AddMember(Fixture("base"), appCode, "classes.dex", appDex);
    AddMember(appCode, original, "assets/upgrade-032-preserve.txt", Encoding.UTF8.GetBytes(string.Concat(Enumerable.Repeat("original app asset 0123456789\n", 64))));
    await Modify(original, current, false, 320);
    string old = Output("upgrade-032-old"), output = Output("upgrade-032-result");
    Repack(current, old, (name, bytes) => name == "classes2.dex" ? oldRuntime : bytes);
    string inputHash = Hash(old);
    object modified = await Modify(old, output, false, 320);
    using var expected = ZipFile.OpenRead(current);
    using var before = ZipFile.OpenRead(old);
    using var after = ZipFile.OpenRead(output);
    byte[] currentRuntime = Read(expected.GetEntry("classes2.dex")!);
    Check(!currentRuntime.SequenceEqual(oldRuntime), "0.3.2 upgrade regression requires a newly built runtime");
    Check(after.Entries.Count(e => e.FullName.EndsWith(".dex", StringComparison.Ordinal)) == 2 &&
        Read(after.GetEntry("classes2.dex")!).SequenceEqual(currentRuntime), "0.3.2 second-DEX component was not replaced in place by the current runtime");
    Check(Read(after.GetEntry("classes.dex")!).SequenceEqual(appDex), "0.3.2 upgrade changed original app code");
    Check(Read(before.GetEntry("AndroidManifest.xml")!).SequenceEqual(Read(after.GetEntry("AndroidManifest.xml")!)), "unchanged 0.3.2 settings rewrote the manifest during upgrade");
    foreach (var entry in before.Entries.Where(e => e.FullName != "AndroidManifest.xml" && e.FullName != "classes2.dex" && !e.FullName.StartsWith("META-INF/", StringComparison.Ordinal)))
    {
        Check(Read(after.GetEntry(entry.FullName)!).SequenceEqual(Read(entry)), "0.3.2 upgrade changed original payload: " + entry.FullName);
        Check(Raw(old, entry.FullName).SequenceEqual(Raw(output, entry.FullName)), "0.3.2 upgrade rewrote original compressed payload: " + entry.FullName);
    }
    Check(Hash(old) == inputHash, "0.3.2 upgrade changed its input APK");
    Check(((IReadOnlyList<string>)modified.GetType().GetProperty("Changes")!.GetValue(modified)!).Any(c => c.Contains("更新")), "0.3.2 runtime upgrade was not disclosed in Changes");
});
await Test("same-length tampering of released 0.3.2 runtime is rejected without output", async () =>
{
    string current = Output("upgrade-032-unsafe"), old = Output("upgrade-032-unsafe-old"), output = Output("upgrade-032-unsafe-result");
    await Modify(Fixture("base"), current, false, 320);
    byte[] oldRuntime = await Released032Runtime();
    byte[] tamperedRuntime = oldRuntime.ToArray();
    tamperedRuntime[^1] ^= 1;
    Repack(current, old, (name, bytes) => name == "classes.dex" ? tamperedRuntime : bytes);
    string inputHash = Hash(old);
    await Reject<InvalidDataException>(() => Modify(old, output, false, 320));
    Check(!File.Exists(output), "tampered 0.3.2 component left a signed output");
    Check(Hash(old) == inputHash, "rejecting a tampered 0.3.2 component changed its input APK");
});
foreach (uint resourceId in new[] { 0x01010010u, 0x01010024u })
    await Test("owned runtime refuses altered Android attribute mapping " + resourceId.ToString("x8"), async () =>
    {
        string first = Output("map1"), input = Output("map2");
        await Modify(Fixture("base"), first, false, 0);
        Repack(first, input, (name, bytes) => name == "AndroidManifest.xml" ? RemapResource(bytes, resourceId) : bytes);
        await Reject<InvalidDataException>(() => Modify(input, Output("map-result"), false, 0));
    });
await Test("runtime class namespace without ownership metadata is rejected", async () =>
{
    string first = Output("collision1"), input = Output("collision2");
    await Modify(Fixture("base"), first, false, 320);
    using var original = ZipFile.OpenRead(Fixture("base"));
    byte[] originalManifest = Read(original.GetEntry("AndroidManifest.xml")!);
    Repack(first, input, (name, bytes) => name == "AndroidManifest.xml" ? originalManifest : bytes);
    await Reject<InvalidDataException>(() => Modify(input, Output("collision-result"), false, 320));
});
await Test("noncanonical DEX sequence is rejected", async () =>
{
    string input = Output("gap-input");
    using (var source = ZipFile.OpenRead(Fixture("base")))
    using (var target = ZipFile.Open(input, ZipArchiveMode.Create))
    {
        foreach (var entry in source.Entries) { using var writer = target.CreateEntry(entry.FullName).Open(); writer.Write(Read(entry)); }
        using var dex = target.CreateEntry("classes2.dex").Open(); dex.Write("invalid but should fail on name first"u8);
    }
    await Reject<InvalidDataException>(() => Modify(input, Output("gap-output"), false, 320));
});
foreach (string name in new[] { "classes1.dex", "classes01.dex", "Classes.dex", "classes0.dex" })
    await Test("reject ambiguous root DEX name " + name, async () =>
    {
        string input = Output("ambiguous-input");
        AddMember(Fixture("base"), input, name, await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "base.dex")));
        await Reject<InvalidDataException>(() => Modify(input, Output("ambiguous-output"), false, 320));
    });
await Test("cancellation and existing-output safety survive DPI path", async () =>
{
    string destination = Output("cancel");
    using var cancelled = new CancellationTokenSource(); cancelled.Cancel();
    await Reject<OperationCanceledException>(() => Modify(Fixture("base"), destination, false, 320, cancelled.Token));
    Check(!File.Exists(destination), "cancel left output");
    await File.WriteAllTextAsync(destination, "keep");
    await Reject<IOException>(() => Modify(Fixture("base"), destination, false, 320));
    Check(await File.ReadAllTextAsync(destination) == "keep", "existing output was overwritten");
});
await Test("signer adds payload and preserves existing raw payload", async () =>
{
    string input = Fixture("base"), output = Output("sign-add");
    await SignPayload(input, output, new[] { ("classes.dex", new byte[] { 1, 2, 3 }, false) });
    using var source = ZipFile.OpenRead(input);
    using var result = ZipFile.OpenRead(output);
    Check(Read(result.GetEntry("classes.dex")!).SequenceEqual(new byte[] { 1, 2, 3 }), "added payload missing");
    foreach (var entry in source.Entries.Where(e => e.FullName != "AndroidManifest.xml"))
        Check(Raw(input, entry.FullName).SequenceEqual(Raw(output, entry.FullName)), "raw compressed payload changed");
});
foreach (var change in new[]
{
    (Name: "../escape.dex", Replace: false),
    (Name: "/classes.dex", Replace: false),
    (Name: "dir\\classes.dex", Replace: false),
    (Name: "META-INF/OTHER.SF", Replace: false),
    (Name: "AndroidManifest.xml", Replace: true),
    (Name: "classes.dex", Replace: true),
})
    await Test("signer rejects unsafe payload request " + change.Name, async () =>
    {
        string output = Output("sign-reject");
        await Reject<ArgumentException>(() => SignPayload(Fixture("base"), output, new[] { (change.Name, new byte[] { 1 }, change.Replace) }));
        Check(!File.Exists(output), "rejected payload left an output");
    });
await Test("signer refuses replacing an existing member without explicit replacement", async () =>
{
    string input = Output("existing-dex"), output = Output("existing-dex-output");
    AddMember(Fixture("base"), input, "classes.dex", new byte[] { 1 });
    await Reject<ArgumentException>(() => SignPayload(input, output, new[] { ("classes.dex", new byte[] { 2 }, false) }));
    Check(!File.Exists(output), "implicit replacement left output");
});
await Test("signer rejects duplicate payload requests", async () =>
    await Reject<ArgumentException>(() => SignPayload(Fixture("base"), Output("duplicate-request"), new[] { ("classes.dex", new byte[] { 1 }, false), ("classes.dex", new byte[] { 2 }, false) })));
await Test("signer explicitly replaces a member and validates its original CRC", async () =>
{
    string input = Output("replace-input"), output = Output("replace-output");
    AddMember(Fixture("base"), input, "classes.dex", new byte[] { 1 });
    await SignPayload(input, output, new[] { ("classes.dex", new byte[] { 2 }, true) });
    using (var zip = ZipFile.OpenRead(output)) Check(Read(zip.GetEntry("classes.dex")!).SequenceEqual(new byte[] { 2 }), "explicit replacement missing");
    byte[] damaged = await File.ReadAllBytesAsync(input);
    int cd = Central(damaged);
    while (cd < damaged.Length && U32(damaged, cd) == 0x02014b50)
    {
        int length = U16(damaged, cd + 28);
        if (Encoding.UTF8.GetString(damaged, cd + 46, length) == "classes.dex")
        {
            int local = checked((int)U32(damaged, cd + 42));
            damaged[cd + 16] ^= 1; damaged[local + 14] ^= 1; break;
        }
        cd += 46 + length + U16(damaged, cd + 30) + U16(damaged, cd + 32);
    }
    string badInput = Output("replace-bad"), badOutput = Output("replace-bad-output");
    await File.WriteAllBytesAsync(badInput, damaged);
    await Reject<InvalidDataException>(() => SignPayload(badInput, badOutput, new[] { ("classes.dex", new byte[] { 2 }, true) }));
    Check(!File.Exists(badOutput), "CRC failure left output");
});

Console.WriteLine($"RESULT {tests - failures.Count}/{tests} passed");
foreach (string failure in failures) Console.WriteLine(failure);
Console.WriteLine("TEST_OUTPUT=" + root);
return failures.Count == 0 ? 0 : 1;

async Task Test(string name, Func<Task> action)
{
    tests++;
    try { await action(); Console.WriteLine("PASS " + name); }
    catch (Exception e) { failures.Add("FAIL " + name + ": " + e.GetType().Name + ": " + e.Message); Console.WriteLine(failures[^1]); }
}
async Task<byte[]> Released031Runtime()
{
    byte[] bytes = await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "runtime-0.3.1.dex"));
    Check(Convert.ToHexString(SHA256.HashData(bytes)).Equals("57A5634E862CE62282EA08F66AA56484A15EB4448496F6B14EACAF977065E48C", StringComparison.Ordinal), "released 0.3.1 runtime fixture changed");
    return bytes;
}
async Task<byte[]> Released032Runtime()
{
    byte[] bytes = await File.ReadAllBytesAsync(Path.Combine(AppContext.BaseDirectory, "Fixtures", "runtime-0.3.2.dex"));
    Check(bytes.Length == 44976 && Convert.ToHexString(SHA256.HashData(bytes)).Equals("68BC6ADFA40FCBC0FC1C4B37F44E7B961D122D7C697D4D1AB57FD69C284201F1", StringComparison.Ordinal), "released 0.3.2 runtime fixture changed");
    return bytes;
}
async Task<object> Modify(string input, string output, bool split, int? dpi, CancellationToken ct = default)
{
    Check(optionsType != null && modify != null, "APK modification API is not implemented");
    object options = Activator.CreateInstance(optionsType!, new object?[] { split, dpi })!;
    Task task;
    try { task = (Task)modify!.Invoke(service, new object?[] { input, output, options, null, ct })!; }
    catch (TargetInvocationException e) when (e.InnerException != null) { System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(e.InnerException).Throw(); throw; }
    await task;
    return task.GetType().GetProperty("Result")!.GetValue(task)!;
}
async Task SignPayload(string input, string output, (string Name, byte[] Bytes, bool Replace)[] values)
{
    Type? payloadType = assembly.GetType("Deepal.Toolbox.Core.Signing.ApkPayloadChange");
    MethodInfo? method = typeof(ApkSigningService).GetMethod("RewriteAndSignWithPayloadsAsync");
    Check(payloadType != null && method != null, "safe payload signing API is not implemented");
    Array changes = Array.CreateInstance(payloadType!, values.Length);
    for (int i = 0; i < values.Length; i++) changes.SetValue(Activator.CreateInstance(payloadType!, values[i].Name, values[i].Bytes, values[i].Replace), i);
    using var zip = ZipFile.OpenRead(input);
    byte[] manifest = Read(zip.GetEntry("AndroidManifest.xml")!);
    try { await (Task)method!.Invoke(new ApkSigningService(), new object?[] { input, output, manifest, changes, Path.Combine(root, "sign-keys"), CancellationToken.None })!; }
    catch (TargetInvocationException e) when (e.InnerException != null) { System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(e.InnerException).Throw(); }
}
static string Property(object value, string name) => (string)value.GetType().GetProperty(name)!.GetValue(value)!;
string Fixture(string name) => Path.Combine(AppContext.BaseDirectory, "Fixtures", name + ".apk");
string Output(string name) => Path.Combine(root, name + "-" + Guid.NewGuid().ToString("N") + ".apk");
static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }
static async Task Reject<T>(Func<Task> action) where T : Exception
{
    try { await action(); }
    catch (T) { return; }
    throw new Exception("Expected rejection: " + typeof(T).Name);
}
static string Hash(string path) => Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(path)));
static byte[] Read(ZipArchiveEntry entry) { using var stream = entry.Open(); using var memory = new MemoryStream(); stream.CopyTo(memory); return memory.ToArray(); }
static bool ManifestString(byte[] bytes, string value) => bytes.AsSpan().IndexOf(Encoding.UTF8.GetBytes(value)) >= 0 || bytes.AsSpan().IndexOf(Encoding.Unicode.GetBytes(value)) >= 0;
static void Repack(string input, string output, Func<string, byte[], byte[]> transform)
{
    using var source = ZipFile.OpenRead(input);
    using var target = ZipFile.Open(output, ZipArchiveMode.Create);
    foreach (var entry in source.Entries)
    {
        using var writer = target.CreateEntry(entry.FullName, CompressionLevel.Optimal).Open();
        writer.Write(transform(entry.FullName, Read(entry)));
    }
}
static void AddMember(string input, string output, string name, byte[] bytes)
{
    Repack(input, output, (_, content) => content);
    using var zip = ZipFile.Open(output, ZipArchiveMode.Update);
    using var stream = zip.CreateEntry(name, CompressionLevel.Optimal).Open(); stream.Write(bytes);
}
static byte[] Raw(string path, string name)
{
    byte[] data = File.ReadAllBytes(path);
    int at = Central(data);
    while (at < data.Length && U32(data, at) == 0x02014b50)
    {
        int length = U16(data, at + 28);
        if (Encoding.UTF8.GetString(data, at + 46, length) == name)
        {
            int local = checked((int)U32(data, at + 42));
            int offset = local + 30 + U16(data, local + 26) + U16(data, local + 28);
            return data.AsSpan(offset, checked((int)U32(data, at + 20))).ToArray();
        }
        at += 46 + length + U16(data, at + 30) + U16(data, at + 32);
    }
    throw new Exception("Missing raw member: " + name);
}
static int Central(byte[] bytes)
{
    for (int at = bytes.Length - 22; at >= 0; at--)
        if (U32(bytes, at) == 0x06054b50 && at + 22 + U16(bytes, at + 20) == bytes.Length) return checked((int)U32(bytes, at + 16));
    throw new Exception("Missing ZIP directory");
}
static uint U32(byte[] bytes, int at) => BinaryPrimitives.ReadUInt32LittleEndian(bytes.AsSpan(at));
static ushort U16(byte[] bytes, int at) => BinaryPrimitives.ReadUInt16LittleEndian(bytes.AsSpan(at));
static byte[] TamperAttribute(byte[] bytes, uint attributeId, string spoof, bool alias = false)
{
    var strings = new List<string>();
    var ids = new List<uint>();
    int resourceStart = -1;
    for (int chunk = U16(bytes, 2); chunk < bytes.Length; chunk += checked((int)U32(bytes, chunk + 4)))
    {
        int header = U16(bytes, chunk + 2), size = checked((int)U32(bytes, chunk + 4));
        switch (U16(bytes, chunk))
        {
            case 1:
                int count = checked((int)U32(bytes, chunk + 8)), start = chunk + checked((int)U32(bytes, chunk + 20));
                bool utf8 = (U32(bytes, chunk + 16) & 256) != 0;
                for (int i = 0; i < count; i++)
                {
                    int at = start + checked((int)U32(bytes, chunk + header + i * 4));
                    int length = ReadStringLength(bytes, ref at, utf8);
                    if (utf8) length = ReadStringLength(bytes, ref at, true);
                    strings.Add((utf8 ? Encoding.UTF8 : Encoding.Unicode).GetString(bytes, at, length * (utf8 ? 1 : 2)));
                }
                break;
            case 0x0180:
                resourceStart = chunk + header;
                for (int at = chunk + header; at < chunk + size; at += 4) ids.Add(U32(bytes, at));
                break;
            case 0x0102:
                int attrStart = chunk + header + U16(bytes, chunk + header + 8);
                int attrCount = U16(bytes, chunk + header + 12);
                for (int i = 0; i < attrCount; i++)
                {
                    int at = attrStart + i * 20;
                    uint attrName = U32(bytes, at + 4);
                    if (attrName >= ids.Count || ids[(int)attrName] != attributeId) continue;
                    int rawIndex = strings.IndexOf(spoof);
                    if (rawIndex < 0) throw new Exception("Spoof string missing");
                    if (alias)
                    {
                        Check(resourceStart >= 0 && rawIndex < ids.Count, "alias does not have an existing resource map slot");
                        BinaryPrimitives.WriteUInt32LittleEndian(bytes.AsSpan(at + 4), (uint)rawIndex);
                        BinaryPrimitives.WriteUInt32LittleEndian(bytes.AsSpan(resourceStart + rawIndex * 4), attributeId);
                    }
                    else BinaryPrimitives.WriteUInt32LittleEndian(bytes.AsSpan(at + 8), (uint)rawIndex);
                    return bytes;
                }
                break;
        }
    }
    throw new Exception("Attribute missing");
}
static int ReadStringLength(byte[] bytes, ref int at, bool utf8)
{
    if (utf8) { int n = bytes[at++]; return (n & 128) == 0 ? n : ((n & 127) << 8) | bytes[at++]; }
    int value = U16(bytes, at); at += 2;
    if ((value & 32768) == 0) return value;
    int second = U16(bytes, at); at += 2;
    return ((value & 32767) << 16) | second;
}
static byte[] RemapResource(byte[] original, uint resourceId)
{
    byte[] bytes = original.ToArray();
    for (int at = U16(bytes, 2); at < bytes.Length; at += checked((int)U32(bytes, at + 4)))
    {
        if (U16(bytes, at) != 0x0180) continue;
        for (int entry = at + U16(bytes, at + 2); entry < at + U32(bytes, at + 4); entry += 4)
            if (U32(bytes, entry) == resourceId) BinaryPrimitives.WriteUInt32LittleEndian(bytes.AsSpan(entry), 0);
    }
    return bytes;
}
static async Task<string> DumpManifest(string path)
{
    string aapt = Path.GetFullPath(Path.Combine("..", "L06-build-cache", "tools", "android-sdk",
        "build-tools", "36.0.0", "aapt2.exe"));
    var start = new ProcessStartInfo(aapt) { RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false, CreateNoWindow = true };
    foreach (string arg in new[] { "dump", "xmltree", path, "--file", "AndroidManifest.xml" }) start.ArgumentList.Add(arg);
    using var process = Process.Start(start) ?? throw new Exception("Could not start the independent Android manifest reader");
    Task<string> output = process.StandardOutput.ReadToEndAsync(), error = process.StandardError.ReadToEndAsync();
    using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));
    try { await process.WaitForExitAsync(timeout.Token); }
    catch { if (!process.HasExited) process.Kill(); throw; }
    string text = await output, errorText = await error;
    Check(process.ExitCode == 0, "Android manifest reader rejected output: " + errorText);
    return text;
}
