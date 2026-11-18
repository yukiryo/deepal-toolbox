namespace Deepal.Toolbox.Android.Modules;

internal static class BootRecoveryCommandPolicy
{
    public static bool ShouldHandle(
        string? action,
        bool autoScaleDesired,
        string startAction,
        string takeoverAction)
        => action is null
            ? autoScaleDesired
            : action == startAction || action == takeoverAction;
}
