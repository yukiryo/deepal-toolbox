using System.Runtime.InteropServices;
using Deepal.Toolbox.App.Modules;
using Deepal.Toolbox.App.Pages;
using Deepal.Toolbox.Core;
using Microsoft.UI;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Graphics;

namespace Deepal.Toolbox.App;

public sealed partial class MainWindow : Window
{
    private readonly ToolRegistry registry = new();
    private readonly Dictionary<string, Page> pages = [];
    private bool busy;
    private bool closingConfirmed;
    private bool closeDialogOpen;
    private bool openingApkInstall;

    public MainWindow()
    {
        InitializeComponent();
        Title = "深蓝工具箱";
        SystemBackdrop = new MicaBackdrop();
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        AppWindow.TitleBar.PreferredHeightOption = TitleBarHeightOption.Tall;
        AppWindow.TitleBar.ButtonBackgroundColor = Colors.Transparent;
        AppWindow.TitleBar.ButtonInactiveBackgroundColor = Colors.Transparent;
        ResizeToWorkArea();

        foreach (var module in registry.Tools)
            Navigation.MenuItems.Add(new NavigationViewItem
            {
                Content = module.Title,
                Tag = module.Id,
                Icon = new FontIcon { Glyph = module.IconGlyph }
            });
        pages["home"] = new HomePage(registry, NavigateTo);
        Navigation.SelectedItem = HomeNavigation;
        PageHost.Content = pages["home"];
        AppWindow.Closing += OnClosing;
    }

    public void NavigateTo(string id)
    {
        if (busy) return;
        var item = Navigation.MenuItems.Concat(Navigation.FooterMenuItems).OfType<NavigationViewItem>()
            .FirstOrDefault(i => i.Tag as string == id);
        if (item != null) Navigation.SelectedItem = item;
    }

    private void TitleBar_PaneToggleRequested(TitleBar sender, object args) => Navigation.IsPaneOpen = !Navigation.IsPaneOpen;

    private void TitleBar_BackRequested(TitleBar sender, object args) => NavigateTo("home");

    private void Navigation_SelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (args.SelectedItemContainer?.Tag is not string id) return;
        if (!pages.TryGetValue(id, out var page))
        {
            page = CreatePage(id);
            if (page is null) return;
            pages[id] = page;
        }
        PageHost.Content = page;
        AppTitleBar.IsBackButtonVisible = id != "home";
        if (Navigation.IsLoaded && Navigation.DisplayMode != NavigationViewDisplayMode.Expanded) Navigation.IsPaneOpen = false;
    }

    private Page? CreatePage(string id) => id == "about" ? new AboutPage()
        : registry.Find(id)?.CreatePage(new ToolContext(this, SetBusy, OpenApkInstallAsync));

    private async Task OpenApkInstallAsync(ApkInstallRequest request, CancellationToken cancellationToken)
    {
        if (openingApkInstall) throw new InvalidOperationException("正在打开安装页，请稍候。");
        openingApkInstall = true;
        var previous = Navigation.SelectedItem;
        try
        {
            cancellationToken.ThrowIfCancellationRequested();
            var item = Navigation.MenuItems.OfType<NavigationViewItem>().SingleOrDefault(value => value.Tag as string == "adb-install")
                ?? throw new InvalidOperationException("安装功能尚未注册。");
            if (!pages.TryGetValue("adb-install", out var page))
            {
                page = CreatePage("adb-install") ?? throw new InvalidOperationException("未能创建安装页。");
                pages["adb-install"] = page;
            }
            if (page is not IApkInstallTarget destination) throw new InvalidOperationException("安装页无法接收安装包。");

            // Complete navigation before ownership changes, so failed navigation cannot
            // leave the cached destination holding a request released by its sender.
            Navigation.SelectedItem = item;
            if (!ReferenceEquals(PageHost.Content, page)) throw new InvalidOperationException("未能打开安装页，请重试。");
            await destination.AcceptApkInstallAsync(request, cancellationToken);
        }
        catch
        {
            Navigation.SelectedItem = previous;
            throw;
        }
        finally { openingApkInstall = false; }
    }

    private void SetBusy(bool value)
    {
        busy = value;
        foreach (var item in Navigation.MenuItems.OfType<NavigationViewItem>()) item.IsEnabled = !value;
        foreach (var item in Navigation.FooterMenuItems.OfType<NavigationViewItem>()) item.IsEnabled = !value;
        AppTitleBar.IsBackButtonEnabled = !value;
    }

    private async void OnClosing(AppWindow sender, AppWindowClosingEventArgs args)
    {
        if (!busy || closingConfirmed) return;
        args.Cancel = true;
        if (closeDialogOpen) return;
        closeDialogOpen = true;
        try
        {
            var dialog = new ContentDialog
            {
                XamlRoot = RootGrid.XamlRoot,
                Title = "任务还在进行中",
                Content = "关闭工具箱会中止当前任务。",
                PrimaryButtonText = "中止并关闭",
                CloseButtonText = "继续任务",
                DefaultButton = ContentDialogButton.Close
            };
            if (await dialog.ShowAsync() == ContentDialogResult.Primary)
            {
                closingConfirmed = true;
                if (PageHost.Content is ICancellableTool tool) await tool.CancelAndWaitAsync();
                Close();
            }
        }
        finally { closeDialogOpen = false; }
    }

    private void ResizeToWorkArea()
    {
        var handle = WinRT.Interop.WindowNative.GetWindowHandle(this);
        var scale = GetDpiForWindow(handle) / 96d;
        var display = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary);
        var area = display.WorkArea;
        var width = Math.Min((int)(1000 * scale), area.Width - 60);
        var height = Math.Min((int)(680 * scale), area.Height - 60);
        AppWindow.MoveAndResize(new RectInt32(area.X + (area.Width - width) / 2, area.Y + (area.Height - height) / 2, width, height));
    }

    [DllImport("user32.dll")]
    private static extern uint GetDpiForWindow(nint window);
}

public interface ICancellableTool
{
    Task CancelAndWaitAsync();
}
