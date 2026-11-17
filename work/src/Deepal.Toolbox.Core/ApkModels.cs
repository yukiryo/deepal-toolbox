namespace Deepal.Toolbox.Core;

public sealed record ApkInfo(
    string FilePath,
    string PackageName,
    string VersionName,
    long VersionCode,
    int MinSdk,
    int TargetSdk,
    int ActivityCount,
    int ConfiguredActivityCount,
    long FileSize)
{
    public bool IsConfigured => ActivityCount > 0 && ActivityCount == ConfiguredActivityCount;
}

public sealed record BuildProgress(int Percent, string Message);

/// <param name="Dpi">null leaves the APK's DPI components untouched; 0 adds a component following the system.</param>
public sealed record ApkModificationOptions(bool EnableSplit = true, int? Dpi = null);

public sealed record ApkModificationResult(
    string OutputPath,
    string PackageName,
    IReadOnlyList<string> Changes,
    string CertificateSha256);

public sealed record SplitBuildResult(
    string OutputPath,
    string PackageName,
    IReadOnlyList<string> Changes,
    string CertificateSha256);
