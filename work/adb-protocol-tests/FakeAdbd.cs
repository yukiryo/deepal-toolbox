using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Numerics;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using Deepal.Toolbox.Core.Adb;

sealed class InstallScenario
{
    public bool AsciiOnly, OmitSyncAck, OmitInstallMarker, SilentSyncAck, InvalidSyncAck, SlowInitialFrame;
    public string? Password, SuppliedPassword;
    public int InstallExitCode;
    public string InstallOutput = "Success\n";
    public byte[] Apk = [];
    public List<byte> Uploaded = [];
    public string? RemotePath, CleanedPath, InstallCommand;
    public bool AuthenticatedBeforeUpload;
}

sealed class FakeAdbd : IAsyncDisposable
{
    const uint Cnxn = 0x4e584e43, Auth = 0x48545541, Open = 0x4e45504f,
        Okay = 0x59414b4f, Wrte = 0x45545257, Close = 0x45524c43;
    readonly TcpListener listener = new(IPAddress.Loopback, 0);
    readonly string mode;
    readonly InstallScenario? scenario;
    readonly Task server;
    readonly Dictionary<uint, ChannelState> channels = [];
    TcpClient? socket;
    NetworkStream? network;
    uint nextRemote = 100;
    bool passwordAccepted, authenticated;
    readonly TaskCompletionSource handshakeReceived = new(TaskCreationOptions.RunContinuationsAsynchronously);
    public AdbEndpoint Endpoint { get; }
    public Task HandshakeReceived => handshakeReceived.Task;

    public FakeAdbd(string mode, InstallScenario? scenario)
    {
        this.mode = mode; this.scenario = scenario;
        passwordAccepted = scenario?.Password is null;
        listener.Start();
        Endpoint = new("127.0.0.1", ((IPEndPoint)listener.LocalEndpoint).Port);
        server = Serve();
    }

    async Task Serve()
    {
        socket = await listener.AcceptTcpClientAsync(); network = socket.GetStream();
        var hello = await Read();
        handshakeReceived.TrySetResult();
        Require(hello.Cmd == Cnxn && hello.Arg0 == 0x01000000 && hello.Arg1 >= 4096, "Invalid CNXN header.");
        if (mode == "silent") { await UntilEof(); return; }
        if (mode == "eof") { socket.Dispose(); return; }
        if (mode == "oversize") { await RawHeader(Cnxn, 0x01000000, 65536, 16_777_216, 0); return; }
        if (mode == "checksum") { await Send(Cnxn, 0x01000000, 65536, "device::"u8.ToArray(), corruptChecksum: true); return; }
        if (mode == "padding") { await Send(Cnxn, 0x01000000, 65536, "x"u8.ToArray(), corruptPadding: true); return; }
        if (mode == "tls") { await Send(0x534c5453, 0x01000000, 0, []); return; }
        if (mode == "auth") await Authenticate();
        await Send(Cnxn, 0x01000000, 65536, "device::product=l06;"u8.ToArray());
        try
        {
            while (true)
            {
                var packet = await Read();
                if (packet.Cmd == Okay) continue;
                if (packet.Cmd == Open)
                {
                    var service = Encoding.UTF8.GetString(packet.Data).TrimEnd('\0');
                    var channel = new ChannelState { Local = packet.Arg0, Remote = nextRemote++, Service = service };
                    channels[channel.Local] = channel;
                    if (mode == "no-open-ack") { await UntilEof(); return; }
                    Require(packet.Arg1 == 0 && packet.Data[^1] == 0, "Invalid stream OPEN.");
                    if (service == "sync:")
                    {
                        Require(authenticated, "sync opened before shell authorization was proven.");
                        scenario!.AuthenticatedBeforeUpload = true;
                    }
                    await Send(Okay, channel.Remote, channel.Local, []);
                    if (service == "shell:" && !passwordAccepted) await Write(channel, "Verify password:"u8.ToArray());
                    if (service == "shell:" && scenario?.SlowInitialFrame == true) await SplitFrame(channel);
                }
                else if (packet.Cmd == Wrte)
                {
                    var channel = channels[packet.Arg0];
                    Require(packet.Arg1 == channel.Remote, "Wrong WRTE remote ID.");
                    if (channel.Service == "shell:")
                    {
                        await Shell(channel, packet.Data); // response may legally precede the write ACK
                        if (!channel.Closed) await Send(Okay, channel.Remote, channel.Local, []);
                    }
                    else
                    {
                        await Send(Okay, channel.Remote, channel.Local, []);
                        channel.Bytes.AddRange(packet.Data);
                        await Sync(channel);
                    }
                }
                else if (packet.Cmd == Close)
                {
                    var channel = channels[packet.Arg0];
                    if (!channel.Closed) { channel.Closed = true; await Send(Close, channel.Remote, channel.Local, []); }
                }
                else throw new Exception($"Unexpected client packet 0x{packet.Cmd:x8}.");
            }
        }
        catch (EndOfStreamException) { }
        catch (IOException) when (socket?.Connected != true) { }
        finally { socket.Dispose(); }
    }

    async Task Authenticate()
    {
        var token = Enumerable.Range(1, 20).Select(x => (byte)x).ToArray();
        await Send(Auth, 2, 0, token);
        var signed = await Read(); Require(signed.Cmd == Auth && signed.Arg0 == 1, "Expected L06 AUTH signature1.");
        await Send(Auth, 2, 0, token);
        var published = await Read(); Require(published.Cmd == Auth && published.Arg0 == 3, "Expected own RSA public key.");
        Require(published.Data[^1] == 0, "Public key is not NUL terminated.");
        var text = Encoding.ASCII.GetString(published.Data).TrimEnd('\0');
        var blob = Convert.FromBase64String(text.Split(' ')[0]);
        Require(blob.Length == 524 && BinaryPrimitives.ReadUInt32LittleEndian(blob) == 64, "Wrong GoogleADB key length.");
        var modulus = blob.AsSpan(8, 256).ToArray(); Array.Reverse(modulus);
        uint e = BinaryPrimitives.ReadUInt32LittleEndian(blob.AsSpan(520));
        var exponent = new BigInteger(e).ToByteArray(isUnsigned: true, isBigEndian: true);
        using var rsa = RSA.Create(); rsa.ImportParameters(new RSAParameters { Modulus = modulus, Exponent = exponent });
        Require(rsa.VerifyHash(token, signed.Data, HashAlgorithmName.SHA1, RSASignaturePadding.Pkcs1), "Challenge was hashed twice or signature is invalid.");
    }

    async Task Shell(ChannelState channel, byte[] data)
    {
        channel.Text.Append(Encoding.UTF8.GetString(data));
        while (channel.Text.ToString().Contains('\n'))
        {
            var text = channel.Text.ToString(); var end = text.IndexOf('\n');
            var line = text[..end].TrimEnd('\r'); channel.Text.Clear().Append(text[(end + 1)..]);
            if (!passwordAccepted)
            {
                if (line == scenario!.Password) { passwordAccepted = true; await Write(channel, "$ "u8.ToArray()); }
                else await Write(channel, "Password:"u8.ToArray());
                continue;
            }
            var marker = Regex.Match(line, @"'([^']+)''([^']+)'" );
            Require(marker.Success, "Command did not provide an echo-safe unique marker.");
            var value = marker.Groups[1].Value + marker.Groups[2].Value;
            string output; int code = 0;
            if (line.StartsWith(":; ", StringComparison.Ordinal)) { authenticated = true; output = ""; }
            else if (line.Contains("pm install -r ", StringComparison.Ordinal))
            {
                Require(authenticated && scenario!.RemotePath is not null, "Install started before upload/authentication.");
                scenario!.InstallCommand = line; output = scenario.InstallOutput; code = scenario.InstallExitCode;
                if (scenario.OmitInstallMarker)
                {
                    await Write(channel, Encoding.UTF8.GetBytes(output));
                    channel.Closed = true; await Send(Close, channel.Remote, channel.Local, []); continue;
                }
            }
            else if (line.StartsWith("rm -f -- '", StringComparison.Ordinal))
            {
                scenario!.CleanedPath = Regex.Match(line, @"rm -f -- '([^']+)'" ).Groups[1].Value; output = "";
            }
            else throw new Exception($"Unexpected shell command: {line}");
            var response = Encoding.UTF8.GetBytes(output + "\n" + value + ":" + code + "\n");
            // Split the marker across WRTE packets so a read boundary cannot decide success.
            var split = Math.Max(1, response.Length - 3);
            await Write(channel, response[..split]); await Write(channel, response[split..]);
        }
    }

    async Task Sync(ChannelState channel)
    {
        while (channel.Bytes.Count >= 8)
        {
            var bytes = channel.Bytes.ToArray();
            uint id = BinaryPrimitives.ReadUInt32LittleEndian(bytes), size = BinaryPrimitives.ReadUInt32LittleEndian(bytes.AsSpan(4));
            bool numeric = id < 256;
            if (id == 7 || id == 0x454e4f44)
            {
                channel.Bytes.RemoveRange(0, 8);
                Require(scenario!.Uploaded.SequenceEqual(scenario.Apk), "Server received wrong APK content.");
                if (scenario.OmitSyncAck) { channel.Closed = true; await Send(Close, channel.Remote, channel.Local, []); }
                else if (!scenario.SilentSyncAck) await Write(channel, SyncMessage(scenario.InvalidSyncAck ? 123u : numeric ? 7u : 0x59414b4f, 0));
                continue;
            }
            Require(size <= 1_000_000, "Unbounded sync input.");
            if (channel.Bytes.Count < 8 + size) return;
            var payload = bytes.AsSpan(8, (int)size).ToArray(); channel.Bytes.RemoveRange(0, 8 + (int)size);
            if (id == 2 || id == 0x54415453)
            {
                Require(Encoding.UTF8.GetString(payload) == "/data/local/tmp", "Unexpected sync probe path.");
                if (numeric && scenario!.AsciiOnly) { channel.Closed = true; await Send(Close, channel.Remote, channel.Local, []); return; }
                await Write(channel, SyncMessage(numeric ? 2u : 0x54415453, 0x41ff, 0, 0));
            }
            else if (id == 4 || id == 0x444e4553)
            {
                var path = Encoding.UTF8.GetString(payload);
                Require(path.EndsWith(",33206", StringComparison.Ordinal), "SEND is missing regular-file mode.");
                scenario!.RemotePath = path[..^6];
            }
            else if (id == 6 || id == 0x41544144) scenario!.Uploaded.AddRange(payload);
            else throw new Exception($"Unexpected sync opcode {id:x8}.");
        }
    }

    static byte[] SyncMessage(params uint[] words)
    {
        var bytes = new byte[words.Length * 4]; for (var i = 0; i < words.Length; i++) BinaryPrimitives.WriteUInt32LittleEndian(bytes.AsSpan(i * 4), words[i]); return bytes;
    }
    Task Write(ChannelState channel, byte[] bytes) => Send(Wrte, channel.Remote, channel.Local, bytes);
    async Task SplitFrame(ChannelState channel)
    {
        uint[] words = [Wrte, channel.Remote, channel.Local, 2, 68, Wrte ^ 0xffffffff];
        var header = new byte[24];
        for (var i = 0; i < 6; i++) BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(i * 4), words[i]);
        await network!.WriteAsync(header.AsMemory(0, 8));
        await Task.Delay(600);
        await network.WriteAsync(header.AsMemory(8));
        await network.WriteAsync("$ "u8.ToArray()); await network.WriteAsync(new byte[2]);
    }
    async Task Send(uint cmd, uint a0, uint a1, byte[] data, bool corruptChecksum = false, bool corruptPadding = false)
    {
        uint checksum = 0; foreach (var value in data) checksum += value;
        await RawHeader(cmd, a0, a1, (uint)data.Length, checksum + (corruptChecksum ? 1u : 0u));
        await network!.WriteAsync(data);
        var padding = new byte[(4 - data.Length % 4) % 4]; if (corruptPadding && padding.Length > 0) padding[0] = 1;
        await network.WriteAsync(padding); await network.FlushAsync();
    }
    async Task RawHeader(uint cmd, uint a0, uint a1, uint length, uint checksum)
    {
        var header = new byte[24]; uint[] words = [cmd, a0, a1, length, checksum, cmd ^ 0xffffffff];
        for (var i = 0; i < 6; i++) BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(i * 4), words[i]);
        await network!.WriteAsync(header);
    }
    async Task<Packet> Read()
    {
        var header = new byte[24]; await network!.ReadExactlyAsync(header);
        uint Word(int i) => BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(i * 4));
        Require(Word(3) <= 1_048_576 && Word(5) == (Word(0) ^ 0xffffffff), "Invalid client frame header.");
        var data = new byte[(int)Word(3)]; await network.ReadExactlyAsync(data);
        uint checksum = 0; foreach (var value in data) checksum += value;
        Require(Word(4) == checksum, "Client checksum mismatch.");
        var padding = new byte[(4 - data.Length % 4) % 4]; await network.ReadExactlyAsync(padding);
        Require(padding.All(b => b == 0), "Nonzero client padding.");
        return new(Word(0), Word(1), Word(2), data);
    }
    async Task UntilEof() { var one = new byte[1]; while (await network!.ReadAsync(one) > 0) { } }
    public async Task Finish() { try { await server.WaitAsync(TimeSpan.FromSeconds(8)); } finally { socket?.Dispose(); } }
    public async ValueTask DisposeAsync() { listener.Stop(); socket?.Dispose(); try { await server; } catch (ObjectDisposedException) { } catch (SocketException) { } }
    static void Require(bool condition, string message) { if (!condition) throw new Exception(message); }
    sealed class ChannelState { public uint Local, Remote; public string Service = ""; public List<byte> Bytes = []; public StringBuilder Text = new(); public bool Closed; }
    record Packet(uint Cmd, uint Arg0, uint Arg1, byte[] Data);
}
