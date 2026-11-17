using System.Reflection;

// The production model is linked into this host. Reflection lets a missing
// model fail as a behavior test during RED, instead of a compiler error.
var assembly = Assembly.GetExecutingAssembly();
int passed = 0, failed = 0;

Type Model(string name) => assembly.GetType("Deepal.Toolbox.Android.Modules." + name)
    ?? throw new Exception("production model is missing: " + name);
dynamic Choice() => Activator.CreateInstance(Model("ApkInstallChoice"))!;
dynamic State(bool installed, bool running, bool granted, bool supported, string? error = null)
    => Activator.CreateInstance(Model("ShizukuInstallState"), installed, running, granted, supported, error)!;
dynamic ReadyState() => State(true, true, true, true);
dynamic ParseState(string? json) => Model("ShizukuInstallJson").GetMethod("ParseState")!.Invoke(null, [json])!;
void Select(dynamic choice, string destination)
    => choice.Select((dynamic)Enum.Parse(Model("ApkInstallDestination"), destination));
void Expect(bool condition, string message)
{
    if (!condition) throw new Exception(message);
}
void Check(string name, Action body)
{
    try { body(); Console.WriteLine("PASS " + name); passed++; }
    catch (Exception ex)
    {
        while (ex is TargetInvocationException { InnerException: not null }) ex = ex.InnerException;
        Console.WriteLine("FAIL " + name + ": " + ex.Message);
        failed++;
    }
}
void ExpectUnknown(dynamic state)
{
    Expect(!state.Installed && !state.Running && !state.Granted && !state.Supported && !state.Ready,
        "invalid state retained a capability or local installation readiness");
    Expect(!state.Busy && !state.Accepted && !state.Succeeded && state.Phase == "idle" && state.ExitCode is null,
        "invalid state retained an active or successful installation result");
    Expect(!string.IsNullOrWhiteSpace((string?)state.Error), "invalid state did not explain the failure");
}

Check("unknown availability keeps the initial ADB destination", () =>
{
    dynamic choice = Choice();
    Expect(choice.Destination.ToString() == "Adb", "unknown state selected local installation");
    Expect(!choice.State.Ready, "unknown state permits local installation");
});
Check("the first ready refresh selects local only while the user has not selected", () =>
{
    dynamic choice = Choice();
    choice.Apply(State(true, true, false, true));
    Expect(choice.Destination.ToString() == "Adb", "ungranted state selected local installation");
    choice.Apply(ReadyState());
    Expect(choice.Destination.ToString() == "Local" && choice.State.Ready,
        "first available local installation was not selected");
});
Check("explicit ADB before authorization survives the first ready refresh", () =>
{
    dynamic choice = Choice();
    Select(choice, "Adb");
    choice.Apply(ReadyState());
    Expect(choice.Destination.ToString() == "Adb", "authorization replaced the user's ADB selection");
});
Check("explicit ADB after automatic local selection survives revoke and grant", () =>
{
    dynamic choice = Choice();
    choice.Apply(ReadyState());
    Select(choice, "Adb");
    choice.Apply(State(true, false, false, true));
    choice.Apply(ReadyState());
    Expect(choice.Destination.ToString() == "Adb", "a later authorization stole the selected ADB destination");
});
Check("revoked permission disables automatic local without switching to an ADB device", () =>
{
    dynamic choice = Choice();
    choice.Apply(ReadyState());
    choice.Apply(State(true, true, false, true));
    Expect(choice.Destination.ToString() == "Local", "revocation silently changed the installation device");
    Expect(!choice.State.Ready, "revoked permission still permits local installation");
});
Check("stopped Shizuku retains local and reauthorization restores its availability", () =>
{
    dynamic choice = Choice();
    choice.Apply(ReadyState());
    choice.Apply(State(true, false, false, true));
    Expect(choice.Destination.ToString() == "Local" && !choice.State.Ready,
        "stopped Shizuku changed the device or retained readiness");
    choice.Apply(ReadyState());
    Expect(choice.Destination.ToString() == "Local" && choice.State.Ready,
        "reauthorization failed to restore the retained local destination");
});
Check("the user may select local before permission so the UI can offer authorization", () =>
{
    dynamic choice = Choice();
    Select(choice, "Local");
    Expect(choice.Destination.ToString() == "Local" && !choice.State.Ready,
        "unavailable local selection was discarded or enabled");
    choice.Apply(ReadyState());
    choice.Apply(State(true, true, false, true));
    Expect(choice.Destination.ToString() == "Local" && !choice.State.Ready,
        "explicit local was replaced on permission loss");
});
Check("every refresh exposes the latest state while keeping the selected device", () =>
{
    dynamic choice = Choice();
    Select(choice, "Local");
    choice.Apply(ReadyState());
    dynamic revoked = State(true, true, false, true, "permission revoked");
    choice.Apply(revoked);
    Expect(ReferenceEquals((object)choice.State, (object)revoked), "the refreshed state was frozen or ignored");
    Expect(choice.State.Error == "permission revoked" && !choice.State.Ready,
        "the UI cannot see the reason local became unavailable");
    Expect(choice.Destination.ToString() == "Local", "state replacement changed the installation device");
});
Check("readiness requires supported running and granted independently", () =>
{
    (bool installed, bool running, bool granted, bool supported, bool ready)[] cases =
    [
        (true, true, true, true, true),
        (false, true, true, true, true),
        (true, false, true, true, false),
        (true, true, false, true, false),
        (true, true, true, false, false),
        (true, false, false, true, false),
        (true, false, true, false, false),
        (true, true, false, false, false),
        (false, false, false, false, false)
    ];
    foreach (var item in cases)
        Expect(State(item.installed, item.running, item.granted, item.supported).Ready == item.ready,
            "an unsupported, stopped or ungranted state was treated as ready");
});

Check("state JSON reads explicit booleans and the bridge error", () =>
{
    dynamic state = ParseState("""{"installed":true,"running":true,"granted":false,"supported":true,"error":"permission denied"}""");
    Expect(state.Installed && state.Running && !state.Granted && state.Supported && !state.Ready,
        "state booleans were misread");
    Expect(state.Error == "permission denied", "bridge error was lost");
});
Check("absent JSON capabilities are unavailable with idle operation defaults", () =>
{
    dynamic state = ParseState("{}");
    Expect(!state.Installed && !state.Running && !state.Granted && !state.Supported && !state.Ready,
        "an absent capability was treated as available");
    Expect(!state.Busy && !state.Accepted && state.Phase == "idle" && state.ExitCode is null && !state.Succeeded,
        "an empty snapshot acquired an operation or success");
    Expect(state.CleanupComplete, "an idle snapshot incorrectly reports cleanup still pending");
});
Check("busy operation JSON preserves the operation identity and progress", () =>
{
    dynamic state = ParseState("""{"installed":true,"running":true,"granted":true,"supported":true,"busy":true,"operationId":"install-42","phase":"installing","status":"正在安装","exitCode":null,"output":"write started","cleanupComplete":false,"accepted":true}""");
    Expect(state.Ready && state.Busy && state.Accepted, "busy or authorization state was lost");
    Expect(state.OperationId == "install-42" && state.Phase == "installing" && state.Status == "正在安装",
        "operation identity or progress was lost");
    Expect(state.ExitCode is null && state.Output == "write started" && !state.CleanupComplete && !state.Succeeded,
        "an unfinished operation was misread as complete");
});
Check("different operation identities remain distinguishable across refreshes", () =>
{
    dynamic previous = ParseState("""{"operationId":"older-operation","phase":"succeeded","exitCode":0,"cleanupComplete":true}""");
    dynamic current = ParseState("""{"operationId":"current-operation","phase":"installing","busy":true,"cleanupComplete":false}""");
    Expect(previous.OperationId == "older-operation" && current.OperationId == "current-operation",
        "operation identity was omitted or replaced");
    Expect(previous.OperationId != current.OperationId && !current.Succeeded,
        "the current operation inherited an older successful result");
});
Check("only nonbusy succeeded phase zero exit and completed cleanup report success", () =>
{
    (string json, bool succeeded)[] cases =
    [
        ("""{"phase":"succeeded","exitCode":0,"cleanupComplete":true}""", true),
        ("""{"busy":true,"phase":"succeeded","exitCode":0,"cleanupComplete":true}""", false),
        ("""{"phase":"succeeded","exitCode":1,"cleanupComplete":true}""", false),
        ("""{"phase":"succeeded","exitCode":0,"cleanupComplete":false}""", false),
        ("""{"phase":"succeeded","exitCode":null,"cleanupComplete":true}""", false),
        ("""{"phase":"failed","exitCode":0,"cleanupComplete":true}""", false),
        ("""{"phase":"cancelled","exitCode":0,"cleanupComplete":true}""", false),
        ("""{"phase":"connecting","exitCode":0,"cleanupComplete":true}""", false),
        ("""{"phase":"installing","exitCode":0,"cleanupComplete":true}""", false),
        ("""{"success":true}""", false)
    ];
    foreach (var item in cases)
        Expect(ParseState(item.json).Succeeded == item.succeeded,
            "terminal result was inferred without all success conditions: " + item.json);
});
Check("nullable optional text and exitCode do not throw or invent a result", () =>
{
    dynamic state = ParseState("""{"error":null,"operationId":null,"phase":null,"status":null,"exitCode":null,"output":null}""");
    Expect(state.Error is null && state.OperationId is null && state.Status is null && state.Output is null,
        "nullable text acquired an invented value");
    Expect(state.Phase == "idle" && state.ExitCode is null && !state.Succeeded,
        "nullable operation fields acquired a successful terminal result");
});
Check("non-object JSON and malformed JSON fail closed without type exceptions", () =>
{
    foreach (string? json in new string?[] { null, "", " ", "{", "null", "[]", "[{}]", "4", "true", "\"text\"" })
        ExpectUnknown(ParseState(json));
});
Check("wrong boolean field types reject the entire snapshot", () =>
{
    string[] names = ["installed", "running", "granted", "supported", "busy", "cleanupComplete", "accepted"];
    string[] invalidValues = ["\"true\"", "1", "null", "[]", "{}"];
    foreach (var name in names)
        foreach (var value in invalidValues)
            ExpectUnknown(ParseState("{\"installed\":true,\"running\":true,\"granted\":true,\"supported\":true,\"" + name + "\":" + value + "}"));
});
Check("wrong text field types reject a snapshot even when it claims success", () =>
{
    string[] names = ["error", "operationId", "phase", "status", "output"];
    string[] invalidValues = ["true", "123", "[]", "{}"];
    foreach (var name in names)
        foreach (var value in invalidValues)
            ExpectUnknown(ParseState("{\"phase\":\"succeeded\",\"exitCode\":0,\"cleanupComplete\":true,\"" + name + "\":" + value + "}"));
});
Check("exitCode must be an integer and cannot coerce a successful result", () =>
{
    foreach (var value in new[] { "\"0\"", "false", "0.5", "2147483648", "[]", "{}" })
        ExpectUnknown(ParseState("{\"phase\":\"succeeded\",\"exitCode\":" + value + ",\"cleanupComplete\":true}"));
});
Check("invalid snapshots disable a retained local destination without fallback", () =>
{
    dynamic choice = Choice();
    choice.Apply(ReadyState());
    choice.Apply(ParseState("[]"));
    Expect(choice.Destination.ToString() == "Local" && !choice.State.Ready,
        "malformed refresh changed the device or left local installation available");
});

var operationCounts = await LocalInstallOperationTests.RunAsync();
passed += operationCounts.Passed;
failed += operationCounts.Failed;
var boundedCounts = await BoundedInstallCallsTests.RunAsync();
passed += boundedCounts.Passed;
failed += boundedCounts.Failed;
Console.WriteLine($"ApkInstallStateTests: {passed} passed, {failed} failed");
return failed == 0 ? 0 : 1;
