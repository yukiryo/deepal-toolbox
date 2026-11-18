namespace Deepal.Toolbox.Android.Modules;

internal static class BootSignalPolicy
{
    public const string BootCompleted = "android.intent.action.BOOT_COMPLETED";
    public const string LockedBootCompleted = "android.intent.action.LOCKED_BOOT_COMPLETED";
    public const string MyPackageReplaced = "android.intent.action.MY_PACKAGE_REPLACED";
    public const string QuickBootPowerOn = "android.intent.action.QUICKBOOT_POWERON";
    public const string HtcQuickBootPowerOn = "com.htc.intent.action.QUICKBOOT_POWERON";

    public static bool IsBootSignal(string? action)
        => action is BootCompleted or LockedBootCompleted or MyPackageReplaced
            or QuickBootPowerOn or HtcQuickBootPowerOn;

    public static bool IsConfirmedUnlocked(bool? isUserUnlocked) => isUserUnlocked is true;
}
