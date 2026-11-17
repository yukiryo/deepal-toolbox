using System.IO.Compression;
using Deepal.Toolbox.Core.Manifest;

var file = args[0];
using var zip = ZipFile.OpenRead(file);
using var stream = zip.GetEntry("AndroidManifest.xml")!.Open();
using var memory = new MemoryStream(); stream.CopyTo(memory);
var original = memory.ToArray();
var before = BinaryManifest.Read(original);
Check(before.PackageName == "com.shihab.diplay" && before.VersionName == "0.2.22" && before.VersionCode == 41, "真实身份");
Check(before.ActivityCount == 8 && before.ConfiguredActivityCount == 0, "真实原版基线");
var patched = BinaryManifest.EnableL06Split(original);
var after = BinaryManifest.Read(patched.Bytes);
Check(after.PackageName == before.PackageName && after.VersionCode == before.VersionCode && after.MinSdk == 24 && after.TargetSdk == 37, "包身份与SDK保留");
Check(after.ConfiguredActivityCount == 8 && patched.Changes.Count == 10, "所有实际页面处理");
var twice = BinaryManifest.EnableL06Split(patched.Bytes);
Check(twice.Bytes.SequenceEqual(patched.Bytes) && twice.Changes.Count == 0, "二次修改完全幂等");
Check(original.SequenceEqual(memory.ToArray()), "输入字节保留");
Reject(Array.Empty<byte>());
Reject("<manifest/>"u8.ToArray());
Reject(original[..^1]);
var corrupt = original.ToArray(); corrupt[4] = 0; Reject(corrupt);
Reject(File.ReadAllBytes("work/apk-analysis/fixture-doubleapp.bin"));
File.WriteAllBytes("work/apk-analysis/engine.patched.manifest.bin", patched.Bytes);
foreach (var encoding in new[] { "utf8", "utf16" })
{
    var fixturePath = "work/apk-analysis/fixture-" + encoding + ".bin";
    var fixtureBytes = File.ReadAllBytes(fixturePath);
    var fi = BinaryManifest.Read(fixtureBytes);
    Check(fi.ActivityCount == 2 && fi.ConfiguredActivityCount == 0, encoding + "原始夹具");
    var patch = BinaryManifest.EnableL06Split(fixtureBytes);
    var output = BinaryManifest.Read(patch.Bytes);
    Check(output.ActivityCount == 2 && output.ConfiguredActivityCount == 2, encoding + "缺失与false属性修正");
    Check(patch.Bytes.AsSpan().IndexOf("KEEPTHIS"u8) >= 0, encoding + "未知块保留");
    Check(BinaryManifest.EnableL06Split(patch.Bytes).Bytes.SequenceEqual(patch.Bytes), encoding + "重复处理幂等");
    File.WriteAllBytes(fixturePath + ".patched", patch.Bytes);
}
var split = File.ReadAllBytes("work/apk-analysis/fixture-split.bin");
Check(BinaryManifest.Read(split).IsSplitApk, "识别拆分包");
try { BinaryManifest.EnableL06Split(split); throw new Exception("应拒绝拆分包"); }
catch (InvalidDataException) { Console.WriteLine("PASS 拒绝制作拆分包"); }
Console.WriteLine("ALL MANIFEST SMOKE CHECKS PASSED");
foreach (var change in patched.Changes) Console.WriteLine(change);
void Reject(byte[] bytes)
{
    try { BinaryManifest.Read(bytes); throw new Exception("应拒绝无效格式"); }
    catch (InvalidDataException e) { Check(e.Message.Any(c => c > 127), "中文格式错误"); }
}
void Check(bool valid, string label)
{
    if (!valid) throw new Exception("FAIL " + label);
    Console.WriteLine("PASS " + label);
}
