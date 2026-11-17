namespace Deepal.Toolbox.Android.Modules;

internal interface ILandscapeOverlay
{
    bool IsAttached { get; }
    void Attach();
    void Detach();
}

internal enum LandscapeCommand { Enable, Stop, UnexpectedRestart }
internal enum LandscapeFailure { None, PermissionRequired, AttachFailed, DetachFailed }

internal sealed class LandscapeLockController(ILandscapeOverlay overlay)
{
    public bool Active => overlay.IsAttached;
    public LandscapeFailure Failure { get; private set; }

    public void Handle(LandscapeCommand command, bool permissionGranted)
    {
        if (command != LandscapeCommand.Enable)
        {
            Release();
            return;
        }
        if (!permissionGranted)
        {
            Release();
            if (!Active) Failure = LandscapeFailure.PermissionRequired;
            return;
        }
        if (Active) { Failure = LandscapeFailure.None; return; }
        try
        {
            overlay.Attach();
            Failure = Active ? LandscapeFailure.None : LandscapeFailure.AttachFailed;
        }
        catch
        {
            Release();
            if (!Active) Failure = LandscapeFailure.AttachFailed;
        }
    }

    private void Release()
    {
        if (!Active) { Failure = LandscapeFailure.None; return; }
        try { overlay.Detach(); }
        catch { /* Read actual attachment before deciding whether release failed. */ }
        Failure = Active ? LandscapeFailure.DetachFailed : LandscapeFailure.None;
    }
}
