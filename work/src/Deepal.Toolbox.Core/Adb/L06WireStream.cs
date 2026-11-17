using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;

namespace Deepal.Toolbox.Core.Adb;

// This framing belongs only to the explicitly selected L06 compatibility mode.
internal sealed class L06WireStream : IAsyncDisposable
{
    internal const uint Cnxn = 0x4e584e43, Auth = 0x48545541, Open = 0x4e45504f,
        Okay = 0x59414b4f, Write = 0x45545257, Close = 0x45524c43, Stls = 0x534c5453;
    internal const int MaximumPayload = 1_048_576;
    private readonly TcpClient socket;
    private readonly NetworkStream network;
    private readonly CancellationTokenSource lifetime = new();
    private Task<AdbFrame>? pendingRead;
    private bool disposed;

    private L06WireStream(TcpClient socket) { this.socket = socket; network = socket.GetStream(); }

    internal static async Task<L06WireStream> ConnectAsync(AdbEndpoint endpoint, CancellationToken token)
    {
        var address = IPAddress.Parse(AdbIpAddress.Normalize(endpoint.Host));
        var socket = new TcpClient(address.AddressFamily) { NoDelay = true };
        try { await socket.ConnectAsync(address, endpoint.Port, token).ConfigureAwait(false); return new(socket); }
        catch { socket.Dispose(); throw; }
    }

    internal async Task SendAsync(uint command, uint arg0, uint arg1, ReadOnlyMemory<byte> data, CancellationToken token)
    {
        ObjectDisposedException.ThrowIf(disposed, this);
        if (data.Length > MaximumPayload) throw new IOException("ADB报文超过允许的大小。");
        var header = new byte[24];
        uint checksum = 0;
        foreach (var value in data.Span) checksum = unchecked(checksum + value);
        BinaryPrimitives.WriteUInt32LittleEndian(header, command);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(4), arg0);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(8), arg1);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(12), (uint)data.Length);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(16), checksum);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(20), command ^ uint.MaxValue);
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token, lifetime.Token);
        timeout.CancelAfter(TimeSpan.FromSeconds(15));
        try
        {
            await network.WriteAsync(header, timeout.Token).ConfigureAwait(false);
            if (!data.IsEmpty) await network.WriteAsync(data, timeout.Token).ConfigureAwait(false);
            var padding = (4 - data.Length % 4) % 4;
            if (padding > 0) await network.WriteAsync(new byte[padding], timeout.Token).ConfigureAwait(false);
            await network.FlushAsync(timeout.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException error) when (!token.IsCancellationRequested && !lifetime.IsCancellationRequested)
        { throw new TimeoutException("向车机发送数据超时，操作未完成。", error); }
    }

    internal async Task<AdbFrame> ReceiveAsync(TimeSpan timeout, CancellationToken token)
    {
        ObjectDisposedException.ThrowIf(disposed, this);
        // A quiet shell read may time out halfway through a frame. Keep that read alive,
        // rather than canceling it and mistaking its remaining bytes for the next header.
        var read = pendingRead ??= ReadFrameAsync(lifetime.Token);
        try
        {
            var frame = await read.WaitAsync(timeout, token).ConfigureAwait(false);
            pendingRead = null;
            return frame;
        }
        catch (TimeoutException error) { throw new TimeoutException("等待车机明确确认超时，操作未完成。", error); }
    }

    private async Task<AdbFrame> ReadFrameAsync(CancellationToken token)
    {
        try
        {
            var header = new byte[24];
            await network.ReadExactlyAsync(header, token).ConfigureAwait(false);
            var command = BinaryPrimitives.ReadUInt32LittleEndian(header);
            var arg0 = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(4));
            var arg1 = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(8));
            var length = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(12));
            var checksum = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(16));
            var magic = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(20));
            if (length > MaximumPayload) throw new IOException("设备发来的ADB报文长度异常。");
            if (magic != (command ^ uint.MaxValue)) throw new IOException("设备发来的ADB报文标识校验失败。");
            var data = new byte[(int)length];
            if (data.Length > 0) await network.ReadExactlyAsync(data, token).ConfigureAwait(false);
            uint actualChecksum = 0;
            foreach (var value in data) actualChecksum = unchecked(actualChecksum + value);
            if (checksum != actualChecksum) throw new IOException("设备发来的ADB报文校验和不正确。");
            var padding = new byte[(4 - data.Length % 4) % 4];
            if (padding.Length > 0) await network.ReadExactlyAsync(padding, token).ConfigureAwait(false);
            if (padding.Any(value => value != 0)) throw new IOException("设备发来的L06报文填充无效。");
            return new(command, arg0, arg1, data);
        }
        catch (EndOfStreamException error) { throw new IOException("设备已中断ADB连接，操作未完成。", error); }
    }

    public async ValueTask DisposeAsync()
    {
        if (disposed) return;
        disposed = true;
        lifetime.Cancel();
        socket.Dispose();
        if (pendingRead is not null) { try { await pendingRead.ConfigureAwait(false); } catch { } }
        lifetime.Dispose();
    }
}

internal sealed record AdbFrame(uint Command, uint Arg0, uint Arg1, byte[] Data);
