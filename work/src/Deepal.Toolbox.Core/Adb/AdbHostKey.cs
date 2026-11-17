using System.Buffers.Binary;
using System.Numerics;
using System.Security.Cryptography;
using System.Text;

namespace Deepal.Toolbox.Core.Adb;

/// <summary>An identity generated on this computer, independent of APK signing identities.</summary>
internal sealed class AdbHostKey : IDisposable
{
    private const int MaxPrivateKeyBytes = 16 * 1024;
    private readonly RSA _rsa;
    private readonly object _gate = new();
    private bool _disposed;

    private AdbHostKey(RSA rsa) => _rsa = rsa;

    public static async Task<AdbHostKey> LoadOrCreateAsync(string directory, CancellationToken token = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(directory);
        token.ThrowIfCancellationRequested();
        directory = Path.GetFullPath(directory);
        if (OperatingSystem.IsWindows()) Directory.CreateDirectory(directory);
        else Directory.CreateDirectory(directory, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        var path = Path.Combine(directory, "l06-host-key.pk8");
        if (File.Exists(path)) return await LoadExistingAsync(path, token).ConfigureAwait(false);

        RSA? generated = RSA.Create(2048);
        var encoded = generated.ExportPkcs8PrivateKey();
        var temporary = Path.Combine(directory, ".l06-host-key-" + Guid.NewGuid().ToString("N") + ".tmp");
        try
        {
            token.ThrowIfCancellationRequested();
            var options = new FileStreamOptions
            {
                Mode = FileMode.CreateNew, Access = FileAccess.Write, Share = FileShare.None,
                Options = FileOptions.Asynchronous | FileOptions.WriteThrough
            };
            if (!OperatingSystem.IsWindows()) options.UnixCreateMode = UnixFileMode.UserRead | UnixFileMode.UserWrite;
            await using (var file = new FileStream(temporary, options))
            {
                await file.WriteAsync(encoded, token).ConfigureAwait(false);
                await file.FlushAsync(token).ConfigureAwait(false);
                file.Flush(flushToDisk: true);
            }
            token.ThrowIfCancellationRequested();
            try { File.Move(temporary, path, overwrite: false); }
            catch (IOException) when (File.Exists(path))
            {
                // Another creator published a complete file. Never replace its identity.
                return await LoadExistingAsync(path, token).ConfigureAwait(false);
            }
            var result = new AdbHostKey(generated);
            generated = null;
            return result;
        }
        finally
        {
            CryptographicOperations.ZeroMemory(encoded);
            generated?.Dispose();
            try { File.Delete(temporary); }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    private static async Task<AdbHostKey> LoadExistingAsync(string path, CancellationToken token)
    {
        byte[]? encoded = null;
        RSA? rsa = null;
        try
        {
            await using var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read,
                bufferSize: 4096, FileOptions.Asynchronous);
            if (file.Length is <= 0 or > MaxPrivateKeyBytes)
                throw new InvalidDataException("本机ADB身份文件大小无效，请检查密钥目录。");
            encoded = new byte[(int)file.Length];
            await file.ReadExactlyAsync(encoded, token).ConfigureAwait(false);
            rsa = RSA.Create();
            rsa.ImportPkcs8PrivateKey(encoded, out var consumed);
            if (consumed != encoded.Length || rsa.KeySize != 2048)
                throw new InvalidDataException("本机ADB身份文件不是完整的RSA-2048密钥。");
            var result = new AdbHostKey(rsa);
            rsa = null;
            return result;
        }
        catch (CryptographicException error)
        {
            throw new InvalidDataException("无法读取本机ADB身份文件；为保留原有授权，未自动覆盖密钥。", error);
        }
        finally
        {
            if (encoded is not null) CryptographicOperations.ZeroMemory(encoded);
            rsa?.Dispose();
        }
    }

    /// <summary>ADB supplies a SHA-1 digest. SignHash must not hash it for a second time.</summary>
    public byte[] SignToken(ReadOnlySpan<byte> token)
    {
        if (token.Length != 20) throw new ArgumentException("ADB认证挑战必须是20字节SHA-1摘要。", nameof(token));
        lock (_gate)
        {
            ObjectDisposedException.ThrowIf(_disposed, this);
            return _rsa.SignHash(token, HashAlgorithmName.SHA1, RSASignaturePadding.Pkcs1);
        }
    }

    public byte[] GetPublicKeyPayload()
    {
        RSAParameters parameters;
        lock (_gate)
        {
            ObjectDisposedException.ThrowIf(_disposed, this);
            parameters = _rsa.ExportParameters(includePrivateParameters: false);
        }
        var modulusBytes = parameters.Modulus!;
        if (modulusBytes.Length != 256 || parameters.Exponent!.Length > 4)
            throw new CryptographicException("ADB公钥必须是RSA-2048。");

        // Android's RSAPublicKey uses 64 little-endian 32-bit words.
        var raw = new byte[524];
        BinaryPrimitives.WriteUInt32LittleEndian(raw, 64);
        for (var i = 0; i < 256; i++) raw[8 + i] = modulusBytes[255 - i];
        var n0 = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(8));
        uint inverse = 1;
        for (var i = 0; i < 5; i++) inverse = unchecked(inverse * (2 - n0 * inverse));
        BinaryPrimitives.WriteUInt32LittleEndian(raw.AsSpan(4), unchecked(0u - inverse));

        var modulus = new BigInteger(modulusBytes, isUnsigned: true, isBigEndian: true);
        var rr = BigInteger.ModPow(2, 4096, modulus).ToByteArray(isUnsigned: true, isBigEndian: false);
        rr.CopyTo(raw, 264);
        uint exponent = 0;
        foreach (var value in parameters.Exponent) exponent = (exponent << 8) | value;
        BinaryPrimitives.WriteUInt32LittleEndian(raw.AsSpan(520), exponent);
        return Encoding.ASCII.GetBytes(Convert.ToBase64String(raw) + " deepal-toolbox@local\0");
    }

    public void Dispose()
    {
        lock (_gate)
        {
            if (_disposed) return;
            _disposed = true;
            _rsa.Dispose();
        }
    }
}
