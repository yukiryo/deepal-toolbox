using Deepal.Toolbox.Android.Modules;
var passed = 0; var failed = 0;
void Test(string name, Action run) { try { run(); passed++; Console.WriteLine("PASS " + name); } catch (Exception e) { failed++; Console.WriteLine("FAIL " + name + ": " + e.Message); } }
void Require(bool condition) { if (!condition) throw new Exception("invalid observable query range"); }
Test("first query includes new events after enable", () => { var q = new LandscapeQueryWindow(1000); var r = q.Next(1200); Require(r.Begin == 1000 && r.End == 1201 && !r.Reset); });
Test("short polling overlaps delayed events without reading before enable", () => { var q = new LandscapeQueryWindow(1000); q.Next(2000); var r = q.Next(2400); Require(r.Begin == 1000 && r.End == 2401); });
Test("clock rollback changes the epoch for subsequent queries", () => { var q = new LandscapeQueryWindow(2000); q.Next(3000); q.Next(500); var r = q.Next(700); Require(r.Begin <= 600 && r.End > 600 && r.Begin <= r.End); });
Test("long screen lock includes resume that precedes next tick", () => { var q = new LandscapeQueryWindow(1000); q.Next(2000); var r = q.Next(100000); Require(r.Reset && r.Begin <= 99250 && r.End > 99250 && r.Begin >= 95000); });
Test("overlap remains bounded after a long gap", () => { var q = new LandscapeQueryWindow(1000); q.Next(100000); var r = q.Next(110000); Require(r.Begin == 95000 && r.End == 110001); });
Console.WriteLine($"{passed}/{passed + failed} passed"); return failed == 0 ? 0 : 1;
