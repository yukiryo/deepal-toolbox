using System.Text.Json;
using System.Text.Json.Serialization;

namespace Deepal.Toolbox.Android.Modules;

internal sealed record AutoScaleApp(string PackageName, string Label);

internal sealed record AutoScaleRule(
    [property: JsonPropertyName("packageName")] string PackageName,
    [property: JsonPropertyName("appLabel")] string AppLabel,
    [property: JsonPropertyName("scalePercent")] int ScalePercent);

internal sealed record AutoScaleState(
    bool Supported,
    bool ShizukuInstalled,
    bool ShizukuRunning,
    bool PermissionGranted,
    bool Enabled,
    bool Connected,
    string? PackageName,
    string? AppLabel,
    int ScalePercent,
    string? Status,
    string? Error,
    bool PendingRestore,
    bool Active,
    IReadOnlyList<AutoScaleRule> Rules,
    string? ActivePackageName,
    string? ActiveAppLabel,
    int ActiveScalePercent)
{
    public static AutoScaleState Unknown { get; } = new(false, false, false, false, false, false,
        null, null, 100, null, null, false, false, [], null, null, 100);

    // A failed read must not replace a previously loaded list with Unknown's empty list.
    public bool HasSettings { get; init; }
}

internal sealed class AutoScaleRuleDraft
{
    public AutoScaleApp App { get; }
    public int ScalePercent { get; set; }

    public AutoScaleRuleDraft(AutoScaleApp app)
    {
        App = app;
        ScalePercent = 100;
    }

    public AutoScaleRuleDraft(AutoScaleRule rule)
    {
        App = new(rule.PackageName, rule.AppLabel);
        ScalePercent = rule.ScalePercent;
    }

    public IReadOnlyList<AutoScaleRule> ApplyTo(IReadOnlyList<AutoScaleRule> rules)
    {
        var replacement = new AutoScaleRule(App.PackageName, App.Label, ScalePercent);
        AutoScaleJson.ValidateRule(replacement);
        var index = -1;
        var updated = rules.ToList();
        for (var i = 0; i < updated.Count; i++)
            if (updated[i].PackageName == App.PackageName) { index = i; break; }
        if (index < 0) updated.Add(replacement);
        else updated[index] = replacement;
        return updated.ToArray();
    }
}

internal static class AutoScaleDetent
{
    public static IReadOnlyList<int> CommonPercentages { get; } = [25, 50, 100, 150, 200];
    public const int CaptureDistance = 1;
    public const int ReleaseDistance = 2;

    public static int Normalize(float value)
        => Math.Clamp((int)MathF.Round(value, MidpointRounding.AwayFromZero), 25, 200);

    internal static int? NearestCommon(int percent)
    {
        int? nearest = null;
        var distance = int.MaxValue;
        foreach (var candidate in CommonPercentages.Skip(1))
        {
            var candidateDistance = Math.Abs(candidate - percent);
            if (candidateDistance < distance)
            {
                nearest = candidate;
                distance = candidateDistance;
            }
        }
        var firstDistance = Math.Abs(CommonPercentages[0] - percent);
        return firstDistance <= distance ? CommonPercentages[0] : nearest;
    }

    internal static bool CrossesCommon(int previousPercent, int currentPercent)
    {
        if (previousPercent == currentPercent) return false;
        return CommonPercentages.Any(percent =>
            (previousPercent < percent && percent <= currentPercent) ||
            (currentPercent <= percent && percent < previousPercent));
    }

    internal static float MarkerX(int percent, float trackStart, float trackWidth)
        => trackStart + trackWidth * (percent - CommonPercentages[0]) /
        (float)(CommonPercentages[^1] - CommonPercentages[0]);
}

internal readonly record struct AutoScaleDetentStep(int Percent, bool Click);

internal sealed class AutoScaleDetentState
{
    private int lastPercent;
    private int? latchedPercent;

    public AutoScaleDetentState(float initialPercent)
    {
        Reset(initialPercent);
    }

    public void Reset(float value)
    {
        lastPercent = AutoScaleDetent.Normalize(value);
        latchedPercent = null;
    }

    public AutoScaleDetentStep Advance(float rawValue)
    {
        var current = AutoScaleDetent.Normalize(rawValue);
        var previous = lastPercent;
        lastPercent = current;

        if (latchedPercent is int latched)
        {
            if (Math.Abs(current - latched) <= AutoScaleDetent.ReleaseDistance)
                return new(latched, false);
            latchedPercent = null;
            return new(current, false);
        }

        var nearest = AutoScaleDetent.NearestCommon(current);
        if (nearest is int anchor && Math.Abs(current - anchor) <= AutoScaleDetent.CaptureDistance)
        {
            latchedPercent = anchor;
            return new(anchor, true);
        }

        return new(current, AutoScaleDetent.CrossesCommon(previous, current));
    }
}

internal static class AutoScaleJson
{
    public static AutoScaleState ParseState(string json)
    {
        try
        {
            using var document = JsonDocument.Parse(json);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
                throw new InvalidOperationException("状态数据格式不正确。");
            var package = ReadString(root, "packageName");
            var label = ReadString(root, "appLabel");
            var percent = Math.Clamp(ReadInt(root, "scalePercent", 100), 25, 200);
            var hasNewRules = root.TryGetProperty("rules", out var rulesJson);
            var hasSettings = hasNewRules || (root.TryGetProperty("packageName", out var legacyPackage) && legacyPackage.ValueKind == JsonValueKind.String);
            var rules = hasNewRules ? ParseRules(rulesJson) : LegacyRules(package, label, percent);
            var active = ReadBool(root, "active");
            var activePackage = active ? ReadString(root, hasNewRules ? "activePackageName" : "packageName") : null;
            var activeLabel = active ? ReadString(root, hasNewRules ? "activeAppLabel" : "appLabel") : null;
            var activePercent = active ? hasNewRules ? ReadInt(root, "activeScalePercent", 0) : percent : 100;
            if (string.IsNullOrWhiteSpace(activePackage) || activePercent is < 25 or > 200)
            {
                active = false;
                activePackage = activeLabel = null;
                activePercent = 100;
            }
            return new AutoScaleState(
                ReadBool(root, "supported"), ReadBool(root, "shizukuInstalled"),
                ReadBool(root, "shizukuRunning"), ReadBool(root, "permissionGranted"),
                ReadBool(root, "enabled"), ReadBool(root, "connected"),
                package, label, percent,
                ReadString(root, "status"), ReadString(root, "error"),
                ReadBool(root, "pendingRestore"), active, rules,
                activePackage, activeLabel, activePercent) { HasSettings = hasSettings };
        }
        catch (Exception exception) when (exception is JsonException or InvalidOperationException)
        {
            return AutoScaleState.Unknown with { Error = "状态数据格式不正确，请重试。" };
        }
    }

    public static string SerializeRules(IReadOnlyList<AutoScaleRule> rules)
    {
        var packages = new HashSet<string>(StringComparer.Ordinal);
        foreach (var rule in rules)
        {
            ValidateRule(rule);
            if (!packages.Add(rule.PackageName)) throw new InvalidOperationException("同一个应用只能添加一次。");
        }
        return JsonSerializer.Serialize(rules);
    }

    internal static void ValidateRule(AutoScaleRule rule)
    {
        if (string.IsNullOrWhiteSpace(rule.PackageName) || rule.PackageName.Length > 255 || rule.PackageName != rule.PackageName.Trim())
            throw new InvalidOperationException("应用数据格式不正确，请重新选择。");
        if (rule.ScalePercent is < 25 or > 200)
            throw new InvalidOperationException("缩放比例应为 25%–200%。");
    }

    private static IReadOnlyList<AutoScaleRule> ParseRules(JsonElement json)
    {
        if (json.ValueKind != JsonValueKind.Array) throw new InvalidOperationException("应用列表格式不正确。");
        var rules = new List<AutoScaleRule>();
        var packages = new HashSet<string>(StringComparer.Ordinal);
        foreach (var item in json.EnumerateArray())
        {
            if (item.ValueKind != JsonValueKind.Object) throw new InvalidOperationException("应用数据格式不正确。");
            var package = ReadString(item, "packageName") ?? "";
            var label = ReadString(item, "appLabel");
            var rule = new AutoScaleRule(package, string.IsNullOrWhiteSpace(label) ? package : label, ReadInt(item, "scalePercent", 0));
            ValidateRule(rule);
            if (!packages.Add(rule.PackageName)) throw new InvalidOperationException("应用列表含有重复项。");
            rules.Add(rule);
        }
        return rules.ToArray();
    }

    private static IReadOnlyList<AutoScaleRule> LegacyRules(string? package, string? label, int percent)
        => string.IsNullOrWhiteSpace(package) ? [] : [new(package, string.IsNullOrWhiteSpace(label) ? package : label, percent)];

    public static IReadOnlyList<AutoScaleApp> ParseApps(string json)
    {
        try
        {
            using var document = JsonDocument.Parse(json);
            if (document.RootElement.ValueKind != JsonValueKind.Array)
                throw new InvalidOperationException("应用列表格式不正确。");
            var apps = new List<AutoScaleApp>();
            foreach (var item in document.RootElement.EnumerateArray())
            {
                var packageName = ReadString(item, "packageName");
                if (string.IsNullOrWhiteSpace(packageName)) continue;
                apps.Add(new AutoScaleApp(packageName, ReadString(item, "label") ?? packageName));
            }
            return apps;
        }
        catch (Exception exception) when (exception is JsonException or InvalidOperationException)
        {
            throw new InvalidOperationException("应用列表格式不正确，请重试。");
        }
    }

    private static bool ReadBool(JsonElement element, string name)
        => element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.True;

    private static string? ReadString(JsonElement element, string name)
        => element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString()
            : null;

    private static int ReadInt(JsonElement element, string name, int fallback)
        => element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number && value.TryGetInt32(out var result) ? result : fallback;
}
