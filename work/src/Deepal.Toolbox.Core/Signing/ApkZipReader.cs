using System.Buffers.Binary;
using System.Text;

namespace Deepal.Toolbox.Core.Signing;

internal sealed record ApkZipArchive(List<ApkZipEntry> Entries, byte[] Comment);

internal sealed record ApkZipEntry(string Name, byte[] NameBytes, ushort Flags, ushort Method,
    ushort VersionNeeded, uint DosTimeDate, uint Crc32, uint CompressedSize, uint UncompressedSize,
    long DataOffset, byte[] LocalExtra, byte[] CentralRecord)
{
    internal static ApkZipEntry Create(string name)
    {
        byte[] nameBytes = Encoding.UTF8.GetBytes(name), record = new byte[46 + nameBytes.Length];
        BinaryPrimitives.WriteUInt32LittleEndian(record, 0x02014b50);
        BinaryPrimitives.WriteUInt16LittleEndian(record.AsSpan(4), 20);
        BinaryPrimitives.WriteUInt16LittleEndian(record.AsSpan(6), 20);
        BinaryPrimitives.WriteUInt16LittleEndian(record.AsSpan(28), checked((ushort)nameBytes.Length));
        nameBytes.CopyTo(record, 46);
        return new(name, nameBytes, 0x0800, 0, 20, 0, 0, 0, 0, 0, [], record);
    }
}

internal static class ApkZipReader
{
    private static readonly UTF8Encoding StrictUtf8 = new(false, true);
    internal static ApkZipArchive Read(Stream stream)
    {
        if (stream.Length < 22 || stream.Length >= uint.MaxValue)
            throw new InvalidDataException("APK 不是有效的普通 ZIP 文件。");
        int tailLength = (int)Math.Min(stream.Length, 22 + ushort.MaxValue);
        byte[] tail = new byte[tailLength]; stream.Position = stream.Length - tailLength; stream.ReadExactly(tail);
        int eocdIndex = -1;
        for (int i = tail.Length - 22; i >= 0; i--)
            if (U32(tail, i) == 0x06054b50 && i + 22 + U16(tail, i + 20) == tail.Length) { eocdIndex = i; break; }
        if (eocdIndex < 0) throw new InvalidDataException("APK 缺少完整的 ZIP 结束目录。");
        long eocdOffset = stream.Length - tailLength + eocdIndex;
        ushort disk = U16(tail, eocdIndex + 4), cdDisk = U16(tail, eocdIndex + 6);
        ushort diskCount = U16(tail, eocdIndex + 8), count = U16(tail, eocdIndex + 10);
        uint cdSize = U32(tail, eocdIndex + 12), cdOffset = U32(tail, eocdIndex + 16);
        if (disk != 0 || cdDisk != 0 || diskCount != count) throw new InvalidDataException("不支持分卷 ZIP APK。");
        if (count == ushort.MaxValue || cdSize == uint.MaxValue || cdOffset == uint.MaxValue)
            throw new InvalidDataException("不支持 ZIP64 APK。");
        if ((long)cdOffset + cdSize != eocdOffset || cdSize > 67108864)
            throw new InvalidDataException("APK 的中央目录位置或大小无效。");
        long contentEnd = FindContentEnd(stream, cdOffset);
        byte[] central = new byte[cdSize]; stream.Position = cdOffset; stream.ReadExactly(central);
        var entries = new List<ApkZipEntry>(count);
        var names = new HashSet<string>(StringComparer.Ordinal);
        var ranges = new List<(long Start, long End)>();
        int at = 0;
        for (int i = 0; i < count; i++)
        {
            if (at > central.Length - 46 || U32(central, at) != 0x02014b50) throw new InvalidDataException("APK 中央目录损坏。");
            int nameLength = U16(central, at + 28), extraLength = U16(central, at + 30), commentLength = U16(central, at + 32);
            int recordLength = 46 + nameLength + extraLength + commentLength;
            if (recordLength > central.Length - at) throw new InvalidDataException("APK 中央目录字段越界。");
            byte[] record = central.AsSpan(at, recordLength).ToArray();
            byte[] nameBytes = record.AsSpan(46, nameLength).ToArray();
            string name;
            try { name = StrictUtf8.GetString(nameBytes); }
            catch (DecoderFallbackException e) { throw new InvalidDataException("APK 文件名不是有效的 UTF-8。", e); }
            ValidateName(name);
            if (!names.Add(name)) throw new InvalidDataException($"APK 包含重复文件：{name}");
            // APPNOTE maps the specification version to the low byte. Some APK
            // packagers also populate the high byte (e.g. 0x0314 still means 2.0).
            ushort flags = U16(record, 8), method = U16(record, 10), version = (ushort)(U16(record, 6) & 0xff);
            uint crc = U32(record, 16), compressed = U32(record, 20), uncompressed = U32(record, 24), localOffset = U32(record, 42);
            if ((flags & ~0x080e) != 0) throw new InvalidDataException("不支持加密或特殊标记的 APK 成员。");
            if (method != 0 && method != 8) throw new InvalidDataException("APK 包含不支持的压缩方法。");
            if (compressed == uint.MaxValue || uncompressed == uint.MaxValue || localOffset == uint.MaxValue || U16(record, 34) != 0)
                throw new InvalidDataException("不支持 ZIP64 或分卷 APK。");
            if (version > 20) throw new InvalidDataException("APK 使用了不支持的 ZIP 扩展版本。");
            ValidateExtra(record.AsSpan(46 + nameLength, extraLength));
            if ((long)localOffset + 30 > contentEnd) throw new InvalidDataException("APK 的本地文件头越界。");
            byte[] local = new byte[30]; stream.Position = localOffset; stream.ReadExactly(local);
            if (U32(local, 0) != 0x04034b50 || U16(local, 6) != flags || U16(local, 8) != method)
                throw new InvalidDataException("APK 的本地文件头与中央目录不一致。");
            if (U32(local, 18) == uint.MaxValue || U32(local, 22) == uint.MaxValue)
                throw new InvalidDataException("不支持 ZIP64 APK。");
            int localNameLength = U16(local, 26), localExtraLength = U16(local, 28);
            long dataOffset = (long)localOffset + 30 + localNameLength + localExtraLength;
            if (dataOffset + compressed > contentEnd) throw new InvalidDataException("APK 的成员数据越界。");
            byte[] localName = new byte[localNameLength], localExtra = new byte[localExtraLength];
            stream.ReadExactly(localName); stream.ReadExactly(localExtra);
            if (!localName.AsSpan().SequenceEqual(nameBytes)) throw new InvalidDataException("APK 的两处文件名不一致。");
            ValidateExtra(localExtra);
            if ((flags & 8) == 0 && (U32(local, 14) != crc || U32(local, 18) != compressed || U32(local, 22) != uncompressed))
                throw new InvalidDataException("APK 的两处成员大小或 CRC 不一致。");
            if (method == 0 && compressed != uncompressed) throw new InvalidDataException("未压缩成员的大小不一致。");
            long rangeEnd = dataOffset + compressed;
            if ((flags & 8) != 0)
            {
                if (rangeEnd + 12 > contentEnd) throw new InvalidDataException("APK 的数据描述符越界。");
                stream.Position = rangeEnd;
                byte[] descriptor = new byte[12]; stream.ReadExactly(descriptor);
                bool valid = U32(descriptor, 0) == crc && U32(descriptor, 4) == compressed && U32(descriptor, 8) == uncompressed;
                if (!valid && U32(descriptor, 0) == 0x08074b50 && rangeEnd + 16 <= contentEnd)
                {
                    byte[] last = new byte[4]; stream.ReadExactly(last);
                    valid = U32(descriptor, 4) == crc && U32(descriptor, 8) == compressed && U32(last, 0) == uncompressed;
                    rangeEnd += 4;
                }
                if (!valid) throw new InvalidDataException("APK 的数据描述符与目录不一致。");
                rangeEnd += 12;
            }
            ranges.Add((localOffset, rangeEnd));
            entries.Add(new(name, nameBytes, flags, method, version, U32(record, 12), crc, compressed, uncompressed, dataOffset, localExtra, record));
            at += recordLength;
        }
        if (at != central.Length) throw new InvalidDataException("APK 中央目录含有未识别数据。");
        var ordered = ranges.OrderBy(r => r.Start).ToArray();
        for (int i = 1; i < ordered.Length; i++)
            if (ordered[i].Start < ordered[i - 1].End) throw new InvalidDataException("APK 的成员数据相互重叠。");
        return new(entries, tail.AsSpan(eocdIndex + 22).ToArray());
    }

    private static long FindContentEnd(Stream stream, uint centralOffset)
    {
        if (centralOffset < 24) return centralOffset;
        byte[] footer = new byte[24]; stream.Position = centralOffset - 24; stream.ReadExactly(footer);
        if (!footer.AsSpan(8).SequenceEqual("APK Sig Block 42"u8)) return centralOffset;
        ulong size = BinaryPrimitives.ReadUInt64LittleEndian(footer);
        if (size < 24 || size > centralOffset - 8) throw new InvalidDataException("旧 APK 签名块长度无效。");
        long start = centralOffset - (long)size - 8;
        byte[] header = new byte[8]; stream.Position = start; stream.ReadExactly(header);
        if (BinaryPrimitives.ReadUInt64LittleEndian(header) != size) throw new InvalidDataException("旧 APK 签名块的两处长度不一致。");
        return start;
    }

    internal static void ValidateName(string name)
    {
        if (string.IsNullOrEmpty(name) || name.StartsWith('/') || name.Contains('\\') || name.Contains(':')
            || name.Any(c => c < ' ') || name.Split('/').Any(s => s is "." or "..")
            || name.TrimEnd('/').Split('/').Any(s => s.Length == 0))
            throw new InvalidDataException("APK 含有不安全的成员路径。");
    }

    internal static byte[] WithoutAlignment(byte[] fields)
    {
        using var output = new MemoryStream(); int at = 0;
        while (at < fields.Length)
        {
            // Older Android zipalign emits raw zero padding rather than a TLV field.
            if (fields.AsSpan(at).IndexOfAnyExcept((byte)0) < 0) break;
            int length = U16(fields, at + 2) + 4;
            if (U16(fields, at) != 0xd935) output.Write(fields, at, length);
            at += length;
        }
        return output.ToArray();
    }

    private static void ValidateExtra(ReadOnlySpan<byte> extra)
    {
        int at = 0;
        while (at < extra.Length)
        {
            if (extra[at..].IndexOfAnyExcept((byte)0) < 0) break;
            if (extra.Length - at < 4) throw new InvalidDataException("ZIP 额外字段不完整。");
            ushort type = BinaryPrimitives.ReadUInt16LittleEndian(extra[at..]);
            int length = BinaryPrimitives.ReadUInt16LittleEndian(extra[(at + 2)..]);
            if (length > extra.Length - at - 4) throw new InvalidDataException("ZIP 额外字段越界。");
            if (type == 1) throw new InvalidDataException("不支持 ZIP64 APK。");
            at += length + 4;
        }
    }

    private static ushort U16(byte[] bytes, int offset) => BinaryPrimitives.ReadUInt16LittleEndian(bytes.AsSpan(offset));
    private static uint U32(byte[] bytes, int offset) => BinaryPrimitives.ReadUInt32LittleEndian(bytes.AsSpan(offset));
}

internal static class ZipCrc32
{
    private static readonly uint[] Table = BuildTable();
    private static uint[] BuildTable()
    {
        var table = new uint[256];
        for (uint i = 0; i < 256; i++)
        {
            uint value = i;
            for (int bit = 0; bit < 8; bit++) value = (value >> 1) ^ ((value & 1) != 0 ? 0xedb88320u : 0);
            table[i] = value;
        }
        return table;
    }
    internal static uint Update(uint crc, ReadOnlySpan<byte> bytes)
    {
        foreach (byte value in bytes) crc = Table[(crc ^ value) & 255] ^ (crc >> 8);
        return crc;
    }
}
