using System.Reflection;
using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using Deepal.Toolbox.Core.Adb;

var failed = 0;
var tests = new (string, Action)[]
{
    ("IPv4 endpoint behavior remains unchanged", () => Equal("127.0.0.1:5555", new AdbEndpoint("127.0.0.1",5555).Address)),
    ("Global IPv6 is normalized and bracketed exactly once", () => Equal("[2001:db8::1]:5555",new AdbEndpoint("2001:0DB8:0:0:0:0:0:1",5555).Address)),
    ("Link-local target without scope is rejected before connecting", () => Reject(() => new AdbEndpoint("fe80::1",5555).Validate())),
    ("IPv6 bracket input is normalized without treating port as host", () => Equal("fe80::1%7", Normalize("[FE80:0:0:0:0:0:0:1%7]"))),
    ("A selected interface supplies missing link-local scope", () => Equal("fe80::1%7", Call("NormalizeForInterface", "fe80::1",7))),
    ("Selected interface never overwrites an explicit scope", () => Equal("fe80::1%8", Call("NormalizeForInterface", "fe80::1%8",7))),
    ("Different scopes are different targets", () => Equal(false, Call("SameHost","fe80::1%7","fe80::1%8"))),
    ("Equivalent IPv6 spelling is the same target", () => Equal(true,Call("SameHost","[FE80:0:0:0:0:0:0:1%7]","fe80::1%7"))),
    ("Host input containing a port is rejected", () => Reject(() => Normalize("[::1]:5555"))),
    ("Zero interface cannot supply missing scope", () => Reject(() => Call("NormalizeForInterface","fe80::1",0))),
    ("Network selection retains an interface identifier", () => Equal(typeof(int),typeof(NetworkSubnet).GetProperty("InterfaceIndex")?.PropertyType)),
    ("L06 compatibility connects over a real IPv6 loopback socket", () => ConnectLegacyIpv6Async().GetAwaiter().GetResult()),
};
foreach(var (name, test) in tests)
{
    try { test(); Console.WriteLine("PASS "+name); }
    catch(Exception error) { failed++; Console.WriteLine("FAIL "+name+": "+error.GetBaseException().Message); }
}
Console.WriteLine($"{tests.Length-failed}/{tests.Length} passed");
return failed==0?0:1;

static object? Call(string method, params object[] values)
{
    var type=typeof(AdbEndpoint).Assembly.GetType("Deepal.Toolbox.Core.Adb.AdbIpAddress")
        ?? throw new Exception("IPv6 address normalization is not implemented");
    try { return type.GetMethods().Single(m=>m.Name==method).Invoke(null,values); }
    catch(TargetInvocationException error) { throw error.InnerException!; }
}
static object? Normalize(string text)=>Call("Normalize",text);
static void Equal(object? expected,object? actual)
{ if(!Equals(expected,actual)) throw new Exception($"expected {expected}, got {actual}"); }
static void Reject(Action operation)
{
    try { operation(); }
    catch(ArgumentException) { return; }
    throw new Exception("An invalid IPv6 address or missing scope was accepted");
}

static async Task ConnectLegacyIpv6Async()
{
    using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(12));
    using var listener = new TcpListener(IPAddress.IPv6Loopback, 0);
    listener.Start();
    var port = ((IPEndPoint)listener.LocalEndpoint).Port;
    var fixture = Task.Run(async () =>
    {
        using var peer = await listener.AcceptTcpClientAsync(deadline.Token);
        var stream = peer.GetStream();
        var header = new byte[24];
        await stream.ReadExactlyAsync(header, deadline.Token);
        Equal(0x4e584e43u,BinaryPrimitives.ReadUInt32LittleEndian(header));
        var length = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(12)));
        var payload = new byte[(length+3)&~3];
        await stream.ReadExactlyAsync(payload, deadline.Token);
        var banner = "device::\0"u8.ToArray();
        var response = new byte[24+((banner.Length+3)&~3)];
        BinaryPrimitives.WriteUInt32LittleEndian(response,0x4e584e43u);
        BinaryPrimitives.WriteUInt32LittleEndian(response.AsSpan(4),0x01000000);
        BinaryPrimitives.WriteUInt32LittleEndian(response.AsSpan(8),65536);
        BinaryPrimitives.WriteUInt32LittleEndian(response.AsSpan(12),(uint)banner.Length);
        BinaryPrimitives.WriteUInt32LittleEndian(response.AsSpan(16),(uint)banner.Sum(b=>(int)b));
        BinaryPrimitives.WriteUInt32LittleEndian(response.AsSpan(20),0x4e584e43u^uint.MaxValue);
        banner.CopyTo(response,24);
        await stream.WriteAsync(response,deadline.Token);
    },deadline.Token);
    var parent=Path.GetFullPath(Path.Combine(Path.GetTempPath(),"DeepalToolboxIpv6EndpointTests"));
    var state=Path.GetFullPath(Path.Combine(parent,Guid.NewGuid().ToString("N")));
    try
    {
        await using var client = new L06AdbClient(state);
        await client.ConnectAsync(new AdbEndpoint("::1",port),deadline.Token);
        Equal(true,client.IsConnected);
        await fixture;
    }
    finally
    {
        listener.Stop();
        deadline.Cancel();
        if (Directory.Exists(state) && state.StartsWith(parent+Path.DirectorySeparatorChar,StringComparison.OrdinalIgnoreCase))
            Directory.Delete(state,true);
        try { await fixture; } catch(OperationCanceledException) { }
    }
}
