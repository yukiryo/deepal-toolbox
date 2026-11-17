using System.Buffers.Binary;
using System.IO.Compression;
using System.Reflection;
using System.Security.Cryptography;
using System.Security.Cryptography.Pkcs;
using System.Text;

// These checks catch lost META-INF data, altered payloads, broken signing, unsafe ZIP input,
// page-alignment regressions and accidental signing-key replacement across concurrent exports.
var testRoot = Path.Combine(AppContext.BaseDirectory, "fixtures", Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(testRoot);
var serviceType = Assembly.GetExecutingAssembly().GetType("Deepal.Toolbox.Core.Signing.ApkSigningService");
if (serviceType is null) throw new Exception("FAIL: APK rewrite/signing feature has not been implemented.");
var service = Activator.CreateInstance(serviceType)!;
var method = serviceType.GetMethod("RewriteAndSignAsync")!;
async Task<string> Sign(string source, string destination, byte[] manifest, string key)
{
    var task = (Task)method.Invoke(service, [source, destination, manifest, key, CancellationToken.None])!;
    await task;
    var result = task.GetType().GetProperty("Result")!.GetValue(task)!;
    return (string)result.GetType().GetProperty("CertificateSha256")!.GetValue(result)!;
}
if (args.Length == 5 && args[0] == "sign")
{
    Console.WriteLine("Certificate SHA256: " + await Sign(args[1], args[2], File.ReadAllBytes(args[3]), args[4]));
    return;
}
void Require(bool condition, string message) { if (!condition) throw new Exception("FAIL: " + message); }
void Fixture(string file, bool duplicate = false, string? badName = null)
{
    using var zip = ZipFile.Open(file, ZipArchiveMode.Create);
    void Add(string name, byte[] data, CompressionLevel compression)
    { using var s = zip.CreateEntry(name, compression).Open(); s.Write(data); }
    Add("AndroidManifest.xml", "old manifest"u8.ToArray(), CompressionLevel.Optimal);
    Add("classes.dex", Enumerable.Range(0, 1200000).Select(i => (byte)i).ToArray(), CompressionLevel.Optimal);
    Add("resources.arsc", [1, 2, 3, 4, 5], CompressionLevel.NoCompression);
    Add("lib/arm64-v8a/libtest.so", [9, 8, 7, 6], CompressionLevel.NoCompression);
    Add("META-INF/services/example.Service", "preserve service"u8.ToArray(), CompressionLevel.Optimal);
    Add("META-INF/example.kotlin_module", [3, 1, 4, 1, 5], CompressionLevel.NoCompression);
    Add("assets/" + new string('雪', 60) + ".json", [1, 9, 9, 6], CompressionLevel.Optimal);
    Add("META-INF/OLD.SF", "old signature"u8.ToArray(), CompressionLevel.Optimal);
    Add("META-INF/OLD.RSA", "old key"u8.ToArray(), CompressionLevel.Optimal);
    if (duplicate) Add("classes.dex", [5], CompressionLevel.Optimal);
    if (badName != null) Add(badName, [7], CompressionLevel.NoCompression);
}
byte[] Read(ZipArchiveEntry entry) { using var s = entry.Open(); using var m = new MemoryStream(); s.CopyTo(m); return m.ToArray(); }
var source = Path.Combine(testRoot, "source.apk"); Fixture(source);
var sourceHash = SHA256.HashData(File.ReadAllBytes(source));
var output = Path.Combine(testRoot, "signed.apk");
var keyDir = Path.Combine(testRoot, "key");
byte[] replacement = "new manifest"u8.ToArray();
var fingerprint = await Sign(source, output, replacement, keyDir);
Require(fingerprint.Length == 64, "certificate fingerprint is missing");
Require(sourceHash.SequenceEqual(SHA256.HashData(File.ReadAllBytes(source))), "input APK was modified");
using (var before = ZipFile.OpenRead(source))
using (var after = ZipFile.OpenRead(output))
{
    Require(Read(after.GetEntry("AndroidManifest.xml")!).SequenceEqual(replacement), "replacement manifest was not written");
    foreach (var entry in before.Entries.Where(e => e.FullName != "AndroidManifest.xml" && !e.FullName.EndsWith(".SF") && !e.FullName.EndsWith(".RSA")))
        Require(Read(after.GetEntry(entry.FullName)!).SequenceEqual(Read(entry)), "unrelated entry changed: " + entry.FullName);
    Require(after.GetEntry("META-INF/OLD.SF") == null && after.GetEntry("META-INF/OLD.RSA") == null, "old signing files remain");
    var sf = Read(after.Entries.Single(e => e.FullName.EndsWith(".SF")));
    var cms = new SignedCms(new ContentInfo(sf), true);
    cms.Decode(Read(after.Entries.Single(e => e.FullName.EndsWith(".RSA"))));
    cms.CheckSignature(true);
    Require(Convert.ToHexString(SHA256.HashData(cms.Certificates[0].RawData)) == fingerprint, "reported signing certificate differs");
    Require(Encoding.UTF8.GetString(sf).Contains("X-Android-APK-Signed: 2\r\n"), "v2 stripping protection is missing");
    var manifest = Read(after.GetEntry("META-INF/MANIFEST.MF")!);
    Require(Encoding.UTF8.GetString(manifest).Split("\r\n").All(l => Encoding.UTF8.GetByteCount(l) <= 72), "JAR manifest long UTF8 names are not folded");
}
var outputData = File.ReadAllBytes(output);
int central = BinaryPrimitives.ReadInt32LittleEndian(outputData.AsSpan(outputData.Length - 6, 4));
int p = central;
while (BinaryPrimitives.ReadUInt32LittleEndian(outputData.AsSpan(p)) == 0x02014b50)
{
    int nameLen = BinaryPrimitives.ReadUInt16LittleEndian(outputData.AsSpan(p + 28));
    int extraLen = BinaryPrimitives.ReadUInt16LittleEndian(outputData.AsSpan(p + 30));
    int commentLen = BinaryPrimitives.ReadUInt16LittleEndian(outputData.AsSpan(p + 32));
    string name = Encoding.UTF8.GetString(outputData, p + 46, nameLen);
    int methodId = BinaryPrimitives.ReadUInt16LittleEndian(outputData.AsSpan(p + 10));
    int local = BinaryPrimitives.ReadInt32LittleEndian(outputData.AsSpan(p + 42));
    int dataStart = local + 30 + BinaryPrimitives.ReadUInt16LittleEndian(outputData.AsSpan(local + 26)) + BinaryPrimitives.ReadUInt16LittleEndian(outputData.AsSpan(local + 28));
    if (methodId == 0) Require(dataStart % (name.EndsWith(".so") ? 16384 : 4) == 0, "stored entry is misaligned: " + name);
    p += 46 + nameLen + extraLen + commentLen;
}
Require(Encoding.ASCII.GetString(outputData, central - 16, 16) == "APK Sig Block 42", "v2 signing block is absent");
Console.WriteLine("PASS: replacement, payload preservation, CMS, UTF8 folding and alignment");
var concurrentKey = Path.Combine(testRoot, "concurrent-key");
var fingerprints = await Task.WhenAll(Enumerable.Range(0, 4).Select(i => Sign(source, Path.Combine(testRoot, $"parallel-{i}.apk"), replacement, concurrentKey)));
Require(fingerprints.Distinct().Count() == 1, "concurrent exports generated different keys");
Require(await Sign(source, Path.Combine(testRoot, "again.apk"), replacement, concurrentKey) == fingerprints[0], "signing key changed between exports");
Console.WriteLine("PASS: persistent signing key and concurrent first-use");
foreach (string invalid in new[] { "duplicate", "slip", "encrypted", "zip64", "truncated" })
{
    var input = Path.Combine(testRoot, invalid + ".apk");
    Fixture(input, invalid == "duplicate", invalid == "slip" ? "../escape" : null);
    if (invalid is "encrypted" or "zip64" or "truncated")
    {
        var bytes = File.ReadAllBytes(input);
        if (invalid == "encrypted") { bytes[6] |= 1; int cd = BinaryPrimitives.ReadInt32LittleEndian(bytes.AsSpan(bytes.Length - 6)); bytes[cd + 8] |= 1; }
        if (invalid == "zip64") BinaryPrimitives.WriteUInt32LittleEndian(bytes.AsSpan(bytes.Length - 6), uint.MaxValue);
        if (invalid == "truncated") bytes = bytes[..^1];
        File.WriteAllBytes(input, bytes);
    }
    var destination = Path.Combine(testRoot, invalid + "-out.apk");
    bool rejected = false;
    try { await Sign(input, destination, replacement, keyDir); }
    catch (Exception e) when ((e is TargetInvocationException ? e.InnerException : e) is InvalidDataException) { rejected = true; }
    Require(rejected, "unsafe input was accepted: " + invalid);
    Require(!File.Exists(destination), "failed export left an output: " + invalid);
}
Console.WriteLine("PASS: duplicate, path traversal, encryption, ZIP64 and truncation rejection");
// Older zipalign versions append raw zero bytes rather than a TLV extra field.
// This catches rejecting valid APKs produced by the Android build tools.
var paddedBytes = File.ReadAllBytes(source);
int oldCd = BinaryPrimitives.ReadInt32LittleEndian(paddedBytes.AsSpan(paddedBytes.Length - 6));
int insertion = 30 + BinaryPrimitives.ReadUInt16LittleEndian(paddedBytes.AsSpan(26));
var padded = new byte[paddedBytes.Length + 1];
paddedBytes.AsSpan(0, insertion).CopyTo(padded);
paddedBytes.AsSpan(insertion).CopyTo(padded.AsSpan(insertion + 1));
BinaryPrimitives.WriteUInt16LittleEndian(padded.AsSpan(28), 1);
int paddedCd = oldCd + 1, cursor = paddedCd;
while (BinaryPrimitives.ReadUInt32LittleEndian(padded.AsSpan(cursor)) == 0x02014b50)
{
    int offset = BinaryPrimitives.ReadInt32LittleEndian(padded.AsSpan(cursor + 42));
    if (offset > 0) BinaryPrimitives.WriteInt32LittleEndian(padded.AsSpan(cursor + 42), offset + 1);
    cursor += 46 + BinaryPrimitives.ReadUInt16LittleEndian(padded.AsSpan(cursor + 28))
        + BinaryPrimitives.ReadUInt16LittleEndian(padded.AsSpan(cursor + 30))
        + BinaryPrimitives.ReadUInt16LittleEndian(padded.AsSpan(cursor + 32));
}
BinaryPrimitives.WriteInt32LittleEndian(padded.AsSpan(padded.Length - 6), paddedCd);
var paddedPath = Path.Combine(testRoot, "legacy-zero-padding.apk"); File.WriteAllBytes(paddedPath, padded);
await Sign(paddedPath, Path.Combine(testRoot, "legacy-zero-padding-signed.apk"), replacement, keyDir);
Console.WriteLine("PASS: legacy zipalign zero padding");
Console.WriteLine("ALL SIGNING CHECKS PASSED");
Console.WriteLine("Test artifacts: " + testRoot);
