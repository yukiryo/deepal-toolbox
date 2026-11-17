namespace Deepal.Toolbox.Android.Modules;

internal sealed class LandscapeLockOwnership
{
    private ILandscapeOverlay? overlay;
    public LandscapeLockController? Controller { get; private set; }
    public LandscapeLockController GetOrCreate(Func<ILandscapeOverlay> create)
    {
        if (Controller is not null) return Controller;
        overlay = create();
        return Controller = new LandscapeLockController(overlay);
    }
    public void ForgetDetached()
    {
        if (Controller?.Active == true) return;
        try { (overlay as IDisposable)?.Dispose(); }
        finally { Controller = null; overlay = null; }
    }
}
