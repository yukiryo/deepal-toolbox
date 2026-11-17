using System.Globalization;
using Android.Text;
using Android.Views;
using Android.Widget;
using Deepal.Toolbox.Core;
using Google.Android.Material.Button;
using Google.Android.Material.Card;
using Google.Android.Material.CheckBox;
using Google.Android.Material.ProgressIndicator;
using Google.Android.Material.TextField;
using Google.Android.Material.TextView;

namespace Deepal.Toolbox.Android.Modules;

internal sealed class SplitApkPage : IToolPage
{
    private readonly MainActivity activity;
    private readonly ApkService service;
    private readonly string outputDirectory;
    private MaterialButton choose = null!;
    private MaterialButton build = null!;
    private MaterialButton install = null!;
    private MaterialButton cancel = null!;
    private MaterialCheckBox splitOption = null!;
    private MaterialCheckBox dpiOption = null!;
    private LinearLayout dpiOptions = null!;
    private TextInputLayout dpiInputBox = null!;
    private TextInputEditText dpiInput = null!;
    private MaterialTextView selectionHint = null!;
    private MaterialTextView fileInfo = null!;
    private MaterialTextView status = null!;
    private LinearProgressIndicator progress = null!;
    private (string Path, string Name)? input;
    private string? resultPath;
    private string fileText = "尚未选择文件";
    private string statusText = "原 APK 会保留。";
    private bool enableSplit = true, includeDpi;
    private string dpiText = "0";
    private int progressValue;
    private bool progressVisible, progressIndeterminate, canCancel, disposed;
    private CancellationTokenSource? cancellation;
    private Task? runningTask;
    public View View { get; private set; } = null!;
    public bool IsBusy { get; private set; }

    public SplitApkPage(MainActivity activity)
    {
        this.activity = activity;
        service = new ApkService(Path.Combine(activity.FilesDir!.AbsolutePath, "DeepalToolbox"));
        outputDirectory = Path.GetFullPath(Path.Combine(activity.CacheDir!.AbsolutePath, "outputs"));
        RefreshLayout();
    }

    public void RefreshLayout()
    {
        var column = activity.Column();
        column.AddView(activity.Text("修改APK", Resource.Style.TextAppearance_Material3_HeadlineMedium));
        activity.AddSpace(column, 8);
        column.AddView(activity.Text("选择完整 APK，勾选要修改的项目，再保存或继续安装。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        activity.AddSpace(column, 24);
        var panels = new LinearLayout(activity.UiContext)
            { Orientation = activity.WideLayout ? Orientation.Horizontal : Orientation.Vertical };

        var inputColumn = activity.Column(20);
        inputColumn.AddView(activity.Text("安装包", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(inputColumn, 16);
        choose = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle)
            { Text = input is null ? "选择 APK" : "更换 APK" };
        choose.SetMinimumHeight(activity.Dp(56));
        choose.Click += async (_, _) => await ChooseAsync();
        inputColumn.AddView(choose, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(inputColumn, 16);
        fileInfo = activity.Text(fileText, Resource.Style.TextAppearance_Material3_BodyLarge);
        fileInfo.SetTextIsSelectable(true);
        inputColumn.AddView(fileInfo);
        var inputCard = new MaterialCardView(activity.UiContext);
        inputCard.AddView(inputColumn);
        var inputPanel = activity.Column(0);
        inputPanel.AddView(inputCard, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(inputPanel, 16);

        var modificationColumn = activity.Column(20);
        modificationColumn.AddView(activity.Text("修改项目", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(modificationColumn, 12);
        splitOption = new MaterialCheckBox(activity.UiContext) { Text = "分屏兼容", Checked = enableSplit };
        splitOption.SetMinimumHeight(activity.Dp(56));
        splitOption.CheckedChange += (_, args) =>
        {
            if (disposed || IsBusy || enableSplit == args.IsChecked) return;
            enableSplit = args.IsChecked;
            OptionsChanged();
        };
        modificationColumn.AddView(splitOption, new LinearLayout.LayoutParams(-1, -2));
        dpiOption = new MaterialCheckBox(activity.UiContext) { Text = "加入应用内DPI工具", Checked = includeDpi };
        dpiOption.SetMinimumHeight(activity.Dp(56));
        dpiOption.CheckedChange += (_, args) =>
        {
            if (disposed || IsBusy || includeDpi == args.IsChecked) return;
            includeDpi = args.IsChecked;
            OptionsChanged();
        };
        modificationColumn.AddView(dpiOption, new LinearLayout.LayoutParams(-1, -2));
        dpiOptions = activity.Column(0);
        activity.AddSpace(dpiOptions, 8);
        dpiInputBox = new TextInputLayout(activity.UiContext) { Hint = "初始 DPI（0 跟随系统）" };
        var edit = new TextInputEditText(activity.UiContext) { InputType = InputTypes.ClassNumber, Text = dpiText };
        edit.SetSingleLine(true);
        edit.SetMinimumHeight(activity.Dp(56));
        edit.TextChanged += (_, _) =>
        {
            var value = edit.Text ?? "";
            if (disposed || IsBusy || string.Equals(dpiText, value, StringComparison.Ordinal)) return;
            dpiText = value;
            OptionsChanged();
        };
        dpiInput = edit;
        dpiInputBox.AddView(dpiInput, new LinearLayout.LayoutParams(-1, -2));
        dpiOptions.AddView(dpiInputBox, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(dpiOptions, 8);
        dpiOptions.AddView(activity.Text("填写 0（跟随系统）或 80–1280 的整数。安装后可在目标应用的 DPI 入口随时调整，仅影响该应用，不改变系统 DPI。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        modificationColumn.AddView(dpiOptions, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(modificationColumn, 12);
        modificationColumn.AddView(activity.Text("未勾选的项目本次不改动，原 APK 已有配置会保留。",
            Resource.Style.TextAppearance_Material3_BodyMedium));
        selectionHint = activity.Text("至少选择一个修改项目。", Resource.Style.TextAppearance_Material3_BodyMedium);
        selectionHint.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        modificationColumn.AddView(selectionHint);
        var modificationCard = new MaterialCardView(activity.UiContext);
        modificationCard.AddView(modificationColumn);
        inputPanel.AddView(modificationCard, new LinearLayout.LayoutParams(-1, -2));
        panels.AddView(inputPanel, activity.WideLayout
            ? new LinearLayout.LayoutParams(0, -2, 1) { MarginEnd = activity.Dp(16) }
            : new LinearLayout.LayoutParams(-1, -2) { BottomMargin = activity.Dp(16) });

        var outputColumn = activity.Column(20);
        outputColumn.AddView(activity.Text("修改与安装", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(outputColumn, 16);
        install = new MaterialButton(activity.UiContext);
        install.SetMinimumHeight(activity.Dp(56));
        install.Click += async (_, _) => await BuildAndInstallAsync();
        outputColumn.AddView(install, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(outputColumn, 12);
        build = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle);
        build.SetMinimumHeight(activity.Dp(56));
        build.Click += async (_, _) => await BuildAndSaveAsync();
        outputColumn.AddView(build, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(outputColumn, 16);
        status = activity.Text(statusText, Resource.Style.TextAppearance_Material3_BodyLarge);
        status.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        outputColumn.AddView(status);
        activity.AddSpace(outputColumn, 12);
        progress = new LinearProgressIndicator(activity.UiContext) { Visibility = ViewStates.Gone, Max = 100 };
        outputColumn.AddView(progress, new LinearLayout.LayoutParams(-1, -2));
        cancel = new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle)
            { Text = "取消操作", Visibility = ViewStates.Gone };
        cancel.SetMinimumHeight(activity.Dp(56));
        cancel.Click += (_, _) => Cancel();
        activity.AddSpace(outputColumn, 12);
        outputColumn.AddView(cancel, new LinearLayout.LayoutParams(-1, -2));
        var outputCard = new MaterialCardView(activity.UiContext);
        outputCard.AddView(outputColumn);
        panels.AddView(outputCard, activity.WideLayout
            ? new LinearLayout.LayoutParams(0, -2, 1)
            : new LinearLayout.LayoutParams(-1, -2));
        column.AddView(panels, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(column, 24);
        column.AddView(activity.Text("安装前须知", Resource.Style.TextAppearance_Material3_TitleMedium));
        activity.AddSpace(column, 8);
        column.AddView(activity.Text("新包会重新签名。若已安装不同签名的版本，可能需要先备份数据、卸载旧版。分屏效果取决于车机系统和应用本身。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        View = activity.Scroll(column);
        UpdateControls();
    }

    private async Task ChooseAsync() => await RunAsync("读取 APK", async token =>
    {
        var selected = await activity.ChooseApkAsync(token);
        if (selected is null)
        {
            statusText = input is null ? "尚未选择文件。" : "已取消选择，可继续处理当前 APK。";
            return;
        }
        var accepted = false;
        try
        {
            var info = await service.InspectAsync(selected.Value.Path, token);
            token.ThrowIfCancellationRequested();
            ClearFiles();
            input = selected;
            fileText = $"{selected.Value.Name}\n\n{info.PackageName}\n版本 {info.VersionName} · {info.FileSize / 1048576d:0.0} MB\n{info.ActivityCount} 个页面";
            accepted = true;
            statusText = info.IsConfigured ? "这个 APK 已包含分屏兼容配置，可继续修改所选项目。" : "准备好了，可以修改所选项目。";
        }
        finally { if (!accepted) DeleteFile(selected.Value.Path); }
    });

    private async Task BuildAndSaveAsync()
    {
        if (input is null || IsBusy || disposed || !HasValidOptions()) return;
        await RunAsync("修改并保存", async token =>
        {
            var path = await EnsureResultAsync(token);
            token.ThrowIfCancellationRequested();
            canCancel = false;
            progressVisible = false;
            statusText = "修改完成，请选择保存位置。";
            UpdateControls();
            var saved = await activity.SaveApkAsync(path, OutputName());
            statusText = saved ? "APK 已保存，也可继续安装。" : "已取消本次保存，可保存或安装已修改的 APK。";
        });
    }

    private async Task BuildAndInstallAsync()
    {
        if (input is null || IsBusy || disposed || !HasValidOptions()) return;
        await RunAsync("修改并安装", async token =>
        {
            var path = await EnsureResultAsync(token);
            token.ThrowIfCancellationRequested();
            progressVisible = progressIndeterminate = true;
            statusText = "正在准备安装包…";
            UpdateControls();
            ApkInstallRequest? request = null;
            try
            {
                request = await ApkInstallRequest.CreateAsync(path, OutputName(),
                    Path.Combine(activity.CacheDir!.AbsolutePath, "install-requests"), token);
                var info = await service.InspectAsync(request.FilePath, token);
                token.ThrowIfCancellationRequested();
                if (!activity.OpenAdbInstallFromSplit(this, request, info))
                {
                    statusText = "暂时无法打开安装页面，修改结果仍可保存或重试。";
                    return;
                }
                request = null; // The destination owns only its independent copy after navigation succeeds.
            }
            finally { request?.Dispose(); }
        });
    }

    private async Task<string> EnsureResultAsync(CancellationToken token)
    {
        if (!HasValidOptions()) throw new InvalidOperationException("请选择修改项目，并输入有效的初始 DPI。");
        if (resultPath is not null) return resultPath;
        var selected = input ?? throw new InvalidOperationException("请先选择 APK。");
        int? dpi = includeDpi && TryGetDpi(out var dpiValue) ? dpiValue : null;
        var options = new ApkModificationOptions(enableSplit, dpi);
        progressVisible = true;
        progressIndeterminate = false;
        progressValue = 0;
        UpdateControls();
        Directory.CreateDirectory(outputDirectory);
        var output = Path.Combine(outputDirectory, Guid.NewGuid().ToString("N") + ".apk");
        var reporting = new Progress<BuildProgress>(value =>
        {
            if (disposed || token.IsCancellationRequested || cancellation?.Token != token) return;
            progressValue = Math.Clamp(value.Percent, 0, 100);
            statusText = value.Message;
            UpdateControls();
        });
        try
        {
            var result = await service.ModifyAsync(selected.Path, output, options, reporting, token);
            resultPath = result.OutputPath;
            return resultPath;
        }
        catch
        {
            DeleteCachedResult(output);
            throw;
        }
    }

    private string OutputName() => Path.GetFileNameWithoutExtension(input!.Value.Name) + "-修改.apk";

    private bool TryGetDpi(out int dpi)
        => int.TryParse(dpiText, NumberStyles.None, CultureInfo.InvariantCulture, out dpi)
            && (dpi == 0 || dpi is >= 80 and <= 1280);

    private bool HasValidOptions() => (enableSplit || includeDpi) && (!includeDpi || TryGetDpi(out _));

    private void OptionsChanged()
    {
        ClearResult();
        statusText = input is null ? "选择 APK 后即可修改。" : "修改项目已更新，可按当前选择修改 APK。";
        UpdateControls();
    }

    private async Task RunAsync(string name, Func<CancellationToken, Task> action)
    {
        if (IsBusy || disposed) return;
        IsBusy = true;
        canCancel = true;
        progressVisible = progressIndeterminate = true;
        statusText = name + "中…";
        var source = cancellation = new CancellationTokenSource();
        UpdateControls();
        try
        {
            runningTask = action(source.Token);
            await runningTask;
        }
        catch (OperationCanceledException)
        {
            statusText = resultPath is null ? "已取消，当前 APK 可继续处理。" : "已取消本次操作，修改结果仍可保存或安装。";
        }
        catch (Exception exception)
        {
            statusText = resultPath is null ? "操作未完成，请检查所选 APK 后重试。" : "操作未完成，修改结果仍可保存或安装。";
            if (!disposed && !activity.IsDestroyed) activity.ShowError(exception.Message);
        }
        finally
        {
            runningTask = null;
            cancellation = null;
            source.Dispose();
            IsBusy = false;
            canCancel = progressVisible = false;
            UpdateControls();
            if (activity.IsFinishing || activity.IsDestroyed) Dispose();
        }
    }

    private void UpdateControls()
    {
        if (disposed) return;
        choose.Enabled = !IsBusy;
        splitOption.Enabled = dpiOption.Enabled = !IsBusy;
        dpiInput.Enabled = dpiInputBox.Enabled = !IsBusy;
        dpiOptions.Visibility = includeDpi ? ViewStates.Visible : ViewStates.Gone;
        dpiInputBox.Error = includeDpi && !TryGetDpi(out _) ? "请输入 0 或 80–1280 的整数。" : null;
        selectionHint.Visibility = enableSplit || includeDpi ? ViewStates.Gone : ViewStates.Visible;
        build.Enabled = install.Enabled = !IsBusy && input is not null && HasValidOptions();
        choose.Text = input is null ? "选择 APK" : "更换 APK";
        build.Text = resultPath is null ? "修改并保存APK" : "保存APK";
        install.Text = resultPath is null ? "修改并安装" : "安装此APK";
        fileInfo.Text = fileText;
        status.Text = statusText;
        if (progress.Indeterminate != progressIndeterminate)
        {
            progress.Visibility = ViewStates.Gone;
            progress.Indeterminate = progressIndeterminate;
        }
        progress.Visibility = progressVisible ? ViewStates.Visible : ViewStates.Gone;
        if (!progressIndeterminate) progress.Progress = progressValue;
        cancel.Visibility = IsBusy && canCancel ? ViewStates.Visible : ViewStates.Gone;
        cancel.Enabled = canCancel && cancellation?.IsCancellationRequested != true;
    }

    public void Cancel()
    {
        if (cancellation is null) return;
        cancellation.Cancel();
        statusText = "正在取消…";
        UpdateControls();
    }

    private void ClearFiles()
    {
        if (input is not null) DeleteFile(input.Value.Path);
        input = null;
        ClearResult();
    }

    private void ClearResult()
    {
        var previous = resultPath;
        resultPath = null;
        if (previous is not null) DeleteCachedResult(previous);
    }

    private void DeleteCachedResult(string path)
    {
        var fullPath = Path.GetFullPath(path);
        if (string.Equals(Path.GetDirectoryName(fullPath), outputDirectory, StringComparison.Ordinal)) DeleteFile(fullPath);
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        Cancel();
        _ = FinishDisposeAsync(runningTask);
    }

    private async Task FinishDisposeAsync(Task? pending)
    {
        try { if (pending is not null) await pending; }
        catch (Exception) { }
        ClearFiles();
    }

    private static void DeleteFile(string path)
    {
        try { File.Delete(path); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }
}
