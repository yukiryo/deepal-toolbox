namespace Deepal.Toolbox.Core;

/// <summary>Owns an independent APK copy while one tool hands it to another.</summary>
public sealed class ApkInstallRequest : IDisposable
{
    private int disposed;

    private ApkInstallRequest(string filePath, string displayName)
    {
        FilePath = filePath;
        DisplayName = displayName;
    }

    public string FilePath { get; }
    public string DisplayName { get; }

    public static async Task<ApkInstallRequest> CreateAsync(string sourcePath, string displayName,
        string stagingDirectory, CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(sourcePath);
        ArgumentException.ThrowIfNullOrWhiteSpace(displayName);
        ArgumentException.ThrowIfNullOrWhiteSpace(stagingDirectory);
        cancellationToken.ThrowIfCancellationRequested();
        string source = Path.GetFullPath(sourcePath);
        string name = Path.GetFileName(displayName.Replace('\\', '/'));
        if (!Path.GetExtension(source).Equals(".apk", StringComparison.OrdinalIgnoreCase) ||
            string.IsNullOrWhiteSpace(name) || !Path.GetExtension(name).Equals(".apk", StringComparison.OrdinalIgnoreCase))
            throw new ArgumentException("请选择有效的 APK 安装包。");
        string directory = Path.GetFullPath(stagingDirectory);
        string copy = Path.Combine(directory, Guid.NewGuid().ToString("N") + ".apk");
        bool created = false;
        try
        {
            await using var input = new FileStream(source, FileMode.Open, FileAccess.Read, FileShare.Read,
                65536, FileOptions.Asynchronous | FileOptions.SequentialScan);
            Directory.CreateDirectory(directory);
            await using (var output = new FileStream(copy, FileMode.CreateNew, FileAccess.Write, FileShare.None,
                65536, FileOptions.Asynchronous | FileOptions.SequentialScan))
            {
                created = true;
                await input.CopyToAsync(output, cancellationToken).ConfigureAwait(false);
                await output.FlushAsync(cancellationToken).ConfigureAwait(false);
            }
            cancellationToken.ThrowIfCancellationRequested();
            return new ApkInstallRequest(copy, name);
        }
        catch
        {
            if (created) DeleteCopy(copy);
            throw;
        }
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref disposed, 1) == 0) DeleteCopy(FilePath);
    }

    private static void DeleteCopy(string path)
    {
        try { File.Delete(path); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }
}
