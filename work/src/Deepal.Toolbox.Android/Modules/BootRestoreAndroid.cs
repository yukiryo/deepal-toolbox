using Android.Content;

namespace Deepal.Toolbox.Android.Modules;

internal sealed class AndroidBootRestoreExecutor(Context context) : IBootRestoreExecutor
{
    public BootFeatureResult Restore(BootFeature feature) => feature switch
    {
        BootFeature.KeepBackground => RestoreBackground(),
        BootFeature.ForceLandscape => RestoreLandscape(),
        BootFeature.AutoScale => RestoreAutoScale(),
        BootFeature.HudLyrics => RestoreHudLyrics(),
        _ => new(feature, BootOutcome.Failed, "未知的开机恢复功能。")
    };

    public void RecordBootReport(BootRestoreReport report) => BootStart.RecordReport(context, report);

    private BootFeatureResult RestoreBackground()
    {
        var state = BackgroundProtection.GetState(context);
        if (!state.Enabled) return new(BootFeature.KeepBackground, BootOutcome.Disabled, "保持后台未开启。");
        if (state.Running) return new(BootFeature.KeepBackground, BootOutcome.AlreadyRunning, "保持后台已在运行。");
        if (BackgroundProtection.SetEnabled(context, true))
            return new(BootFeature.KeepBackground, BootOutcome.Requested, "已请求恢复保持后台。");
        return new(BootFeature.KeepBackground, BootOutcome.Failed, state.Error ?? "保持后台未能启动。");
    }

    private BootFeatureResult RestoreLandscape()
    {
        if (!ForceLandscapeService.IsDesiredEnabled(context))
            return new(BootFeature.ForceLandscape, BootOutcome.Disabled, "横屏未开启。");
        var before = ForceLandscapeService.GetState(context);
        if (before.Enabled || before.Active)
            return new(BootFeature.ForceLandscape, BootOutcome.AlreadyRunning, "横屏监测已在运行。");
        if (ForceLandscapeService.StartPersisted(context))
            return new(BootFeature.ForceLandscape, BootOutcome.Requested, "已请求恢复横屏监测。");
        var after = ForceLandscapeService.GetState(context);
        return new(BootFeature.ForceLandscape, BootOutcome.Blocked,
            string.IsNullOrWhiteSpace(after.Error) ? "横屏权限或目标应用当前不可用。" : after.Error);
    }

    private BootFeatureResult RestoreAutoScale()
    {
        var desired = BootStart.AutoScaleRequested(context);
        AutoScaleState state;
        try { state = AutoScaleBridge.GetState(context); }
        catch (Exception error)
        {
            return new(BootFeature.AutoScale, BootOutcome.Failed, "自动缩放初始化失败：" + error.GetType().Name);
        }
        if (!desired) return new(BootFeature.AutoScale, BootOutcome.Disabled, "自动缩放未开启。");
        if (state.Rules.Count == 0) return new(BootFeature.AutoScale, BootOutcome.Disabled, "没有已保存的缩放应用。");
        if (!state.ShizukuInstalled) return new(BootFeature.AutoScale, BootOutcome.Waiting, "未检测到 Shizuku，等待安装。");
        if (!state.ShizukuRunning) return new(BootFeature.AutoScale, BootOutcome.Waiting, "等待 Shizuku 启动后自动重连。");
        if (!state.PermissionGranted) return new(BootFeature.AutoScale, BootOutcome.Blocked, "Shizuku 未授权，请打开工具箱重新授权。");
        if (state.Connected && new BootAutoScaleDesiredDecision(desired, state.Rules.Count != 0, state.Enabled).ShouldReassert)
            return new(BootFeature.AutoScale, BootOutcome.Waiting, "Shizuku 已连接，后台正在重新启用保存的自动缩放。");
        if (state.Connected) return new(BootFeature.AutoScale, BootOutcome.AlreadyRunning, "Shizuku 已连接，自动缩放正在等待目标应用。");
        return new(BootFeature.AutoScale, BootOutcome.Requested, string.IsNullOrWhiteSpace(state.Status)
            ? "已请求自动连接 Shizuku。" : state.Status);
    }

    private BootFeatureResult RestoreHudLyrics()
    {
        HudLyricsState state;
        try { state = HudLyricsBridge.GetState(context); }
        catch (Exception error)
        {
            return new(BootFeature.HudLyrics, BootOutcome.Failed,
                "HUD 歌词桥初始化失败：" + error.GetType().Name);
        }
        if (!state.Enabled)
            return new(BootFeature.HudLyrics, BootOutcome.Disabled, "HUD 歌词桥未开启。");
        if (!state.NotificationAccess)
            return new(BootFeature.HudLyrics, BootOutcome.Blocked, "HUD 歌词桥缺少媒体读取权限。");
        if (state.Running)
            return new(BootFeature.HudLyrics, BootOutcome.AlreadyRunning, "HUD 歌词桥已在运行。");
        if (HudLyricsBridge.Restore(context))
            return new(BootFeature.HudLyrics, BootOutcome.Requested, "已请求恢复 HUD 歌词桥。");
        return new(BootFeature.HudLyrics, BootOutcome.Failed, "HUD 歌词桥未能启动。");
    }
}
