using System.Buffers.Binary;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Deepal.Toolbox.Core;
using Deepal.Toolbox.Core.Signing;

if (args.Length == 4 && args[0] == "sample")
{
    string input = Path.GetFullPath(args[1]), output = Path.GetFullPath(args[2]);
    string before = HashFile(input);
    var service = new ApkService();
    try
    {
        var info = await service.InspectAsync(input);
        Console.WriteLine($"INPUT {info.PackageName} {info.VersionName}; {info.ActivityCount} activities");
        var result = await service.BuildAsync(input, output);
        var inspected = await service.InspectAsync(output);
        if (info.PackageName != inspected.PackageName || info.VersionCode != inspected.VersionCode ||
            info.VersionName != inspected.VersionName || info.ActivityCount != inspected.ActivityCount ||
            !inspected.IsConfigured || before != HashFile(input))
            throw new Exception("Generated APK or source preservation checks failed.");
        var report = new
        {
            result = "passed", inputName = Path.GetFileName(input), inputSha256 = before,
            originalUnchanged = true, packageName = info.PackageName, versionName = info.VersionName,
            versionCode = info.VersionCode, minSdk = info.MinSdk, targetSdk = info.TargetSdk,
            activities = info.ActivityCount, configuredActivities = inspected.ConfiguredActivityCount,
            changes = result.Changes.Count, outputName = Path.GetFileName(output),
            outputBytes = new FileInfo(output).Length, outputSha256 = HashFile(output),
            certificateSha256 = result.CertificateSha256,
        };
        File.WriteAllText(args[3], JsonSerializer.Serialize(report, new JsonSerializerOptions { WriteIndented = true }) + "\n");
        Console.WriteLine($"PASS: {inspected.ConfiguredActivityCount}/{info.ActivityCount} activities configured; source unchanged.");
        return 0;
    }
    catch (Exception e)
    {
        File.WriteAllText(args[3], JsonSerializer.Serialize(new
        {
            result = "failed", inputName = Path.GetFileName(input), inputSha256 = before,
            originalUnchanged = before == HashFile(input), outputExists = File.Exists(output),
            exception = e.GetType().Name, message = e.Message,
        }, new JsonSerializerOptions { WriteIndented = true }) + "\n");
        Console.WriteLine($"FAIL: {e.GetType().Name}: {e.Message}");
        return 1;
    }
}

if (args.Length > 0)
{
    Console.Error.WriteLine("Use: [sample input.apk output.apk report.json]");
    return 2;
}

var root = Path.Combine(Path.GetTempPath(), "DeepalZipCompatTests", Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(root);
var signer = new ApkSigningService();
var failures = new List<string>();
int tests = 0;
byte[] replacement = "new manifest"u8.ToArray();

// These cases reproduce the raw 0x0314 / 0x030a declarations in the reported APK.
// They fail if harmless version metadata is again mistaken for a ZIP feature.
foreach (var (name, local, central) in new (string, ushort, ushort)[]
{
    ("sample-version-both-headers", 0x0314, 0x0314),
    ("high-byte-central-only", 20, 0x0314),
    ("high-byte-local-only", 0x0314, 20),
    ("sample-version-data-descriptor", 0x0314, 0x0314),
})
{
    await Test(name, async () =>
    {
        var fixture = CreateFixture();
        foreach (int cd in Records(fixture))
        {
            bool stored = U16(fixture, cd + 10) == 0;
            W16(fixture, cd + 6, central == 0x0314 && stored ? (ushort)0x030a : central);
            W16(fixture, Local(fixture, cd) + 4, local == 0x0314 && stored ? (ushort)0x030a : local);
        }
        if (name == "sample-version-data-descriptor") fixture = WithDescriptor(fixture, zip64LocalSize: false);
        string input = Path.Combine(root, name + ".apk"), output = Path.Combine(root, name + "-out.apk");
        await File.WriteAllBytesAsync(input, fixture);
        string before = HashFile(input);
        await signer.RewriteAndSignAsync(input, output, replacement, Path.Combine(root, "signing"));
        Check(before == HashFile(input), "source was modified");
        using var sourceZip = ZipFile.OpenRead(input);
        using var resultZip = ZipFile.OpenRead(output);
        Check(Read(resultZip.GetEntry("AndroidManifest.xml")!).SequenceEqual(replacement), "replacement missing");
        foreach (var entry in sourceZip.Entries.Where(e => e.FullName != "AndroidManifest.xml"))
            Check(Read(entry).SequenceEqual(Read(resultZip.GetEntry(entry.FullName)!)), "payload changed");
        byte[] actual = await File.ReadAllBytesAsync(output);
        foreach (int cd in Records(actual))
        {
            Check(U16(actual, cd + 6) == 20 && U16(actual, Local(actual, cd) + 4) == 20,
                "rewritten ZIP version declarations were not normalized in both headers");
        }
        string second = Path.Combine(root, name + "-second.apk");
        await signer.RewriteAndSignAsync(output, second, replacement, Path.Combine(root, "signing"));
        Check(File.Exists(second), "normalized output cannot be processed again");
    });
}

// Every invalid fixture also has the reported high version byte. Accepting it must
// never bypass validation of actual ZIP features, ranges, names or member content.
foreach (string name in new[]
{
    "encrypted", "unsupported-method", "zip64-central-size", "zip64-central-offset",
    "zip64-local-size", "zip64-central-extra", "zip64-local-extra", "local-method-mismatch",
    "local-name-mismatch", "crc-mismatch", "data-range-overflow", "zip64-eocd",
    "unsupported-feature-version",
})
{
    await Test("reject-" + name, async () =>
    {
        byte[] bytes = CreateFixture();
        var records = Records(bytes);
        foreach (int cd in records)
        {
            W16(bytes, cd + 6, 0x0314);
            W16(bytes, Local(bytes, cd) + 4, 0x0314);
        }
        int first = records[0], local = Local(bytes, first);
        switch (name)
        {
            case "encrypted": W16(bytes, first + 8, 1); W16(bytes, local + 6, 1); break;
            case "unsupported-method": W16(bytes, first + 10, 12); W16(bytes, local + 8, 12); break;
            case "zip64-central-size": W32(bytes, first + 20, uint.MaxValue); break;
            case "zip64-central-offset": W32(bytes, first + 42, uint.MaxValue); break;
            // bit 3 deliberately present: the descriptor must not hide ZIP64 local sentinels.
            case "zip64-local-size": bytes = WithDescriptor(bytes, zip64LocalSize: true); break;
            case "zip64-central-extra": bytes = AddExtra(bytes, first, localExtra: false); break;
            case "zip64-local-extra": bytes = AddExtra(bytes, first, localExtra: true); break;
            case "local-method-mismatch": W16(bytes, local + 8, 0); break;
            case "local-name-mismatch": bytes[local + 30] ^= 1; break;
            case "crc-mismatch": bytes[first + 16] ^= 1; bytes[local + 14] ^= 1; break;
            case "data-range-overflow": W32(bytes, first + 20, 1000000); W32(bytes, local + 18, 1000000); break;
            case "zip64-eocd": W16(bytes, bytes.Length - 22 + 8, ushort.MaxValue); W16(bytes, bytes.Length - 22 + 10, ushort.MaxValue); break;
            case "unsupported-feature-version": W16(bytes, first + 6, 0x032d); W16(bytes, local + 4, 0x032d); break;
        }
        string input = Path.Combine(root, name + ".apk"), output = Path.Combine(root, name + "-out.apk");
        await File.WriteAllBytesAsync(input, bytes);
        string before = HashFile(input);
        bool rejected = false;
        try { await signer.RewriteAndSignAsync(input, output, replacement, Path.Combine(root, "signing")); }
        catch (InvalidDataException) { rejected = true; }
        Check(rejected, "unsafe input accepted: " + name);
        Check(!File.Exists(output), "failed export left an output");
        Check(before == HashFile(input), "invalid input was modified");
    });
}

Console.WriteLine($"RESULT {tests - failures.Count}/{tests} passed");
foreach (string failure in failures) Console.WriteLine(failure);
return failures.Count == 0 ? 0 : 1;

async Task Test(string name, Func<Task> test)
{
    tests++;
    try { await test(); Console.WriteLine("PASS " + name); }
    catch (Exception e) { failures.Add($"FAIL {name}: {e.GetType().Name}: {e.Message}"); Console.WriteLine(failures[^1]); }
}

static byte[] CreateFixture()
{
    using var memory = new MemoryStream();
    using (var zip = new ZipArchive(memory, ZipArchiveMode.Create, leaveOpen: true))
    {
        void Add(string name, byte[] data, CompressionLevel level)
        {
            using var stream = zip.CreateEntry(name, level).Open(); stream.Write(data);
        }
        Add("AndroidManifest.xml", "old manifest"u8.ToArray(), CompressionLevel.Optimal);
        Add("classes.dex", Enumerable.Range(0, 8192).Select(i => (byte)i).ToArray(), CompressionLevel.Optimal);
        Add("resources.arsc", [3, 1, 4, 1, 5], CompressionLevel.NoCompression);
    }
    return memory.ToArray();
}

static List<int> Records(byte[] data)
{
    int at = checked((int)U32(data, data.Length - 6));
    var records = new List<int>();
    while (at <= data.Length - 46 && U32(data, at) == 0x02014b50)
    {
        records.Add(at);
        at += 46 + U16(data, at + 28) + U16(data, at + 30) + U16(data, at + 32);
    }
    return records;
}

static byte[] AddExtra(byte[] before, int central, bool localExtra)
{
    int cdStart = checked((int)U32(before, before.Length - 6));
    int local = Local(before, central);
    int insertion = localExtra ? local + 30 + U16(before, local + 26) : central + 46 + U16(before, central + 28);
    byte[] after = new byte[before.Length + 4];
    before.AsSpan(0, insertion).CopyTo(after);
    // Empty ZIP64 TLV is sufficient to prove the feature is actually present.
    W16(after, insertion, 1);
    before.AsSpan(insertion).CopyTo(after.AsSpan(insertion + 4));
    if (localExtra)
    {
        W16(after, local + 28, 4);
        foreach (int originalCd in Records(before))
        {
            int originalLocal = Local(before, originalCd);
            if (originalLocal > local) W32(after, originalCd + 4 + 42, checked((uint)(originalLocal + 4)));
        }
        W32(after, after.Length - 6, checked((uint)(cdStart + 4)));
    }
    else
    {
        W16(after, central + 30, 4);
        W32(after, after.Length - 10, U32(before, before.Length - 10) + 4);
    }
    return after;
}

static byte[] WithDescriptor(byte[] before, bool zip64LocalSize)
{
    var records = Records(before);
    int first = records[0], local = Local(before, first);
    int insertion = checked(local + 30 + U16(before, local + 26) + U16(before, local + 28) + (int)U32(before, first + 20));
    byte[] after = new byte[before.Length + 16];
    before.AsSpan(0, insertion).CopyTo(after);
    before.AsSpan(insertion).CopyTo(after.AsSpan(insertion + 16));
    W32(after, insertion, 0x08074b50);
    W32(after, insertion + 4, U32(before, first + 16));
    W32(after, insertion + 8, U32(before, first + 20));
    W32(after, insertion + 12, U32(before, first + 24));
    W16(after, first + 16 + 8, (ushort)(U16(before, first + 8) | 8));
    W16(after, local + 6, (ushort)(U16(before, local + 6) | 8));
    W32(after, local + 14, 0);
    W32(after, local + 18, zip64LocalSize ? uint.MaxValue : 0);
    W32(after, local + 22, zip64LocalSize ? uint.MaxValue : 0);
    foreach (int cd in records)
    {
        int originalLocal = Local(before, cd);
        if (originalLocal > local) W32(after, cd + 16 + 42, checked((uint)(originalLocal + 16)));
    }
    W32(after, after.Length - 6, U32(before, before.Length - 6) + 16);
    return after;
}

static int Local(byte[] data, int central) => checked((int)U32(data, central + 42));
static ushort U16(byte[] data, int at) => BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(at));
static uint U32(byte[] data, int at) => BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(at));
static void W16(byte[] data, int at, ushort value) => BinaryPrimitives.WriteUInt16LittleEndian(data.AsSpan(at), value);
static void W32(byte[] data, int at, uint value) => BinaryPrimitives.WriteUInt32LittleEndian(data.AsSpan(at), value);
static byte[] Read(ZipArchiveEntry entry)
{
    using var stream = entry.Open(); using var memory = new MemoryStream(); stream.CopyTo(memory); return memory.ToArray();
}
static void Check(bool condition, string message) { if (!condition) throw new Exception(message); }

static string HashFile(string path)
{
    using var stream = File.OpenRead(path);
    return Convert.ToHexString(SHA256.HashData(stream));
}
