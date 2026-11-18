using Android.App;
using Android.Content;
using Android.OS;
using Android.Views;
using Android.Widget;
using AndroidX.AppCompat.App;
using AndroidX.Core.View;
using AndroidX.DrawerLayout.Widget;
using Deepal.Toolbox.Android.Modules;
using Deepal.Toolbox.Core;
using Google.Android.Material.AppBar;
using Google.Android.Material.Button;
using Google.Android.Material.Card;
using Google.Android.Material.Dialog;
using Google.Android.Material.Navigation;
using Google.Android.Material.TextView;
using Configuration = global::Android.Content.Res.Configuration;
using OperationCanceledException = System.OperationCanceledException;
using Uri = Android.Net.Uri;

namespace Deepal.Toolbox.Android;

[Activity(Label = "深蓝工具箱", MainLauncher = true, Exported = true,
    Theme = "@style/Theme.Deepal", ConfigurationChanges =
    global::Android.Content.PM.ConfigChanges.Orientation | global::Android.Content.PM.ConfigChanges.ScreenSize |
    global::Android.Content.PM.ConfigChanges.SmallestScreenSize | global::Android.Content.PM.ConfigChanges.Density |
    global::Android.Content.PM.ConfigChanges.ScreenLayout | global::Android.Content.PM.ConfigChanges.FontScale |
    global::Android.Content.PM.ConfigChanges.UiMode)]
public sealed partial class MainActivity : AppCompatActivity
{
    private const int OpenDocumentRequest = 501;
    private const int SaveDocumentRequest = 502;
    private const int DiagnosticDocumentRequest = 503;
    private const string DocumentSequenceKey = "document-request-sequence";
    private static int nextDocumentRequestCode = 1000;
    private const int HomeDestination = 100;
    private const int AboutDestination = 101;
    private const int FirstToolDestination = 1000;
    private MaterialToolbar toolbar = null!;
    private FrameLayout content = null!;
    private NavigationView navigation = null!;
    private NavigationView footerNavigation = null!;
    private DrawerLayout? drawer;
    private LinearLayout drawerPanel = null!;
    private bool permanentDrawer;
    private bool sidebarExpanded = true;
    private float windowWidthDp, windowHeightDp;
    private int drawerWidthDp;
    private IToolPage? toolPage;
    private readonly DocumentRequestCoordinator<Uri> documentRequests = new();
    private readonly DiagnosticExportWorkflow diagnosticExport = new();
    private readonly CancellationTokenSource activityCancellation = new();
    private CancellationTokenSource? diagnosticCancellation;
    private MaterialButton? exportDiagnostics;
    private int diagnosticPageGeneration;
    private bool diagnosticActivityDestroyed;
    private bool showingAbout;
    private string toolTitle = "";
    private string? currentToolId;
    private int requestedScale;
    private int scalePercent;
    public Context UiContext { get; private set; } = null!;
    public bool WideLayout { get; private set; }

    protected override void OnCreate(Bundle? savedInstanceState)
    {
        base.OnCreate(savedInstanceState);
        var savedSequence = savedInstanceState?.GetInt(DocumentSequenceKey, 1000) ?? 1000;
        int observed;
        do { observed = Volatile.Read(ref nextDocumentRequestCode); }
        while (savedSequence > observed && Interlocked.CompareExchange(ref nextDocumentRequestCode, savedSequence, observed) != observed);
        DiagnosticBridge.Initialize(ApplicationContext ?? this);
        DiagnosticBridge.Event("app", "start");
        BootStart.SyncBootMirror(this);
        BackgroundProtection.EnsureStarted(this);
        requestedScale = GetSharedPreferences("display", FileCreationMode.Private)!.GetInt("scalePercent", 0);
        RebuildShell();
        OnBackPressedDispatcher.AddCallback(this, new BackAction(() =>
        {
            if (drawer?.IsDrawerVisible((int)GravityCompat.Start) == true)
            {
                drawer.CloseDrawer((int)GravityCompat.Start);
                return;
            }
            if (toolPage is not null || showingAbout) ShowHome();
            else if (BackgroundProtection.IsEnabled(this)) MoveTaskToBack(true);
            else Finish();
        }));
    }

    public override void OnConfigurationChanged(Configuration newConfig)
    {
        base.OnConfigurationChanged(newConfig);
        RebuildShell();
    }

    private void RebuildShell()
    {
        var reopenDrawer = drawer?.IsDrawerVisible((int)GravityCompat.Start) == true;
        var configuration = Resources!.Configuration!;
        var systemDensity = Resources.DisplayMetrics!.Density;
        var widthPixels = configuration.ScreenWidthDp * systemDensity;
        var heightPixels = configuration.ScreenHeightDp * systemDensity;
        // 车机可能固定为1280dpi，只在工具箱中按窗口像素建立可用的显示基准。
        var referenceDpi = configuration.DensityDpi >= 960
            ? Math.Min(configuration.DensityDpi, Math.Max(160, (int)Math.Round(Math.Min(widthPixels, heightPixels) * 160 / 720)))
            : configuration.DensityDpi;
        var shortSide = Math.Min(widthPixels, heightPixels) * 160 / referenceDpi;
        scalePercent = requestedScale == 0 ? (shortSide >= 600 ? 150 : shortSide >= 480 ? 125 : 100) : requestedScale;
        var displayContext = new ContextThemeWrapper(this, Resource.Style.Theme_Deepal);
        displayContext.ApplyOverrideConfiguration(new Configuration { DensityDpi = referenceDpi * scalePercent / 100 });
        UiContext = displayContext;
        var uiDensity = UiContext.Resources!.DisplayMetrics!.Density;
        windowWidthDp = widthPixels / uiDensity;
        windowHeightDp = heightPixels / uiDensity;
        permanentDrawer = windowWidthDp >= 900;
        drawerWidthDp = (int)Math.Min(280, Math.Max(160, windowWidthDp - 56));
        UpdateWideLayout();
        drawer = null;

        var root = new LinearLayout(UiContext) { Orientation = Orientation.Vertical };
        root.SetBackgroundColor(new global::Android.Graphics.Color(GetColor(Resource.Color.deepal_surface)));
        ViewCompat.SetOnApplyWindowInsetsListener(root, new SystemInsets());
        toolbar = new MaterialToolbar(UiContext) { Title = "深蓝工具箱" };
        toolbar.SetMinimumHeight(Dp(64));
        toolbar.SetNavigationIcon(Resource.Drawable.ic_menu);
        toolbar.NavigationIcon!.SetTintList(GetColorStateList(Resource.Color.deepal_on_surface));
        toolbar.NavigationContentDescription = "打开导航菜单";
        toolbar.NavigationClick += (_, _) => ToggleNavigation();
        var displayMenu = toolbar.Menu!.Add(0, 200, 0, "界面大小")!;
        displayMenu.SetIcon(Resource.Drawable.ic_text_size);
        displayMenu.Icon?.SetTintList(GetColorStateList(Resource.Color.deepal_on_surface));
        displayMenu.SetShowAsAction(ShowAsAction.Always);
        displayMenu.SetContentDescription("界面大小");
        toolbar.MenuItemClick += (_, args) =>
        {
            if (args.Item?.ItemId != 200) return;
            ShowDisplaySize();
            args.Handled = true;
        };
        root.AddView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        drawerPanel = CreateNavigationPanel();
        content = new FrameLayout(UiContext);
        if (permanentDrawer)
        {
            var body = new LinearLayout(UiContext) { Orientation = Orientation.Horizontal };
            drawerPanel.Visibility = sidebarExpanded ? ViewStates.Visible : ViewStates.Gone;
            body.AddView(drawerPanel, new LinearLayout.LayoutParams(Dp(drawerWidthDp), -1));
            body.AddView(content, new LinearLayout.LayoutParams(0, -1, 1));
            root.AddView(body, new LinearLayout.LayoutParams(-1, 0, 1));
            toolbar.NavigationContentDescription = sidebarExpanded ? "收起导航菜单" : "展开导航菜单";
        }
        else
        {
            drawer = new DrawerLayout(UiContext);
            drawer.AddView(content, new DrawerLayout.LayoutParams(-1, -1));
            drawer.AddView(drawerPanel, new DrawerLayout.LayoutParams(Dp(drawerWidthDp), -1)
                { Gravity = (int)GravityCompat.Start });
            root.AddView(drawer, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        SetContentView(root);
        UpdateSystemBars(Window!, root);

        if (toolPage is not null)
        {
            toolPage.RefreshLayout();
            RenderTool();
        }
        else if (showingAbout) RenderAbout();
        else RenderHome();
        if (reopenDrawer && drawer is not null) drawer.OpenDrawer((int)GravityCompat.Start, false);
    }

    private LinearLayout CreateNavigationPanel()
    {
        var panel = new LinearLayout(UiContext) { Orientation = Orientation.Vertical };
        panel.SetBackgroundColor(new global::Android.Graphics.Color(GetColor(Resource.Color.deepal_surface_container)));
        navigation = new NavigationView(UiContext) { ItemMaxLines = 2 };
        navigation.SetBackgroundColor(global::Android.Graphics.Color.Transparent);
        var header = Column(20);
        header.AddView(Text("深蓝工具箱", Resource.Style.TextAppearance_Material3_TitleLarge));
        navigation.AddHeaderView(header);
        navigation.Menu!.Add(0, HomeDestination, 0, "工具箱")!.SetIcon(Resource.Drawable.ic_toolbox);
        for (var index = 0; index < ToolRegistry.All.Count; index++)
        {
            var tool = ToolRegistry.All[index];
            navigation.Menu.Add(0, FirstToolDestination + index, index + 1, tool.Title)!.SetIcon(tool.Icon);
        }
        // Selection spans both the scrollable destinations and the fixed footer.
        navigation.Menu.SetGroupCheckable(0, true, false);
        navigation.NavigationItemSelected += (_, args) => args.Handled = NavigateTo(args.MenuItem.ItemId);
        panel.AddView(navigation, new LinearLayout.LayoutParams(-1, 0, 1));
        footerNavigation = new NavigationView(UiContext) { ItemMaxLines = 2 };
        footerNavigation.SetBackgroundColor(global::Android.Graphics.Color.Transparent);
        footerNavigation.Menu!.Add(0, AboutDestination, 0, "关于")!.SetIcon(Resource.Drawable.ic_info);
        footerNavigation.Menu.SetGroupCheckable(0, true, false);
        footerNavigation.NavigationItemSelected += (_, args) => args.Handled = NavigateTo(args.MenuItem.ItemId);
        panel.AddView(footerNavigation, new LinearLayout.LayoutParams(-1, -2));
        return panel;
    }

    private bool NavigateTo(int destination)
    {
        if (destination == SelectedDestination()) { CloseNavigation(); return true; }
        if (!CanLeaveTool()) return false;
        if (destination == HomeDestination) ShowHome();
        else if (destination == AboutDestination) ShowAbout();
        else
        {
            var index = destination - FirstToolDestination;
            if (index < 0 || index >= ToolRegistry.All.Count) return false;
            OpenTool(ToolRegistry.All[index]);
        }
        CloseNavigation();
        return true;
    }

    private int SelectedDestination()
    {
        if (showingAbout) return AboutDestination;
        for (var index = 0; index < ToolRegistry.All.Count; index++)
            if (ToolRegistry.All[index].Id == currentToolId) return FirstToolDestination + index;
        return HomeDestination;
    }

    private void UpdateNavigationSelection()
    {
        var selected = SelectedDestination();
        for (var index = 0; index < navigation.Menu!.Size(); index++)
        {
            var item = navigation.Menu.GetItem(index)!;
            item.SetChecked(item.ItemId == selected);
        }
        footerNavigation.Menu!.FindItem(AboutDestination)!.SetChecked(selected == AboutDestination);
    }

    private void ToggleNavigation()
    {
        if (drawer is not null)
        {
            if (drawer.IsDrawerVisible((int)GravityCompat.Start)) CloseNavigation();
            else drawer.OpenDrawer((int)GravityCompat.Start);
            return;
        }
        sidebarExpanded = !sidebarExpanded;
        drawerPanel.Visibility = sidebarExpanded ? ViewStates.Visible : ViewStates.Gone;
        toolbar.NavigationContentDescription = sidebarExpanded ? "收起导航菜单" : "展开导航菜单";
        UpdateWideLayout();
        if (toolPage is not null) { toolPage.RefreshLayout(); RenderTool(); }
    }

    private void CloseNavigation() => drawer?.CloseDrawer((int)GravityCompat.Start);

    private void UpdateWideLayout()
    {
        var contentWidth = windowWidthDp - (permanentDrawer && sidebarExpanded ? drawerWidthDp : 0);
        WideLayout = windowWidthDp > windowHeightDp && contentWidth >= 800 && windowHeightDp >= 360;
    }

    private void ShowDisplaySize()
    {
        int[] values = [0, 100, 125, 150, 175, 200];
        string[] labels = [$"自动（当前 {scalePercent}%）", "100%", "125%", "150%", "175%", "200%"];
        AndroidX.AppCompat.App.AlertDialog? dialog = null;
        dialog = new MaterialAlertDialogBuilder(UiContext).SetTitle("界面大小")!
            .SetSingleChoiceItems(labels, Array.IndexOf(values, requestedScale), (_, args) =>
            {
                dialog!.Dismiss();
                requestedScale = values[args.Which];
                GetSharedPreferences("display", FileCreationMode.Private)!.Edit()!.PutInt("scalePercent", requestedScale)!.Apply();
                RebuildShell();
            })!.SetNegativeButton("取消", (_, _) => { })!.Create();
        dialog!.Show();
        FitDialogWindow(dialog);
    }

    public void FitDialogWindow(AndroidX.AppCompat.App.AlertDialog dialog)
    {
        if (Resources!.Configuration!.ScreenWidthDp > Resources.Configuration.ScreenHeightDp)
            dialog.Window!.SetLayout(ViewGroup.LayoutParams.MatchParent, ViewGroup.LayoutParams.MatchParent);
        UpdateSystemBars(dialog.Window!, dialog.Window!.DecorView);
    }

    private void UpdateSystemBars(Window window, View view)
    {
        var controller = WindowCompat.GetInsetsController(window, view)!;
        controller.SystemBarsBehavior = WindowInsetsControllerCompat.BehaviorShowTransientBarsBySwipe;
        if (Resources!.Configuration!.DensityDpi >= 960) controller.Hide(WindowInsetsCompat.Type.SystemBars());
        else controller.Show(WindowInsetsCompat.Type.SystemBars());
    }

    public int Dp(float value) => (int)(value * UiContext.Resources!.DisplayMetrics!.Density + 0.5f);

    public MaterialTextView Text(string value, int appearance)
    {
        var text = new MaterialTextView(UiContext) { Text = value };
        text.SetTextAppearance(appearance);
        return text;
    }

    public LinearLayout Column(int padding = 24)
    {
        var column = new LinearLayout(UiContext) { Orientation = Orientation.Vertical };
        column.SetPadding(Dp(padding), Dp(padding), Dp(padding), Dp(padding));
        return column;
    }

    public void AddSpace(LinearLayout column, int height)
        => column.AddView(new View(UiContext), new LinearLayout.LayoutParams(1, Dp(height)));

    private sealed class OvalOutlineProvider : ViewOutlineProvider
    {
        public static readonly OvalOutlineProvider Instance = new();

        public override void GetOutline(View view, global::Android.Graphics.Outline outline)
        {
            outline.SetOval(0, 0, view.Width, view.Height);
        }
    }

    public void ShowError(string message)
    {
        DiagnosticBridge.Event("app", "error_dialog");
        var dialog = new MaterialAlertDialogBuilder(UiContext).SetTitle("无法完成")!
            .SetMessage(message)!.SetPositiveButton("知道了", (_, _) => { })!.Show()!;
        FitDialogWindow(dialog);
    }

    private bool CanLeaveTool()
    {
        if (toolPage?.IsBusy != true) return true;
        Toast.MakeText(this, "请等待完成，或先取消当前操作", ToastLength.Short)?.Show();
        return false;
    }

    private void ShowHome()
    {
        if (!CanLeaveTool()) return;
        toolPage?.Dispose();
        toolPage = null;
        currentToolId = null;
        showingAbout = false;
        RenderHome();
    }

    private void RenderHome()
    {
        toolbar.Title = "深蓝工具箱";
        UpdateNavigationSelection();
        var column = Column();
        column.AddView(Text("工具箱", Resource.Style.TextAppearance_Material3_HeadlineMedium));
        AddSpace(column, 8);
        column.AddView(Text("为深蓝车机准备的实用工具。", Resource.Style.TextAppearance_Material3_BodyLarge));
        AddSpace(column, 24);
        foreach (var tool in ToolRegistry.All)
        {
            var card = new MaterialCardView(UiContext) { Clickable = true, Focusable = true };
            var row = new LinearLayout(UiContext) { Orientation = Orientation.Horizontal };
            row.SetGravity(GravityFlags.CenterVertical);
            row.SetPadding(Dp(20), Dp(24), Dp(20), Dp(24));
            var icon = new ImageView(UiContext);
            icon.SetImageResource(tool.Icon);
            icon.ImageTintList = GetColorStateList(Resource.Color.deepal_primary);
            row.AddView(icon, new LinearLayout.LayoutParams(Dp(36), Dp(36)) { MarginEnd = Dp(20) });
            var labels = new LinearLayout(UiContext) { Orientation = Orientation.Vertical };
            labels.AddView(Text(tool.Title, Resource.Style.TextAppearance_Material3_TitleLarge));
            AddSpace(labels, 8);
            labels.AddView(Text(tool.Description, Resource.Style.TextAppearance_Material3_BodyLarge));
            row.AddView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            card.AddView(row);
            card.Click += (_, _) => OpenTool(tool);
            column.AddView(card, new LinearLayout.LayoutParams(-1, -2));
            AddSpace(column, 12);
        }
        SetPage(Scroll(column));
    }

    private void OpenTool(ToolDefinition tool)
    {
        if (currentToolId == tool.Id) { CloseNavigation(); return; }
        if (!CanLeaveTool()) return;
        var next = tool.CreatePage(this);
        toolPage?.Dispose();
        toolPage = next;
        currentToolId = tool.Id;
        showingAbout = false;
        toolTitle = tool.Title;
        RenderTool();
    }

    internal bool OpenAdbInstallFromSplit(SplitApkPage source, ApkInstallRequest request, ApkInfo info)
    {
        if (!ReferenceEquals(toolPage, source) || IsFinishing || IsDestroyed) return false;
        var next = new AdbInstallPage(this, request, info);
        var previousTitle = toolTitle;
        var previousToolId = currentToolId;
        try
        {
            toolPage = next;
            toolTitle = "安装 APK";
            currentToolId = "adb-install";
            RenderTool(); // Detach the source view before disposing its temporary result.
        }
        catch
        {
            toolPage = source;
            toolTitle = previousTitle;
            currentToolId = previousToolId;
            next.Dispose();
            try { RenderTool(); }
            catch (Exception) { }
            throw;
        }
        next.TakeInstallRequest(request);
        source.Dispose();
        return true;
    }

    private void RenderTool()
    {
        toolbar.Title = toolTitle;
        UpdateNavigationSelection();
        SetPage(toolPage!.View);
    }

    private void ShowAbout()
    {
        if (!CanLeaveTool()) return;
        toolPage?.Dispose();
        toolPage = null;
        currentToolId = null;
        showingAbout = true;
        RenderAbout();
    }

    private void RenderAbout()
    {
        toolbar.Title = "关于";
        UpdateNavigationSelection();
        var column = Column();
        AddSpace(column, 24);
        column.AddView(Text("深蓝工具箱", Resource.Style.TextAppearance_Material3_HeadlineLarge));
        AddSpace(column, 24);
        column.AddView(Text("版本 " + (PackageManager!.GetPackageInfo(PackageName!, 0)?.VersionName ?? "0.4.24"), Resource.Style.TextAppearance_Material3_BodyLarge));
        AddSpace(column, 16);
        column.AddView(Text("一个简单的工具箱，每个工具专注解决一件事。", Resource.Style.TextAppearance_Material3_BodyLarge));
        AddSpace(column, 16);
        column.AddView(Text("APK 文件在本机处理，无需账号。Shizuku 安装到本机，ADB 安装到你选择的网络设备。", Resource.Style.TextAppearance_Material3_BodyLarge));
        AddSpace(column, 16);
        column.AddView(Text("卸载工具箱会清除本机签名身份。之后修改的包，更新已安装应用时需留意签名和数据。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        AddSpace(column, 24);
        var authorCard = new MaterialCardView(UiContext) { Clickable = true, Focusable = true };
        var authorRow = new LinearLayout(UiContext) { Orientation = Orientation.Horizontal };
        authorRow.SetGravity(GravityFlags.CenterVertical);
        authorRow.SetPadding(Dp(20), Dp(20), Dp(20), Dp(20));
        var avatar = new ImageView(UiContext);
        avatar.SetImageResource(Resource.Drawable.author_avatar);
        avatar.ClipToOutline = true;
        avatar.OutlineProvider = OvalOutlineProvider.Instance;
        avatar.Background = new global::Android.Graphics.Drawables.ColorDrawable(new global::Android.Graphics.Color(GetColor(Resource.Color.deepal_primary)));
        var avatarParams = new LinearLayout.LayoutParams(Dp(56), Dp(56)) { MarginEnd = Dp(16) };
        avatarParams.Gravity = GravityFlags.CenterVertical;
        authorRow.AddView(avatar, avatarParams);
        var authorLabels = new LinearLayout(UiContext) { Orientation = Orientation.Vertical };
        authorLabels.AddView(Text("雪凌Yukiryo", Resource.Style.TextAppearance_Material3_TitleLarge));
        AddSpace(authorLabels, 8);
        authorLabels.AddView(Text("mtf🏳️‍⚧️", Resource.Style.TextAppearance_Material3_BodyLarge));
        AddSpace(authorLabels, 2);
        authorLabels.AddView(Text("Indie Developer", Resource.Style.TextAppearance_Material3_BodyLarge));
        AddSpace(authorLabels, 8);
        authorLabels.AddView(Text("GitHub：github.com/yukiryo", Resource.Style.TextAppearance_Material3_BodyLarge));
        authorRow.AddView(authorLabels, new LinearLayout.LayoutParams(0, -2, 1));
        authorCard.AddView(authorRow);
        authorCard.Click += (_, _) =>
        {
            StartActivity(new Intent(Intent.ActionView, Uri.Parse("https://github.com/yukiryo")));
        };
        column.AddView(authorCard, new LinearLayout.LayoutParams(-1, -2));
        AddSpace(column, 24);
        exportDiagnostics = new MaterialButton(UiContext) { Text = "导出诊断日志" };
        exportDiagnostics.SetMinimumHeight(Dp(56));
        exportDiagnostics.Click += async (_, _) => await ExportDiagnosticsAsync();
        column.AddView(exportDiagnostics, new LinearLayout.LayoutParams(-1, -2));
        AddSpace(column, 8);
        column.AddView(Text("复现自动缩放或 APK 安装问题后，导出日志以便排查。", Resource.Style.TextAppearance_Material3_BodyMedium));
        AddSpace(column, 24);
        column.AddView(Text("使用与传播", Resource.Style.TextAppearance_Material3_TitleLarge));
        AddSpace(column, 16);
        column.AddView(Text("本工具仅供个人使用，未经作者许可，请勿二次分发、转载或发布修改版。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        SetPage(Scroll(column));
        UpdateDiagnosticButton();
    }

    public ScrollView Scroll(View child)
    {
        var scroll = new ScrollView(UiContext) { FillViewport = true };
        scroll.AddView(child);
        return scroll;
    }

    private void SetPage(View page)
    {
        diagnosticPageGeneration++;
        diagnosticCancellation?.Cancel();
        content.RemoveAllViews();
        content.AddView(page, new FrameLayout.LayoutParams(-1, -1));
    }

    public async Task<(string Path, string Name)?> ChooseApkAsync(CancellationToken token)
    {
        var intent = new Intent(Intent.ActionOpenDocument);
        intent.AddCategory(Intent.CategoryOpenable);
        intent.SetType("application/vnd.android.package-archive");
        var uri = await RequestDocumentAsync(intent, OpenDocumentRequest);
        if (uri is null) return null;
        using var cursor = ContentResolver!.Query(uri, ["_display_name"], null, null, null);
        var name = cursor?.MoveToFirst() == true ? cursor.GetString(0) ?? "安装包.apk" : "安装包.apk";
        if (!name.EndsWith(".apk", StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("请选择 .apk 文件。XAPK、APKM 和 AAB 不能直接修改。");
        var folder = Path.Combine(CacheDir!.AbsolutePath, "inputs");
        Directory.CreateDirectory(folder);
        var path = Path.Combine(folder, Guid.NewGuid().ToString("N") + ".apk");
        try
        {
            await using var source = ContentResolver.OpenInputStream(uri)!;
            await using var target = File.Create(path);
            await source.CopyToAsync(target, token);
            return (path, name);
        }
        catch
        {
            File.Delete(path);
            throw;
        }
    }

    public async Task<bool> SaveApkAsync(string path, string name)
    {
        var intent = new Intent(Intent.ActionCreateDocument);
        intent.AddCategory(Intent.CategoryOpenable);
        intent.SetType("application/vnd.android.package-archive");
        intent.PutExtra(Intent.ExtraTitle, name);
        var uri = await RequestDocumentAsync(intent, SaveDocumentRequest);
        if (uri is null) return false;
        await using var source = File.OpenRead(path);
        await using var target = ContentResolver!.OpenOutputStream(uri, "wt")!;
        await source.CopyToAsync(target);
        return true;
    }

    private Task<Uri?> RequestDocumentAsync(Intent intent, int requestKind, CancellationToken token = default)
    {
        if (diagnosticActivityDestroyed || IsFinishing || IsDestroyed) throw new OperationCanceledException("页面已关闭。");
        var requestCode = Interlocked.Increment(ref nextDocumentRequestCode);
        if (requestCode > ushort.MaxValue) throw new InvalidOperationException("文件选择次数过多，请重新启动工具箱。");
        return documentRequests.RequestAsync(requestCode, () => StartActivityForResult(intent, requestCode), token);
    }

    protected override void OnActivityResult(int requestCode, Result resultCode, Intent? data)
    {
        base.OnActivityResult(requestCode, resultCode, data);
        documentRequests.Complete(requestCode, resultCode == Result.Ok ? data?.Data : null);
    }

    protected override void OnSaveInstanceState(Bundle outState)
    {
        outState.PutInt(DocumentSequenceKey, Volatile.Read(ref nextDocumentRequestCode));
        base.OnSaveInstanceState(outState);
    }

    protected override void OnDestroy()
    {
        backgroundPermissionFlow?.Cancel();
        diagnosticActivityDestroyed = true;
        activityCancellation.Cancel();
        diagnosticCancellation?.Cancel();
        if (toolPage?.IsBusy == true) toolPage.Cancel(); else toolPage?.Dispose();
        documentRequests.Cancel();
        base.OnDestroy();
    }

    private bool DiagnosticPageIsCurrent(int generation)
        => !diagnosticActivityDestroyed && !IsFinishing && !IsDestroyed && showingAbout && generation == diagnosticPageGeneration;

    private void UpdateDiagnosticButton()
    {
        if (diagnosticActivityDestroyed || !showingAbout || exportDiagnostics is null) return;
        exportDiagnostics.Enabled = diagnosticCancellation is null && !diagnosticExport.IsBusy && !documentRequests.IsPending;
        exportDiagnostics.Text = diagnosticCancellation is null ? "导出诊断日志" : "正在整理诊断日志…";
    }

    private async Task ExportDiagnosticsAsync()
    {
        if (diagnosticActivityDestroyed || !showingAbout || diagnosticCancellation is not null || documentRequests.IsPending) return;
        var generation = diagnosticPageGeneration;
        using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(activityCancellation.Token);
        diagnosticCancellation = cancellation;
        UpdateDiagnosticButton();
        DiagnosticBridge.Event("diagnostics", "export_requested");
        var appContext = ApplicationContext ?? this;
        try
        {
            var fileName = $"深蓝工具箱-诊断-{DateTime.Now:yyyyMMdd-HHmmss}.txt";
            var result = await diagnosticExport.RunAsync(() => DiagnosticBridge.Export(appContext), async token =>
            {
                token.ThrowIfCancellationRequested();
                if (!DiagnosticPageIsCurrent(generation)) throw new OperationCanceledException(token);
                using var intent = new Intent(Intent.ActionCreateDocument);
                intent.AddCategory(Intent.CategoryOpenable);
                intent.SetType("text/plain");
                intent.PutExtra(Intent.ExtraTitle, fileName);
                Uri? uri;
                try { uri = await RequestDocumentAsync(intent, DiagnosticDocumentRequest, token); }
                catch (ActivityNotFoundException) { throw new DiagnosticDocumentUnavailableException(); }
                token.ThrowIfCancellationRequested();
                if (!DiagnosticPageIsCurrent(generation)) throw new OperationCanceledException(token);
                if (uri is null) return null;
                var resolver = appContext.ContentResolver ?? throw new IOException("文件保存器不可用。");
                return () => resolver.OpenOutputStream(uri, "wt") ?? throw new IOException("无法打开保存位置。");
            }, cancellation.Token);
            if (cancellation.IsCancellationRequested || !DiagnosticPageIsCurrent(generation)) return;
            switch (result.Outcome)
            {
                case DiagnosticExportOutcome.Saved:
                    DiagnosticBridge.Event("diagnostics", "export_saved");
                    Toast.MakeText(this, "诊断日志已保存", ToastLength.Short)?.Show();
                    break;
                case DiagnosticExportOutcome.Cancelled:
                    DiagnosticBridge.Event("diagnostics", "export_cancelled");
                    break;
                case DiagnosticExportOutcome.Busy:
                    Toast.MakeText(this, "上一项日志操作仍在结束，请稍后再试", ToastLength.Short)?.Show();
                    break;
                case DiagnosticExportOutcome.CopyAvailable:
                    ShowDiagnosticCopyFallback(result.Path!, generation);
                    break;
                case DiagnosticExportOutcome.Failed:
                    DiagnosticBridge.Event("diagnostics", "export_failed", result.Stage + ":" + result.Error?.GetType().Name);
                    ShowError(result.Error is TimeoutException
                        ? result.Stage == DiagnosticExportStage.Collecting ? "日志整理等待超时，请稍后重试。" : "日志保存等待超时，请稍后查看目标文件；本次未确认保存完成。"
                        : result.Stage == DiagnosticExportStage.Collecting ? "诊断日志未能生成，请重试。" : "日志未能保存，请重新选择保存位置。");
                    break;
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception error)
        {
            DiagnosticBridge.Event("diagnostics", "export_failed", error.GetType().Name);
            if (DiagnosticPageIsCurrent(generation)) ShowError("诊断日志导出未完成，请重试。");
        }
        finally
        {
            if (ReferenceEquals(diagnosticCancellation, cancellation)) diagnosticCancellation = null;
            UpdateDiagnosticButton();
        }
    }

    private void ShowDiagnosticCopyFallback(string path, int generation)
    {
        var dialog = new MaterialAlertDialogBuilder(UiContext).SetTitle("复制诊断日志")!
            .SetMessage("此设备没有可用的文件保存器。可以复制日志，再粘贴发送；较长日志会截断。")!
            .SetPositiveButton("复制日志", async (_, _) => await CopyDiagnosticLogAsync(path, generation))!
            .SetNegativeButton("取消", (_, _) => { })!.Show()!;
        FitDialogWindow(dialog);
    }

    private async Task CopyDiagnosticLogAsync(string path, int generation)
    {
        if (!DiagnosticPageIsCurrent(generation) || diagnosticCancellation is not null) return;
        using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(activityCancellation.Token);
        diagnosticCancellation = cancellation;
        UpdateDiagnosticButton();
        try
        {
            var text = await diagnosticExport.PrepareClipboardAsync(path, cancellation.Token);
            if (cancellation.IsCancellationRequested || !DiagnosticPageIsCurrent(generation)) return;
            var clipboard = GetSystemService(ClipboardService) as global::Android.Content.ClipboardManager
                ?? throw new IOException("剪贴板不可用。");
            using var clip = ClipData.NewPlainText("深蓝工具箱诊断日志", text);
            clipboard.PrimaryClip = clip;
            DiagnosticBridge.Event("diagnostics", "export_copied");
            Toast.MakeText(this, "诊断日志已复制", ToastLength.Short)?.Show();
        }
        catch (OperationCanceledException) { }
        catch (Exception error)
        {
            DiagnosticBridge.Event("diagnostics", "copy_failed", error.GetType().Name);
            if (DiagnosticPageIsCurrent(generation)) ShowError("日志未能复制，请稍后重试。");
        }
        finally
        {
            if (ReferenceEquals(diagnosticCancellation, cancellation)) diagnosticCancellation = null;
            UpdateDiagnosticButton();
        }
    }

    private sealed class BackAction(Action action) : AndroidX.Activity.OnBackPressedCallback(true)
    {
        public override void HandleOnBackPressed() => action();
    }

    private sealed class SystemInsets : Java.Lang.Object, IOnApplyWindowInsetsListener
    {
        public WindowInsetsCompat? OnApplyWindowInsets(View? view, WindowInsetsCompat? insets)
        {
            if (view is null || insets is null) return insets;
            var bars = insets.GetInsets(WindowInsetsCompat.Type.SystemBars())!;
            view.SetPadding(bars.Left, bars.Top, bars.Right, bars.Bottom);
            return WindowInsetsCompat.Consumed;
        }
    }
}
