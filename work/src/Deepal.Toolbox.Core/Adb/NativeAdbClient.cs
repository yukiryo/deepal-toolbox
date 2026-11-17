using System.Diagnostics;
using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Text;

namespace Deepal.Toolbox.Core.Adb;

/// <summary>本应用持有的回环ADB服务器，不使用或关闭系统默认5037服务。</summary>
public sealed class NativeAdbClient(AdbRuntimeOptions options) : IAdbCommandClient
{
    private readonly SemaphoreSlim startLock = new(1, 1);
    private readonly CancellationTokenSource lifetime = new();
    private Process? server;
    private Task<string>? serverError;
    private Task<string>? serverOutput;
    private int port;
    private int disposed;

    public async Task<AdbCommandResult> RunAsync(IReadOnlyList<string> arguments, string? standardInput = null,
        CancellationToken cancellationToken = default)
    {
        await EnsureServerAsync(cancellationToken);
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, lifetime.Token);
        timeout.CancelAfter(arguments.Contains("install") || arguments.Contains("shell") ? TimeSpan.FromMinutes(5)
            : arguments.Contains("pair") ? TimeSpan.FromSeconds(60) : TimeSpan.FromSeconds(25));
        var info = CreateStartInfo();
        foreach (var value in new[] { "-H", "127.0.0.1", "-P", port.ToString(CultureInfo.InvariantCulture) })
            info.ArgumentList.Add(value);
        foreach (var value in arguments) info.ArgumentList.Add(value);
        using var process = Process.Start(info) ?? throw new IOException("无法启动随工具箱提供的ADB。");
        using var registration = timeout.Token.Register(() => StopOwnedProcess(process));
        var output = process.StandardOutput.ReadToEndAsync();
        var error = process.StandardError.ReadToEndAsync();
        if (standardInput is not null) await process.StandardInput.WriteLineAsync(standardInput.AsMemory(), timeout.Token);
        process.StandardInput.Close();
        try { await process.WaitForExitAsync(timeout.Token); }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested && !lifetime.IsCancellationRequested)
        { throw new TimeoutException("ADB操作超时，请检查设备是否在线及车机上的授权提示。"); }
        return new AdbCommandResult(process.ExitCode, (await output + "\n" + await error).Trim());
    }

    private async Task EnsureServerAsync(CancellationToken token)
    {
        await startLock.WaitAsync(token);
        try
        {
            lifetime.Token.ThrowIfCancellationRequested();
            if (server is { HasExited: false }) return;
            if (options.IsAndroid && Environment.SystemPageSize > 4096)
                throw new PlatformNotSupportedException("当前系统使用16KB内存页，内置标准ADB组件暂不支持。可使用Windows版连接安装；L06兼容连接仍可使用。");
            if (!File.Exists(options.ExecutablePath)) throw new FileNotFoundException("程序中缺少ADB组件，请重新下载完整工具箱。");
            Directory.CreateDirectory(options.StateDirectory);
            var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            port = ((IPEndPoint)listener.LocalEndpoint).Port;
            listener.Stop();
            var info = CreateStartInfo();
            foreach (var value in new[] { "--one-device", "deepal-toolbox-network-only", "-L", $"tcp:{port}", "server", "nodaemon" }) info.ArgumentList.Add(value);
            server = Process.Start(info) ?? throw new IOException("无法启动ADB连接服务。");
            serverOutput = server.StandardOutput.ReadToEndAsync();
            serverError = server.StandardError.ReadToEndAsync();
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token, lifetime.Token);
            timeout.CancelAfter(TimeSpan.FromSeconds(12));
            while (true)
            {
                timeout.Token.ThrowIfCancellationRequested();
                if (server.HasExited) throw new IOException("ADB启动失败：" + await serverError);
                try
                {
                    using var socket = new TcpClient();
                    await socket.ConnectAsync(IPAddress.Loopback, port, timeout.Token);
                    var stream = socket.GetStream();
                    await stream.WriteAsync(Encoding.ASCII.GetBytes("000chost:version"), timeout.Token);
                    var status = new byte[4];
                    await stream.ReadExactlyAsync(status, timeout.Token);
                    if (Encoding.ASCII.GetString(status) == "OKAY") return;
                }
                catch (SocketException) { }
                catch (IOException) { }
                await Task.Delay(100, timeout.Token);
            }
        }
        catch
        {
            if (server is not null) StopOwnedProcess(server);
            throw;
        }
        finally { startLock.Release(); }
    }

    private ProcessStartInfo CreateStartInfo()
    {
        Directory.CreateDirectory(options.StateDirectory);
        var info = new ProcessStartInfo(options.ExecutablePath)
        {
            WorkingDirectory = options.StateDirectory, UseShellExecute = false, CreateNoWindow = true,
            RedirectStandardOutput = true, RedirectStandardError = true, RedirectStandardInput = true
        };
        info.Environment["ADB_MDNS_OPENSCREEN"] = "1";
        info.Environment["ADB_MDNS_AUTO_CONNECT"] = "0";
        info.Environment["ADB_LOCAL_TRANSPORT_MAX_PORT"] = "0";
        info.Environment["ADB_TRACE"] = "";
        if (options.IsAndroid)
        {
            info.Environment["HOME"] = options.StateDirectory;
            var temporary = Path.Combine(options.StateDirectory, "tmp");
            Directory.CreateDirectory(temporary);
            info.Environment["TMPDIR"] = temporary;
        }
        return info;
    }

    private static void StopOwnedProcess(Process process)
    {
        try { if (!process.HasExited) process.Kill(); }
        catch (InvalidOperationException) { }
        catch (System.ComponentModel.Win32Exception) { }
    }

    public async ValueTask DisposeAsync()
    {
        if (Interlocked.Exchange(ref disposed, 1) != 0) return;
        lifetime.Cancel();
        if (server is not null)
        {
            StopOwnedProcess(server);
            try { await server.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(2)); }
            catch (TimeoutException) { }
            server.Dispose();
            server = null;
        }
        lifetime.Dispose();
    }
}
