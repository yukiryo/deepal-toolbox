using System.IO.Compression;
using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;
using Deepal.Toolbox.Core;

var fixture = args.FirstOrDefault() ?? throw new ArgumentException("传入官方 DiPlay APK 的路径。");
var runDirectory = Path.Combine(Path.GetTempPath(), "DeepalToolboxTests", Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(runDirectory);
var service = new ApkService(Path.Combine(runDirectory, "data"));
var failures = new List<string>();
var count = 0;
await Test("读取真实APK版本与包名", async () =>
{
    var info = await service.InspectAsync(fixture);
    Check(info.PackageName == "com.shihab.diplay", "包名");
    Check(info.VersionName == "0.2.22", "版本");
    Check(info.ActivityCount >= 3, "入口数量");
    Check(!info.IsConfigured, "官方原版尚无L06分屏metadata");
});
await Test("取消不创建产物", async () =>
{
    var destination = Path.Combine(runDirectory, "cancel.apk");
    using var cts = new CancellationTokenSource();
    cts.Cancel();
    await Reject<OperationCanceledException>(() => service.BuildAsync(fixture, destination, cancellationToken: cts.Token));
    Check(!File.Exists(destination), "取消不能留下输出");
});
await Test("拒绝覆盖输入并保留原文件", async () =>
{
    var before = await HashFile(fixture);
    await Reject<IOException>(() => service.BuildAsync(fixture, fixture));
    Check(before == await HashFile(fixture), "原文件内容不变");
});
await Test("拒绝已有输出", async () =>
{
    var destination = Path.Combine(runDirectory, "existing.apk");
    await File.WriteAllTextAsync(destination, "keep this file");
    await Reject<IOException>(() => service.BuildAsync(fixture, destination));
    Check(await File.ReadAllTextAsync(destination) == "keep this file", "原输出内容不变");
});
await Test("损坏输入失败且没有输出", async () =>
{
    var input = Path.Combine(runDirectory, "损坏 input.apk");
    var destination = Path.Combine(runDirectory, "invalid-output.apk");
    await File.WriteAllTextAsync(input, "not an APK");
    await Reject<InvalidDataException>(() => service.BuildAsync(input, destination));
    Check(!File.Exists(destination), "失败不留下输出");
});
foreach (var name in new[] { "requiredsplit.apk", "requiredsplittypes.apk", "required-play-splits.apk" })
{
    await Test("拒绝需要配套拆分包：" + name, async () =>
    {
        var input = Path.Combine(AppContext.BaseDirectory, "Fixtures", name);
        var destination = Path.Combine(runDirectory, name);
        await Reject<InvalidDataException>(() => service.InspectAsync(input));
        await Reject<InvalidDataException>(() => service.BuildAsync(input, destination));
        Check(!File.Exists(destination), "缺少拆分依赖不应产生伪成功文件");
    });
}
await Test("接受带 Play 资源元数据的完整独立 APK", async () =>
{
    var input = Path.Combine(AppContext.BaseDirectory, "Fixtures", "standalone-metadata.apk");
    var inspected = await service.InspectAsync(input);
    var result = await service.BuildAsync(input, Path.Combine(runDirectory, "standalone-metadata-output.apk"));
    var output = await service.InspectAsync(result.OutputPath);
    Check(output.PackageName == inspected.PackageName && output.IsConfigured,
        "splits.required=false 或 splits XML资源记录本身不代表缺少拆分包");
});
await Test("清单校验值损坏时拒绝制作", async () =>
{
    var bytes = await File.ReadAllBytesAsync(fixture);
    var eocd = bytes.Length - 22;
    var central = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(bytes.AsSpan(eocd + 16)));
    for (var at = central; at < eocd;)
    {
        var nameLength = BinaryPrimitives.ReadUInt16LittleEndian(bytes.AsSpan(at + 28));
        if (Encoding.UTF8.GetString(bytes, at + 46, nameLength) == "AndroidManifest.xml")
        {
            var local = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(bytes.AsSpan(at + 42)));
            bytes[at + 16] ^= 1;
            bytes[local + 14] ^= 1;
            break;
        }
        at += 46 + nameLength + BinaryPrimitives.ReadUInt16LittleEndian(bytes.AsSpan(at + 30))
            + BinaryPrimitives.ReadUInt16LittleEndian(bytes.AsSpan(at + 32));
    }
    var input = Path.Combine(runDirectory, "bad-manifest-crc.apk");
    var destination = Path.Combine(runDirectory, "bad-manifest-crc-output.apk");
    await File.WriteAllBytesAsync(input, bytes);
    await Reject<InvalidDataException>(() => service.BuildAsync(input, destination));
    Check(!File.Exists(destination), "校验失败不保存结果");
});

var built = Path.Combine(runDirectory, "中文路径 分屏.apk");
SplitBuildResult? result = null;
await Test("真实制作、保留有效载荷与原包名", async () =>
{
    var before = await HashFile(fixture);
    result = await service.BuildAsync(fixture, built);
    var info = await service.InspectAsync(built);
    Check(info.IsConfigured, "全部Activity具有分屏配置");
    Check(info.PackageName == "com.shihab.diplay", "包名不变");
    Check(result.Changes.Count > 0, "列出实际变更");
    Check(result.CertificateSha256.Length == 64, "证书指纹");
    Check(before == await HashFile(fixture), "输入保留");
    using var source = ZipFile.OpenRead(fixture);
    using var output = ZipFile.OpenRead(built);
    foreach (var entry in source.Entries.Where(e => e.FullName != "AndroidManifest.xml" && !IsSignature(e.FullName)))
    {
        var other = output.GetEntry(entry.FullName);
        Check(other != null, "保留成员：" + entry.FullName);
        using var originalStream = entry.Open();
        using var outputStream = other!.Open();
        Check(SHA256.HashData(originalStream).SequenceEqual(SHA256.HashData(outputStream)), "成员内容相同：" + entry.FullName);
    }
    Check(output.Entries.Any(e => e.FullName.EndsWith(".RSA", StringComparison.OrdinalIgnoreCase)), "存在V1签名");
});
await Test("重复制作幂等且签名身份稳定", async () =>
{
    Check(result != null, "首次制作完成");
    var second = await service.BuildAsync(built, Path.Combine(runDirectory, "second.apk"));
    Check(second.CertificateSha256 == result!.CertificateSha256, "继续使用本地签名身份");
    using var firstZip = ZipFile.OpenRead(built);
    using var secondZip = ZipFile.OpenRead(second.OutputPath);
    using var firstManifest = firstZip.GetEntry("AndroidManifest.xml")!.Open();
    using var secondManifest = secondZip.GetEntry("AndroidManifest.xml")!.Open();
    Check(SHA256.HashData(firstManifest).SequenceEqual(SHA256.HashData(secondManifest)), "二次清单无重复配置");
});

Console.WriteLine($"RESULT {count - failures.Count}/{count} passed");
Console.WriteLine("TEST_OUTPUT=" + runDirectory);
foreach (var failure in failures) Console.WriteLine(failure);
return failures.Count == 0 ? 0 : 1;

async Task Test(string name, Func<Task> test)
{
    count++;
    try { await test(); Console.WriteLine("PASS " + name); }
    catch (Exception exception) { failures.Add($"FAIL {name}: {exception.GetType().Name}: {exception.Message}"); Console.WriteLine(failures[^1]); }
}
static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }
static async Task Reject<T>(Func<Task> action) where T : Exception
{
    try { await action(); }
    catch (T) { return; }
    throw new Exception("预期拒绝：" + typeof(T).Name);
}
static async Task<string> HashFile(string path)
{
    await using var file = File.OpenRead(path);
    return Convert.ToHexString(await SHA256.HashDataAsync(file));
}
static bool IsSignature(string name)
{
    if (!name.StartsWith("META-INF/", StringComparison.OrdinalIgnoreCase)) return false;
    var file = name[9..];
    return !file.Contains('/') && (file.Equals("MANIFEST.MF", StringComparison.OrdinalIgnoreCase) ||
        file.EndsWith(".SF", StringComparison.OrdinalIgnoreCase) || file.EndsWith(".RSA", StringComparison.OrdinalIgnoreCase) ||
        file.EndsWith(".DSA", StringComparison.OrdinalIgnoreCase) || file.EndsWith(".EC", StringComparison.OrdinalIgnoreCase) ||
        file.StartsWith("SIG-", StringComparison.OrdinalIgnoreCase));
}
