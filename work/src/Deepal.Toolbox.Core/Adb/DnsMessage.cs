using System.Buffers.Binary;
using System.Net;
using System.Text;

namespace Deepal.Toolbox.Core.Adb;

internal readonly record struct DnsQuestion(string Name, ushort Type);
internal sealed record DnsRecord(string Name, ushort Type, uint Ttl, bool CacheFlush,
    string? Target = null, ushort Port = 0, IPAddress? Address = null);
internal sealed record DnsPacket(bool IsResponse, IReadOnlyList<DnsQuestion> Questions, IReadOnlyList<DnsRecord> Records);

internal static class DnsMessage
{
    private static readonly UTF8Encoding Utf8 = new(false, true);

    internal static bool TryParse(ReadOnlySpan<byte> data, out DnsPacket? packet)
    {
        packet = null;
        if (data.Length is < 12 or > 65535) return false;
        var flags = BinaryPrimitives.ReadUInt16BigEndian(data[2..]);
        if ((flags & 0x780F) != 0) return false; // Only normal queries and successful responses.
        var questionCount = BinaryPrimitives.ReadUInt16BigEndian(data[4..]);
        var recordCount = (int)BinaryPrimitives.ReadUInt16BigEndian(data[6..])
            + BinaryPrimitives.ReadUInt16BigEndian(data[8..]) + BinaryPrimitives.ReadUInt16BigEndian(data[10..]);
        if (questionCount > 128 || recordCount > 1024) return false;
        var questions = new List<DnsQuestion>();
        var records = new List<DnsRecord>();
        var offset = 12;
        for (var i = 0; i < questionCount; i++)
        {
            if (!TryReadName(data, ref offset, data.Length, out var name) || offset > data.Length - 4) return false;
            var type = BinaryPrimitives.ReadUInt16BigEndian(data[offset..]);
            var recordClass = BinaryPrimitives.ReadUInt16BigEndian(data[(offset + 2)..]);
            offset += 4;
            if ((recordClass & 0x7FFF) == 1) questions.Add(new(name, type));
        }
        for (var i = 0; i < recordCount; i++)
        {
            if (!TryReadName(data, ref offset, data.Length, out var name) || offset > data.Length - 10) return false;
            var type = BinaryPrimitives.ReadUInt16BigEndian(data[offset..]);
            var recordClass = BinaryPrimitives.ReadUInt16BigEndian(data[(offset + 2)..]);
            var ttl = BinaryPrimitives.ReadUInt32BigEndian(data[(offset + 4)..]);
            var length = BinaryPrimitives.ReadUInt16BigEndian(data[(offset + 8)..]);
            offset += 10;
            if (length > data.Length - offset) return false;
            var end = offset + length;
            if ((recordClass & 0x7FFF) == 1)
            {
                var flush = (recordClass & 0x8000) != 0;
                switch (type)
                {
                    case 1:
                    case 28:
                        if (length != (type == 1 ? 4 : 16)) return false;
                        records.Add(new(name, type, ttl, flush, Address: new IPAddress(data.Slice(offset, length))));
                        break;
                    case 12:
                        var ptrOffset = offset;
                        if (!TryReadName(data, ref ptrOffset, end, out var target) || ptrOffset != end) return false;
                        records.Add(new(name, type, ttl, flush, Target: target));
                        break;
                    case 33:
                        if (length < 7) return false;
                        var port = BinaryPrimitives.ReadUInt16BigEndian(data[(offset + 4)..]);
                        var srvOffset = offset + 6;
                        if (!TryReadName(data, ref srvOffset, end, out var host) || srvOffset != end) return false;
                        records.Add(new(name, type, ttl, flush, Target: host, Port: port));
                        break;
                }
            }
            offset = end;
        }
        packet = new((flags & 0x8000) != 0, questions, records);
        return true;
    }

    private static bool TryReadName(ReadOnlySpan<byte> data, ref int offset, int encodedEnd, out string name)
    {
        name = "";
        var cursor = offset;
        var jumped = false;
        var encodedLength = 1;
        var labels = new List<string>();
        var visited = new HashSet<int>();
        // A legal name is at most 255 wire bytes; an independent step bound also limits pointer chains.
        for (var step = 0; step < 128; step++)
        {
            var limit = jumped ? data.Length : encodedEnd;
            if (cursor < 12 || cursor >= limit || !visited.Add(cursor)) return false;
            var size = data[cursor++];
            if ((size & 0xC0) == 0xC0)
            {
                if (cursor >= limit) return false;
                var target = ((size & 0x3F) << 8) | data[cursor++];
                if (!jumped) offset = cursor;
                jumped = true;
                cursor = target;
                continue;
            }
            if ((size & 0xC0) != 0 || size > 63) return false;
            if (size == 0)
            {
                if (!jumped) offset = cursor;
                name = string.Join('.', labels);
                return true;
            }
            encodedLength += size + 1;
            if (encodedLength > 255 || size > limit - cursor) return false;
            try
            {
                // Escape label separators so a literal dot in an instance name cannot change its DNS identity.
                labels.Add(Utf8.GetString(data.Slice(cursor, size)).Replace("\\", "\\\\").Replace(".", "\\."));
            }
            catch (DecoderFallbackException) { return false; }
            cursor += size;
        }
        return false;
    }

    internal static byte[] CreateQuery(IReadOnlyList<DnsQuestion> questions)
    {
        if (questions.Count is < 1 or > 128) throw new ArgumentException("DNS查询数量超出范围。", nameof(questions));
        using var stream = new MemoryStream();
        Span<byte> header = stackalloc byte[12];
        header.Clear();
        BinaryPrimitives.WriteUInt16BigEndian(header[4..], (ushort)questions.Count);
        stream.Write(header);
        Span<byte> tail = stackalloc byte[4];
        foreach (var question in questions)
        {
            WriteName(stream, question.Name);
            BinaryPrimitives.WriteUInt16BigEndian(tail, question.Type);
            BinaryPrimitives.WriteUInt16BigEndian(tail[2..], 1);
            stream.Write(tail);
        }
        return stream.ToArray();
    }

    private static void WriteName(Stream stream, string name)
    {
        var label = new StringBuilder();
        var wireLength = 1;
        for (var i = 0; i <= name.Length; i++)
        {
            if (i < name.Length && name[i] == '\\')
            {
                if (++i >= name.Length) throw new ArgumentException("DNS名称中的转义不完整。", nameof(name));
                label.Append(name[i]);
            }
            else if (i < name.Length && name[i] != '.') label.Append(name[i]);
            else
            {
                if (label.Length == 0)
                {
                    if (i == name.Length) break;
                    throw new ArgumentException("DNS名称包含空标签。", nameof(name));
                }
                var bytes = Utf8.GetBytes(label.ToString());
                wireLength += bytes.Length + 1;
                if (bytes.Length > 63 || wireLength > 255) throw new ArgumentException("DNS名称过长。", nameof(name));
                stream.WriteByte((byte)bytes.Length);
                stream.Write(bytes);
                label.Clear();
            }
        }
        stream.WriteByte(0);
    }
}
