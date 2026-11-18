using Deepal.Toolbox.Android.Modules;

var passed = 0;
var failed = 0;

void Check(string name, Action body)
{
    try
    {
        body();
        passed++;
        Console.WriteLine("PASS " + name);
    }
    catch (Exception error)
    {
        failed++;
        Console.WriteLine("FAIL " + name + ": " + error.Message);
    }
}

void Expect(bool condition, string message)
{
    if (!condition) throw new InvalidOperationException(message);
}

Check("parses active hud lyric state", () =>
{
    var state = HudLyricsJson.ParseState("""
        {
          "enabled": true,
          "notificationAccess": true,
          "running": true,
          "dsiConnected": true,
          "focusGranted": true,
          "targetPackage": "com.example.player",
          "appLabel": "示例音乐",
          "songTitle": "晴天",
          "artist": "周杰伦",
          "album": "叶惠美",
          "lyricState": "ready",
          "currentLyric": "故事的小黄花",
          "nextLyric": "从出生那年就飘着",
          "next2Lyric": "童年的荡秋千",
          "cached": true,
          "lastError": ""
        }
        """);
    Expect(state.Enabled && state.NotificationAccess && state.Running, "switch state lost");
    Expect(state.DsiConnected && state.FocusGranted, "HUD channel state lost");
    Expect(state.SongTitle == "晴天" && state.Artist == "周杰伦", "track metadata lost");
    Expect(state.CurrentLyric == "故事的小黄花", "current lyric lost");
    Expect(state.NextLyric == "从出生那年就飘着", "next lyric lost");
    Expect(state.Cached, "cache flag lost");
});

Check("invalid state becomes readable unknown", () =>
{
    var state = HudLyricsJson.ParseState("not json");
    Expect(!state.Enabled && !state.Running, "invalid state enabled the bridge");
    Expect(!string.IsNullOrWhiteSpace(state.LastError), "invalid state had no readable error");
});

Check("missing optional fields use safe defaults", () =>
{
    var state = HudLyricsJson.ParseState("""{"enabled":true,"notificationAccess":false}""");
    Expect(state.Enabled && !state.NotificationAccess, "boolean defaults mismatch");
    Expect(state.LyricState == "waiting", "lyric state default mismatch");
    Expect(!state.Cached, "cache default mismatch");
});

Console.WriteLine($"RESULT {passed} passed, {failed} failed");
return failed == 0 ? 0 : 1;
