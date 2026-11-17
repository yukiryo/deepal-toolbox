using System.IO.Compression;
using Deepal.Toolbox.Core.Dpi;
using Deepal.Toolbox.Core.Manifest;
using Deepal.Toolbox.Core.Signing;

namespace Deepal.Toolbox.Core;

public sealed class ApkService
{
    private const int MaximumManifestSize = 16 * 1024 * 1024;
    private readonly string dataDirectory;

    public ApkService(string? dataDirectory = null)
    {
        this.dataDirectory = dataDirectory ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DeepalToolbox");
    }

    public Task<ApkInfo> InspectAsync(string path, CancellationToken cancellationToken = default)
        => Task.Run(() =>
        {
            cancellationToken.ThrowIfCancellationRequested();
            var fullPath = InputPath(path);
            using var file = File.Open(fullPath, FileMode.Open, FileAccess.Read, FileShare.Read);
            using var zip = OpenApk(file);
            var manifest = ReadManifest(zip, cancellationToken);
            var info = BinaryManifest.Read(manifest);
            if (info.IsSplitApk)
                throw new InvalidDataException("这是拆分安装包（split APK）。请使用完整的独立 APK，不能直接改造配置包。文件名带 split 不一定是拆分安装包，工具会依据清单判断。");
            return ToApkInfo(fullPath, file.Length, info);
        }, cancellationToken);

    public async Task<SplitBuildResult> BuildAsync(string inputPath, string outputPath,
        IProgress<BuildProgress>? progress = null, CancellationToken cancellationToken = default)
    {
        var result = await ModifyAsync(inputPath, outputPath, new ApkModificationOptions(), progress,
            cancellationToken).ConfigureAwait(false);
        return new(result.OutputPath, result.PackageName, result.Changes, result.CertificateSha256);
    }

    public Task<ApkModificationResult> ModifyAsync(string inputPath, string outputPath,
        ApkModificationOptions options, IProgress<BuildProgress>? progress = null,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(options);
        if (options.Dpi is { } dpi && dpi != 0 && dpi is < 80 or > 1280)
            throw new ArgumentOutOfRangeException(nameof(options), "DPI 需要是 0（跟随系统）或 80–1280。");
        if (!options.EnableSplit && options.Dpi == null)
            throw new ArgumentException("请至少选择一项 APK 修改。", nameof(options));
        return Task.Run(async () =>
        {
            cancellationToken.ThrowIfCancellationRequested();
            var input = InputPath(inputPath);
            var output = Path.GetFullPath(outputPath);
            var comparison = OperatingSystem.IsWindows() ? StringComparison.OrdinalIgnoreCase : StringComparison.Ordinal;
            if (string.Equals(input, output, comparison))
                throw new IOException("请另选一个输出文件名，工具箱会保留原 APK。");
            if (!string.Equals(Path.GetExtension(output), ".apk", StringComparison.OrdinalIgnoreCase))
                throw new IOException("输出文件名需要以 .apk 结尾。");
            if (File.Exists(output) || Directory.Exists(output))
                throw new IOException("输出位置已经有同名文件，请更换文件名。");
            progress?.Report(new(5, "正在读取安装包…"));
            using var source = File.Open(input, FileMode.Open, FileAccess.Read, FileShare.Read);
            // Validate duplicate names and ZIP structure before interpreting DEX ownership.
            if (options.Dpi != null) ApkZipReader.Read(source);
            using var zip = OpenApk(source);
            var original = ReadManifest(zip, cancellationToken);
            var info = BinaryManifest.Read(original);
            byte[] manifest = original;
            var changes = new List<string>();
            DpiPayloadPlan? runtimePlan = null;
            if (options.EnableSplit)
            {
                var split = BinaryManifest.EnableL06Split(manifest);
                manifest = split.Bytes;
                changes.AddRange(split.Changes);
            }
            if (options.Dpi is { } initialDpi)
            {
                progress?.Report(new(16, "正在检查独立 DPI 组件兼容性…"));
                runtimePlan = DpiRuntime.Prepare(zip, original, cancellationToken);
                // Parse the split result again; inserted AXML nodes must be visible to the next patch.
                var density = BinaryManifest.ConfigureDpi(manifest, initialDpi, runtimePlan.DexPath);
                manifest = density.Bytes;
                changes.AddRange(density.Changes);
                if (runtimePlan.Payloads.Any(payload => payload.ReplaceExisting))
                    changes.Add("更新应用内 DPI 调节工具");
            }
            cancellationToken.ThrowIfCancellationRequested();
            progress?.Report(new(22, "正在应用所选 APK 修改…"));
            var parent = Path.GetDirectoryName(output) ?? throw new IOException("请选择有效的输出位置。");
            Directory.CreateDirectory(parent);
            var temporary = Path.Combine(parent, ".deepal-" + Guid.NewGuid().ToString("N") + ".tmp");
            try
            {
                progress?.Report(new(35, "正在保留原包内容并重新签名…"));
                var signature = await new ApkSigningService().RewriteAndSignWithPayloadsAsync(input, temporary,
                    manifest, runtimePlan?.Payloads ?? Array.Empty<ApkPayloadChange>(),
                    Path.Combine(dataDirectory, "signing"), cancellationToken).ConfigureAwait(false);
                cancellationToken.ThrowIfCancellationRequested();
                progress?.Report(new(85, "正在检查制作结果…"));
                using (var resultFile = File.OpenRead(temporary))
                {
                    ApkZipReader.Read(resultFile);
                    using var resultZip = OpenApk(resultFile);
                    var resultManifest = ReadManifest(resultZip, cancellationToken);
                    var resultInfo = BinaryManifest.Read(resultManifest);
                    if (resultInfo.PackageName != info.PackageName || resultInfo.ActivityCount != info.ActivityCount ||
                        resultInfo.VersionCode != info.VersionCode || resultInfo.VersionName != info.VersionName ||
                        resultInfo.TargetSdk != info.TargetSdk ||
                        resultInfo.MinSdk != (options.Dpi != null ? Math.Max(21, info.MinSdk) : info.MinSdk) ||
                        options.EnableSplit && resultInfo.ConfiguredActivityCount != resultInfo.ActivityCount ||
                        !resultManifest.SequenceEqual(manifest))
                        throw new InvalidDataException("结果检查未通过，已停止保存。原 APK 没有改变。");
                    if (runtimePlan != null)
                    {
                        var runtimeState = BinaryManifest.ReadDpiState(resultManifest);
                        if (runtimeState.RuntimeDex != runtimePlan.DexPath || runtimeState.InitialDpi != options.Dpi)
                            throw new InvalidDataException("DPI 组件清单检查未通过，已停止保存。");
                        DpiRuntime.Verify(resultZip, runtimePlan.DexPath, cancellationToken);
                    }
                }
                cancellationToken.ThrowIfCancellationRequested();
                File.Move(temporary, output, overwrite: false);
                progress?.Report(new(100, "制作完成"));
                return new ApkModificationResult(output, info.PackageName, changes.AsReadOnly(), signature.CertificateSha256);
            }
            finally
            {
                if (File.Exists(temporary))
                {
                    try { File.Delete(temporary); }
                    catch (IOException) { }
                    catch (UnauthorizedAccessException) { }
                }
            }
        }, cancellationToken);
    }

    private static string InputPath(string path)
    {
        if (string.IsNullOrWhiteSpace(path)) throw new IOException("请先选择 APK。");
        var full = Path.GetFullPath(path);
        if (!string.Equals(Path.GetExtension(full), ".apk", StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("请选择 .apk 文件。XAPK、APKM 和 AAB 不能直接制作。");
        if (!File.Exists(full)) throw new FileNotFoundException("找不到所选 APK，请重新选择。", full);
        return full;
    }

    private static ZipArchive OpenApk(Stream source)
    {
        try { return new ZipArchive(source, ZipArchiveMode.Read, leaveOpen: true); }
        catch (InvalidDataException exception)
        { throw new InvalidDataException("这个文件不是有效的 APK，或文件已经损坏。", exception); }
    }

    private static byte[] ReadManifest(ZipArchive zip, CancellationToken token)
    {
        var entries = zip.Entries.Where(entry => entry.FullName == "AndroidManifest.xml").ToList();
        if (entries.Count != 1) throw new InvalidDataException("APK 必须包含唯一的 AndroidManifest.xml 清单。");
        var manifest = entries[0];
        if (manifest.Length is <= 0 or > MaximumManifestSize)
            throw new InvalidDataException("APK 清单大小异常，无法安全处理。");
        token.ThrowIfCancellationRequested();
        using var stream = manifest.Open();
        using var memory = new MemoryStream((int)manifest.Length);
        var buffer = new byte[65536];
        int read;
        while ((read = stream.Read(buffer)) != 0)
        {
            token.ThrowIfCancellationRequested();
            if (memory.Length + read > MaximumManifestSize) throw new InvalidDataException("APK 清单过大。");
            memory.Write(buffer, 0, read);
        }
        if (memory.Length != manifest.Length) throw new InvalidDataException("APK 清单不完整。");
        return memory.ToArray();
    }

    private static ApkInfo ToApkInfo(string path, long length, ManifestInfo info)
        => new(path, info.PackageName, info.VersionName, info.VersionCode, info.MinSdk,
            info.TargetSdk, info.ActivityCount, info.ConfiguredActivityCount, length);
}
