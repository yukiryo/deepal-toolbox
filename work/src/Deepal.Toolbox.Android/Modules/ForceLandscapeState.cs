namespace Deepal.Toolbox.Android.Modules;

internal enum LandscapeScope { Global, SelectedApp }
internal sealed record LandscapeApp(string PackageName, string Label);
internal sealed record ForceLandscapeState(bool OverlayGranted, bool Active, string? Error,
    bool Enabled = false, LandscapeScope Scope = LandscapeScope.Global, string? PackageName = null,
    string? AppLabel = null, bool UsageGranted = false, bool DesiredEnabled = false);
