using System.Buffers.Binary;
using System.Formats.Asn1;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;

namespace Deepal.Toolbox.Core.Signing;

public sealed record ApkSigningResult(string CertificateSha256);

public sealed record ApkPayloadChange(string Name, byte[] Bytes, bool ReplaceExisting = false);

/// <summary>Rebuilds a regular, single-disk APK without recompressing unrelated members.</summary>
public sealed class ApkSigningService
{
    public Task<ApkSigningResult> RewriteAndSignAsync(string sourcePath, string destinationPath,
        byte[] manifestBytes, string keyDirectory, CancellationToken cancellationToken = default)
        => RewriteAndSignWithPayloadsAsync(sourcePath, destinationPath, manifestBytes,
            Array.Empty<ApkPayloadChange>(), keyDirectory, cancellationToken);

    public Task<ApkSigningResult> RewriteAndSignWithPayloadsAsync(string sourcePath, string destinationPath,
        byte[] manifestBytes, IReadOnlyList<ApkPayloadChange> payloadChanges, string keyDirectory,
        CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(sourcePath);
        ArgumentException.ThrowIfNullOrWhiteSpace(destinationPath);
        ArgumentException.ThrowIfNullOrWhiteSpace(keyDirectory);
        ArgumentNullException.ThrowIfNull(manifestBytes);
        ArgumentNullException.ThrowIfNull(payloadChanges);
        if (manifestBytes.Length is 0 or > 67108864)
            throw new ArgumentException("AndroidManifest.xml 的大小无效。", nameof(manifestBytes));
        string source = Path.GetFullPath(sourcePath), destination = Path.GetFullPath(destinationPath);
        if (string.Equals(source, destination, StringComparison.OrdinalIgnoreCase))
            throw new ArgumentException("输出文件不能覆盖原始 APK。", nameof(destinationPath));
        var snapshots = new Dictionary<string, ApkPayloadChange>(StringComparer.Ordinal);
        long total = 0;
        foreach (var change in payloadChanges)
        {
            if (change == null || change.Name == null || change.Bytes == null)
                throw new ArgumentException("新增 APK 成员不能为空。", nameof(payloadChanges));
            try { ApkZipReader.ValidateName(change.Name); }
            catch (InvalidDataException e) { throw new ArgumentException("新增 APK 成员的路径不安全。", nameof(payloadChanges), e); }
            if (change.Name.EndsWith('/') || change.Name.Equals("AndroidManifest.xml", StringComparison.OrdinalIgnoreCase) ||
                IsOldSignature(change.Name) || Encoding.UTF8.GetByteCount(change.Name) > ushort.MaxValue ||
                change.Bytes.Length is 0 or > 67108864 || (total += change.Bytes.Length) > 67108864 ||
                !snapshots.TryAdd(change.Name, change with { Bytes = change.Bytes.ToArray() }))
                throw new ArgumentException("APK 成员请求包含重复、保留路径或不支持的大小。", nameof(payloadChanges));
        }
        byte[] manifestSnapshot = manifestBytes.ToArray();
        return Task.Run(() => Rewrite(source, destination, manifestSnapshot, snapshots, keyDirectory, cancellationToken), cancellationToken);
    }

    private static ApkSigningResult Rewrite(string sourcePath, string destinationPath, byte[] manifest,
        IReadOnlyDictionary<string, ApkPayloadChange> payloadChanges, string keyDirectory, CancellationToken ct)
    {
        bool created = false;
        try
        {
            ct.ThrowIfCancellationRequested();
            using var source = new FileStream(sourcePath, FileMode.Open, FileAccess.Read, FileShare.Read);
            var archive = ApkZipReader.Read(source);
            var manifestEntry = archive.Entries.SingleOrDefault(e => e.Name == "AndroidManifest.xml")
                ?? throw new InvalidDataException("APK 中没有 AndroidManifest.xml。");
            var sourceNames = archive.Entries.Select(e => e.Name).ToHashSet(StringComparer.Ordinal);
            foreach (var change in payloadChanges.Values)
                if (change.ReplaceExisting != sourceNames.Contains(change.Name))
                    throw new ArgumentException(change.ReplaceExisting
                        ? "要求替换的 APK 成员不存在：" + change.Name
                        : "新增 APK 成员已存在，必须明确指定替换：" + change.Name, nameof(payloadChanges));
            using var identity = LocalSigningKey.LoadOrCreate(keyDirectory, ct);
            var certificate = identity.Certificate;
            var rsa = identity.PrivateKey;
            using var zip = new ZipArchive(source, ZipArchiveMode.Read, leaveOpen: true, entryNameEncoding: Encoding.UTF8);
            var digests = new List<(string Name, byte[] Digest)>();
            var records = new List<byte[]>();
            using var output = new FileStream(destinationPath, FileMode.CreateNew, FileAccess.ReadWrite, FileShare.None);
            created = true;
            foreach (var entry in archive.Entries)
            {
                ct.ThrowIfCancellationRequested();
                if (IsOldSignature(entry.Name)) continue;
                var digest = HashAndValidate(zip.GetEntry(entry.Name)
                    ?? throw new InvalidDataException("APK 的 ZIP 目录不一致。"), entry, ct);
                if (entry == manifestEntry)
                {
                    WriteNewEntry(output, entry, manifest, records);
                    digests.Add((entry.Name, SHA256.HashData(manifest)));
                }
                else if (payloadChanges.TryGetValue(entry.Name, out var replacement))
                {
                    // A replacement must never hide a corrupt original member.
                    WriteNewEntry(output, entry, replacement.Bytes, records);
                    digests.Add((entry.Name, SHA256.HashData(replacement.Bytes)));
                }
                else
                {
                    if (!entry.Name.EndsWith('/')) digests.Add((entry.Name, digest));
                    WriteRawEntry(source, output, entry, records, ct);
                }
            }
            foreach (var addition in payloadChanges.Values.Where(x => !x.ReplaceExisting))
            {
                ct.ThrowIfCancellationRequested();
                WriteNewEntry(output, ApkZipEntry.Create(addition.Name), addition.Bytes, records);
                digests.Add((addition.Name, SHA256.HashData(addition.Bytes)));
            }
            var (jarManifest, signatureFile) = BuildJarMetadata(digests);
            WriteNewEntry(output, ApkZipEntry.Create("META-INF/MANIFEST.MF"), jarManifest, records);
            WriteNewEntry(output, ApkZipEntry.Create("META-INF/DEEPAL.SF"), signatureFile, records);
            WriteNewEntry(output, ApkZipEntry.Create("META-INF/DEEPAL.RSA"), BuildPkcs7(signatureFile, certificate, rsa), records);
            if (records.Count >= ushort.MaxValue) throw new InvalidDataException("APK 的文件数超出普通 ZIP 限制。");
            byte[] central = Join(records);
            long signingBlockOffset = output.Position;
            CheckZip32(signingBlockOffset);
            byte[] eocd = BuildEocd(records.Count, central.Length, signingBlockOffset, archive.Comment);
            byte[] digestV2 = ComputeV2Digest(output, signingBlockOffset, central, eocd, ct);
            byte[] block = BuildV2Block(digestV2, certificate, rsa);
            CheckZip32(signingBlockOffset + block.Length + central.Length + eocd.Length);
            output.Position = signingBlockOffset;
            output.Write(block);
            output.Write(central);
            BinaryPrimitives.WriteUInt32LittleEndian(eocd.AsSpan(16), checked((uint)(signingBlockOffset + block.Length)));
            output.Write(eocd);
            output.Flush(flushToDisk: true);
            ct.ThrowIfCancellationRequested();
            return new(Convert.ToHexString(SHA256.HashData(certificate.RawData)));
        }
        catch
        {
            if (created)
            {
                try { File.Delete(destinationPath); }
                catch (IOException) { }
                catch (UnauthorizedAccessException) { }
            }
            throw;
        }
    }

    private static bool IsOldSignature(string name)
    {
        if (name.Equals("META-INF/MANIFEST.MF", StringComparison.OrdinalIgnoreCase)) return true;
        if (!name.StartsWith("META-INF/", StringComparison.OrdinalIgnoreCase)) return false;
        string leaf = name[9..];
        if (leaf.Contains('/')) return false;
        return leaf.StartsWith("SIG-", StringComparison.OrdinalIgnoreCase)
            || new[] { ".SF", ".RSA", ".DSA", ".EC" }.Contains(Path.GetExtension(leaf), StringComparer.OrdinalIgnoreCase);
    }

    private static byte[] HashAndValidate(ZipArchiveEntry zipEntry, ApkZipEntry entry, CancellationToken ct)
    {
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        using var input = zipEntry.Open();
        byte[] buffer = new byte[65536];
        uint crc = uint.MaxValue;
        long count = 0;
        int read;
        while ((read = input.Read(buffer)) != 0)
        {
            ct.ThrowIfCancellationRequested();
            count += read;
            if (count > entry.UncompressedSize) throw new InvalidDataException("APK 的解压大小与目录不符。");
            hash.AppendData(buffer, 0, read);
            crc = ZipCrc32.Update(crc, buffer.AsSpan(0, read));
        }
        if (count != entry.UncompressedSize || ~crc != entry.Crc32)
            throw new InvalidDataException($"APK 文件损坏，CRC 或大小不符：{entry.Name}");
        return hash.GetHashAndReset();
    }

    private static void WriteRawEntry(Stream source, Stream output, ApkZipEntry entry,
        List<byte[]> records, CancellationToken ct)
    {
        WriteHeader(output, entry, entry.Crc32, entry.CompressedSize, entry.UncompressedSize, records);
        source.Position = entry.DataOffset;
        byte[] buffer = new byte[65536];
        long remaining = entry.CompressedSize;
        while (remaining > 0)
        {
            ct.ThrowIfCancellationRequested();
            int amount = (int)Math.Min(buffer.Length, remaining);
            source.ReadExactly(buffer.AsSpan(0, amount));
            output.Write(buffer, 0, amount);
            remaining -= amount;
        }
    }

    private static void WriteNewEntry(Stream output, ApkZipEntry entry, byte[] bytes, List<byte[]> records)
    {
        byte[] compressed = bytes;
        if (entry.Method == 8)
        {
            using var stream = new MemoryStream();
            using (var compressor = new DeflateStream(stream, CompressionLevel.Optimal, leaveOpen: true))
                compressor.Write(bytes);
            compressed = stream.ToArray();
        }
        uint crc = ~ZipCrc32.Update(uint.MaxValue, bytes);
        WriteHeader(output, entry, crc, checked((uint)compressed.Length), checked((uint)bytes.Length), records);
        output.Write(compressed);
    }

    private static void WriteHeader(Stream output, ApkZipEntry entry, uint crc, uint compressedSize,
        uint uncompressedSize, List<byte[]> records)
    {
        CheckZip32(output.Position);
        uint offset = (uint)output.Position;
        byte[] extra = ApkZipReader.WithoutAlignment(entry.LocalExtra);
        if (entry.Method == 0)
        {
            int alignment = entry.Name.EndsWith(".so", StringComparison.OrdinalIgnoreCase) ? 16384 : 4;
            long dataStart = output.Position + 30 + entry.NameBytes.Length + extra.Length;
            if (dataStart % alignment != 0)
            {
                int padding = (int)((alignment - ((dataStart + 6) % alignment)) % alignment);
                byte[] field = new byte[6 + padding];
                BinaryPrimitives.WriteUInt16LittleEndian(field, 0xd935);
                BinaryPrimitives.WriteUInt16LittleEndian(field.AsSpan(2), checked((ushort)(padding + 2)));
                BinaryPrimitives.WriteUInt16LittleEndian(field.AsSpan(4), (ushort)alignment);
                extra = Join([extra, field]);
            }
        }
        if (extra.Length > ushort.MaxValue) throw new InvalidDataException("ZIP 的额外字段过长，无法对齐。");
        ushort flags = (ushort)((entry.Flags & ~8) | 0x0800);
        byte[] header = new byte[30];
        BinaryPrimitives.WriteUInt32LittleEndian(header, 0x04034b50);
        // The rewritten ZIP uses only Store/Deflate and ZIP32. Normalize both
        // headers to 2.0 instead of carrying non-version high bytes into output.
        BinaryPrimitives.WriteUInt16LittleEndian(header.AsSpan(4), 20);
        BinaryPrimitives.WriteUInt16LittleEndian(header.AsSpan(6), flags);
        BinaryPrimitives.WriteUInt16LittleEndian(header.AsSpan(8), entry.Method);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(10), entry.DosTimeDate);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(14), crc);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(18), compressedSize);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(22), uncompressedSize);
        BinaryPrimitives.WriteUInt16LittleEndian(header.AsSpan(26), checked((ushort)entry.NameBytes.Length));
        BinaryPrimitives.WriteUInt16LittleEndian(header.AsSpan(28), (ushort)extra.Length);
        output.Write(header); output.Write(entry.NameBytes); output.Write(extra);
        byte[] record = (byte[])entry.CentralRecord.Clone();
        BinaryPrimitives.WriteUInt16LittleEndian(record.AsSpan(6), 20);
        BinaryPrimitives.WriteUInt16LittleEndian(record.AsSpan(8), flags);
        BinaryPrimitives.WriteUInt32LittleEndian(record.AsSpan(16), crc);
        BinaryPrimitives.WriteUInt32LittleEndian(record.AsSpan(20), compressedSize);
        BinaryPrimitives.WriteUInt32LittleEndian(record.AsSpan(24), uncompressedSize);
        BinaryPrimitives.WriteUInt32LittleEndian(record.AsSpan(42), offset);
        records.Add(record);
    }

    private static (byte[] Manifest, byte[] SignatureFile) BuildJarMetadata(List<(string Name, byte[] Digest)> entries)
    {
        byte[] main = Encoding.UTF8.GetBytes("Manifest-Version: 1.0\r\nCreated-By: Deepal Toolbox\r\n\r\n");
        var sections = entries.OrderBy(e => e.Name, StringComparer.Ordinal).Select(e =>
            (e.Name, Bytes: Encoding.UTF8.GetBytes(FoldHeader("Name: " + e.Name)
                + "SHA-256-Digest: " + Convert.ToBase64String(e.Digest) + "\r\n\r\n"))).ToList();
        byte[] manifest = Join(new[] { main }.Concat(sections.Select(s => s.Bytes)));
        using var signature = new MemoryStream();
        signature.Write(Encoding.UTF8.GetBytes("Signature-Version: 1.0\r\nCreated-By: Deepal Toolbox\r\n"
            + "SHA-256-Digest-Manifest: " + Convert.ToBase64String(SHA256.HashData(manifest))
            + "\r\nX-Android-APK-Signed: 2\r\n\r\n"));
        foreach (var section in sections)
            signature.Write(Encoding.UTF8.GetBytes(FoldHeader("Name: " + section.Name)
                + "SHA-256-Digest: " + Convert.ToBase64String(SHA256.HashData(section.Bytes)) + "\r\n\r\n"));
        return (manifest, signature.ToArray());
    }

    private static string FoldHeader(string text)
    {
        var result = new StringBuilder();
        int bytes = 0;
        foreach (var rune in text.EnumerateRunes())
        {
            if (bytes + rune.Utf8SequenceLength > 72) { result.Append("\r\n "); bytes = 1; }
            result.Append(rune.ToString()); bytes += rune.Utf8SequenceLength;
        }
        return result.Append("\r\n").ToString();
    }

    // The legacy APK signature is detached PKCS#7 SignedData. Omitting signedAttrs
    // makes the signature cover the exact SF bytes and avoids platform CMS dependencies.
    private static byte[] BuildPkcs7(byte[] sf, X509Certificate2 certificate, RSA rsa)
    {
        var writer = new AsnWriter(AsnEncodingRules.DER);
        var context0 = new Asn1Tag(TagClass.ContextSpecific, 0, isConstructed: true);
        writer.PushSequence();
        writer.WriteObjectIdentifier("1.2.840.113549.1.7.2");
        writer.PushSequence(context0);
        writer.PushSequence();
        writer.WriteInteger(1);
        writer.PushSetOf(); WriteAlgorithm("2.16.840.1.101.3.4.2.1"); writer.PopSetOf();
        writer.PushSequence(); writer.WriteObjectIdentifier("1.2.840.113549.1.7.1"); writer.PopSequence();
        writer.PushSetOf(context0); writer.WriteEncodedValue(certificate.RawData); writer.PopSetOf(context0);
        writer.PushSetOf();
        writer.PushSequence();
        writer.WriteInteger(1);
        writer.PushSequence();
        writer.WriteEncodedValue(certificate.IssuerName.RawData);
        byte[] serial = certificate.GetSerialNumber(); Array.Reverse(serial); writer.WriteIntegerUnsigned(serial);
        writer.PopSequence();
        WriteAlgorithm("2.16.840.1.101.3.4.2.1");
        WriteAlgorithm("1.2.840.113549.1.1.1");
        writer.WriteOctetString(rsa.SignData(sf, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1));
        writer.PopSequence(); writer.PopSetOf(); writer.PopSequence(); writer.PopSequence(context0); writer.PopSequence();
        return writer.Encode();

        void WriteAlgorithm(string oid)
        { writer.PushSequence(); writer.WriteObjectIdentifier(oid); writer.WriteNull(); writer.PopSequence(); }
    }

    private static byte[] BuildEocd(int count, int centralLength, long centralOffset, byte[] comment)
    {
        byte[] data = new byte[22 + comment.Length];
        BinaryPrimitives.WriteUInt32LittleEndian(data, 0x06054b50);
        BinaryPrimitives.WriteUInt16LittleEndian(data.AsSpan(8), (ushort)count);
        BinaryPrimitives.WriteUInt16LittleEndian(data.AsSpan(10), (ushort)count);
        BinaryPrimitives.WriteUInt32LittleEndian(data.AsSpan(12), checked((uint)centralLength));
        BinaryPrimitives.WriteUInt32LittleEndian(data.AsSpan(16), checked((uint)centralOffset));
        BinaryPrimitives.WriteUInt16LittleEndian(data.AsSpan(20), checked((ushort)comment.Length));
        comment.CopyTo(data, 22);
        return data;
    }

    private static byte[] ComputeV2Digest(Stream output, long contentLength, byte[] central, byte[] eocd, CancellationToken ct)
    {
        const int chunkSize = 1 << 20;
        long chunks = (contentLength + chunkSize - 1) / chunkSize
            + ((long)central.Length + chunkSize - 1) / chunkSize + ((long)eocd.Length + chunkSize - 1) / chunkSize;
        using var top = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        Span<byte> prefix = stackalloc byte[5]; prefix[0] = 0x5a;
        BinaryPrimitives.WriteUInt32LittleEndian(prefix[1..], checked((uint)chunks)); top.AppendData(prefix);
        byte[] buffer = new byte[chunkSize];
        output.Flush(); output.Position = 0;
        AddSection(output, contentLength);
        using var cdStream = new MemoryStream(central, writable: false); AddSection(cdStream, central.Length);
        using var eocdStream = new MemoryStream(eocd, writable: false); AddSection(eocdStream, eocd.Length);
        return top.GetHashAndReset();

        void AddSection(Stream stream, long remaining)
        {
            Span<byte> header = stackalloc byte[5]; header[0] = 0xa5;
            while (remaining > 0)
            {
                ct.ThrowIfCancellationRequested();
                int length = (int)Math.Min(chunkSize, remaining);
                stream.ReadExactly(buffer.AsSpan(0, length));
                using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
                BinaryPrimitives.WriteUInt32LittleEndian(header[1..], (uint)length);
                hash.AppendData(header); hash.AppendData(buffer, 0, length); top.AppendData(hash.GetHashAndReset());
                remaining -= length;
            }
        }
    }

    private static byte[] BuildV2Block(byte[] digest, X509Certificate2 certificate, RSA rsa)
    {
        byte[] signedData = Join([Lp(Lp(Join([UInt32(0x0103), Lp(digest)]))), Lp(Lp(certificate.RawData)), UInt32(0)]);
        byte[] signature = rsa.SignData(signedData, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        byte[] signer = Join([Lp(signedData), Lp(Lp(Join([UInt32(0x0103), Lp(signature)]))), Lp(rsa.ExportSubjectPublicKeyInfo())]);
        byte[] value = Lp(Lp(signer));
        using var result = new MemoryStream();
        using var writer = new BinaryWriter(result, Encoding.UTF8, leaveOpen: true);
        ulong size = checked((ulong)(36 + value.Length));
        writer.Write(size); writer.Write(checked((ulong)(4 + value.Length))); writer.Write(0x7109871au);
        writer.Write(value); writer.Write(size); writer.Write("APK Sig Block 42"u8);
        return result.ToArray();
    }

    private static byte[] Lp(byte[] bytes) => Join([UInt32(checked((uint)bytes.Length)), bytes]);
    private static byte[] UInt32(uint value) { byte[] bytes = new byte[4]; BinaryPrimitives.WriteUInt32LittleEndian(bytes, value); return bytes; }
    private static byte[] Join(IEnumerable<byte[]> parts) { using var stream = new MemoryStream(); foreach (byte[] part in parts) stream.Write(part); return stream.ToArray(); }
    private static void CheckZip32(long size) { if (size < 0 || size >= uint.MaxValue) throw new InvalidDataException("不支持需要 ZIP64 的 APK。"); }
}
