using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text.Json;
using Deepal.Toolbox.App.Modules;
using Deepal.Toolbox.App.Modules.SplitApk;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Graphics;

namespace Deepal.Toolbox.App;

internal sealed class RegressionHost
{
    private const int ExStyleIndex = -20;
    private const long NoActivateStyle = 0x08000000;
    private const uint CloseMessage = 0x0010;
    private readonly TestConfig config;
    private readonly List<object> exceptions = [];
    private readonly List<object> checks = [];
    private readonly List<WindowState> windows = [];
    private readonly List<object> events = [];
    private object? closeResult;
    private object? infoResult;
    private object? probeResult;
    private bool safetyViolation;
    private string? fatalError;

    internal RegressionHost()
    {
        config = JsonSerializer.Deserialize<TestConfig>(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "test-config.json")),
            new JsonSerializerOptions { PropertyNameCaseInsensitive = true })!;
        Directory.CreateDirectory(config.SandboxPath);
    }

    internal void Note(string value) => Log("Startup", value);

    internal void FailStartup(Exception exception)
    {
        Log("StartupFailed", exception.ToString());
        File.WriteAllText(config.ResultPath, JsonSerializer.Serialize(new { variant = config.Variant, passed = false, fatalError = exception.ToString(), events }, new JsonSerializerOptions { WriteIndented = true }));
        Application.Current?.Exit();
        Environment.Exit(2);
    }

    internal void RecordUnhandledException(Exception exception)
    {
        exceptions.Add(new { type = exception.GetType().FullName, exception.Message, hresult = $"0x{exception.HResult:X8}", detail = exception.ToString() });
        Log("UnhandledException", exception.Message);
    }

    internal async Task RunAsync(MainWindow window)
    {
        var stopwatch = Stopwatch.StartNew();
        try
        {
            // Keep the real test window alive while the separate Close() semantics probe closes.
            var state = PrepareOwnWindow(window, "production-components");
            await WaitForAsync(() => window.TestRoot.XamlRoot != null && window.TestRoot.IsLoaded, "MainWindow loaded");
            await DelayAsync(100);
            Check("production XAML root laid out", window.TestRoot.ActualWidth > 0 && window.TestRoot.ActualHeight > 0);
            // WinUI ContentDialog.ShowAsync was observed to activate this own off-screen window
            // despite Show(false) and WS_EX_NOACTIVATE. Do not repeat that known unsafe path.
            closeResult = new { status = "not_run", reason = "Known WinUI ContentDialog activation; see preserved close-containment-attempt.trace.json" };
            Log("CloseDialogTestSkipped", "Non-activation constraint prevents ContentDialog regression test on this framework.");
            await RunInfoBarAsync(window);
        }
        catch (Exception exception)
        {
            fatalError = exception.ToString();
            Log("HostFailure", fatalError);
            Check("test host reached all assertions", false, exception.Message);
        }
        finally
        {
            foreach (var state in windows)
            {
                if (state.Closed) continue;
                try
                {
                    foreach (var dialog in OpenDialogs(state.Window)) dialog.Hide();
                    state.Window.TestSetBusy(false);
                    state.Window.Close();
                }
                catch (Exception exception) { Log("CleanupException", exception.ToString()); }
            }
            // Closing the last WinUI window shuts down its dispatcher. Finish synchronously here.
            Check("all own windows closed", windows.All(windowState => windowState.Closed));
            Check("no test window was activated", !safetyViolation && windows.All(windowState => windowState.Activations == 0));
            Check("global unhandled exception count is zero", exceptions.Count == 0);
            var passed = fatalError == null && !safetyViolation && checks.All(CheckPassed);
            var report = new
            {
                variant = config.Variant,
                scope = "InfoBarOnly",
                passed,
                durationMilliseconds = stopwatch.ElapsedMilliseconds,
                processId = Environment.ProcessId,
                containment = new
                {
                    ownWindowHandlesOnly = true,
                    showApi = "AppWindow.Show(false)",
                    activationSuppression = "WS_EX_NOACTIVATE on each own HWND before showing",
                    switchers = false,
                    positioning = "Disjoint from every DisplayArea.OuterBounds before Show(false) and throughout test",
                    prohibitedInputOrDesktopAutomationApisUsed = false,
                    safetyViolation,
                    windows = windows.Select(value => new { value.Label, value.Handle, value.Closed, value.Activations, value.OffScreenChecks, value.OffScreenFailures })
                },
                closeApiProbe = probeResult,
                closeTest = closeResult,
                infoBarTest = infoResult,
                checks,
                unhandledExceptions = exceptions,
                fatalError,
                events
            };
            File.WriteAllText(config.ResultPath, JsonSerializer.Serialize(report, new JsonSerializerOptions { WriteIndented = true }));
            Application.Current?.Exit();
            Environment.Exit(passed ? 0 : 1);
        }
    }

    private static bool CheckPassed(object check) => (bool)check.GetType().GetProperty("passed")!.GetValue(check)!;

    private WindowState PrepareOwnWindow(MainWindow window, string label)
    {
        Log("PrepareOwnWindow", label);
        var handle = WinRT.Interop.WindowNative.GetWindowHandle(window);
        GetWindowThreadProcessId(handle, out var ownerProcess);
        if (ownerProcess != Environment.ProcessId) throw new InvalidOperationException("Refusing to touch a handle not owned by this test process.");
        var state = new WindowState(window, label, handle);
        windows.Add(state);
        window.Closed += (_, _) => { state.Closed = true; Log("WindowClosed", label); };
        window.Activated += (_, args) =>
        {
            if (args.WindowActivationState == WindowActivationState.Deactivated) return;
            state.Activations++;
            safetyViolation = true;
            // Hide our own window immediately; never manipulate another application's window.
            window.AppWindow.Hide();
            Log("ActivationSafetyViolation", label);
        };
        var style = GetWindowLongPtrW(handle, ExStyleIndex).ToInt64();
        SetWindowLongPtrW(handle, ExStyleIndex, new nint(style | NoActivateStyle));
        if ((GetWindowLongPtrW(handle, ExStyleIndex).ToInt64() & NoActivateStyle) == 0)
            throw new InvalidOperationException("Cannot establish no-activation containment; window will not be shown.");
        window.AppWindow.IsShownInSwitchers = false;
        var areas = GetDisplayBounds();
        var minX = areas.Min(area => area.X);
        var minY = areas.Min(area => area.Y);
        window.AppWindow.MoveAndResize(new RectInt32(minX - 4000, minY - 4000, 1100, 1600));
        VerifySafety(state);
        Log("BeforeShowWithoutActivation", label);
        window.AppWindow.Show(false);
        VerifySafety(state);
        Log("ShownWithoutActivation", label);
        return state;
    }

    private void VerifySafety(WindowState state)
    {
        if (state.Closed) return;
        state.OffScreenChecks++;
        var position = state.Window.AppWindow.Position;
        var size = state.Window.AppWindow.Size;
        var own = new RectInt32(position.X, position.Y, size.Width, size.Height);
        var overlaps = GetDisplayBounds().Any(area => Intersects(own, area));
        if (overlaps || state.Window.AppWindow.IsShownInSwitchers || state.Activations > 0)
        {
            state.OffScreenFailures++;
            safetyViolation = true;
            state.Window.AppWindow.Hide();
            throw new InvalidOperationException("Own window containment failed; testing stopped.");
        }
    }

    private static bool Intersects(RectInt32 left, RectInt32 right) =>
        left.X < (long)right.X + right.Width && (long)left.X + left.Width > right.X &&
        left.Y < (long)right.Y + right.Height && (long)left.Y + left.Height > right.Y;

    private static RectInt32[] GetDisplayBounds()
    {
        // The SDK's IVectorView supports indexed access; its IIterable projection fails in this .NET 10 host.
        var displays = DisplayArea.FindAll();
        var bounds = new RectInt32[displays.Count];
        for (var i = 0; i < bounds.Length; i++) bounds[i] = displays[i].OuterBounds;
        return bounds;
    }

    private async Task ProbeWindowCloseAsync()
    {
        var probe = new MainWindow();
        var state = PrepareOwnWindow(probe, "Window.Close-api-probe");
        var closingEvents = 0;
        probe.AppWindow.Closing += (_, _) => closingEvents++;
        await WaitForAsync(() => probe.TestRoot.XamlRoot != null && probe.TestRoot.IsLoaded, "probe loaded");
        probe.TestSetBusy(true);
        probe.Close();
        await DelayAsync(150);
        probeResult = new { method = "Microsoft.UI.Xaml.Window.Close()", closingEvents, windowClosed = state.Closed, bypassedClosing = state.Closed && closingEvents == 0 };
        Log("CloseApiProbe", $"Closing events={closingEvents}; closed={state.Closed}");
        if (!state.Closed)
        {
            foreach (var dialog in OpenDialogs(probe)) dialog.Hide();
            await DelayAsync(50);
            probe.TestSetBusy(false);
            probe.Close();
        }
    }

    private async Task RunCloseRegressionAsync(MainWindow window, WindowState state)
    {
        var beforeExceptions = exceptions.Count;
        var closingEvents = 0;
        var canceled = new List<bool>();
        window.AppWindow.Closing += (_, args) => { closingEvents++; canceled.Add(args.Cancel); };
        window.TestSetBusy(true);
        RequestOwnClose(state);
        await WaitForAsync(() => OpenDialogs(window).Count == 1, "first real close dialog");
        var firstDialog = OpenDialogs(window).Single();
        var firstGuardOpen = window.TestCloseDialogOpen;
        Check("first close traversed AppWindow.Closing", closingEvents == 1);
        Check("first close was canceled and kept window alive", canceled.Count == 1 && canceled[0] && !state.Closed);
        Check("first close has one real production ContentDialog", firstDialog.Title?.ToString() == "任务还在进行中" && firstGuardOpen);
        RequestOwnClose(state);
        await WaitForAsync(() => closingEvents >= 2 || state.Closed, "second closing event");
        await DelayAsync(250);
        var secondDialogs = OpenDialogs(window);
        var newExceptions = exceptions.Count - beforeExceptions;
        var sameDialog = secondDialogs.Count == 1 && ReferenceEquals(firstDialog, secondDialogs[0]);
        var guardStillOpen = window.TestCloseDialogOpen;
        Check("second close traversed AppWindow.Closing", closingEvents == 2);
        Check("both close requests canceled", canceled.Count == 2 && canceled.All(value => value));
        Check("repeated close keeps the same single dialog", sameDialog);
        Check("repeated close produces no unhandled exception", newExceptions == 0);
        Check("window remains alive while dialog waits", !state.Closed);
        Check("guard remains set while first dialog waits", guardStillOpen);
        closeResult = new
        {
            trigger = "PostMessageW(WM_CLOSE) only to WindowNative.GetWindowHandle(new own MainWindow); current PID checked",
            closingEventCount = closingEvents,
            canceled,
            firstDialogCount = 1,
            secondDialogCount = secondDialogs.Count,
            sameDialog,
            firstGuardOpen,
            guardStillOpen,
            unhandledExceptionCount = newExceptions,
            windowRetained = !state.Closed
        };
        foreach (var dialog in secondDialogs) dialog.Hide();
        await WaitForAsync(() => !window.TestCloseDialogOpen && OpenDialogs(window).Count == 0, "dialog dismissed by own test code");
        window.TestSetBusy(false);
    }

    private void RequestOwnClose(WindowState state)
    {
        VerifySafety(state);
        GetWindowThreadProcessId(state.NativeHandle, out var ownerProcess);
        if (ownerProcess != Environment.ProcessId) throw new InvalidOperationException("Close target ownership changed.");
        if (!PostMessageW(state.NativeHandle, CloseMessage, 0, 0)) throw new InvalidOperationException("Could not post own close request.");
        Log("OwnCloseRequest", state.Label);
    }

    private async Task RunInfoBarAsync(MainWindow window)
    {
        var beforeExceptions = exceptions.Count;
        var inputBefore = Fingerprint(config.InputPath);
        var sentinelPath = Path.Combine(config.SandboxPath, "existing-output.apk");
        var sentinelBytes = System.Text.Encoding.UTF8.GetBytes("WinUI component regression sentinel: existing output must remain intact.\r\n");
        File.WriteAllBytes(sentinelPath, sentinelBytes);
        var sentinelBefore = Fingerprint(sentinelPath);
        var busyTransitions = new List<bool>();
        var page = new SplitApkPage(new ToolContext(window,
            value => { busyTransitions.Add(value); window.TestSetBusy(value); },
            (_, _) => Task.FromException(new NotSupportedException("该错误提示测试不提供跨工具安装导航。"))));
        window.TestSetPage(page);
        await WaitForAsync(() => page.IsLoaded && page.XamlRoot != null, "production SplitApkPage loaded");
        await page.TestSelectAsync(config.InputPath);
        Check("real official APK inspected and selected", page.TestSelectedPackage == "com.shihab.diplay" && page.TestSelectedPath == config.InputPath && page.TestBuildEnabled);
        page.TestBuildExistingOutput(sentinelPath);
        await WaitForAsync(() => !page.TestBusy && page.TestStatus.IsOpen, "real BuildButton handler completed error path");
        page.UpdateLayout();
        page.TestStatus.StartBringIntoView(new BringIntoViewOptions { AnimationDesired = false });
        await DelayAsync(150);
        page.UpdateLayout();
        var status = page.TestStatus;
        var inputAfter = Fingerprint(config.InputPath);
        var sentinelAfter = Fingerprint(sentinelPath);
        var exactMessage = status.Message == "输出位置已经有同名文件，请更换文件名。";
        var laidOut = status.IsLoaded && status.Visibility == Visibility.Visible && status.ActualWidth > 0 && status.ActualHeight > 0;
        var infoBounds = status.TransformToVisual(window.TestRoot).TransformBounds(new Windows.Foundation.Rect(0, 0, status.ActualWidth, status.ActualHeight));
        var insideRoot = infoBounds.Left >= 0 && infoBounds.Top >= 0 && infoBounds.Right <= window.TestRoot.ActualWidth && infoBounds.Bottom <= window.TestRoot.ActualHeight;
        Check("production error InfoBar is open with exact error", status.IsOpen && status.Severity == InfoBarSeverity.Error && status.Title == "未能完成" && exactMessage);
        Check("production error InfoBar is loaded and has visible layout", laidOut);
        Check("production error InfoBar fits within own window viewport", insideRoot);
        Check("busy UI recovered after error", !page.TestBusy && page.TestBuildEnabled && page.TestProgressVisibility == Visibility.Collapsed && page.TestResultVisibility == Visibility.Collapsed);
        Check("official input APK unchanged", inputBefore == inputAfter);
        Check("pre-existing output bytes unchanged", sentinelBefore == sentinelAfter && File.ReadAllBytes(sentinelPath).SequenceEqual(sentinelBytes));
        Check("no signing temporary output created", !Directory.EnumerateFiles(config.SandboxPath, ".deepal-*.tmp").Any());
        Check("error handler produces no unhandled exception", exceptions.Count == beforeExceptions);
        infoResult = new
        {
            inputPath = config.InputPath,
            selectedPackage = page.TestSelectedPackage,
            handler = "unmodified SplitApkPage.SelectAsync and BuildButton_Click in copied production component",
            status.IsOpen,
            severity = status.Severity.ToString(),
            status.Title,
            status.Message,
            status.IsLoaded,
            visibility = status.Visibility.ToString(),
            status.ActualWidth,
            status.ActualHeight,
            infoBounds = new { infoBounds.X, infoBounds.Y, infoBounds.Width, infoBounds.Height },
            insideRoot,
            progressVisibility = page.TestProgressVisibility.ToString(),
            resultVisibility = page.TestResultVisibility.ToString(),
            busyTransitions,
            inputBefore,
            inputAfter,
            sentinelPath,
            sentinelBefore,
            sentinelAfter,
            sentinelBytesUnchanged = File.ReadAllBytes(sentinelPath).SequenceEqual(sentinelBytes),
            unhandledExceptionCount = exceptions.Count - beforeExceptions
        };
    }

    private static string Fingerprint(string path)
    {
        using var stream = File.OpenRead(path);
        return $"{stream.Length}:{Convert.ToHexString(SHA256.HashData(stream))}";
    }

    private static List<ContentDialog> OpenDialogs(MainWindow window)
    {
        var root = window.TestRoot.XamlRoot;
        if (root == null) return [];
        var found = new List<ContentDialog>();
        var popups = VisualTreeHelper.GetOpenPopupsForXamlRoot(root);
        for (var i = 0; i < popups.Count; i++)
        {
            var popup = popups[i];
            if (popup.IsOpen && popup.Child != null) FindDialogs(popup.Child, found);
        }
        return found.Distinct().ToList();
    }

    private static void FindDialogs(DependencyObject value, List<ContentDialog> found)
    {
        if (value is ContentDialog dialog) found.Add(dialog);
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(value); i++) FindDialogs(VisualTreeHelper.GetChild(value, i), found);
    }

    private async Task DelayAsync(int milliseconds)
    {
        await Task.Delay(milliseconds);
        foreach (var state in windows) VerifySafety(state);
    }

    private async Task WaitForAsync(Func<bool> predicate, string description)
    {
        var watch = Stopwatch.StartNew();
        while (!predicate())
        {
            if (watch.ElapsedMilliseconds > 5000) throw new TimeoutException(description);
            await DelayAsync(20);
        }
        foreach (var state in windows) VerifySafety(state);
        Log("WaitCompleted", description);
    }

    private void Check(string name, bool passed, string? detail = null)
    {
        checks.Add(new { name, passed, detail });
        Log(passed ? "AssertionPassed" : "AssertionFailed", detail == null ? name : $"{name}: {detail}");
    }

    private void Log(string kind, string detail)
    {
        events.Add(new { time = DateTimeOffset.Now.ToString("o"), kind, detail });
        File.WriteAllText(config.ResultPath + ".trace.json", JsonSerializer.Serialize(events, new JsonSerializerOptions { WriteIndented = true }));
    }

    private sealed record TestConfig(string Variant, string InputPath, string ResultPath, string SandboxPath);
    private sealed class WindowState(MainWindow window, string label, nint handle)
    {
        public MainWindow Window { get; } = window;
        public string Label { get; } = label;
        public nint NativeHandle { get; } = handle;
        public long Handle => NativeHandle.ToInt64();
        public bool Closed { get; set; }
        public int Activations { get; set; }
        public int OffScreenChecks { get; set; }
        public int OffScreenFailures { get; set; }
    }

    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(nint window, out uint processId);
    [DllImport("user32.dll", SetLastError = true)] private static extern nint GetWindowLongPtrW(nint window, int index);
    [DllImport("user32.dll", SetLastError = true)] private static extern nint SetWindowLongPtrW(nint window, int index, nint value);
    [DllImport("user32.dll", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool PostMessageW(nint window, uint message, nuint wParam, nint lParam);
}
