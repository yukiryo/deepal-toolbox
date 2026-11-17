using Deepal.Toolbox.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage;
using Microsoft.Windows.Storage.Pickers;
using Windows.System;

namespace Deepal.Toolbox.App.Modules.SplitApk;

public sealed partial class SplitApkPage : Page, ICancellableTool
{
    private readonly ToolContext context;
    private readonly ApkService service = new();
    private ApkInfo? selected;
    private ApkModificationResult? result;
    private CancellationTokenSource? cancellation;
    private Task? running;
    private bool busy;
    private bool initialized;

    public SplitApkPage(ToolContext context)
    {
        InitializeComponent();
        this.context = context;
        initialized = true;
        SetBusy(false);
    }

    private async void ChooseButton_Click(object sender, RoutedEventArgs args)
    {
        try
        {
            var picker = new FileOpenPicker(context.Window.AppWindow.Id) { SuggestedStartLocation = PickerLocationId.Downloads };
            picker.FileTypeFilter.Add(".apk");
            if (await picker.PickSingleFileAsync() is { } file) await SelectAsync(file.Path);
        }
        catch (Exception exception) { ShowError(exception); }
    }

    private async Task SelectAsync(string path)
    {
        if (busy) return;
        SetBusy(true);
        StatusBar.IsOpen = false;
        ResultCard.Visibility = Visibility.Collapsed;
        result = null;
        selected = null;
        try
        {
            var info = await service.InspectAsync(path);
            selected = info;
            FileNameLabel.Text = Path.GetFileName(info.FilePath);
            InputHintLabel.Text = info.FilePath;
            PackageLabel.Text = info.PackageName;
            VersionLabel.Text = $"{info.VersionName} · {info.FileSize / 1048576d:0.0} MB";
            FileDetails.Visibility = Visibility.Visible;
            AlreadyConfiguredBar.IsOpen = info.IsConfigured;
            OutputPathBox.Text = AvailablePath(Path.GetDirectoryName(info.FilePath)!, Path.GetFileNameWithoutExtension(info.FilePath) + "-修改");
            ChooseButton.Content = "重新选择";
        }
        catch (Exception exception)
        {
            FileNameLabel.Text = "选择一个 APK";
            InputHintLabel.Text = "也可以将文件拖到这里";
            FileDetails.Visibility = Visibility.Collapsed;
            AlreadyConfiguredBar.IsOpen = false;
            OutputPathBox.Text = "";
            ShowError(exception);
        }
        finally { SetBusy(false); }
    }

    private async void OutputFolderButton_Click(object sender, RoutedEventArgs args)
    {
        if (selected is null) return;
        try
        {
            var picker = new FolderPicker(context.Window.AppWindow.Id);
            if (await picker.PickSingleFolderAsync() is { } folder)
                OutputPathBox.Text = AvailablePath(folder.Path, Path.GetFileNameWithoutExtension(selected.FilePath) + "-修改");
        }
        catch (Exception exception) { ShowError(exception); }
    }

    private async void BuildButton_Click(object sender, RoutedEventArgs args) => await StartBuildAsync(false);

    private async void BuildAndInstallButton_Click(object sender, RoutedEventArgs args) => await StartBuildAsync(true);

    private async Task StartBuildAsync(bool openInstall)
    {
        if (selected is null || busy || Options() is null) return;
        using var cts = new CancellationTokenSource();
        cancellation = cts;
        SetBusy(true);
        StatusBar.IsOpen = false;
        ResultCard.Visibility = Visibility.Collapsed;
        result = null;
        ProgressPanel.Visibility = Visibility.Visible;
        BuildProgressBar.Value = 0;
        try
        {
            var progress = new Progress<BuildProgress>(value =>
            {
                if (cts.IsCancellationRequested || cancellation != cts) return;
                BuildProgressBar.Value = value.Percent;
                ProgressLabel.Text = value.Message;
            });
            var task = BuildAndOpenAsync(selected.FilePath, OutputPathBox.Text.Trim(), openInstall, progress, cts.Token);
            running = task;
            await task;
        }
        catch (OperationCanceledException) { ShowCancelled(); }
        catch (Exception exception) { ShowBuildOrHandoffError(exception); }
        finally
        {
            running = null;
            cancellation = null;
            ProgressPanel.Visibility = Visibility.Collapsed;
            SetBusy(false);
        }
    }

    private async Task BuildAndOpenAsync(string inputPath, string outputPath, bool openInstall,
        IProgress<BuildProgress> progress, CancellationToken token)
    {
        var options = Options() ?? throw new InvalidOperationException("请选择修改项目，并填写有效的初始 DPI。");
        result = await service.ModifyAsync(inputPath, outputPath, options, progress, token);
        token.ThrowIfCancellationRequested();
        ResultPathLabel.Text = result.OutputPath;
        ResultDetailsLabel.Text = (result.Changes.Count == 0 ? "原包已有所选配置，保留并重新签名。" : string.Join("\n", result.Changes))
            + "\n\n包名：" + result.PackageName + "\n签名证书 SHA-256：\n" + result.CertificateSha256;
        ResultCard.Visibility = Visibility.Visible;
        if (openInstall) await OpenResultForInstallAsync(result, token);
    }

    private async void InstallResultButton_Click(object sender, RoutedEventArgs args)
    {
        if (busy || result is not { } completed) return;
        using var source = new CancellationTokenSource();
        cancellation = source;
        SetBusy(true);
        StatusBar.IsOpen = false;
        try
        {
            running = OpenResultForInstallAsync(completed, source.Token);
            await running;
        }
        catch (OperationCanceledException) { ShowCancelled(); }
        catch (Exception exception) { ShowBuildOrHandoffError(exception); }
        finally
        {
            running = null;
            cancellation = null;
            SetBusy(false);
        }
    }

    private async Task OpenResultForInstallAsync(ApkModificationResult completed, CancellationToken token)
    {
        ApkInstallRequest? request = null;
        try
        {
            ProgressLabel.Text = "正在准备安装包…";
            request = await ApkInstallRequest.CreateAsync(completed.OutputPath, Path.GetFileName(completed.OutputPath),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DeepalToolbox", "install-staging"), token);
            token.ThrowIfCancellationRequested();
            await context.OpenApkInstallAsync(request, token);
            request = null;
        }
        finally { request?.Dispose(); }
    }

    private void ShowCancelled() => ShowStatus("已取消", result is null
        ? "原 APK 保留，可以重新修改。" : "修改后的 APK 已保留，可以稍后点击“安装此APK”。", InfoBarSeverity.Informational);

    private void ShowBuildOrHandoffError(Exception exception)
    {
        if (result is null) ShowError(exception);
        else ShowStatus("已修改，未能打开安装", exception.Message + "\n修改后的 APK 已保留，可点击“安装此APK”重试。", InfoBarSeverity.Warning);
    }

    private void CancelButton_Click(object sender, RoutedEventArgs args)
    {
        cancellation?.Cancel();
        CancelButton.IsEnabled = false;
        ProgressLabel.Text = "正在取消…";
    }

    public async Task CancelAndWaitAsync()
    {
        cancellation?.Cancel();
        if (running is { } task)
        {
            try { await task; }
            catch (OperationCanceledException) { }
            catch (Exception) { /* The active operation reports its own error. */ }
        }
    }

    private async void OpenFolderButton_Click(object sender, RoutedEventArgs args)
    {
        if (busy || result is null) return;
        try
        {
            var folder = await StorageFolder.GetFolderFromPathAsync(Path.GetDirectoryName(result.OutputPath)!);
            var file = await StorageFile.GetFileFromPathAsync(result.OutputPath);
            var options = new FolderLauncherOptions();
            options.ItemsToSelect.Add(file);
            await Launcher.LaunchFolderAsync(folder, options);
        }
        catch (Exception exception) { ShowError(exception); }
    }

    private void DropZone_DragOver(object sender, DragEventArgs args)
    {
        args.AcceptedOperation = !busy && args.DataView.Contains(StandardDataFormats.StorageItems)
            ? DataPackageOperation.Copy : DataPackageOperation.None;
        args.DragUIOverride.Caption = "选择这个 APK";
    }

    private async void DropZone_Drop(object sender, DragEventArgs args)
    {
        if (busy) return;
        var deferral = args.GetDeferral();
        try
        {
            var items = await args.DataView.GetStorageItemsAsync();
            if (items.Count != 1 || items[0] is not StorageFile file)
                ShowStatus("请选择一个 APK", "每次制作一个安装包。", InfoBarSeverity.Warning);
            else await SelectAsync(file.Path);
        }
        catch (Exception exception) { ShowError(exception); }
        finally { deferral.Complete(); }
    }

    private void SetBusy(bool value)
    {
        busy = value;
        context.SetBusy(value);
        ChooseButton.IsEnabled = !value;
        BuildButton.IsEnabled = !value && selected != null && Options() is not null;
        BuildAndInstallButton.IsEnabled = BuildButton.IsEnabled;
        InstallResultButton.IsEnabled = !value && result != null;
        OpenFolderButton.IsEnabled = !value && result != null;
        OutputFolderButton.IsEnabled = !value && selected != null;
        OutputPathBox.IsEnabled = !value && selected != null;
        EnableSplitCheckBox.IsEnabled = EnableDpiCheckBox.IsEnabled = !value;
        DpiNumberBox.IsEnabled = !value;
        DpiSettingsPanel.Visibility = EnableDpiCheckBox.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        CancelButton.Visibility = value && cancellation != null ? Visibility.Visible : Visibility.Collapsed;
        CancelButton.IsEnabled = true;
    }

    private ApkModificationOptions? Options()
    {
        var split = EnableSplitCheckBox.IsChecked == true;
        if (EnableDpiCheckBox.IsChecked != true) return split ? new ApkModificationOptions(true, null) : null;
        var value = DpiNumberBox.Value;
        if (double.IsNaN(value) || value != Math.Truncate(value) || value > 1280 || (value != 0 && value < 80)) return null;
        return new ApkModificationOptions(split, (int)value);
    }

    private void ModificationOptions_Changed(object sender, RoutedEventArgs args) => InvalidateResult();
    private void DpiNumberBox_ValueChanged(NumberBox sender, NumberBoxValueChangedEventArgs args) => InvalidateResult();

    private void InvalidateResult()
    {
        if (!initialized || busy) return;
        if (result is { } previous && selected is not null && OutputPathBox.Text.Trim() == previous.OutputPath)
            OutputPathBox.Text = AvailablePath(Path.GetDirectoryName(previous.OutputPath)!, Path.GetFileNameWithoutExtension(selected.FilePath) + "-修改");
        result = null;
        ResultCard.Visibility = Visibility.Collapsed;
        SetBusy(false);
    }

    private void ShowError(Exception exception) => ShowStatus("未能完成", exception.Message, InfoBarSeverity.Error);

    private void ShowStatus(string title, string message, InfoBarSeverity severity)
    {
        StatusBar.Title = title;
        StatusBar.Message = message;
        StatusBar.Severity = severity;
        StatusBar.IsOpen = true;
    }

    private static string AvailablePath(string directory, string baseName)
    {
        var path = Path.Combine(directory, baseName + ".apk");
        for (var i = 2; File.Exists(path); i++) path = Path.Combine(directory, $"{baseName} ({i}).apk");
        return path;
    }
}
