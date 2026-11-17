using Android.App;
using Android.Content;
using Android.Content.PM;
using Android.Graphics;
using Android.OS;
using Android.Provider;
using Android.Runtime;
using Android.Views;

namespace Deepal.Toolbox.Android.Modules;

[Service(Name = ComponentName, Exported = false, ForegroundServiceType = ForegroundService.TypeSpecialUse)]
public sealed class ForceLandscapeService : Service
{
    public const string ComponentName = "dev.deepal.toolbox.ForceLandscapeService";
    private const string StartAction = "dev.deepal.toolbox.landscape.START";
    private const string StopAction = "dev.deepal.toolbox.landscape.STOP";
    private const string ChannelId = "force-landscape";
    private const int NotificationId = 4101;
    private static readonly object StateGate = new();
    private static readonly LandscapeLockOwnership Ownership = new();
    private static bool active, enabled;
    private static string? error;
    private static LandscapeScope runningScope;
    private static LandscapeApp? runningTarget;
    private LandscapeLockController? controller;
    private LandscapeMonitor? monitor;
    private LandscapeAndroidAccess? foregroundReader;
    private LandscapeScope scope;
    private LandscapeApp? target;
    private Handler? handler;
    private Java.Lang.Runnable? watch;
    private string? lastNotification;

    private static (LandscapeScope Scope, LandscapeApp? Target) Selection(Context context)
    {
        var prefs = context.GetSharedPreferences("force-landscape", FileCreationMode.Private)!;
        var mode = prefs.GetInt("scope", 0) == 1 ? LandscapeScope.SelectedApp : LandscapeScope.Global;
        var package = prefs.GetString("package", null);
        return (mode, string.IsNullOrWhiteSpace(package) ? null : new(package, prefs.GetString("label", package) ?? package));
    }

    internal static ForceLandscapeState GetState(Context context)
    {
        var granted = Settings.CanDrawOverlays(context);
        var usage = LandscapeAndroidAccess.UsageGranted(context);
        lock (StateGate)
        {
            var selected = enabled || active ? (runningScope, runningTarget) : Selection(context);
            return new(granted, active, error, enabled, selected.Item1, selected.Item2?.PackageName, selected.Item2?.Label, usage);
        }
    }

    internal static IReadOnlyList<LandscapeApp> GetApps(Context context) => LandscapeAndroidAccess.Apps(context);

    internal static void ConfigureSelection(Context context, LandscapeScope scope, LandscapeApp? target)
    {
        if (scope is not LandscapeScope.Global and not LandscapeScope.SelectedApp) throw new ArgumentException("无效的横屏范围。");
        lock (StateGate)
        {
            if (enabled || active) throw new InvalidOperationException("请先停止横屏监测，再修改生效范围。");
            var edit = context.GetSharedPreferences("force-landscape", FileCreationMode.Private)!.Edit()!;
            edit.PutInt("scope", (int)scope);
            if (target is null) { edit.Remove("package"); edit.Remove("label"); }
            else { edit.PutString("package", target.PackageName); edit.PutString("label", target.Label); }
            if (!edit.Commit()) throw new IOException("横屏选择未能保存，请重试。");
            error = null;
        }
    }

    internal static void Start(Context context) => Start(context, LandscapeScope.Global, null);

    internal static void Start(Context context, LandscapeScope scope, LandscapeApp? target)
    {
        string? failure = !Settings.CanDrawOverlays(context) ? "请先允许显示在其他应用上层。"
            : scope == LandscapeScope.SelectedApp && !LandscapeAndroidAccess.UsageGranted(context) ? "请先允许使用情况访问。"
            : scope == LandscapeScope.SelectedApp && !LandscapeAndroidAccess.IsLaunchable(context, target?.PackageName) ? "请选择一个已安装且可打开的应用。" : null;
        if (failure is not null) { lock (StateGate) error = failure; return; }
        try
        {
            ConfigureSelection(context, scope, target);
            var intent = new Intent(context, typeof(ForceLandscapeService)).SetAction(StartAction);
            intent.PutExtra("scope", (int)scope);
            intent.PutExtra("package", target?.PackageName);
            intent.PutExtra("label", target?.Label);
            intent.PutExtra("since", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            context.StartForegroundService(intent);
        }
        catch { lock (StateGate) error = "系统未允许启动横屏监测，请在工具箱页面重新开启。"; }
    }

    internal static void Stop(Context context)
    {
        try
        {
            bool running;
            lock (StateGate) running = enabled || active;
            if (running) context.StartService(new Intent(context, typeof(ForceLandscapeService)).SetAction(StopAction));
            else { context.StopService(new Intent(context, typeof(ForceLandscapeService))); lock (StateGate) error = null; }
        }
        catch { lock (StateGate) error = "停止横屏失败，请重试或在系统应用信息中停止工具箱。"; }
    }

    public override void OnCreate()
    {
        base.OnCreate();
        handler = new Handler(Looper.MainLooper!);
        controller = Ownership.Controller;
        if (controller is not null) { lock (StateGate) { scope = runningScope; target = runningTarget; } }
        watch = new Java.Lang.Runnable(Tick);
    }

    public override StartCommandResult OnStartCommand(Intent? intent, StartCommandFlags flags, int startId)
    {
        if (intent?.Action != StartAction)
        {
            monitor?.Stop();
            controller?.Handle(LandscapeCommand.Stop, false);
            Publish();
            if (controller?.Active != true) FinishService(startId);
            else Schedule();
            return StartCommandResult.NotSticky;
        }
        try
        {
            scope = intent.GetIntExtra("scope", 0) == 1 ? LandscapeScope.SelectedApp : LandscapeScope.Global;
            var package = intent.GetStringExtra("package");
            target = package is null ? null : new(package, intent.GetStringExtra("label") ?? package);
            CreateChannel();
            var notification = CreateNotification(false);
            if (OperatingSystem.IsAndroidVersionAtLeast(34)) StartForeground(NotificationId, notification, ForegroundService.TypeSpecialUse);
            else StartForeground(NotificationId, notification);
            controller = Ownership.GetOrCreate(() => new AndroidLandscapeOverlay(this));
            monitor = new LandscapeMonitor(controller);
            var validTarget = scope != LandscapeScope.SelectedApp || LandscapeAndroidAccess.IsLaunchable(this, target?.PackageName);
            monitor.Start(scope, validTarget ? target?.PackageName : null, Settings.CanDrawOverlays(this), LandscapeAndroidAccess.UsageGranted(this));
            foregroundReader = scope == LandscapeScope.SelectedApp ? new(this, intent.GetLongExtra("since", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds())) : null;
            Tick();
        }
        catch
        {
            monitor?.Stop();
            controller?.Handle(LandscapeCommand.Stop, false);
            lock (StateGate) { enabled = false; active = controller?.Active == true; error = "无法建立横屏监测，请检查授权及设备限制。"; }
            if (controller?.Active == true) Schedule(); else FinishService(startId);
        }
        return StartCommandResult.NotSticky;
    }

    private void Tick()
    {
        try
        {
            var usable = LandscapeAndroidAccess.ScreenUsable(this);
            var usage = LandscapeAndroidAccess.UsageGranted(this);
            var queryOk = true;
            string? foreground = null;
            if (monitor?.Enabled == true && scope == LandscapeScope.SelectedApp && usable && usage)
                foreground = foregroundReader!.Foreground(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), out queryOk);
            else foregroundReader?.Forget();
            monitor?.Update(foreground, usable, Settings.CanDrawOverlays(this), usage, queryOk);
            if (monitor is null) controller?.Handle(LandscapeCommand.Stop, false);
        }
        catch
        {
            foregroundReader?.Forget();
            monitor?.Update(null, false, Settings.CanDrawOverlays(this), false, false);
            controller?.Handle(LandscapeCommand.Stop, false);
        }
        Publish();
        if (monitor?.Enabled == true || controller?.Active == true)
        {
            UpdateNotification();
            Schedule();
        }
        else FinishService();
    }

    private void Schedule()
    {
        handler!.RemoveCallbacks(watch!);
        handler.PostDelayed(watch!, 750);
    }

    private void Publish()
    {
        var message = monitor?.Failure switch
        {
            LandscapeMonitorFailure.OverlayRequired => "悬浮窗权限已关闭，横屏监测已停止。",
            LandscapeMonitorFailure.UsageRequired => "使用情况访问已关闭，分应用横屏已停止。",
            LandscapeMonitorFailure.TargetRequired => "目标应用不可用，请重新选择。",
            LandscapeMonitorFailure.ForegroundUnavailable => "暂时无法识别前台，已撤回横屏；等待应用切换后重试。",
            LandscapeMonitorFailure.WindowOperationFailed => "横屏窗口未能完成操作，请停止并恢复后重试。",
            _ => controller?.Failure == LandscapeFailure.DetachFailed ? "横屏窗口尚未移除，请再次停止并恢复。" : null
        };
        lock (StateGate)
        {
            enabled = monitor?.Enabled == true; active = controller?.Active == true;
            runningScope = scope; runningTarget = target; error = message;
        }
    }

    private void CreateChannel()
    {
        using var channel = new NotificationChannel(ChannelId, "横屏锁定", NotificationImportance.Low) { Description = "横屏监测状态和停止入口" };
        ((NotificationManager)GetSystemService(NotificationService)!).CreateNotificationChannel(channel);
    }

    private Notification CreateNotification(bool applied)
    {
        var open = new Intent(this, typeof(MainActivity)).AddFlags(ActivityFlags.SingleTop | ActivityFlags.ClearTop);
        var openPending = PendingIntent.GetActivity(this, 4101, open, PendingIntentFlags.Immutable | PendingIntentFlags.UpdateCurrent)!;
        var stopPending = PendingIntent.GetService(this, 4102, new Intent(this, typeof(ForceLandscapeService)).SetAction(StopAction), PendingIntentFlags.Immutable | PendingIntentFlags.UpdateCurrent)!;
        var cleanupPending = monitor is not null && !monitor.Enabled && applied;
        return new Notification.Builder(this, ChannelId).SetSmallIcon(Resource.Drawable.ic_landscape)
            .SetContentTitle(cleanupPending ? "横屏恢复待重试" : scope == LandscapeScope.Global ? "全局横屏已开启" : applied ? "指定应用正在横屏" : "分应用横屏监测中")!
            .SetContentText(scope == LandscapeScope.Global ? "点击停止并恢复交还方向控制" : $"{target?.Label ?? "目标应用"}：{(applied ? "离开后自动恢复" : "进入时自动横屏")}")!
            .SetContentIntent(openPending)!.SetOngoing(true)!.SetCategory(Notification.CategoryService)!
            .AddAction(new Notification.Action.Builder(null, "停止并恢复", stopPending).Build())!.Build();
    }

    private void UpdateNotification()
    {
        var key = $"{scope}/{monitor?.Enabled}/{controller?.Active}/{target?.PackageName}";
        if (lastNotification == key) return;
        lastNotification = key;
        ((NotificationManager)GetSystemService(NotificationService)!).Notify(NotificationId, CreateNotification(controller?.Active == true));
    }

    private void FinishService(int? startId = null)
    {
        handler?.RemoveCallbacks(watch!);
        StopForeground(StopForegroundFlags.Remove);
        if (startId.HasValue) StopSelfResult(startId.Value); else StopSelf();
    }

    public override void OnDestroy()
    {
        handler?.RemoveCallbacks(watch!);
        monitor?.Stop();
        controller?.Handle(LandscapeCommand.Stop, false);
        lock (StateGate)
        {
            enabled = false; active = controller?.Active == true;
            if (active) error = "横屏窗口尚未移除，请再次停止并恢复。";
        }
        if (controller?.Active != true) Ownership.ForgetDetached();
        handler?.Dispose(); watch?.Dispose();
        base.OnDestroy();
    }

    public override IBinder? OnBind(Intent? intent) => null;

    private sealed class AndroidLandscapeOverlay : IDisposable, ILandscapeOverlay
    {
        private readonly Context windowContext;
        private readonly IWindowManager manager;
        private readonly View view;
        // AddView registers a ViewRoot parent synchronously. IsAttachedToWindow
        // only becomes true on the later traversal and is too early here.
        public bool IsAttached => view.Parent is not null;

        public AndroidLandscapeOverlay(Context context)
        {
            if (OperatingSystem.IsAndroidVersionAtLeast(30))
            {
                var displays = (global::Android.Hardware.Display.DisplayManager)context.GetSystemService(DisplayService)!;
                var displayContext = context.CreateDisplayContext(displays.GetDisplay(Display.DefaultDisplay)!)
                    ?? throw new InvalidOperationException("Default display context is unavailable.");
                windowContext = displayContext.CreateWindowContext((int)WindowManagerTypes.ApplicationOverlay, null)!;
            }
            else windowContext = context;
            manager = windowContext.GetSystemService(WindowService)!.JavaCast<IWindowManager>();
            view = new View(windowContext)
            {
                ImportantForAccessibility = ImportantForAccessibility.No,
                ContentDescription = null
            };
            view.SetBackgroundColor(Color.Transparent);
        }

        public void Attach()
        {
            var layout = new WindowManagerLayoutParams(0, 0, WindowManagerTypes.ApplicationOverlay,
                WindowManagerFlags.NotFocusable | WindowManagerFlags.NotTouchable,
                Format.Translucent)
            {
                ScreenOrientation = ScreenOrientation.Landscape,
                Gravity = GravityFlags.Top | GravityFlags.Start,
                Title = "Deepal landscape direction"
            };
            manager.AddView(view, layout);
        }

        public void Detach() => manager.RemoveViewImmediate(view);
        public void Dispose()
        {
            view.Dispose();
            if (OperatingSystem.IsAndroidVersionAtLeast(30)) windowContext.Dispose();
        }
    }
}
