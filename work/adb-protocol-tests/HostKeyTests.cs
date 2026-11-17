using System.Buffers.Binary;
using System.Numerics;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;

internal static class HostKeyTests
{
    private delegate byte[] TokenSigner(ReadOnlySpan<byte> token);

    public static async Task RunAllAsync()
    {
        var type = typeof(HostKeyTests).Assembly.GetType("Deepal.Toolbox.Core.Adb.AdbHostKey");
        Require(type is not null, "ADB host-key implementation is missing.");
        var testRoot = Path.Combine(AppContext.BaseDirectory, "host-key-fixtures-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(testRoot);
        try
        {
            await FormatAndPrehashedSignatureAsync(type!, Path.Combine(testRoot, "signature"));
            await PersistsSameKeyAsync(type!, Path.Combine(testRoot, "persistence"));
            await ConcurrentCreatorsShareKeyAsync(type!, Path.Combine(testRoot, "concurrent"));
            await CancelledCreationDoesNotWriteAsync(type!, Path.Combine(testRoot, "cancelled"));
            await CorruptIdentityIsNotReplacedAsync(type!, Path.Combine(testRoot, "corrupt"));
        }
        finally
        {
            var resolved = Path.GetFullPath(testRoot);
            var intended = Path.GetFullPath(AppContext.BaseDirectory).TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar;
            if (!resolved.StartsWith(intended, StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException("Fixture cleanup escaped its test directory.");
            Directory.Delete(resolved, recursive: true);
        }
    }

    private static async Task FormatAndPrehashedSignatureAsync(Type type, string directory)
    {
        using var key = await LoadAsync(type, directory);
        var payload = Payload(type, key);
        Require(payload[^1] == 0 && payload.Count(b => b == 0) == 1, "Public-key payload must end in exactly one NUL.");
        var text = Encoding.ASCII.GetString(payload.AsSpan(0, payload.Length - 1));
        var parts = text.Split(' ');
        Require(parts.Length == 2 && parts[1].StartsWith("deepal-toolbox", StringComparison.Ordinal), "Public-key comment must identify this toolbox.");
        var raw = Convert.FromBase64String(parts[0]);
        Require(raw.Length == 524, "ADB public key must contain 524 bytes.");
        Require(BinaryPrimitives.ReadUInt32LittleEndian(raw) == 64, "ADB key word count must be 64.");
        var n0inv = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(4));
        var n0 = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(8));
        Require(unchecked(n0 * n0inv) == uint.MaxValue, "ADB n0inv is not the negative inverse modulo 2^32.");
        var modulus = new BigInteger(raw.AsSpan(8, 256), isUnsigned: true, isBigEndian: false);
        var rr = new BigInteger(raw.AsSpan(264, 256), isUnsigned: true, isBigEndian: false);
        Require(rr == BigInteger.ModPow(2, 4096, modulus), "ADB Montgomery rr field is incorrect.");
        var exponent = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(520));
        Require(exponent == 65537, "Generated RSA exponent must be 65537.");

        var publicModulus = raw.AsSpan(8, 256).ToArray();
        Array.Reverse(publicModulus);
        using var verifier = RSA.Create();
        verifier.ImportParameters(new RSAParameters { Modulus = publicModulus, Exponent = [1, 0, 1] });
        var token = SHA1.HashData(Encoding.ASCII.GetBytes("independent-adbd-challenge"));
        var signer = Signer(type, key);
        var signature = signer(token);
        Require(signature.Length == 256 && verifier.VerifyHash(token, signature, HashAlgorithmName.SHA1, RSASignaturePadding.Pkcs1),
            "Signature must verify against the supplied SHA-1 digest.");
        Require(!verifier.VerifyData(token, signature, HashAlgorithmName.SHA1, RSASignaturePadding.Pkcs1),
            "Signature must not hash the already-hashed challenge again.");
        foreach (var length in new[] { 0, 19, 21, 32 })
        {
            try { signer(new byte[length]); }
            catch (ArgumentException) { continue; }
            throw new Exception($"Expected a rejected ADB token length: {length}.");
        }
        key.Dispose();
        try { signer(token); }
        catch (ObjectDisposedException)
        {
            Console.WriteLine("PASS host key: Google ADB format, prehashed signature and token bounds");
            return;
        }
        throw new Exception("A disposed host key must not sign a challenge.");
    }

    private static async Task PersistsSameKeyAsync(Type type, string directory)
    {
        byte[] expected;
        using (var first = await LoadAsync(type, directory)) expected = Payload(type, first);
        using (var second = await LoadAsync(type, directory))
            Require(expected.SequenceEqual(Payload(type, second)), "Reload must preserve the existing host identity.");
        Require(Directory.GetFiles(directory).Length == 1, "Persistence must leave one private-key file and no temporary files.");
        Console.WriteLine("PASS host key: persisted identity survives reload");
    }

    private static async Task ConcurrentCreatorsShareKeyAsync(Type type, string directory)
    {
        var keys = await Task.WhenAll(Enumerable.Range(0, 6).Select(_ => Task.Run(() => LoadAsync(type, directory))));
        try
        {
            var expected = Payload(type, keys[0]);
            Require(keys.All(key => expected.SequenceEqual(Payload(type, key))), "Concurrent creators must load the same atomically published key.");
            Require(Directory.GetFiles(directory).Length == 1, "Concurrent creation must not leave temporary key files.");
        }
        finally { foreach (var key in keys) key.Dispose(); }
        Console.WriteLine("PASS host key: concurrent creation preserves one identity");
    }

    private static async Task CancelledCreationDoesNotWriteAsync(Type type, string directory)
    {
        using var cancellation = new CancellationTokenSource();
        cancellation.Cancel();
        try { using var key = await LoadAsync(type, directory, cancellation.Token); }
        catch (OperationCanceledException)
        {
            Require(!Directory.Exists(directory) || Directory.GetFiles(directory).Length == 0, "Cancelled creation must not persist a key.");
            Console.WriteLine("PASS host key: pre-cancelled creation does not persist a key");
            return;
        }
        throw new Exception("Expected cancelled key creation to stop.");
    }

    private static async Task CorruptIdentityIsNotReplacedAsync(Type type, string directory)
    {
        using (var first = await LoadAsync(type, directory)) { }
        var file = Directory.GetFiles(directory).Single();
        foreach (var damaged in new[] { new byte[] { 1, 2, 3 }, new byte[17 * 1024] })
        {
            await File.WriteAllBytesAsync(file, damaged);
            try { using var key = await LoadAsync(type, directory); }
            catch (InvalidDataException)
            {
                var retained = await File.ReadAllBytesAsync(file);
                Require(damaged.SequenceEqual(retained), "Corrupt identity must not be overwritten with a new authorization key.");
                continue;
            }
            throw new Exception("Invalid or oversized identity must be rejected.");
        }
        Console.WriteLine("PASS host key: corrupt or oversized identities fail without overwriting");
    }

    private static async Task<IDisposable> LoadAsync(Type type, string directory, CancellationToken token = default)
    {
        var method = type.GetMethod("LoadOrCreateAsync", BindingFlags.Public | BindingFlags.Static)
            ?? throw new Exception("Missing LoadOrCreateAsync.");
        Task task;
        try { task = (Task)method.Invoke(null, [directory, token])!; }
        catch (TargetInvocationException error) { throw error.InnerException!; }
        await task;
        return (IDisposable)task.GetType().GetProperty("Result")!.GetValue(task)!;
    }

    private static byte[] Payload(Type type, object key) => (byte[])type.GetMethod("GetPublicKeyPayload")!.Invoke(key, null)!;
    private static TokenSigner Signer(Type type, object key) => type.GetMethod("SignToken")!.CreateDelegate<TokenSigner>(key);
    private static void Require(bool condition, string message) { if (!condition) throw new Exception(message); }
}
