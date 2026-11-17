using System.Buffers.Binary;
using System.Diagnostics;
using System.Net.Sockets;
using System.Text;
using System.Text.RegularExpressions;

namespace Deepal.Toolbox.Core.Adb;

/// <summary>Explicit L06 legacy compatibility. TLS pairing is handled by the standard ADB client.</summary>
public sealed class L06AdbClient : IAsyncDisposable
{
    private const int MaximumBufferedBytes = 1_048_576;
    private static readonly TimeSpan ResponseTimeout = TimeSpan.FromSeconds(15);
    private static readonly Regex PasswordPrompt = new(
        @"(?im)(verify\s*(password|code)|input\s+[^\r\n]*password|password\s*[:：]|(?:请输入|输入|验证)[^\r\n]{0,12}(?:密码|口令|验证码)|(?:密码|口令|验证码)\s*[:：])",
        RegexOptions.CultureInvariant, TimeSpan.FromSeconds(1));
    private readonly string keyDirectory;
    private readonly SemaphoreSlim operation = new(1, 1);
    private readonly Dictionary<uint, AdbChannel> channels = [];
    private L06WireStream? wire;
    private AdbHostKey? key;
    private uint nextLocalId = 1;
    private int maximumWrite = 65536;
    private bool connected, disposed;

    public L06AdbClient(string keyDirectory)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(keyDirectory);
        this.keyDirectory = Path.GetFullPath(keyDirectory);
    }

    public bool IsConnected => connected && !disposed;

    public async Task ConnectAsync(AdbEndpoint endpoint, CancellationToken token = default)
    {
        ArgumentNullException.ThrowIfNull(endpoint);
        endpoint.Validate();
        await operation.WaitAsync(token).ConfigureAwait(false);
        try
        {
            ObjectDisposedException.ThrowIf(disposed, this);
            if (endpoint.Kind != AdbServiceKind.Legacy)
                throw new NotSupportedException("L06兼容连接只支持传统网络ADB；配对或TLS端口请使用标准ADB连接。");
            await DisconnectAsync().ConfigureAwait(false);
            key = await AdbHostKey.LoadOrCreateAsync(keyDirectory, token).ConfigureAwait(false);
            using (var connectTimeout = CancellationTokenSource.CreateLinkedTokenSource(token))
            {
                connectTimeout.CancelAfter(TimeSpan.FromSeconds(8));
                try { wire = await L06WireStream.ConnectAsync(endpoint, connectTimeout.Token).ConfigureAwait(false); }
                catch (OperationCanceledException) when (!token.IsCancellationRequested)
                { throw new TimeoutException("连接设备超时，请检查IP、端口和无线调试开关。"); }
            }
            await SendAsync(L06WireStream.Cnxn, 0x01000000, 262144, "host::\0"u8.ToArray(), token).ConfigureAwait(false);
            var deadline = Deadline(TimeSpan.FromSeconds(60));
            var authStep = 0;
            while (true)
            {
                var frame = await wire.ReceiveAsync(Remaining(deadline), token).ConfigureAwait(false);
                if (frame.Command == L06WireStream.Stls) throw TlsUnsupported();
                if (frame.Command == L06WireStream.Cnxn)
                {
                    if (frame.Arg1 < 4096 || frame.Arg1 > L06WireStream.MaximumPayload)
                        throw new IOException("设备返回了无效的ADB传输大小。");
                    maximumWrite = (int)Math.Min(frame.Arg1, 65536u);
                    connected = true;
                    return;
                }
                if (frame.Command == L06WireStream.Close)
                    throw new IOException("设备关闭了握手连接，请检查L06模式、端口及车机调试授权。");
                if (frame.Command != L06WireStream.Auth || frame.Arg0 != 2 || frame.Arg1 != 0 || frame.Data.Length != 20)
                    throw new IOException("设备返回了不符合L06兼容模式的认证报文，请尝试标准ADB连接。");
                if (authStep == 0)
                    await SendAsync(L06WireStream.Auth, 1, 0, key.SignToken(frame.Data), token).ConfigureAwait(false);
                else if (authStep == 1)
                    await SendAsync(L06WireStream.Auth, 3, 0, key.GetPublicKeyPayload(), token).ConfigureAwait(false);
                else
                    throw new IOException("设备未允许本工具的调试密钥，请在车机屏幕确认调试授权后重试。");
                authStep++;
            }
        }
        catch (SocketException error)
        {
            await DisconnectAsync().ConfigureAwait(false);
            throw new IOException("无法连接设备，请确认两端在同一网络、IP和ADB端口正确。", error);
        }
        catch
        {
            await DisconnectAsync().ConfigureAwait(false);
            throw;
        }
        finally { operation.Release(); }
    }

    public async Task<string> InstallAsync(string localApkPath, string? password, bool applyInstallFlag,
        IProgress<AdbProgress>? progress, CancellationToken token = default)
    {
        await operation.WaitAsync(token).ConfigureAwait(false);
        AdbChannel? shell = null;
        var remotePath = $"/data/local/tmp/deepal-toolbox-{Guid.NewGuid():N}.apk";
        var remoteTouched = false;
        var success = false;
        try
        {
            ObjectDisposedException.ThrowIf(disposed, this);
            if (!IsConnected || wire is null) throw new InvalidOperationException("请先连接车机。");
            if (!File.Exists(localApkPath) || !string.Equals(Path.GetExtension(localApkPath), ".apk", StringComparison.OrdinalIgnoreCase))
                throw new IOException("找不到要安装的APK文件，请重新选择。");
            await using var apk = new FileStream(localApkPath, FileMode.Open, FileAccess.Read, FileShare.Read,
                65536, FileOptions.Asynchronous | FileOptions.SequentialScan);
            if (apk.Length == 0) throw new IOException("APK文件为空，无法安装。");
            progress?.Report(new(AdbStage.Connecting, 0, "正在确认车机调试权限…"));
            shell = await OpenChannelAsync("shell:", token).ConfigureAwait(false);
            await AuthorizeShellAsync(shell, password, token).ConfigureAwait(false);
            var codec = await DetectSyncCodecAsync(token).ConfigureAwait(false);
            progress?.Report(new(AdbStage.Uploading, 0, "正在传送APK…"));
            remoteTouched = true;
            await UploadAsync(apk, remotePath, codec, progress, token).ConfigureAwait(false);
            progress?.Report(new(AdbStage.Installing, 100, "正在安装应用…"));
            var install = "pm install -r " + Quote(remotePath);
            if (applyInstallFlag) install = "setprop vecentek.model 1 && " + install;
            var result = await ExecuteShellAsync(shell, install, TimeSpan.FromMinutes(3), false, token).ConfigureAwait(false);
            if (result.ExitCode != 0 || !result.Output.Split('\n').Any(line => line.Trim() == "Success"))
                throw new IOException($"安装未成功（退出码 {result.ExitCode}）：{LastOutput(RedactPassword(result.Output, password))}");
            success = true;
            return RedactPassword(result.Output, password);
        }
        catch (IOException error) when (!string.IsNullOrEmpty(password) && error.Message.Contains(password, StringComparison.Ordinal))
        {
            // An interactive shell may echo input late. Never return that echo in diagnostics.
            throw new IOException(RedactPassword(error.Message, password));
        }
        finally
        {
            if (remoteTouched && shell is not null && !shell.RemoteClosed && IsConnected)
            {
                using var cleanup = new CancellationTokenSource(TimeSpan.FromSeconds(5));
                try
                {
                    progress?.Report(new(AdbStage.Cleaning, 100, "正在清理本次临时安装包…"));
                    var result = await ExecuteShellAsync(shell, "rm -f -- " + Quote(remotePath),
                        TimeSpan.FromSeconds(5), false, cleanup.Token).ConfigureAwait(false);
                    if (result.ExitCode != 0) progress?.Report(new(AdbStage.Cleaning, 100, "临时安装包清理未确认。"));
                }
                catch { /* Preserve the original install/cancellation result; cleanup is bounded best effort. */ }
            }
            if (wire is not null)
            {
                using var close = new CancellationTokenSource(TimeSpan.FromSeconds(2));
                try
                {
                    foreach (var channel in channels.Values.ToArray())
                        await CloseChannelAsync(channel, close.Token).ConfigureAwait(false);
                }
                catch { success = false; }
            }
            if (!success) await DisconnectAsync().ConfigureAwait(false);
            operation.Release();
        }
    }

    private async Task AuthorizeShellAsync(AdbChannel shell, string? password, CancellationToken token)
    {
        var initial = await ReadQuietShellAsync(shell, token).ConfigureAwait(false);
        var sent = false;
        if (PasswordPrompt.IsMatch(initial))
        {
            await SendPasswordAsync(shell, password, token).ConfigureAwait(false);
            sent = true;
        }
        for (var attempt = 0; attempt < 2; attempt++)
        {
            try
            {
                var proof = await ExecuteShellAsync(shell, ":", ResponseTimeout, true, token).ConfigureAwait(false);
                if (proof.ExitCode != 0) throw new IOException("车机未确认调试命令权限。");
                return;
            }
            catch (PasswordRequiredException) when (!sent)
            {
                await SendPasswordAsync(shell, password, token).ConfigureAwait(false);
                sent = true;
            }
            catch (PasswordRequiredException)
            {
                throw new IOException("车机密码验证未通过，尚未传送APK。");
            }
        }
        throw new IOException("车机密码验证未通过，尚未传送APK。");
    }

    private async Task SendPasswordAsync(AdbChannel shell, string? password, CancellationToken token)
    {
        if (string.IsNullOrEmpty(password)) throw new IOException("车机要求调试密码，请填写密码后重试。");
        if (password.IndexOfAny(['\r', '\n', '\0']) >= 0) throw new IOException("调试密码不能包含换行或控制分隔符。");
        await WriteChannelAsync(shell, Encoding.UTF8.GetBytes(password + "\n"), token).ConfigureAwait(false);
        var response = await ReadQuietShellAsync(shell, token).ConfigureAwait(false);
        if (PasswordPrompt.IsMatch(response)) throw new IOException("车机密码验证未通过，尚未传送APK。");
        // Silence is not authentication. AuthorizeShellAsync still requires a unique command marker.
    }

    private async Task<string> ReadQuietShellAsync(AdbChannel shell, CancellationToken token)
    {
        var output = new StringBuilder();
        var decoder = Encoding.UTF8.GetDecoder();
        var deadline = Deadline(TimeSpan.FromSeconds(3));
        while (true)
        {
            var available = Drain(shell);
            if (available.Length > 0) AppendText(output, decoder, available);
            if (shell.RemoteClosed) throw new IOException("车机关闭了调试命令通道。");
            try { await PumpAsync(Min(Remaining(deadline), TimeSpan.FromMilliseconds(250)), token).ConfigureAwait(false); }
            catch (TimeoutException) { return output.ToString(); }
        }
    }

    private async Task<AdbCommandResult> ExecuteShellAsync(AdbChannel shell, string command, TimeSpan timeout,
        bool detectPassword, CancellationToken token)
    {
        var marker = "__DEEPAL_" + Guid.NewGuid().ToString("N");
        var split = marker.Length / 2;
        var wrapped = command + "; __dt_rc=$?; printf '\\n%s:%d\\n' '" + marker[..split] + "''" + marker[split..] + "' \"$__dt_rc\"\n";
        await WriteChannelAsync(shell, Encoding.UTF8.GetBytes(wrapped), token).ConfigureAwait(false);
        var pattern = new Regex(@"(?:^|[\r\n])" + Regex.Escape(marker) + @":([0-9]{1,10})\r?\n",
            RegexOptions.CultureInvariant, TimeSpan.FromSeconds(1));
        var output = new StringBuilder();
        var decoder = Encoding.UTF8.GetDecoder();
        var deadline = Deadline(timeout);
        while (true)
        {
            var bytes = Drain(shell);
            if (bytes.Length > 0) AppendText(output, decoder, bytes);
            var text = output.ToString();
            var match = pattern.Match(text);
            if (match.Success)
            {
                if (!int.TryParse(match.Groups[1].Value, out var code)) throw new IOException("车机返回了无效的命令退出码。");
                return new(code, text[..match.Index]);
            }
            if (detectPassword && PasswordPrompt.IsMatch(text)) throw new PasswordRequiredException();
            if (shell.RemoteClosed) throw new IOException("车机未确认命令完成便关闭了通道，不能判定操作成功。");
            await PumpAsync(Remaining(deadline), token).ConfigureAwait(false);
        }
    }

    private async Task<SyncCodec> DetectSyncCodecAsync(CancellationToken token)
    {
        foreach (var codec in new[] { SyncCodec.Numeric, SyncCodec.Ascii })
        {
            AdbChannel? channel = null;
            try
            {
                channel = await OpenChannelAsync("sync:", token).ConfigureAwait(false);
                var path = "/data/local/tmp"u8.ToArray();
                await WriteChannelAsync(channel, SyncPacket(codec.Stat, path), token).ConfigureAwait(false);
                var reply = await ReadBytesAsync(channel, 4, TimeSpan.FromSeconds(3), token).ConfigureAwait(false);
                var id = BinaryPrimitives.ReadUInt32LittleEndian(reply);
                if (id == codec.Fail) throw new IOException("车机拒绝了文件传输探测：" + await ReadSyncErrorAsync(channel, token).ConfigureAwait(false));
                if (id != codec.Stat) continue;
                await ReadBytesAsync(channel, 12, TimeSpan.FromSeconds(3), token).ConfigureAwait(false);
                return codec;
            }
            catch (ChannelClosedException) { }
            catch (TimeoutException) { }
            finally
            {
                if (channel is not null) await CloseChannelAsync(channel, token).ConfigureAwait(false);
            }
        }
        throw new IOException("未能确认车机的文件传输协议，尚未传送APK。请检查连接模式。");
    }

    private async Task UploadAsync(FileStream apk, string path, SyncCodec codec,
        IProgress<AdbProgress>? progress, CancellationToken token)
    {
        var channel = await OpenChannelAsync("sync:", token).ConfigureAwait(false);
        var transferConfirmed = false;
        try
        {
            await WriteChannelAsync(channel, SyncPacket(codec.Send, Encoding.UTF8.GetBytes(path + ",33206")), token).ConfigureAwait(false);
            var buffer = new byte[65536];
            long sent = 0;
            int count;
            while ((count = await apk.ReadAsync(buffer, token).ConfigureAwait(false)) > 0)
            {
                await WriteChannelAsync(channel, SyncPacket(codec.Data, buffer.AsSpan(0, count)), token).ConfigureAwait(false);
                sent += count;
                progress?.Report(new(AdbStage.Uploading, (int)(sent * 100 / apk.Length), "正在传送APK…"));
            }
            var done = new byte[8];
            BinaryPrimitives.WriteUInt32LittleEndian(done, codec.Done);
            BinaryPrimitives.WriteUInt32LittleEndian(done.AsSpan(4), (uint)DateTimeOffset.UtcNow.ToUnixTimeSeconds());
            await WriteChannelAsync(channel, done, token).ConfigureAwait(false);
            var reply = await ReadBytesAsync(channel, 8, ResponseTimeout, token).ConfigureAwait(false);
            var id = BinaryPrimitives.ReadUInt32LittleEndian(reply);
            var length = BinaryPrimitives.ReadUInt32LittleEndian(reply.AsSpan(4));
            if (id == codec.Fail)
            {
                if (length > 65536) throw new IOException("设备返回的文件传输错误过长。");
                var error = await ReadBytesAsync(channel, (int)length, ResponseTimeout, token).ConfigureAwait(false);
                throw new IOException("车机拒绝写入APK：" + Encoding.UTF8.GetString(error));
            }
            if (id != codec.Okay || length != 0) throw new IOException("车机没有明确确认APK传送完成。");
            transferConfirmed = true;
        }
        finally
        {
            try { await CloseChannelAsync(channel, token).ConfigureAwait(false); }
            catch when (!transferConfirmed) { /* Preserve the transfer error or cancellation. */ }
        }
    }

    private async Task<string> ReadSyncErrorAsync(AdbChannel channel, CancellationToken token)
    {
        var size = BinaryPrimitives.ReadUInt32LittleEndian(await ReadBytesAsync(channel, 4, ResponseTimeout, token).ConfigureAwait(false));
        if (size > 65536) throw new IOException("设备返回的文件传输错误过长。");
        return Encoding.UTF8.GetString(await ReadBytesAsync(channel, (int)size, ResponseTimeout, token).ConfigureAwait(false));
    }

    private async Task<AdbChannel> OpenChannelAsync(string service, CancellationToken token)
    {
        if (!IsConnected) throw new IOException("ADB连接已中断。");
        if (channels.Count >= 16 || nextLocalId == uint.MaxValue) throw new IOException("ADB通道数量异常，请重新连接。");
        var channel = new AdbChannel(nextLocalId++);
        channels.Add(channel.LocalId, channel);
        await SendAsync(L06WireStream.Open, channel.LocalId, 0, Encoding.UTF8.GetBytes(service + '\0'), token).ConfigureAwait(false);
        var deadline = Deadline(ResponseTimeout);
        while (!channel.Opened && !channel.RemoteClosed) await PumpAsync(Remaining(deadline), token).ConfigureAwait(false);
        if (!channel.Opened || channel.RemoteClosed) throw new ChannelClosedException("车机拒绝打开ADB通道。");
        return channel;
    }

    private async Task WriteChannelAsync(AdbChannel channel, ReadOnlyMemory<byte> data, CancellationToken token)
    {
        for (var offset = 0; offset < data.Length; offset += maximumWrite)
        {
            if (channel.LocalClosed || channel.RemoteClosed) throw new ChannelClosedException("车机已关闭ADB通道，操作未完成。");
            channel.WaitingForAck = true;
            await SendAsync(L06WireStream.Write, channel.LocalId, channel.RemoteId,
                data.Slice(offset, Math.Min(maximumWrite, data.Length - offset)), token).ConfigureAwait(false);
            var deadline = Deadline(ResponseTimeout);
            while (channel.WaitingForAck && !channel.RemoteClosed) await PumpAsync(Remaining(deadline), token).ConfigureAwait(false);
            if (channel.WaitingForAck) throw new ChannelClosedException("设备关闭通道前没有确认数据，操作未完成。");
        }
    }

    private async Task<byte[]> ReadBytesAsync(AdbChannel channel, int count, TimeSpan timeout, CancellationToken token)
    {
        if (count < 0 || count > MaximumBufferedBytes) throw new IOException("ADB读取长度异常。");
        var result = new byte[count];
        var offset = 0;
        var deadline = Deadline(timeout);
        while (offset < count)
        {
            while (channel.Incoming.Count > 0 && offset < count)
            {
                var part = channel.Incoming.Peek();
                var take = Math.Min(count - offset, part.Length - channel.ReadOffset);
                part.AsSpan(channel.ReadOffset, take).CopyTo(result.AsSpan(offset));
                offset += take; channel.ReadOffset += take; channel.BufferedBytes -= take;
                if (channel.ReadOffset == part.Length) { channel.Incoming.Dequeue(); channel.ReadOffset = 0; }
            }
            if (offset == count) return result;
            if (channel.RemoteClosed) throw new ChannelClosedException("设备在明确确认传输完成前关闭了通道。");
            await PumpAsync(Remaining(deadline), token).ConfigureAwait(false);
        }
        return result;
    }

    private async Task PumpAsync(TimeSpan timeout, CancellationToken token)
    {
        AdbFrame frame;
        try { frame = await (wire ?? throw new IOException("ADB连接已中断。")).ReceiveAsync(timeout, token).ConfigureAwait(false); }
        catch (IOException) { connected = false; throw; }
        if (frame.Command == L06WireStream.Stls) throw TlsUnsupported();
        if (!channels.TryGetValue(frame.Arg1, out var channel)) throw new IOException("设备返回了未知的ADB通道。");
        if (frame.Command == L06WireStream.Okay)
        {
            if (frame.Data.Length != 0 || frame.Arg0 == 0) throw new IOException("设备返回了无效的ADB确认。");
            if (!channel.Opened) { channel.RemoteId = frame.Arg0; channel.Opened = true; }
            else if (frame.Arg0 != channel.RemoteId || !channel.WaitingForAck) throw new IOException("设备返回的ADB确认顺序异常。");
            channel.WaitingForAck = false;
        }
        else if (frame.Command == L06WireStream.Write)
        {
            if (!channel.Opened || frame.Arg0 != channel.RemoteId) throw new IOException("设备返回了不匹配的ADB数据通道。");
            if (channel.LocalClosed)
            {
                await SendAsync(L06WireStream.Close, channel.LocalId, channel.RemoteId, ReadOnlyMemory<byte>.Empty, token).ConfigureAwait(false);
                return;
            }
            if (frame.Data.Length > MaximumBufferedBytes - channel.BufferedBytes) throw new IOException("设备返回的数据过多，已停止接收。");
            if (frame.Data.Length > 0) { channel.Incoming.Enqueue(frame.Data); channel.BufferedBytes += frame.Data.Length; }
            await SendAsync(L06WireStream.Okay, channel.LocalId, channel.RemoteId, ReadOnlyMemory<byte>.Empty, token).ConfigureAwait(false);
        }
        else if (frame.Command == L06WireStream.Close)
        {
            if (frame.Data.Length != 0 || (channel.Opened && frame.Arg0 != channel.RemoteId && frame.Arg0 != 0))
                throw new IOException("设备返回了无效的ADB关闭报文。");
            channel.RemoteClosed = true;
            if (!channel.LocalClosed)
            {
                channel.LocalClosed = true;
                await SendAsync(L06WireStream.Close, channel.LocalId, channel.RemoteId, ReadOnlyMemory<byte>.Empty, token).ConfigureAwait(false);
            }
        }
        else throw new IOException("设备返回了不符合L06兼容模式的ADB报文。");
    }

    private async Task CloseChannelAsync(AdbChannel channel, CancellationToken token)
    {
        if (!channel.LocalClosed)
        {
            channel.LocalClosed = true;
            await SendAsync(L06WireStream.Close, channel.LocalId, channel.RemoteId, ReadOnlyMemory<byte>.Empty, token).ConfigureAwait(false);
        }
        var deadline = Deadline(TimeSpan.FromSeconds(2));
        while (!channel.RemoteClosed) await PumpAsync(Remaining(deadline), token).ConfigureAwait(false);
        channels.Remove(channel.LocalId);
    }

    private async Task SendAsync(uint command, uint arg0, uint arg1, ReadOnlyMemory<byte> data, CancellationToken token)
    {
        try { await (wire ?? throw new IOException("ADB连接已中断。")).SendAsync(command, arg0, arg1, data, token).ConfigureAwait(false); }
        catch { connected = false; throw; } // A partially written frame cannot be reused for cleanup.
    }

    private static byte[] SyncPacket(uint id, ReadOnlySpan<byte> payload)
    {
        var result = new byte[8 + payload.Length];
        BinaryPrimitives.WriteUInt32LittleEndian(result, id);
        BinaryPrimitives.WriteUInt32LittleEndian(result.AsSpan(4), (uint)payload.Length);
        payload.CopyTo(result.AsSpan(8));
        return result;
    }

    private static byte[] Drain(AdbChannel channel)
    {
        if (channel.BufferedBytes == 0) return [];
        var result = new byte[channel.BufferedBytes];
        var offset = 0;
        while (channel.Incoming.Count > 0)
        {
            var part = channel.Incoming.Dequeue();
            part.AsSpan(channel.ReadOffset).CopyTo(result.AsSpan(offset));
            offset += part.Length - channel.ReadOffset; channel.ReadOffset = 0;
        }
        channel.BufferedBytes = 0;
        return result;
    }

    private static void AppendText(StringBuilder output, Decoder decoder, byte[] bytes)
    {
        var text = new char[Encoding.UTF8.GetMaxCharCount(bytes.Length)];
        var count = decoder.GetChars(bytes, text, flush: false);
        if (count > MaximumBufferedBytes - output.Length) throw new IOException("设备命令输出过长，已停止接收。");
        output.Append(text, 0, count);
    }

    private static string Quote(string value) => "'" + value.Replace("'", "'\\''", StringComparison.Ordinal) + "'";
    private static string RedactPassword(string value, string? password) => string.IsNullOrEmpty(password)
        ? value : value.Replace(password, "[已隐藏]", StringComparison.Ordinal);
    private static string LastOutput(string output) => output.Split(['\r', '\n'], StringSplitOptions.RemoveEmptyEntries)
        .LastOrDefault(line => !string.IsNullOrWhiteSpace(line)) is { } line ? line[..Math.Min(line.Length, 300)] : "设备没有返回明确的安装成功结果。";
    private static NotSupportedException TlsUnsupported() => new("设备要求TLS配对连接。请切换到标准ADB，先完成无线调试配对。");
    private static long Deadline(TimeSpan duration) => Stopwatch.GetTimestamp() + (long)(duration.TotalSeconds * Stopwatch.Frequency);
    private static TimeSpan Remaining(long deadline)
    {
        var seconds = (deadline - Stopwatch.GetTimestamp()) / (double)Stopwatch.Frequency;
        return seconds > 0 ? TimeSpan.FromSeconds(seconds) : throw new TimeoutException("等待车机明确确认超时，操作未完成。");
    }
    private static TimeSpan Min(TimeSpan left, TimeSpan right) => left <= right ? left : right;

    private async ValueTask DisconnectAsync()
    {
        connected = false;
        if (wire is not null) { await wire.DisposeAsync().ConfigureAwait(false); wire = null; }
        key?.Dispose(); key = null;
        channels.Clear(); nextLocalId = 1;
    }

    public async ValueTask DisposeAsync()
    {
        if (disposed) return;
        disposed = true;
        // Closing the socket also unblocks an in-flight read when another caller disposes.
        if (wire is not null) await wire.DisposeAsync().ConfigureAwait(false);
        await operation.WaitAsync().ConfigureAwait(false);
        try { await DisconnectAsync().ConfigureAwait(false); }
        finally { operation.Release(); }
    }

    private sealed class AdbChannel(uint localId)
    {
        internal readonly uint LocalId = localId;
        internal uint RemoteId;
        internal bool Opened, WaitingForAck, LocalClosed, RemoteClosed;
        internal readonly Queue<byte[]> Incoming = [];
        internal int BufferedBytes, ReadOffset;
    }
    private sealed class ChannelClosedException(string message) : IOException(message);
    private sealed class PasswordRequiredException : IOException;
    private sealed record SyncCodec(uint Stat, uint Send, uint Data, uint Done, uint Okay, uint Fail)
    {
        internal static readonly SyncCodec Numeric = new(2, 4, 6, 7, 7, 8);
        internal static readonly SyncCodec Ascii = new(0x54415453, 0x444e4553, 0x41544144, 0x454e4f44, 0x59414b4f, 0x4c494146);
    }
}
