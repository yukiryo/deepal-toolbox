using System.Text.Json;

namespace Deepal.Toolbox.Android.Modules;

internal enum ApkInstallDestination { Local, Adb }

internal sealed record ShizukuInstallState(
    bool Installed, bool Running, bool Granted, bool Supported, string? Error)
{
    public static ShizukuInstallState Unknown { get; } = new(false, false, false, false, null);

    public bool Ready => Supported && Running && Granted;
    public bool Busy { get; init; }
    public string? OperationId { get; init; }
    public string Phase { get; init; } = "idle";
    public string? Status { get; init; }
    public int? ExitCode { get; init; }
    public string? Output { get; init; }
    public bool CleanupComplete { get; init; } = true;
    public bool Accepted { get; init; }
    public bool Succeeded => !Busy && Phase == "succeeded" && ExitCode == 0 && CleanupComplete;
}

internal sealed class ApkInstallChoice
{
    private bool userSelected;

    public ApkInstallDestination Destination { get; private set; } = ApkInstallDestination.Adb;
    public ShizukuInstallState State { get; private set; } = ShizukuInstallState.Unknown;

    public void Apply(ShizukuInstallState state)
    {
        ArgumentNullException.ThrowIfNull(state);
        State = state;
        if (!userSelected && state.Ready) Destination = ApkInstallDestination.Local;
    }

    public void Select(ApkInstallDestination destination)
    {
        Destination = destination;
        userSelected = true;
    }
}

internal static class ShizukuInstallJson
{
    public static ShizukuInstallState ParseState(string json)
    {
        try
        {
            using var document = JsonDocument.Parse(json);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
                throw new JsonException("Expected an installation state object.");

            return new ShizukuInstallState(
                ReadBool(root, "installed"), ReadBool(root, "running"),
                ReadBool(root, "granted"), ReadBool(root, "supported"), ReadString(root, "error"))
            {
                Busy = ReadBool(root, "busy"),
                OperationId = ReadString(root, "operationId"),
                Phase = ReadString(root, "phase") ?? "idle",
                Status = ReadString(root, "status"),
                ExitCode = ReadExitCode(root),
                Output = ReadString(root, "output"),
                CleanupComplete = ReadBool(root, "cleanupComplete", true),
                Accepted = ReadBool(root, "accepted")
            };
        }
        catch (Exception ex) when (ex is JsonException or ArgumentException)
        {
            return ShizukuInstallState.Unknown with { Error = "安装状态数据格式不正确，请重试。" };
        }
    }

    private static bool ReadBool(JsonElement root, string name, bool fallback = false)
    {
        if (!root.TryGetProperty(name, out var value)) return fallback;
        return value.ValueKind switch
        {
            JsonValueKind.True => true,
            JsonValueKind.False => false,
            _ => throw new JsonException("Invalid installation state boolean: " + name)
        };
    }

    private static string? ReadString(JsonElement root, string name)
    {
        if (!root.TryGetProperty(name, out var value) || value.ValueKind == JsonValueKind.Null) return null;
        if (value.ValueKind == JsonValueKind.String) return value.GetString();
        throw new JsonException("Invalid installation state text: " + name);
    }

    private static int? ReadExitCode(JsonElement root)
    {
        if (!root.TryGetProperty("exitCode", out var value) || value.ValueKind == JsonValueKind.Null) return null;
        if (value.ValueKind == JsonValueKind.Number && value.TryGetInt32(out var exitCode)) return exitCode;
        throw new JsonException("Invalid installation exit code.");
    }
}
