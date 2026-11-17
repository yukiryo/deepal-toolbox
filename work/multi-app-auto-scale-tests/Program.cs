using System.Collections;
using System.Reflection;
using System.Text.Json;
using Deepal.Toolbox.Android.Modules;

var passed = 0;
var failed = 0;
void Expect(bool condition, string message)
{
    if (!condition) throw new InvalidOperationException(message);
}
void Check(string name, Action body)
{
    try { body(); passed++; Console.WriteLine("PASS " + name); }
    catch (Exception exception) { failed++; Console.WriteLine("FAIL " + name + ": " + exception.Message); }
}
object Property(object value, string name)
{
    var property = value.GetType().GetProperty(name);
    Expect(property is not null, name + " is missing from the parsed production state");
    return property!.GetValue(value)!;
}
(string Package, string Label, int Percent)[] Rules(AutoScaleState state)
    => RuleValues(Property(state, "Rules"));
(string Package, string Label, int Percent)[] RuleValues(object rules)
    => ((IEnumerable)rules).Cast<object>().Select(rule =>
        ((string)Property(rule, "PackageName"), (string)Property(rule, "AppLabel"), (int)Property(rule, "ScalePercent"))).ToArray();
object Draft(object appOrRule)
{
    var type = typeof(AutoScaleJson).Assembly.GetType("Deepal.Toolbox.Android.Modules.AutoScaleRuleDraft");
    Expect(type is not null, "independent per-application editing is missing from production models");
    return Activator.CreateInstance(type!, [appOrRule])!;
}
object ApplyDraft(object draft, AutoScaleState state)
    => draft.GetType().GetMethod("ApplyTo")!.Invoke(draft, [Property(state, "Rules")])!;

Check("new state keeps two applications with their independent saved percentages", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"enabled":true,"rules":[
          {"packageName":"app.alpha","appLabel":"甲应用","scalePercent":65},
          {"packageName":"app.beta","appLabel":"乙应用","scalePercent":145}]}
        """);
    var rules = Rules(state);
    Expect(rules.Length == 2 && rules[0] == ("app.alpha", "甲应用", 65) && rules[1] == ("app.beta", "乙应用", 145),
        "the returned rule list lost an application or reused another application's percentage");
});
Check("legacy single application remains one saved rule", () =>
{
    var rules = Rules(AutoScaleJson.ParseState("""
        {"supported":true,"packageName":"app.legacy","appLabel":"原应用","scalePercent":73,"enabled":true}
        """));
    Expect(rules.Length == 1 && rules[0] == ("app.legacy", "原应用", 73), "legacy settings were lost or reset");
});
Check("an explicit empty new list never revives a removed legacy application", () =>
{
    var rules = Rules(AutoScaleJson.ParseState("""
        {"supported":true,"rules":[],"packageName":"app.legacy","scalePercent":73}
        """));
    Expect(rules.Length == 0, "a deliberately emptied list was migrated again");
});
Check("actual active application is independent of the first saved application", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"enabled":true,"active":true,"packageName":"app.alpha","appLabel":"甲应用","scalePercent":65,
         "rules":[{"packageName":"app.alpha","appLabel":"甲应用","scalePercent":65},
                  {"packageName":"app.beta","appLabel":"乙应用","scalePercent":145}],
         "activePackageName":"app.beta","activeAppLabel":"乙应用","activeScalePercent":145}
        """);
    Expect((string)Property(state, "ActivePackageName") == "app.beta" &&
           (string)Property(state, "ActiveAppLabel") == "乙应用" && (int)Property(state, "ActiveScalePercent") == 145,
        "active text would display saved application A while B is being scaled");
});
Check("inactive state discards stale active application metadata", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"active":false,"rules":[],"activePackageName":"app.old","activeAppLabel":"旧应用","activeScalePercent":42}
        """);
    Expect(Property(state, "ActivePackageName") is null && Property(state, "ActiveAppLabel") is null,
        "inactive state still describes a previously active application");
});
Check("malformed rule array cannot be shown as a successfully loaded empty list", () =>
{
    var state = AutoScaleJson.ParseState("""{"supported":true,"rules":{"packageName":"app.alpha"}}""");
    Expect(!string.IsNullOrWhiteSpace(state.Error), "invalid new-list data silently became a valid old state");
});
Check("duplicate package entries are rejected before the UI can replace the list", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"rules":[{"packageName":"app.alpha","appLabel":"A","scalePercent":65},
                                    {"packageName":"app.alpha","appLabel":"A2","scalePercent":145}]}
        """);
    Expect(!string.IsNullOrWhiteSpace(state.Error), "duplicate rules could produce ambiguous per-app scaling");
});
Check("an invalid saved rule percentage is rejected instead of silently clamping it", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"rules":[{"packageName":"app.alpha","appLabel":"A","scalePercent":201}]}
        """);
    Expect(!string.IsNullOrWhiteSpace(state.Error), "a corrupt percentage was silently accepted");
});
Check("100 percent remains a real saved rule", () =>
{
    var rules = Rules(AutoScaleJson.ParseState("""
        {"supported":true,"rules":[{"packageName":"app.original","appLabel":"原大小","scalePercent":100}]}
        """));
    Expect(rules.Length == 1 && rules[0].Percent == 100, "100 percent disappeared from the user's saved list");
});
Check("legacy active state retains its confirmed active percentage", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"enabled":true,"active":true,"packageName":"app.legacy","appLabel":"原应用","scalePercent":73}
        """);
    Expect((string)Property(state, "ActivePackageName") == "app.legacy" && (int)Property(state, "ActiveScalePercent") == 73,
        "the old protocol no longer describes its active application");
});
Check("a new active flag without actual metadata never borrows the first saved rule", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"enabled":true,"active":true,"packageName":"app.alpha","appLabel":"A","scalePercent":65,
         "rules":[{"packageName":"app.alpha","appLabel":"A","scalePercent":65}]}
        """);
    Expect(!state.Active && Property(state, "ActivePackageName") is null,
        "an incomplete active snapshot could be displayed as a confirmed 100 percent application");
});
Check("an active percentage outside the supported range is not reported as confirmed scaling", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"enabled":true,"active":true,"rules":[],
         "activePackageName":"app.alpha","activeAppLabel":"A","activeScalePercent":201}
        """);
    Expect(!state.Active, "a corrupt actual percentage was clamped and reported as confirmed");
});
Check("runtime errors retain valid saved settings but parse failures do not offer an empty replacement", () =>
{
    var runtimeFailure = AutoScaleJson.ParseState("""
        {"supported":true,"error":"service unavailable","rules":[{"packageName":"app.alpha","appLabel":"A","scalePercent":65}]}
        """);
    var parseFailure = AutoScaleJson.ParseState("not-json");
    Expect((bool)Property(runtimeFailure, "HasSettings") && Rules(runtimeFailure).Single().Percent == 65 &&
           !(bool)Property(parseFailure, "HasSettings") && !string.IsNullOrWhiteSpace(parseFailure.Error),
        "an unavailable service erased saved rules, or an invalid read looked like an authoritative empty list");
});
Check("a valid partial failure object is not an authoritative empty application list", () =>
{
    var partial = AutoScaleJson.ParseState("""{"supported":false,"active":false,"status":"状态读取失败"}""");
    var empty = AutoScaleJson.ParseState("{}");
    var explicitEmpty = AutoScaleJson.ParseState("""{"supported":true,"rules":[]}""");
    Expect(!(bool)Property(partial, "HasSettings") && partial.Status == "状态读取失败" &&
           !(bool)Property(empty, "HasSettings") && (bool)Property(explicitEmpty, "HasSettings"),
        "a valid JSON error object could erase the last good list, or explicit deletion lost its authority");
});
Check("existing launchable-app JSON still falls back to package name", () =>
{
    var apps = AutoScaleJson.ParseApps("""[{"packageName":"app.alpha"},{"packageName":"app.beta","label":"乙应用"}]""");
    Expect(apps.Count == 2 && apps[0].Label == "app.alpha" && apps[1].Label == "乙应用", "existing app selection changed");
});
Check("new application draft starts at 100 percent without inheriting another row", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"rules":[{"packageName":"app.alpha","appLabel":"A","scalePercent":65}]}
        """);
    var draft = Draft(new AutoScaleApp("app.beta", "B"));
    Expect((int)Property(draft, "ScalePercent") == 100, "new application inherited the existing application's 65 percent");
    var saved = RuleValues(ApplyDraft(draft, state));
    Expect(saved.Length == 2 && saved[0].Percent == 65 && saved[1] == ("app.beta", "B", 100),
        "saving the new draft replaced an existing application or changed its percentage");
    Expect(Rules(state).Length == 1, "building an edit submission mutated authoritative settings before success");
});
Check("cancelled per-application editing cannot mutate the saved rule list", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"rules":[{"packageName":"app.alpha","appLabel":"A","scalePercent":65},
                                    {"packageName":"app.beta","appLabel":"B","scalePercent":145}]}
        """);
    var originalRule = ((IEnumerable)Property(state, "Rules")).Cast<object>().First();
    var draft = Draft(originalRule);
    draft.GetType().GetProperty("ScalePercent")!.SetValue(draft, 120);
    var unchanged = Rules(state);
    Expect(unchanged.Length == 2 && unchanged[0].Percent == 65 && unchanged[1].Percent == 145,
        "moving an unconfirmed slider changed saved settings");
});
Check("saving one edited application preserves another application's independent percentage", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"rules":[{"packageName":"app.alpha","appLabel":"A","scalePercent":65},
                                    {"packageName":"app.beta","appLabel":"B","scalePercent":145}]}
        """);
    var originalRule = ((IEnumerable)Property(state, "Rules")).Cast<object>().First();
    var draft = Draft(originalRule);
    draft.GetType().GetProperty("ScalePercent")!.SetValue(draft, 120);
    var saved = RuleValues(ApplyDraft(draft, state));
    Expect(saved.Length == 2 && saved[0] == ("app.alpha", "A", 120) && saved[1] == ("app.beta", "B", 145),
        "editing A changed B, changed order, or duplicated A");
});
Check("the actual JNI payload uses the agreed lower-case rule fields and exact independent values", () =>
{
    var state = AutoScaleJson.ParseState("""
        {"supported":true,"rules":[{"packageName":"app.alpha","appLabel":"甲","scalePercent":65},
                                    {"packageName":"app.beta","appLabel":"乙","scalePercent":145}]}
        """);
    var serialize = typeof(AutoScaleJson).GetMethod("SerializeRules", BindingFlags.Static | BindingFlags.Public);
    Expect(serialize is not null, "configureRules JSON serialization is missing");
    var json = (string)serialize!.Invoke(null, [Property(state, "Rules")])!;
    using var document = JsonDocument.Parse(json);
    var list = document.RootElement;
    Expect(list.ValueKind == JsonValueKind.Array && list.GetArrayLength() == 2 &&
           list[0].GetProperty("packageName").GetString() == "app.alpha" && list[0].GetProperty("appLabel").GetString() == "甲" &&
           list[0].GetProperty("scalePercent").GetInt32() == 65 && list[1].GetProperty("scalePercent").GetInt32() == 145,
        "the emitted JNI payload lost or renamed per-application settings");
});
Check("common scale anchors are exactly the five requested percentages in usable order", () =>
{
    var anchors = AutoScaleDetent.CommonPercentages.ToArray();
    Expect(anchors.SequenceEqual([25, 50, 100, 150, 200]),
        "the inline slider lost a requested anchor or exposed redundant duplicates");
});
Check("slow dragging into a common percentage creates a temporary detent and can still pass it", () =>
{
    var detent = new AutoScaleDetentState(96);
    Expect(detent.Advance(97) == new AutoScaleDetentStep(97, false), "ordinary movement before the detent changed");
    Expect(detent.Advance(98) == new AutoScaleDetentStep(98, false), "the detent began too early");
    Expect(detent.Advance(99) == new AutoScaleDetentStep(100, true), "entering 100 did not click and hold");
    Expect(detent.Advance(100) == new AutoScaleDetentStep(100, false), "the detent clicked repeatedly while held");
    Expect(detent.Advance(101) == new AutoScaleDetentStep(100, false), "the detent released immediately");
    Expect(detent.Advance(102) == new AutoScaleDetentStep(100, false), "the detent did not resist movement");
    Expect(detent.Advance(103) == new AutoScaleDetentStep(103, false), "the slider could not continue past the detent");
});
Check("fast movement across a common percentage gives one click without changing the destination", () =>
{
    var detent = new AutoScaleDetentState(90);
    Expect(detent.Advance(110) == new AutoScaleDetentStep(110, true),
        "a fast pass over 100 did not provide a detent click or changed the raw destination");
});
Check("values outside the detent zones keep their exact one-percent position", () =>
{
    var detent = new AutoScaleDetentState(60);
    Expect(detent.Advance(61) == new AutoScaleDetentStep(61, false), "ordinary 1 percent movement changed");
    Expect(detent.Advance(72) == new AutoScaleDetentStep(72, false), "a far value was pulled toward an anchor");
    Expect(detent.Advance(88) == new AutoScaleDetentStep(88, false), "approaching a zone too early changed the value");
});
Check("a slider starting on a common percentage must pull through the detent to leave", () =>
{
    var detent = new AutoScaleDetentState(150);
    Expect(detent.Advance(151) == new AutoScaleDetentStep(150, true), "leaving 150 did not click and resist");
    Expect(detent.Advance(152) == new AutoScaleDetentStep(150, false), "the initial detent released too early");
    Expect(detent.Advance(153) == new AutoScaleDetentStep(153, false), "leaving the detent did not resume exact movement");
});
Check("descending through a common percentage also produces a detent", () =>
{
    var detent = new AutoScaleDetentState(54);
    Expect(detent.Advance(52) == new AutoScaleDetentStep(52, false), "descending before the detent changed");
    Expect(detent.Advance(51) == new AutoScaleDetentStep(50, true), "descending into 50 did not click and hold");
    Expect(detent.Advance(48) == new AutoScaleDetentStep(50, false), "descending released the detent too early");
    Expect(detent.Advance(47) == new AutoScaleDetentStep(47, false), "descending could not pass the detent");
});
Check("scale normalization keeps every 1 percent value inside 25 through 200", () =>
{
    Expect(AutoScaleDetent.Normalize(24.6f) == 25 && AutoScaleDetent.Normalize(25) == 25 &&
           AutoScaleDetent.Normalize(87) == 87 && AutoScaleDetent.Normalize(199.6f) == 200 &&
           AutoScaleDetent.Normalize(260) == 200, "the inline slider produced an invalid saved percentage");
});
Check("a dot jump resets stale detent state and keeps every target value exact", () =>
{
    var detent = new AutoScaleDetentState(96);
    Expect(detent.Advance(99) == new AutoScaleDetentStep(100, true), "detent setup did not latch 100");
    detent.Reset(70);
    Expect(detent.Advance(72) == new AutoScaleDetentStep(72, false),
        "reset retained a stale 100 detent after the marker jump");
    foreach (var marker in AutoScaleDetent.CommonPercentages)
        Expect(AutoScaleDetent.Normalize(marker) == marker, "marker target changed during normalization");
});
Check("clickable dots map to the exact five slider track positions", () =>
{
    Expect(Math.Abs(AutoScaleDetent.MarkerX(25, 20f, 175f) - 20f) < 0.001f,
        "25 percent dot is not at the track start");
    Expect(Math.Abs(AutoScaleDetent.MarkerX(100, 20f, 175f) - 95f) < 0.001f,
        "100 percent dot is not at 75/175 of the track");
    Expect(Math.Abs(AutoScaleDetent.MarkerX(200, 20f, 175f) - 195f) < 0.001f,
        "200 percent dot is not at the track end");
});

Console.WriteLine($"RESULT {passed} passed, {failed} failed");
return failed == 0 ? 0 : 1;
