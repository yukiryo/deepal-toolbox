using System.Text.Json;

namespace Deepal.Toolbox.Android.Modules;

internal sealed record HudLyricsState(
    bool Enabled,
    bool NotificationAccess,
    bool Running,
    bool DsiConnected,
    bool FocusGranted,
    string? PackageName,
    string? AppLabel,
    string? SongTitle,
    string? Artist,
    string? Album,
    string? LyricState,
    string? CurrentLyric,
    string? NextLyric,
    string? Next2Lyric,
    bool Cached,
    string? LyricsMessage,
    string? DsiError,
    string? LastError)
{
    public static HudLyricsState Unknown { get; } = new(false, false, false, false, false,
        null, null, null, null, null, "waiting", null, null, null, false,
        null, null, "状态读取失败，请重试。");
}

internal static class HudLyricsJson
{
    public static HudLyricsState ParseState(string json)
    {
        try
        {
            using var document = JsonDocument.Parse(json);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
                throw new InvalidOperationException("状态数据格式不正确。");
            return new HudLyricsState(
                ReadBool(root, "enabled"),
                ReadBool(root, "notificationAccess"),
                ReadBool(root, "running"),
                ReadBool(root, "dsiConnected"),
                ReadBool(root, "focusGranted"),
                ReadString(root, "targetPackage"),
                ReadString(root, "appLabel"),
                ReadString(root, "songTitle"),
                ReadString(root, "artist"),
                ReadString(root, "album"),
                ReadString(root, "lyricState") ?? "waiting",
                ReadString(root, "currentLyric"),
                ReadString(root, "nextLyric"),
                ReadString(root, "next2Lyric"),
                ReadBool(root, "cached"),
                ReadString(root, "lyricsMessage"),
                ReadString(root, "dsiError"),
                ReadString(root, "lastError"));
        }
        catch (Exception exception) when (exception is JsonException or InvalidOperationException)
        {
            return HudLyricsState.Unknown;
        }
    }

    private static bool ReadBool(JsonElement element, string name)
        => element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.True;

    private static string? ReadString(JsonElement element, string name)
        => element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString()
            : null;
}
