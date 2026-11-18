using Android.Views;
using Android.Widget;
using Android.Graphics;
using Android.Content;
using Google.Android.Material.Button;
using Google.Android.Material.Card;
using Google.Android.Material.Dialog;
using Google.Android.Material.ProgressIndicator;
using Google.Android.Material.TextView;
using MaterialSlider = Google.Android.Material.Slider.Slider;
using MaterialDialog = AndroidX.AppCompat.App.AlertDialog;

namespace Deepal.Toolbox.Android.Modules;

internal sealed class AutoScalePage : IToolPage
{
    private readonly MainActivity activity;
    private readonly CancellationTokenSource pollCancellation = new();
    private readonly List<MaterialButton> ruleButtons = [];
    private readonly List<MaterialSlider> ruleSliders = [];
    private IReadOnlyList<AutoScaleRule> savedRules = [];
    private AutoScaleState state = AutoScaleState.Unknown with { Error = null, Status = "正在读取状态。" };
    private bool disposed, receivedState, settingsLoaded;
    private long operationEpoch, dialogGeneration;
    private MaterialDialog? activeDialog;
    private static bool PlatformSupported => (int)global::Android.OS.Build.VERSION.SdkInt >= 34;
    private MaterialButton authorize = null!, addApp = null!, enable = null!, disable = null!, restore = null!;
    private MaterialTextView stateText = null!, listHint = null!, componentHint = null!;
    private LinearLayout ruleRows = null!;
    private LinearProgressIndicator progress = null!;

    public View View { get; private set; } = null!;
    public bool IsBusy { get; private set; }

    public AutoScalePage(MainActivity activity)
    {
        this.activity = activity;
        RefreshLayout();
        _ = PollStateAsync(pollCancellation.Token);
    }

    public void RefreshLayout()
    {
        if (disposed) return;
        CloseDialog();
        var column = activity.Column();
        column.AddView(activity.Text("应用自动缩放", Resource.Style.TextAppearance_Material3_HeadlineMedium));
        activity.AddSpace(column, 8);
        column.AddView(activity.Text("添加多个应用，直接拖动各自滑块设置 25%–200% 的比例。打开列表内应用时自动缩放，离开后恢复。需要 Shizuku。",
            Resource.Style.TextAppearance_Material3_BodyLarge));
        activity.AddSpace(column, 20);

        var shizuku = activity.Column(20);
        shizuku.AddView(activity.Text("Shizuku", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(shizuku, 12);
        stateText = activity.Text("正在读取状态。", Resource.Style.TextAppearance_Material3_BodyLarge);
        stateText.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
        stateText.SetTextIsSelectable(true);
        shizuku.AddView(stateText);
        activity.AddSpace(shizuku, 12);
        authorize = Button("授权 Shizuku", AuthorizeAsync, outlined: true);
        shizuku.AddView(authorize, new LinearLayout.LayoutParams(-1, -2));
        AddCard(column, shizuku);

        activity.AddSpace(column, 20);
        var applications = activity.Column(20);
        applications.AddView(activity.Text("应用列表", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(applications, 12);
        listHint = activity.Text("正在读取已保存的应用。", Resource.Style.TextAppearance_Material3_BodyMedium);
        applications.AddView(listHint);
        activity.AddSpace(applications, 12);
        ruleRows = activity.Column(0);
        applications.AddView(ruleRows, new LinearLayout.LayoutParams(-1, -2));
        addApp = Button("添加应用", LoadAppsAsync, outlined: true);
        applications.AddView(addApp, new LinearLayout.LayoutParams(-1, -2));
        AddCard(column, applications);

        activity.AddSpace(column, 20);
        var actions = activity.Column(20);
        actions.AddView(activity.Text("操作", Resource.Style.TextAppearance_Material3_TitleLarge));
        activity.AddSpace(actions, 12);
        enable = Button("启用自动缩放", EnableAsync);
        actions.AddView(enable, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(actions, 8);
        disable = Button("停用并恢复", DisableAsync, outlined: true);
        actions.AddView(disable, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(actions, 8);
        restore = Button("立即恢复", () => RestoreAsync(clearBootIntent: false), outlined: true);
        actions.AddView(restore, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(actions, 12);
        progress = new LinearProgressIndicator(activity.UiContext)
        {
            Indeterminate = true,
            Visibility = IsBusy ? ViewStates.Visible : ViewStates.Gone
        };
        actions.AddView(progress, new LinearLayout.LayoutParams(-1, -2));
        activity.AddSpace(actions, 12);
        componentHint = activity.Text("停用会恢复窗口并保留应用列表。调整的是应用任务窗口，系统显示密度保持不变。Shizuku 中断时可能需要重新连接后恢复。",
            Resource.Style.TextAppearance_Material3_BodyMedium);
        actions.AddView(componentHint);
        AddCard(column, actions);

        View = activity.Scroll(column);
        RenderRules();
        stateText.Text = DescribeState();
        UpdateControls();
    }

    private MaterialButton Button(string text, Func<Task> action, bool outlined = false)
    {
        var button = outlined
            ? new MaterialButton(activity.UiContext, null, Resource.Attribute.materialButtonOutlinedStyle) { Text = text }
            : new MaterialButton(activity.UiContext) { Text = text };
        button.SetMinimumHeight(activity.Dp(56));
        button.Click += async (_, _) => { if (!disposed && !IsBusy && activeDialog is null) await action(); };
        return button;
    }

    private void AddCard(LinearLayout column, LinearLayout child)
    {
        var card = new MaterialCardView(activity.UiContext);
        card.AddView(child);
        column.AddView(card, new LinearLayout.LayoutParams(-1, -2));
    }

    private void RenderRules()
    {
        ruleRows.RemoveAllViews();
        ruleButtons.Clear();
        ruleSliders.Clear();
        listHint.Text = !settingsLoaded ? "正在读取已保存的应用。"
            : savedRules.Count == 0 ? "还没有添加应用。添加后会直接显示滑块，再启用自动缩放。"
            : $"已保存 {savedRules.Count} 个应用。拖动后松手即保存；启用后统一生效。";
        foreach (var rule in savedRules)
        {
            var row = activity.Column(0);
            row.AddView(activity.Text(rule.AppLabel, Resource.Style.TextAppearance_Material3_TitleMedium));
            activity.AddSpace(row, 4);
            var package = activity.Text(rule.PackageName, Resource.Style.TextAppearance_Material3_BodyMedium);
            package.SetTextIsSelectable(true);
            row.AddView(package);
            activity.AddSpace(row, 12);

            var summary = new LinearLayout(activity.UiContext) { Orientation = Orientation.Horizontal };
            summary.AddView(activity.Text("缩放比例", Resource.Style.TextAppearance_Material3_BodyLarge),
                new LinearLayout.LayoutParams(0, -2, 1) { Gravity = GravityFlags.CenterVertical });
            var percentText = activity.Text($"{rule.ScalePercent}%", Resource.Style.TextAppearance_Material3_HeadlineSmall);
            percentText.AccessibilityLiveRegion = AccessibilityLiveRegion.Polite;
            summary.AddView(percentText, new LinearLayout.LayoutParams(-2, -2));
            row.AddView(summary, new LinearLayout.LayoutParams(-1, -2));
            activity.AddSpace(row, 4);

            var slider = new AutoScaleSlider(activity.UiContext)
            {
                ValueFrom = 25,
                ValueTo = 200,
                StepSize = 1,
                Value = rule.ScalePercent,
                TickVisible = false,
                ContentDescription = $"{rule.AppLabel} 的缩放比例，滑块上的圆点可直接跳转到常用比例"
            };
            slider.SetMinimumHeight(activity.Dp(72));
            slider.SetPadding(0, activity.Dp(8), 0, activity.Dp(8));
            var detent = new AutoScaleDetentState(rule.ScalePercent);
            var suppressChange = false;
            slider.Change += (_, args) =>
            {
                if (suppressChange || disposed || IsBusy) return;
                var rawPercent = AutoScaleDetent.Normalize(args.P1);
                if (!args.P2)
                {
                    percentText.Text = $"{rawPercent}%";
                    return;
                }
                var step = detent.Advance(rawPercent);
                if (step.Click)
                    slider.PerformHapticFeedback(DetentFeedback());
                if (step.Percent != rawPercent)
                {
                    suppressChange = true;
                    slider.Value = step.Percent;
                    suppressChange = false;
                }
                percentText.Text = $"{step.Percent}%";
            };
            slider.StopTrackingTouch += async (_, _) =>
                await CommitSliderAsync(rule, slider, percentText);
            slider.FocusChange += async (_, args) =>
            {
                if (args.HasFocus) return;
                await Task.Delay(200);
                if (!disposed && !IsBusy) await CommitSliderAsync(rule, slider, percentText);
            };
            slider.MarkerTapped += async anchor =>
            {
                if (disposed || IsBusy) return;
                slider.Value = anchor;
                detent.Reset(anchor);
                percentText.Text = $"{anchor}%";
                slider.PerformHapticFeedback(DetentFeedback());
                await CommitSliderAsync(rule, slider, percentText);
            };
            row.AddView(slider, new LinearLayout.LayoutParams(-1, -2));
            activity.AddSpace(row, 4);
            row.AddView(activity.Text("拖动经过常用比例有段落阻尼；点击滑块上的圆点可直接跳转；松手即保存。",
                Resource.Style.TextAppearance_Material3_BodyMedium));
            activity.AddSpace(row, 12);

            var remove = Button("移除", async () =>
                await ChangeRulesAsync(rules => rules.Where(item => item.PackageName != rule.PackageName).ToArray()),
                outlined: true);
            remove.ContentDescription = $"从自动缩放列表移除 {rule.AppLabel}";
            row.AddView(remove, new LinearLayout.LayoutParams(-1, -2));
            ruleButtons.Add(remove);
            ruleSliders.Add(slider);
            ruleRows.AddView(row, new LinearLayout.LayoutParams(-1, -2));
            activity.AddSpace(ruleRows, 20);
        }
    }

    private async Task CommitSliderAsync(AutoScaleRule savedRule, MaterialSlider slider, MaterialTextView percentText)
    {
        if (disposed || IsBusy) return;
        var percent = AutoScaleDetent.Normalize(slider.Value);
        percentText.Text = $"{percent}%";
        await SaveRulePercentAsync(savedRule, percent);
    }

    private static FeedbackConstants DetentFeedback()
        => OperatingSystem.IsAndroidVersionAtLeast(34)
            ? FeedbackConstants.SegmentTick
            : FeedbackConstants.ClockTick;

    private async Task PollStateAsync(CancellationToken token)
    {
        while (!token.IsCancellationRequested)
        {
            var requestedEpoch = operationEpoch;
            if (!IsBusy)
            {
                AutoScaleState nextState;
                try { nextState = await Task.Run(() => AutoScaleBridge.GetState(activity), token); }
                catch (OperationCanceledException) { break; }
                catch (Exception exception)
                {
                    nextState = AutoScaleState.Unknown with
                    {
                        Error = exception is InvalidOperationException ? exception.Message : "读取自动缩放状态失败。"
                    };
                }
                if (!disposed && !IsBusy && requestedEpoch == operationEpoch) ApplyState(nextState);
            }
            try { await Task.Delay(1000, token); }
            catch (OperationCanceledException) { break; }
        }
    }

    private void ApplyState(AutoScaleState nextState)
    {
        state = nextState;
        receivedState = true;
        if (nextState.HasSettings && (!settingsLoaded || !savedRules.SequenceEqual(nextState.Rules)))
        {
            settingsLoaded = true;
            savedRules = nextState.Rules.ToArray();
            RenderRules();
        }
        stateText.Text = DescribeState();
        UpdateControls();
    }

    private async Task AuthorizeAsync()
        => await RunOperation(async token =>
        {
            RequirePlatform();
            await Task.Run(() => AutoScaleBridge.RequestPermission(activity), token);
        });

    private async Task LoadAppsAsync()
    {
        await RunOperation(async token =>
        {
            RequirePlatform();
            var requestedGeneration = dialogGeneration;
            var found = await Task.Run(() => AutoScaleBridge.GetApps(activity), token);
            if (disposed || requestedGeneration != dialogGeneration) return;
            // Capture this query's immutable array; later polling cannot change dialog indexes.
            var available = found.Where(app => !savedRules.Any(rule => rule.PackageName == app.PackageName))
                .OrderBy(app => app.Label, StringComparer.CurrentCulture).ToArray();
            if (available.Length == 0) throw new InvalidOperationException("没有找到可添加的应用。已保存的应用可直接拖动滑块设置比例。");
            var generation = CloseDialog();
            var dialog = new MaterialAlertDialogBuilder(activity.UiContext).SetTitle("添加应用")!
                .SetItems(available.Select(app => $"{app.Label}\n{app.PackageName}").ToArray(), async (_, args) =>
                {
                    if (disposed || IsBusy || args.Which < 0 || args.Which >= available.Length) return;
                    await AddApplicationAsync(available[args.Which]);
                })!.SetNegativeButton("取消", (_, _) => { })!.Create();
            ShowDialog(dialog, generation);
        });
    }

    private async Task AddApplicationAsync(AutoScaleApp app)
    {
        var savedOk = await ChangeRulesAsync(rules =>
        {
            if (rules.Any(rule => rule.PackageName == app.PackageName))
                throw new InvalidOperationException("该应用已在列表中，请直接拖动它的滑块。");
            return new AutoScaleRuleDraft(app).ApplyTo(rules);
        });
        if (!disposed && savedOk && savedRules.Any(rule => rule.PackageName == app.PackageName))
            Toast.MakeText(activity, $"已添加 {app.Label}，拖动滑块设置比例", ToastLength.Short)?.Show();
    }

    private async Task SaveRulePercentAsync(AutoScaleRule savedRule, int percent)
    {
        if (savedRule.ScalePercent == percent) return;
        var savedOk = await ChangeRulesAsync(rules =>
        {
            if (!rules.Any(rule => rule.PackageName == savedRule.PackageName))
                throw new InvalidOperationException("此应用已从列表移除，请重新添加。");
            return new AutoScaleRuleDraft(new AutoScaleRule(savedRule.PackageName, savedRule.AppLabel, percent)).ApplyTo(rules);
        });
        var saved = savedRules.FirstOrDefault(rule => rule.PackageName == savedRule.PackageName);
        if (disposed) return;
        if (!savedOk || saved?.ScalePercent != percent)
        {
            RenderRules();
            return;
        }
        Toast.MakeText(activity, $"{savedRule.AppLabel}：{percent}% 已保存", ToastLength.Short)?.Show();
    }

    private long CloseDialog()
    {
        dialogGeneration++;
        var previous = activeDialog;
        activeDialog = null;
        previous?.Dismiss();
        return dialogGeneration;
    }

    private bool DialogCurrent(long generation) => !disposed && generation == dialogGeneration;

    private void ShowDialog(MaterialDialog dialog, long generation)
    {
        if (!DialogCurrent(generation)) { dialog.Dispose(); return; }
        activeDialog = dialog;
        dialog.DismissEvent += (_, _) =>
        {
            if (!ReferenceEquals(activeDialog, dialog)) return;
            activeDialog = null;
            dialogGeneration++;
            if (!disposed) UpdateControls();
        };
        dialog.Show();
        activity.FitDialogWindow(dialog);
        UpdateControls();
    }

    private async Task<bool> ChangeRulesAsync(Func<IReadOnlyList<AutoScaleRule>, IReadOnlyList<AutoScaleRule>> change)
    {
        return await RunOperation(async token =>
        {
            RequirePlatform();
            var current = await ReadCurrentAsync(token);
            if (disposed) return;
            var requested = change(current.Rules).ToArray();
            if (requested.SequenceEqual(current.Rules)) return;
            if (requested.Length == 0 && !BootStart.SetAutoScaleDesired(activity, false))
                throw new InvalidOperationException("应用列表已清空，但开机自启意图未能保存。");
            await ConfigureRulesAsync(requested, current.Enabled && requested.Length != 0, token);
        });
    }

    private async Task EnableAsync()
    {
        await RunOperation(async token =>
        {
            RequirePlatform();
            var current = await ReadCurrentAsync(token);
            if (disposed) return;
            if (current.Rules.Count == 0) throw new InvalidOperationException("请先添加应用并保存缩放比例。");
            if (!current.Supported) throw new InvalidOperationException(current.Status ?? "当前系统暂不支持安全调整应用窗口。");
            if (!current.ShizukuInstalled) throw new InvalidOperationException("请先安装并启动 Shizuku。");
            if (!current.ShizukuRunning) throw new InvalidOperationException("Shizuku 服务未启动，请先在 Shizuku 中启动服务。");
            if (!current.PermissionGranted) throw new InvalidOperationException("请先点击“授权 Shizuku”。");
            if (!BootStart.SetAutoScaleDesired(activity, true))
                throw new InvalidOperationException("自动缩放已请求启用，但开机恢复意图未能保存。请重试。");
            await ConfigureRulesAsync(current.Rules, enabled: true, token);
        });
    }

    private async Task<AutoScaleState> ReadCurrentAsync(CancellationToken token)
    {
        var current = await Task.Run(() => AutoScaleBridge.GetState(activity), token);
        token.ThrowIfCancellationRequested();
        if (disposed) throw new OperationCanceledException(token);
        ApplyState(current);
        if (!current.HasSettings) throw new InvalidOperationException(current.Error ?? current.Status ?? "未能读取已保存的应用列表，请稍后重试。");
        return current;
    }

    private async Task ConfigureRulesAsync(IReadOnlyList<AutoScaleRule> requested, bool enabled, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (disposed) return;
        var next = await Task.Run(() => AutoScaleBridge.ConfigureRules(activity, requested, enabled), token);
        if (disposed) return;
        ApplyState(next);
        if (!next.HasSettings) throw new InvalidOperationException(next.Error ?? "未能读取保存结果，请重试。");
        var saved = requested.Count == next.Rules.Count && requested.All(rule => next.Rules.Any(actual =>
            actual.PackageName == rule.PackageName && actual.ScalePercent == rule.ScalePercent));
        if (!saved) throw new InvalidOperationException(string.IsNullOrWhiteSpace(next.Error)
            ? "应用列表未能保存，请重试。" : ReadableComponentError(next.Error));
        if (!string.IsNullOrWhiteSpace(next.Error))
            throw new InvalidOperationException("应用列表已保存。\n" + ReadableComponentError(next.Error));
        if (enabled && !next.Enabled)
            throw new InvalidOperationException("应用列表已保存，但自动缩放未启用。请查看 Shizuku 状态后重新启用。");
    }

    private Task DisableAsync() => RestoreAsync(clearBootIntent: true);

    private async Task RestoreAsync(bool clearBootIntent)
    {
        await RunOperation(async token =>
        {
            RequirePlatform();
            var intentSaved = !clearBootIntent || BootStart.SetAutoScaleDesired(activity, false);
            var next = await Task.Run(() => AutoScaleBridge.Restore(activity), token);
            if (disposed) return;
            ApplyState(next);
            var runtimeError = string.IsNullOrWhiteSpace(next.Error) ? null : ReadableComponentError(next.Error);
            if (!intentSaved && runtimeError is not null)
                throw new InvalidOperationException("自动缩放已停止，但开机恢复意图未清除。\n" + runtimeError);
            if (!intentSaved)
                throw new InvalidOperationException("自动缩放已停止，但开机恢复意图未清除，请重试。");
            if (runtimeError is not null)
                throw new InvalidOperationException(runtimeError);
        });
    }

    private static void RequirePlatform()
    {
        if (!PlatformSupported) throw new InvalidOperationException("此功能仅支持 Android 14 及以上系统。");
    }

    private async Task<bool> RunOperation(Func<CancellationToken, Task> action)
    {
        if (IsBusy || disposed) return false;
        operationEpoch++;
        IsBusy = true;
        progress.Visibility = ViewStates.Visible;
        UpdateControls();
        try
        {
            await action(pollCancellation.Token);
            return true;
        }
        catch (OperationCanceledException) when (pollCancellation.IsCancellationRequested) { return false; }
        catch (Exception exception)
        {
            if (!disposed && !activity.IsFinishing && !activity.IsDestroyed) activity.ShowError(ReadableError(exception));
            return false;
        }
        finally
        {
            if (!disposed)
            {
                IsBusy = false;
                progress.Visibility = ViewStates.Gone;
                stateText.Text = DescribeState();
                UpdateControls();
            }
        }
    }

    private void UpdateControls()
    {
        if (disposed) return;
        var available = !IsBusy && activeDialog is null;
        authorize.Enabled = available && PlatformSupported &&
            (!state.PermissionGranted || !state.ShizukuRunning || !state.Connected);
        addApp.Enabled = available && PlatformSupported && settingsLoaded;
        foreach (var button in ruleButtons) button.Enabled = available && PlatformSupported && settingsLoaded;
        foreach (var slider in ruleSliders) slider.Enabled = available && PlatformSupported && settingsLoaded;
        var desired = BootStart.AutoScaleRequested(activity);
        var visibility = new BootAutoScaleDesiredDecision(desired, savedRules.Count != 0, state.Enabled);
        enable.Enabled = available && state.Supported && settingsLoaded &&
            savedRules.Count != 0 && visibility.ShouldOfferEnable;
        enable.Visibility = visibility.ShouldOfferEnable ? ViewStates.Visible : ViewStates.Gone;
        disable.Enabled = available && PlatformSupported && visibility.ShouldOfferStop;
        disable.Visibility = visibility.ShouldOfferStop ? ViewStates.Visible : ViewStates.Gone;
        disable.Text = desired && !state.Enabled ? "停用并清除开机恢复" : "停用并恢复";
        restore.Enabled = available && PlatformSupported;
        restore.Visibility = state.PendingRestore && !state.Active ? ViewStates.Visible : ViewStates.Gone;
        authorize.Text = state.PermissionGranted && state.ShizukuRunning
            ? state.Connected ? "Shizuku 已连接" : "重新连接监测服务"
            : "授权 Shizuku";
        componentHint.Visibility = PlatformSupported ? ViewStates.Visible : ViewStates.Gone;
    }

    private string DescribeState()
    {
        var description = DescribeStateCore();
        return state.PendingRestore && !state.Active && !description.Contains("等待恢复") && !description.Contains("正在恢复")
            ? description + "\n仍有窗口等待恢复，请保持 Shizuku 可用。" : description;
    }

    private string DescribeStateCore()
    {
        if (!receivedState) return "正在检查 Shizuku 和窗口缩放能力。";
        if (!PlatformSupported) return "此功能仅支持 Android 14 及以上系统，当前设备不可用。";
        if (!string.IsNullOrWhiteSpace(state.Error))
            return (string.IsNullOrWhiteSpace(state.Status) ? "" : state.Status + "\n") + ReadableComponentError(state.Error);
        if (!state.HasSettings) return state.Status ?? "暂时无法读取自动缩放状态，已保留页面中的应用列表。";
        if (!state.ShizukuInstalled) return "未检测到 Shizuku。请先安装并启动它。应用列表可先保存。";
        if (!state.ShizukuRunning) return "Shizuku 已安装，但服务未启动。应用列表可先保存。";
        if (!state.PermissionGranted) return "Shizuku 未授权。点击“授权 Shizuku”后请在系统窗口中允许。";
        if (!state.Connected) return state.Status ?? "正在连接独立监测服务。";
        if (!state.Supported) return state.Status ?? "此系统暂不支持安全调整应用窗口。";
        if (state.Active)
        {
            var label = string.IsNullOrWhiteSpace(state.ActiveAppLabel) ? state.ActivePackageName ?? "列表内应用" : state.ActiveAppLabel;
            return $"正在缩放 {label}：{state.ActiveScalePercent}%。离开该应用时会自动恢复。";
        }
        if (state.PendingRestore && !state.Enabled) return "正在恢复之前应用的原始窗口配置，请保持 Shizuku 可用。";
        if (state.Enabled) return $"已启用 {savedRules.Count} 个应用的自动缩放。\n{state.Status ?? "等待列表内应用进入前台。"}";
        if (settingsLoaded && BootStart.AutoScaleRequested(activity))
            return $"自动缩放当前未运行，但已保存 {savedRules.Count} 个应用并设为下次开机自动恢复。\n" +
                "可以连接 Shizuku 后点“立即恢复”，或点“停用并清除开机恢复”取消。";
        return settingsLoaded && savedRules.Count != 0
            ? $"已保存 {savedRules.Count} 个应用的独立比例。自动缩放未启用。"
            : "Shizuku 已连接。添加应用并保存比例后，再启用自动缩放。";
    }

    private static string ReadableComponentError(string error) => $"自动缩放组件提示：{error}";

    private static string ReadableError(Exception exception)
        => exception is InvalidOperationException or FormatException ? exception.Message : $"操作未完成：{exception.Message}";

    public void Cancel() => Dispose();

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        operationEpoch++;
        CloseDialog();
        pollCancellation.Cancel();
        pollCancellation.Dispose();
    }

    private sealed class AutoScaleSlider : MaterialSlider
    {
        private readonly Paint markerPaint = new(PaintFlags.AntiAlias);
        private readonly Paint outlinePaint = new(PaintFlags.AntiAlias);
        private readonly float markerRadius;
        private readonly float markerCoreRadius;
        private readonly float touchRadius;
        private bool markerGesture;

        public event Action<int>? MarkerTapped;

        public AutoScaleSlider(Context context) : base(context)
        {
            var density = context.Resources!.DisplayMetrics!.Density;
            markerRadius = 4f * density;
            markerCoreRadius = 2.4f * density;
            touchRadius = 20f * density;
            markerPaint.SetARGB(255, 49, 93, 168);
            outlinePaint.SetARGB(255, 248, 249, 255);
            markerPaint.SetStyle(Paint.Style.Fill);
            outlinePaint.SetStyle(Paint.Style.Fill);
        }

        protected override void OnDraw(Canvas? canvas)
        {
            if (canvas is null) return;
            base.OnDraw(canvas);
            if (!Enabled) return;
            var trackStart = (float)TrackSidePadding;
            var trackWidth = Math.Max(0f, Width - trackStart * 2f);
            if (trackWidth <= 0f) return;
            var centerY = Height / 2f;
            markerPaint.Alpha = 215;
            outlinePaint.Alpha = 235;
            foreach (var percent in AutoScaleDetent.CommonPercentages)
            {
                var centerX = AutoScaleDetent.MarkerX(percent, trackStart, trackWidth);
                canvas.DrawCircle(centerX, centerY, markerRadius, outlinePaint);
                canvas.DrawCircle(centerX, centerY, markerCoreRadius, markerPaint);
            }
        }

        public override bool OnTouchEvent(MotionEvent? e)
        {
            if (e is null) return false;
            var action = e.ActionMasked;
            if (markerGesture)
            {
                if (action is MotionEventActions.Up or MotionEventActions.Cancel)
                    markerGesture = false;
                return true;
            }
            if (action == MotionEventActions.Down && MarkerAt(e.GetX(), e.GetY()) is int marker)
            {
                markerGesture = true;
                MarkerTapped?.Invoke(marker);
                return true;
            }
            return base.OnTouchEvent(e);
        }

        private int? MarkerAt(float x, float y)
        {
            var trackStart = (float)TrackSidePadding;
            var trackWidth = Math.Max(0f, Width - trackStart * 2f);
            if (trackWidth <= 0f || Math.Abs(y - Height / 2f) > touchRadius) return null;
            var thumbX = AutoScaleDetent.MarkerX(
                AutoScaleDetent.Normalize(Value), trackStart, trackWidth);
            if (Math.Abs(x - thumbX) <= touchRadius) return null;
            int? nearest = null;
            var best = touchRadius;
            foreach (var percent in AutoScaleDetent.CommonPercentages)
            {
                var distance = Math.Abs(x - AutoScaleDetent.MarkerX(percent, trackStart, trackWidth));
                if (distance <= best)
                {
                    nearest = percent;
                    best = distance;
                }
            }
            return nearest;
        }
    }
}
