using System.Runtime.InteropServices;
using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace Deepal.Toolbox.Core.Signing;

internal static class LocalSigningKey
{
    internal static SigningIdentity LoadOrCreate(string directory, CancellationToken ct)
    {
        directory = Path.GetFullPath(directory);
        Directory.CreateDirectory(directory);
        string keyPath = Path.Combine(directory, OperatingSystem.IsWindows() ? "apk-signing-key-v1.dpapi" : "apk-signing-key-v1.key");
        using var keyLock = AcquireLock(Path.Combine(directory, "apk-signing-key.lock"), ct);
        if (File.Exists(keyPath)) return Load(keyPath);
        using var rsa = RSA.Create(2048);
        var request = new CertificateRequest("CN=Deepal Toolbox Local APK Signing", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        request.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature, critical: true));
        using var certificate = request.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddYears(30));
        byte[] certificateData = certificate.RawData;
        byte[] privateKeyData = rsa.ExportPkcs8PrivateKey();
        byte[] keyData = new byte[16 + certificateData.Length + privateKeyData.Length];
        "DPTKEY01"u8.CopyTo(keyData);
        BinaryPrimitives.WriteInt32LittleEndian(keyData.AsSpan(8), certificateData.Length);
        certificateData.CopyTo(keyData, 12);
        BinaryPrimitives.WriteInt32LittleEndian(keyData.AsSpan(12 + certificateData.Length), privateKeyData.Length);
        privateKeyData.CopyTo(keyData, 16 + certificateData.Length);
        string temporary = keyPath + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            byte[] protectedData = OperatingSystem.IsWindows() ? Protect(keyData, unprotect: false) : (byte[])keyData.Clone();
            var options = new FileStreamOptions { Mode = FileMode.CreateNew, Access = FileAccess.Write, Share = FileShare.None };
            if (!OperatingSystem.IsWindows()) options.UnixCreateMode = UnixFileMode.UserRead | UnixFileMode.UserWrite;
            try
            {
                using var output = new FileStream(temporary, options);
                output.Write(protectedData); output.Flush(flushToDisk: true);
            }
            finally { CryptographicOperations.ZeroMemory(protectedData); }
            ct.ThrowIfCancellationRequested();
            File.Move(temporary, keyPath);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(keyData);
            CryptographicOperations.ZeroMemory(privateKeyData);
            if (File.Exists(temporary)) File.Delete(temporary);
        }
        return Load(keyPath);
    }

    private static SigningIdentity Load(string path)
    {
        if (new FileInfo(path).Length > 65536) throw new CryptographicException("本地签名密钥文件过大。");
        byte[] stored = File.ReadAllBytes(path);
        byte[] data = OperatingSystem.IsWindows() ? Protect(stored, unprotect: true) : stored;
        try
        {
            if (data.Length < 16 || !data.AsSpan(0, 8).SequenceEqual("DPTKEY01"u8))
                throw new CryptographicException("本地签名密钥格式不正确。");
            int certLength = BinaryPrimitives.ReadInt32LittleEndian(data.AsSpan(8));
            if (certLength <= 0 || certLength > data.Length - 16) throw new CryptographicException("本地签名证书长度不正确。");
            int keyLength = BinaryPrimitives.ReadInt32LittleEndian(data.AsSpan(12 + certLength));
            if (keyLength <= 0 || keyLength != data.Length - 16 - certLength) throw new CryptographicException("本地签名私钥长度不正确。");
            var certificate = X509CertificateLoader.LoadCertificate(data.AsSpan(12, certLength));
            var rsa = RSA.Create();
            try
            {
                rsa.ImportPkcs8PrivateKey(data.AsSpan(16 + certLength, keyLength), out int consumed);
                using var publicKey = certificate.GetRSAPublicKey();
                if (consumed != keyLength || publicKey == null || !publicKey.ExportSubjectPublicKeyInfo().AsSpan().SequenceEqual(rsa.ExportSubjectPublicKeyInfo()))
                    throw new CryptographicException("本地签名证书和私钥不匹配。");
                return new(certificate, rsa);
            }
            catch { certificate.Dispose(); rsa.Dispose(); throw; }
        }
        finally { CryptographicOperations.ZeroMemory(data); CryptographicOperations.ZeroMemory(stored); }
    }

    private static FileStream AcquireLock(string path, CancellationToken ct)
    {
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            try { return new FileStream(path, FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None); }
            catch (IOException e) when ((e.HResult & 0xffff) is 11 or 32 or 33)
            { if (ct.WaitHandle.WaitOne(50)) ct.ThrowIfCancellationRequested(); }
        }
    }

    private static byte[] Protect(byte[] data, bool unprotect)
    {
        var input = new DataBlob { Length = data.Length, Data = Marshal.AllocHGlobal(data.Length) };
        DataBlob output = default;
        try
        {
            Marshal.Copy(data, 0, input.Data, data.Length);
            bool success = unprotect
                ? CryptUnprotectData(ref input, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, 1, out output)
                : CryptProtectData(ref input, "Deepal Toolbox APK signing key", IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, 1, out output);
            if (!success) throw new CryptographicException(Marshal.GetLastWin32Error());
            byte[] result = new byte[output.Length]; Marshal.Copy(output.Data, result, 0, result.Length); return result;
        }
        finally
        {
            // Clear unmanaged copies of the private key before releasing their storage.
            for (int i = 0; i < input.Length; i++) Marshal.WriteByte(input.Data, i, 0);
            Marshal.FreeHGlobal(input.Data);
            if (output.Data != IntPtr.Zero)
            {
                for (int i = 0; i < output.Length; i++) Marshal.WriteByte(output.Data, i, 0);
                LocalFree(output.Data);
            }
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct DataBlob { internal int Length; internal IntPtr Data; }

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CryptProtectData(ref DataBlob input, string description, IntPtr entropy,
        IntPtr reserved, IntPtr prompt, int flags, out DataBlob output);

    [DllImport("crypt32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CryptUnprotectData(ref DataBlob input, IntPtr description, IntPtr entropy,
        IntPtr reserved, IntPtr prompt, int flags, out DataBlob output);

    [DllImport("kernel32.dll")]
    private static extern IntPtr LocalFree(IntPtr memory);
}

internal sealed record SigningIdentity(X509Certificate2 Certificate, RSA PrivateKey) : IDisposable
{
    public void Dispose() { Certificate.Dispose(); PrivateKey.Dispose(); }
}
