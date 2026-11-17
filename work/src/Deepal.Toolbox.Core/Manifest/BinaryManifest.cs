using System.Buffers.Binary;
using System.Text;

namespace Deepal.Toolbox.Core.Manifest;

public sealed record ManifestInfo(string PackageName, string VersionName, long VersionCode,
    int MinSdk, int TargetSdk, bool IsSplitApk, int ActivityCount, int ConfiguredActivityCount);

public sealed record ManifestPatchResult(byte[] Bytes, IReadOnlyList<string> Changes);

/// <summary>Reads and edits Android binary XML without rebuilding APK resources or changing package identity.</summary>
public static partial class BinaryManifest
{
    private const uint Missing = uint.MaxValue;
    private const string AndroidNs = "http://schemas.android.com/apk/res/android";
    private const string SplitMetadata = "META_DATA_MULTI_WINDOW_MODE";
    private const uint NameId = 0x01010003, ValueId = 0x01010024, ResizableId = 0x010104f6;

    public static ManifestInfo Read(byte[] bytes)
    {
        var doc = Document.Parse(bytes);
        return Describe(doc);
    }

    public static ManifestPatchResult EnableL06Split(byte[] bytes)
    {
        var doc = Document.Parse(bytes);
        var info = Describe(doc);
        if (info.IsSplitApk)
            throw Bad("这是拆分安装包（split APK），请使用包含完整程序的独立 APK。");
        if (info.ActivityCount == 0) throw Bad("安装包没有可配置的 Activity 页面。");
        var changes = new List<string>();
        var app = doc.Nodes.SingleOrDefault(x => x.Name == "application" && x.Parent?.Name == "manifest")
            ?? throw Bad("安装包清单缺少 application 节点。");
        var activities = doc.Nodes.Where(x => x.Name == "activity" && x.Parent == app).ToList();
        // An activity-alias inherits its target's ActivityInfo. Mutate real activities only.
        var needsChanges = !IsTrue(app.Attribute("resizeableActivity", AndroidNs)) || activities.Any(a =>
            !IsTrue(a.Attribute("resizeableActivity", AndroidNs)) ||
            !MetadataConfigured(a));
        if (!needsChanges) return new(bytes.ToArray(), Array.Empty<string>());

        var android = doc.FindString(AndroidNs);
        if (android < 0 || !doc.HasAndroidNamespace)
            throw Bad("清单缺少标准 Android 命名空间，无法安全修改。");
        var nameIndex = doc.ResourceString("name", NameId);
        var valueIndex = doc.ResourceString("value", ValueId);
        var resizeIndex = doc.ResourceString("resizeableActivity", ResizableId);
        var metadataTag = doc.String("meta-data");
        var metadataValue = doc.String(SplitMetadata);
        SetResizable(app, "application");
        foreach (var activity in activities)
        {
            var label = activity.Attribute("name", AndroidNs)?.Text ?? "（未命名 Activity）";
            SetResizable(activity, label);
            var metadata = activity.Children.Where(x => x.Name == "meta-data" &&
                x.Attribute("name", AndroidNs)?.Text == SplitMetadata).ToList();
            if (metadata.Count > 1) throw Bad($"页面 {label} 存在重复分屏配置，无法安全修改。");
            if (metadata.Count == 1)
            {
                if (MetadataConfigured(activity)) continue;
                if (metadata[0].Attribute("resource", AndroidNs) != null)
                    throw Bad($"页面 {label} 的分屏配置使用资源引用，无法安全替换。");
                metadata[0].SetAttribute((uint)android, valueIndex, 0x10, 1);
                changes.Add($"{label}：分屏兼容标记设为 1");
            }
            else
            {
                var addition = NewMetadata((uint)android, metadataTag, nameIndex, valueIndex, metadataValue,
                    activity.LineNumber);
                doc.InsertAfter(activity, addition);
                changes.Add($"{label}：添加分屏兼容标记");
            }
        }
        var result = doc.Serialize();
        var verified = Describe(Document.Parse(result));
        if (verified.PackageName != info.PackageName || verified.ActivityCount != info.ActivityCount ||
            verified.ConfiguredActivityCount != verified.ActivityCount)
            throw Bad("修改后的清单验证失败，已停止制作。");
        return new(result, changes.AsReadOnly());

        void SetResizable(Node node, string label)
        {
            if (IsTrue(node.Attribute("resizeableActivity", AndroidNs))) return;
            node.SetAttribute((uint)android, resizeIndex, 0x12, uint.MaxValue);
            changes.Add($"{label}：允许调整页面大小");
        }
    }

    private static ManifestInfo Describe(Document doc)
    {
        var root = doc.Nodes.FirstOrDefault(x => x.Name == "manifest" && x.Parent == null)
            ?? throw Bad("文件不是有效的 Android 安装包清单。");
        var packageName = root.Attribute("package")?.Text;
        if (string.IsNullOrWhiteSpace(packageName)) throw Bad("清单缺少应用包名。");
        var sdk = root.Children.FirstOrDefault(x => x.Name == "uses-sdk");
        var minSdk = Number(sdk?.Attribute("minSdkVersion", AndroidNs), 1);
        var targetSdk = Number(sdk?.Attribute("targetSdkVersion", AndroidNs), minSdk);
        var applications = root.Children.Where(x => x.Name == "application").ToList();
        if (applications.Count != 1) throw Bad("清单必须包含且仅包含一个 application 节点。");
        var app = applications[0];
        var activities = app?.Children.Where(x => x.Name == "activity").ToList() ?? [];
        var configured = activities.Count(x => MetadataConfigured(x) &&
            (IsTrue(x.Attribute("resizeableActivity", AndroidNs)) ||
             (x.Attribute("resizeableActivity", AndroidNs) == null && IsTrue(app?.Attribute("resizeableActivity", AndroidNs)))));
        var low = root.Attribute("versionCode", AndroidNs);
        var high = root.Attribute("versionCodeMajor", AndroidNs);
        var versionCode = (long)(low?.Data ?? 0) | ((long)(high?.Data ?? 0) << 32);
        var split = root.Attribute("split") != null || root.Attribute("configForSplit", AndroidNs) != null ||
            IsTrue(root.Attribute("isSplitRequired", AndroidNs)) ||
            !string.IsNullOrWhiteSpace(root.Attribute("requiredSplitTypes", AndroidNs)?.Text) ||
            root.Attribute("isFeatureSplit", AndroidNs) is { } feature && IsTrue(feature) ||
            root.Children.Any(x => x.Name == "uses-split") ||
            app?.Children.Any(x => x.Name == "meta-data" &&
                x.Attribute("name", AndroidNs)?.Text == "com.android.vending.splits.required" &&
                IsTrue(x.Attribute("value", AndroidNs))) == true;
        return new(packageName, root.Attribute("versionName", AndroidNs)?.Text ?? "未知",
            versionCode, minSdk, targetSdk, split, activities.Count, configured);
    }

    private static int Number(Attr? attribute, int fallback)
    {
        if (attribute == null) return fallback;
        if (attribute.Type is 0x10 or 0x11 && attribute.Data <= int.MaxValue) return (int)attribute.Data;
        if (int.TryParse(attribute.Text, out var number)) return number;
        // Preview/codename values are deliberately not guessed as numeric API versions.
        throw Bad($"清单中的 {attribute.Name} 不是可识别的数字版本。");
    }

    private static bool IsTrue(Attr? attr) => attr != null &&
        (attr.Type == 0x12 && attr.Data != 0 || attr.Text == "true");

    private static bool MetadataConfigured(Node node)
    {
        var entries = node.Children.Where(x => x.Name == "meta-data" &&
            x.Attribute("name", AndroidNs)?.Text == SplitMetadata).ToList();
        return entries.Count == 1 && entries[0].Attribute("value", AndroidNs) is
            { Type: 0x10 or 0x11, Data: 1 };
    }

    private static List<byte[]> NewMetadata(uint ns, uint tag, uint name, uint value, uint key, uint line)
    {
        var start = new byte[76];
        W16(start, 0, 0x0102); W16(start, 2, 16); W32(start, 4, (uint)start.Length);
        W32(start, 8, line); W32(start, 12, Missing); W32(start, 16, Missing); W32(start, 20, tag);
        W16(start, 24, 20); W16(start, 26, 20); W16(start, 28, 2);
        WriteAttr(start, 36, ns, name, 0x03, key);
        WriteAttr(start, 56, ns, value, 0x10, 1);
        var end = new byte[24];
        W16(end, 0, 0x0103); W16(end, 2, 16); W32(end, 4, 24);
        W32(end, 8, line); W32(end, 12, Missing); W32(end, 16, Missing); W32(end, 20, tag);
        return [start, end];
    }

    private static void WriteAttr(byte[] data, int at, uint ns, uint name, byte type, uint value)
    {
        W32(data, at, ns); W32(data, at + 4, name); W32(data, at + 8, Missing);
        W16(data, at + 12, 8); data[at + 14] = 0; data[at + 15] = type; W32(data, at + 16, value);
    }

    private sealed class Attr
    {
        public required string Name { get; init; }
        public string? Namespace { get; init; }
        public required string Text { get; init; }
        public byte Type { get; init; }
        public uint Data { get; init; }
        public uint ResourceId { get; init; }
        public int Offset { get; init; }
    }

    private sealed class Node
    {
        public required Document Document { get; init; }
        public required byte[] Chunk { get; set; }
        public byte[] EndChunk { get; set; } = [];
        public required string Name { get; init; }
        public Node? Parent { get; init; }
        public List<Node> Children { get; } = [];
        public List<Attr> Attributes { get; } = [];
        public uint LineNumber => U32(Chunk, 8);
        public Attr? Attribute(string name, string? ns = null) =>
            Attributes.FirstOrDefault(a => a.Name == name && a.Namespace == ns);

        public void ReadAttributes()
        {
            Attributes.Clear();
            var h = U16(Chunk, 2);
            var start = h + U16(Chunk, h + 8);
            var count = U16(Chunk, h + 12);
            for (var i = 0; i < count; i++)
            {
                var at = start + i * 20;
                if (U16(Chunk, at + 12) != 8 || Chunk[at + 14] != 0) throw Bad("清单属性值格式不受支持。");
                var ns = U32(Chunk, at); var raw = U32(Chunk, at + 8);
                var vt = Chunk[at + 15]; var data = U32(Chunk, at + 16);
                var rawText = raw != Missing ? Document.GetString(raw) : null;
                // Android resolves TYPE_STRING from the typed data, not its optional XML spelling.
                // Safety decisions about package/process/shared UID must use the same value.
                var text = vt == 3 ? Document.GetString(data) : rawText ??
                    (vt == 0x12 ? (data == 0 ? "false" : "true") : data.ToString(System.Globalization.CultureInfo.InvariantCulture));
                var attr = new Attr { Name = Document.GetString(U32(Chunk, at + 4)), Namespace = ns == Missing ? null : Document.GetString(ns), Text = text, Type = vt, Data = data, ResourceId = Document.ResourceId(U32(Chunk, at + 4)), Offset = at };
                if (Attributes.Any(a => a.Name == attr.Name && a.Namespace == attr.Namespace))
                    throw Bad("清单包含重复属性，无法安全处理。");
                Attributes.Add(attr);
            }
        }

        public void SetAttribute(uint ns, uint name, byte type, uint value)
        {
            var textName = Document.Strings[(int)name];
            var attr = Attribute(textName, ns == Missing ? null : Document.Strings[(int)ns]);
            if (attr != null)
            {
                WriteAttr(Chunk, attr.Offset, ns, name, type, value);
                ReadAttributes();
                return;
            }
            var h = U16(Chunk, 2);
            var start = h + U16(Chunk, h + 8);
            var count = U16(Chunk, h + 12);
            var insertIndex = count;
            for (var i = 0; i < count; i++)
            {
                var currentName = U32(Chunk, start + i * 20 + 4);
                if (Document.ResourceId(currentName) > Document.ResourceId(name)) { insertIndex = (ushort)i; break; }
            }
            var at = start + insertIndex * 20;
            var changed = new byte[Chunk.Length + 20];
            Chunk.AsSpan(0, at).CopyTo(changed);
            Chunk.AsSpan(at).CopyTo(changed.AsSpan(at + 20));
            WriteAttr(changed, at, ns, name, type, value);
            W32(changed, 4, (uint)changed.Length); W16(changed, h + 12, checked((ushort)(count + 1)));
            foreach (var field in new[] { h + 14, h + 16, h + 18 })
            {
                var index = U16(changed, field);
                if (index > insertIndex) W16(changed, field, (ushort)(index + 1));
            }
            Document.ReplaceChunk(Chunk, changed);
            Chunk = changed;
            ReadAttributes();
        }
    }

    private sealed class Document
    {
        public List<byte[]> Chunks { get; } = [];
        public List<string> Strings { get; } = [];
        public List<uint> ResourceIds { get; } = [];
        public List<Node> Nodes { get; } = [];
        public bool HasAndroidNamespace { get; private set; }
        private byte[] Header = [];
        private byte[] Pool = [];
        private byte[]? Map;
        private int OriginalStringCount;

        public int FindString(string text) => Strings.IndexOf(text);
        public uint String(string text)
        {
            var index = FindString(text);
            if (index >= 0) return (uint)index;
            Strings.Add(text); return (uint)(Strings.Count - 1);
        }
        public uint ResourceId(uint index) => index < ResourceIds.Count ? ResourceIds[(int)index] : 0;
        public uint ResourceString(string text, uint id)
        {
            for (var i = 0; i < Strings.Count; i++)
                if (Strings[i] == text && ResourceId((uint)i) == id) return (uint)i;
            // Duplicate string values are legal: existing unrelated indices must keep their meaning.
            var index = Strings.Count;
            Strings.Add(text);
            while (ResourceIds.Count <= index) ResourceIds.Add(0);
            ResourceIds[index] = id;
            return (uint)index;
        }
        public void ReplaceChunk(byte[] before, byte[] after) => Chunks[Chunks.IndexOf(before)] = after;
        public void InsertAfter(Node parent, List<byte[]> addition) => Chunks.InsertRange(Chunks.IndexOf(parent.Chunk) + 1, addition);

        public static Document Parse(byte[] bytes)
        {
            try { return ParseChecked(bytes); }
            catch (InvalidDataException) { throw; }
            catch (Exception e) when (e is ArgumentException or IndexOutOfRangeException or OverflowException or DecoderFallbackException)
            { throw Bad("Android 清单数据损坏或格式不受支持。", e); }
        }

        private static Document ParseChecked(byte[] bytes)
        {
            if (bytes == null || bytes.Length < 8 || bytes.Length > 32 * 1024 * 1024 || U16(bytes, 0) != 3)
                throw Bad("仅支持标准 Android 二进制清单；不支持文本 XML、AAB 或损坏文件。");
            var hs = U16(bytes, 2);
            if (hs < 8 || hs > bytes.Length || U32(bytes, 4) != bytes.Length)
                throw Bad("Android 清单文件长度不正确。");
            var doc = new Document { Header = bytes[..hs] };
            var stack = new Stack<Node>();
            for (var off = (int)hs; off < bytes.Length;)
            {
                Require(bytes, off, 8);
                var type = U16(bytes, off); var ch = U16(bytes, off + 2);
                var size = checked((int)U32(bytes, off + 4));
                if (size < 8 || ch < 8 || ch > size) throw Bad("Android 清单包含无效数据块。");
                Require(bytes, off, size);
                var chunk = bytes.AsSpan(off, size).ToArray();
                doc.Chunks.Add(chunk);
                switch (type)
                {
                    case 1:
                        if (doc.Pool.Length > 0 || doc.Nodes.Count > 0) throw Bad("清单包含重复或位置异常的字符串池。");
                        doc.Pool = chunk;
                        doc.ReadPool();
                        break;
                    case 0x0180:
                        if (doc.Map != null || ch != 8 || (size - ch) % 4 != 0 || doc.Nodes.Count > 0)
                            throw Bad("清单资源映射格式不受支持。");
                        doc.Map = chunk;
                        for (var at = ch; at < size; at += 4) doc.ResourceIds.Add(U32(chunk, at));
                        break;
                    case 0x0100:
                        if (ch < 16 || size < ch + 8) throw Bad("清单命名空间格式损坏。");
                        if (doc.GetString(U32(chunk, ch + 4)) == AndroidNs) doc.HasAndroidNamespace = true;
                        break;
                    case 0x0102:
                        if (ch < 16 || size < ch + 20 || doc.Pool.Length == 0)
                            throw Bad("清单节点格式损坏。");
                        var attrStart = ch + U16(chunk, ch + 8);
                        var attrSize = U16(chunk, ch + 10); var attrCount = U16(chunk, ch + 12);
                        if (attrSize != 20 || attrStart < ch + 20) throw Bad("清单属性编码格式不受支持。");
                        Require(chunk, attrStart, checked(attrCount * attrSize));
                        var node = new Node { Document = doc, Chunk = chunk, Name = doc.GetString(U32(chunk, ch + 4)), Parent = stack.TryPeek(out var p) ? p : null };
                        node.Parent?.Children.Add(node);
                        node.ReadAttributes();
                        doc.Nodes.Add(node); stack.Push(node);
                        break;
                    case 0x0103:
                        if (ch < 16 || size < ch + 8 || !stack.TryPop(out var opening) ||
                            opening.Name != doc.GetString(U32(chunk, ch + 4))) throw Bad("清单节点没有正确闭合。");
                        opening.EndChunk = chunk;
                        break;
                }
                off += size;
            }
            if (stack.Count != 0 || doc.Pool.Length == 0 || doc.Nodes.Count == 0 || doc.ResourceIds.Count > doc.Strings.Count)
                throw Bad("Android 清单结构不完整。");
            if (doc.Nodes.Count(x => x.Parent == null) != 1) throw Bad("Android 清单根节点数量异常。");
            return doc;
        }

        public string GetString(uint index) => index < Strings.Count ? Strings[(int)index] : throw Bad("清单字符串引用超出范围。");
        private void ReadPool()
        {
            var hs = U16(Pool, 2);
            if (hs < 28) throw Bad("清单字符串池格式不受支持。");
            var count = checked((int)U32(Pool, 8)); var styles = checked((int)U32(Pool, 12));
            var start = checked((int)U32(Pool, 20)); var styleStart = checked((int)U32(Pool, 24));
            if (count > 1_000_000 || styles > count || start < hs + ((long)count + styles) * 4 || start > Pool.Length ||
                styleStart != 0 && (styleStart < start || styleStart > Pool.Length)) throw Bad("清单字符串池长度异常。");
            Require(Pool, hs, checked((count + styles) * 4));
            var utf8 = (U32(Pool, 16) & 0x100) != 0;
            var limit = styleStart == 0 ? Pool.Length : styleStart;
            for (var i = 0; i < count; i++)
            {
                var at = checked(start + (int)U32(Pool, hs + i * 4));
                var length = ReadLength(Pool, ref at, utf8);
                if (utf8) length = ReadLength(Pool, ref at, true);
                var byteLength = checked(length * (utf8 ? 1 : 2));
                if (at < start || byteLength < 0 || at > limit - byteLength - (utf8 ? 1 : 2)) throw Bad("清单字符串数据不完整。");
                Encoding encoding = utf8 ? new UTF8Encoding(false, true) : new UnicodeEncoding(false, false, true);
                Strings.Add(encoding.GetString(Pool, at, byteLength));
            }
            OriginalStringCount = count;
        }

        public byte[] Serialize()
        {
            if (Strings.Count != OriginalStringCount) ReplaceChunk(Pool, BuildPool());
            var map = new byte[8 + ResourceIds.Count * 4];
            W16(map, 0, 0x0180); W16(map, 2, 8); W32(map, 4, (uint)map.Length);
            for (var i = 0; i < ResourceIds.Count; i++) W32(map, 8 + i * 4, ResourceIds[i]);
            if (Map != null) ReplaceChunk(Map, map);
            else Chunks.Insert(Chunks.FindIndex(x => U16(x, 0) == 1) + 1, map);
            var length = checked(Header.Length + Chunks.Sum(x => x.Length));
            var result = new byte[length]; Header.CopyTo(result, 0); W32(result, 4, (uint)length);
            var off = Header.Length;
            foreach (var chunk in Chunks) { chunk.CopyTo(result, off); off += chunk.Length; }
            return result;
        }

        private byte[] BuildPool()
        {
            var hs = U16(Pool, 2); var styles = (int)U32(Pool, 12);
            var oldStart = (int)U32(Pool, 20); var oldStyles = (int)U32(Pool, 24);
            var oldEnd = oldStyles == 0 ? Pool.Length : oldStyles;
            var utf8 = (U32(Pool, 16) & 0x100) != 0;
            using var data = new MemoryStream();
            data.Write(Pool.AsSpan(oldStart, oldEnd - oldStart));
            var offsets = new List<uint>();
            for (var i = 0; i < OriginalStringCount; i++) offsets.Add(U32(Pool, hs + i * 4));
            for (var i = OriginalStringCount; i < Strings.Count; i++)
            {
                offsets.Add((uint)data.Length);
                if (utf8)
                {
                    var encoded = Encoding.UTF8.GetBytes(Strings[i]);
                    WriteLength(data, Strings[i].Length, true); WriteLength(data, encoded.Length, true);
                    data.Write(encoded); data.WriteByte(0);
                }
                else
                {
                    WriteLength(data, Strings[i].Length, false); data.Write(Encoding.Unicode.GetBytes(Strings[i])); data.WriteByte(0); data.WriteByte(0);
                }
            }
            while (data.Length % 4 != 0) data.WriteByte(0);
            var newStart = hs + (Strings.Count + styles) * 4;
            var newStyles = oldStyles == 0 ? 0 : newStart + (int)data.Length;
            var styleBytes = oldStyles == 0 ? [] : Pool[oldStyles..];
            var result = new byte[newStart + data.Length + styleBytes.Length];
            Pool.AsSpan(0, hs).CopyTo(result);
            W32(result, 4, (uint)result.Length); W32(result, 8, (uint)Strings.Count);
            W32(result, 16, U32(Pool, 16) & ~1u); W32(result, 20, (uint)newStart); W32(result, 24, (uint)newStyles);
            for (var i = 0; i < offsets.Count; i++) W32(result, hs + i * 4, offsets[i]);
            Pool.AsSpan(hs + OriginalStringCount * 4, styles * 4).CopyTo(result.AsSpan(hs + Strings.Count * 4));
            data.ToArray().CopyTo(result, newStart);
            if (newStyles != 0) styleBytes.CopyTo(result, newStyles);
            return result;
        }
    }

    private static int ReadLength(byte[] data, ref int at, bool utf8)
    {
        if (utf8)
        {
            Require(data, at, 1); var first = data[at++];
            if ((first & 0x80) == 0) return first;
            Require(data, at, 1); return ((first & 0x7f) << 8) | data[at++];
        }
        Require(data, at, 2); var value = U16(data, at); at += 2;
        if ((value & 0x8000) == 0) return value;
        Require(data, at, 2); var next = U16(data, at); at += 2;
        return checked(((value & 0x7fff) << 16) | next);
    }

    private static void WriteLength(Stream stream, int length, bool utf8)
    {
        if (utf8)
        {
            if (length > 0x7fff) throw Bad("清单字符串过长，无法安全修改。");
            if (length > 0x7f) stream.WriteByte((byte)((length >> 8) | 0x80));
            stream.WriteByte((byte)length);
        }
        else
        {
            if (length > 0x7fff) { stream.WriteByte((byte)(length >> 16)); stream.WriteByte((byte)((length >> 24) | 0x80)); }
            stream.WriteByte((byte)length); stream.WriteByte((byte)(length >> 8));
        }
    }

    private static void Require(byte[] bytes, int offset, int length)
    {
        if (offset < 0 || length < 0 || offset > bytes.Length - length) throw Bad("Android 清单数据不完整。");
    }
    private static ushort U16(byte[] b, int at) { Require(b, at, 2); return BinaryPrimitives.ReadUInt16LittleEndian(b.AsSpan(at, 2)); }
    private static uint U32(byte[] b, int at) { Require(b, at, 4); return BinaryPrimitives.ReadUInt32LittleEndian(b.AsSpan(at, 4)); }
    private static void W16(byte[] b, int at, ushort n) => BinaryPrimitives.WriteUInt16LittleEndian(b.AsSpan(at, 2), n);
    private static void W32(byte[] b, int at, uint n) => BinaryPrimitives.WriteUInt32LittleEndian(b.AsSpan(at, 4), n);
    private static InvalidDataException Bad(string message, Exception? inner = null) => new(message, inner);
}
