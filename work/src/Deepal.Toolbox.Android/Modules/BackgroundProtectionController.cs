namespace Deepal.Toolbox.Android.Modules;

internal interface IBackgroundProtectionPlatform
{
    bool Enabled { get; }
    bool Running { get; }
    void SaveEnabled(bool enabled);
    void RequestStart();
    void RequestStop();
    void SetTaskHidden(bool hidden);
}

internal sealed class BackgroundProtectionController(IBackgroundProtectionPlatform platform)
{
    public bool Enabled => platform.Enabled;
    public bool Running => platform.Running;
    public string? Error { get; private set; }

    public bool SetEnabled(bool value)
    {
        Error = null;
        var previous = Enabled;
        try { platform.SaveEnabled(value); }
        catch
        {
            RecordError("未能保存保持后台设置，请重试。");
            return false;
        }

        if (value)
        {
            try
            {
                // The service confirms foreground startup before hiding a task.
                // A successful request alone does not establish protection.
                platform.RequestStart();
                return true;
            }
            catch
            {
                RecordError("系统未允许启动保持后台，请重新开启。");
                try { platform.SaveEnabled(previous); }
                catch { RecordError("未能还原保持后台设置，请关闭开关后重试。"); }
                return false;
            }
        }

        ShowTask();
        // Persisting false first prevents a late or restarted service from
        // reviving protection, even if task restoration or stopping fails.
        try { platform.RequestStop(); }
        catch { RecordError("保持后台暂未停止，请重试。"); }
        return Error is null;
    }

    public bool ServiceStarted()
    {
        if (!Enabled) return false;
        try { platform.SetTaskHidden(true); }
        catch { RecordError("后台卡片未能隐藏，保持后台仍在运行。"); }
        return true;
    }

    public void ReconcileTask()
    {
        try { platform.SetTaskHidden(Enabled && Running); }
        catch { RecordError("后台卡片状态未能更新，请重新打开工具箱后重试。"); }
    }

    public void ServiceStopped()
    {
        ShowTask();
        if (Enabled) RecordError("保持后台服务已中断，请重新打开工具箱或再次开启。");
    }

    private void ShowTask()
    {
        try { platform.SetTaskHidden(false); }
        catch { RecordError("后台卡片未能恢复显示，请重新打开工具箱后重试。"); }
    }

    private void RecordError(string message)
        => Error = Error is null ? message : Error + "\n" + message;
}
