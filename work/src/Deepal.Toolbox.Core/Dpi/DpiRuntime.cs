using System.Buffers.Binary;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using Deepal.Toolbox.Core.Manifest;
using Deepal.Toolbox.Core.Signing;

namespace Deepal.Toolbox.Core.Dpi;

internal sealed record DpiPayloadPlan(string DexPath, IReadOnlyList<ApkPayloadChange> Payloads);

/// <summary>Plans a separate, owned runtime DEX without rewriting the original application's code.</summary>
internal static class DpiRuntime
{
    private const int MaximumDexSize = 256 * 1024 * 1024;
    private static readonly Lazy<(byte[] Bytes, byte[] Hash)> Runtime = new(LoadRuntime);
    private static readonly byte[] ReservedDescriptorPrefix = "Ldev/deepal/apk/dpi/"u8.ToArray();
    // Exact previously shipped payloads; other versions or modified code remain untrusted.
    private static readonly byte[] Released030Hash = Convert.FromHexString(
        "0e285b44858b39d475a4ac49e1c38be3fb8601007a388568ae85c09ed2c6b2fe");
    private static readonly byte[] Released031Hash = Convert.FromHexString(
        "57a5634e862ce62282ea08f66aa56484a15eb4448496f6b14eacaf977065e48c");
    private static readonly byte[] Released032Hash = Convert.FromHexString(
        "68bc6adfa40fcbc0fc1c4b37f44e7b961d122d7c697d4d1ab57fd69c284201f1");

    internal static DpiPayloadPlan Prepare(ZipArchive zip, byte[] manifest, CancellationToken ct)
    {
        var state = BinaryManifest.ReadDpiState(manifest);
        var entries = new SortedDictionary<int, ZipArchiveEntry>();
        foreach (var entry in zip.Entries)
        {
            ct.ThrowIfCancellationRequested();
            if (KnownPackerPayload(entry.FullName))
                throw new InvalidDataException("检测到已知加固壳文件，无法保证 DPI 组件安全启动，请使用未加固 APK。");
            if (entry.FullName.Contains('/') || !entry.FullName.StartsWith("classes", StringComparison.OrdinalIgnoreCase) ||
                !entry.FullName.EndsWith(".dex", StringComparison.OrdinalIgnoreCase)) continue;
            int index = DexIndex(entry.FullName);
            if (index == 0 || !entries.TryAdd(index, entry))
                throw new InvalidDataException("APK 的 DEX 文件名不是标准、唯一的 classes.dex / classes2.dex 顺序。");
        }
        int expected = 1;
        foreach (var index in entries.Keys)
            if (index != expected++) throw new InvalidDataException("APK 的 DEX 编号不连续，无法安全加入独立 DPI 组件。");
        var runtime = Runtime.Value;
        bool ownedRuntimeFound = false;
        bool upgradeRuntime = false;
        foreach (var entry in entries.Values)
        {
            byte[] bytes = ReadDex(entry, ct);
            if (entry.FullName == state.RuntimeDex)
            {
                byte[] hash = SHA256.HashData(bytes);
                if (!CryptographicOperations.FixedTimeEquals(hash, runtime.Hash))
                {
                    if (CryptographicOperations.FixedTimeEquals(hash, Released030Hash) ||
                        CryptographicOperations.FixedTimeEquals(hash, Released031Hash) ||
                        CryptographicOperations.FixedTimeEquals(hash, Released032Hash)) upgradeRuntime = true;
                    else
                        throw new InvalidDataException("已有 DPI 组件的 DEX 内容不属于当前已知版本，不能覆盖未知或被修改的组件。");
                }
                ownedRuntimeFound = true;
            }
            else if (HasReservedClass(bytes, ct))
                throw new InvalidDataException("原应用 DEX 已占用 DPI 组件命名空间，无法安全加入组件。");
        }
        if (state.RuntimeDex != null)
        {
            if (DexIndex(state.RuntimeDex) == 0 || !ownedRuntimeFound)
                throw new InvalidDataException("DPI 组件标记指向不存在或不规范的 DEX 文件。");
            return new(state.RuntimeDex, upgradeRuntime
                ? new[] { new ApkPayloadChange(state.RuntimeDex, runtime.Bytes, ReplaceExisting: true) }
                : Array.Empty<ApkPayloadChange>());
        }
        string path = entries.Count == 0 ? "classes.dex" : "classes" + (entries.Count + 1) + ".dex";
        return new(path, new[] { new ApkPayloadChange(path, runtime.Bytes, ReplaceExisting: false) });
    }

    internal static void Verify(ZipArchive zip, string dexPath, CancellationToken ct)
    {
        var entries = zip.Entries.Where(x => x.FullName == dexPath).ToList();
        if (entries.Count != 1 || !CryptographicOperations.FixedTimeEquals(
                SHA256.HashData(ReadDex(entries[0], ct)), Runtime.Value.Hash))
            throw new InvalidDataException("DPI 组件输出校验未通过，已停止保存。");
    }

    private static int DexIndex(string name)
    {
        if (name == "classes.dex") return 1;
        if (!name.StartsWith("classes", StringComparison.Ordinal) || !name.EndsWith(".dex", StringComparison.Ordinal)) return 0;
        var number = name.AsSpan(7, name.Length - 11);
        if (number.Length == 0 || number[0] == '0' || !int.TryParse(number, System.Globalization.NumberStyles.None,
                System.Globalization.CultureInfo.InvariantCulture, out int index) || index < 2 ||
            name != "classes" + index + ".dex") return 0;
        return index;
    }

    private static bool KnownPackerPayload(string name)
    {
        var leaf = name[(name.LastIndexOf('/') + 1)..];
        return leaf.StartsWith("libjiagu", StringComparison.OrdinalIgnoreCase) && leaf.EndsWith(".so", StringComparison.OrdinalIgnoreCase) ||
            leaf is "libDexHelper.so" or "libDexHelper-x86.so" or "libprotectClass.so" or "libshell-super.2019.so";
    }

    private static byte[] ReadDex(ZipArchiveEntry entry, CancellationToken ct)
    {
        if (entry.Length is < 112 or > MaximumDexSize)
            throw new InvalidDataException("APK 的 DEX 大小异常或超过 256MB，无法安全检查 DPI 组件冲突。");
        using var input = entry.Open();
        using var memory = new MemoryStream((int)entry.Length);
        byte[] buffer = new byte[65536];
        int amount;
        while ((amount = input.Read(buffer)) > 0)
        {
            ct.ThrowIfCancellationRequested();
            if (memory.Length + amount > entry.Length) throw new InvalidDataException("APK 的 DEX 解压长度与目录不符。");
            memory.Write(buffer, 0, amount);
        }
        if (memory.Length != entry.Length) throw new InvalidDataException("APK 的 DEX 数据不完整。");
        return memory.ToArray();
    }

    private static bool HasReservedClass(byte[] dex, CancellationToken ct)
    {
        if (dex.Length < 112 || !dex.AsSpan(0, 4).SequenceEqual("dex\n"u8) || dex[7] != 0 ||
            Encoding.ASCII.GetString(dex, 4, 3) is not ("035" or "037" or "038" or "039" or "040") ||
            U32(dex, 32) != dex.Length || U32(dex, 36) != 112 || U32(dex, 40) != 0x12345678)
            throw new InvalidDataException("APK 使用损坏或不支持的 DEX 编码，无法安全加入 DPI 组件。");
        if (!SHA1.HashData(dex.AsSpan(32)).AsSpan().SequenceEqual(dex.AsSpan(12, 20)) || U32(dex, 8) != Adler32(dex.AsSpan(12)))
            throw new InvalidDataException("APK 的原 DEX 校验值不匹配，已停止修改。");
        uint strings = U32(dex, 56), stringOffset = U32(dex, 60), types = U32(dex, 64), typeOffset = U32(dex, 68),
            classes = U32(dex, 96), classOffset = U32(dex, 100);
        Table(dex, stringOffset, strings, 4); Table(dex, typeOffset, types, 4); Table(dex, classOffset, classes, 32);
        bool collision = false;
        for (uint i = 0; i < classes; i++)
        {
            if ((i & 1023) == 0) ct.ThrowIfCancellationRequested();
            uint type = U32(dex, checked((int)(classOffset + i * 32)));
            if (type >= types) throw new InvalidDataException("DEX 的类型引用越界。");
            uint descriptor = U32(dex, checked((int)(typeOffset + type * 4)));
            if (descriptor >= strings) throw new InvalidDataException("DEX 的类名引用越界。");
            uint offset = U32(dex, checked((int)(stringOffset + descriptor * 4)));
            if (offset >= dex.Length) throw new InvalidDataException("DEX 的类名数据越界。");
            int at = (int)offset;
            bool lengthComplete = false;
            for (var n = 0; n < 5; n++)
            {
                if (at >= dex.Length) throw new InvalidDataException("DEX 的类名长度不完整。");
                if ((dex[at++] & 0x80) == 0) { lengthComplete = true; break; }
            }
            if (!lengthComplete) throw new InvalidDataException("DEX 的类名长度编码无效。");
            int length = dex.AsSpan(at, Math.Min(65536, dex.Length - at)).IndexOf((byte)0);
            if (length < 2 || dex[at] != 'L' || dex[at + length - 1] != ';')
                throw new InvalidDataException("DEX 的类名描述符损坏。");
            if (dex.AsSpan(at, length).StartsWith(ReservedDescriptorPrefix)) collision = true;
        }
        return collision;
    }

    private static void Table(byte[] dex, uint offset, uint count, uint width)
    {
        if (count == 0) return;
        if (offset < 112 || (offset & 3) != 0 || (ulong)offset + (ulong)count * width > (ulong)dex.Length)
            throw new InvalidDataException("DEX 的索引表长度或位置无效。");
    }

    private static (byte[] Bytes, byte[] Hash) LoadRuntime()
    {
        var assembly = typeof(DpiRuntime).Assembly;
        using var dex = assembly.GetManifestResourceStream("Deepal.Toolbox.Core.Dpi.runtime.dex")
            ?? throw new InvalidDataException("工具箱缺少 DPI 运行组件，请重新安装完整版本。");
        using var hashStream = assembly.GetManifestResourceStream("Deepal.Toolbox.Core.Dpi.runtime.sha256")
            ?? throw new InvalidDataException("工具箱缺少 DPI 组件校验文件。");
        using var memory = new MemoryStream(); dex.CopyTo(memory);
        byte[] bytes = memory.ToArray();
        using var reader = new StreamReader(hashStream, Encoding.UTF8);
        string text = reader.ReadToEnd().Trim();
        if (text.Length != 64 || !text.All(Uri.IsHexDigit)) throw new InvalidDataException("DPI 组件校验文件无效。");
        byte[] hash = Convert.FromHexString(text);
        if (bytes.Length is < 112 or > 1048576 || !CryptographicOperations.FixedTimeEquals(SHA256.HashData(bytes), hash) ||
            !HasReservedClass(bytes, CancellationToken.None))
            throw new InvalidDataException("DPI 组件内容与内置校验值不符。");
        return (bytes, hash);
    }

    private static uint Adler32(ReadOnlySpan<byte> data)
    {
        uint first = 1, second = 0;
        foreach (byte value in data) { first = (first + value) % 65521; second = (second + first) % 65521; }
        return second << 16 | first;
    }

    private static uint U32(byte[] bytes, int at) => BinaryPrimitives.ReadUInt32LittleEndian(bytes.AsSpan(at));
}
