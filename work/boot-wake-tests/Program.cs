using Deepal.Toolbox.Android.Modules;

var passed = 0;
var failed = 0;

void Check(string name, Action body)
{
    try
    {
        body();
        passed++;
        Console.WriteLine("PASS " + name);
    }
    catch (Exception exception)
    {
        failed++;
        Console.WriteLine("FAIL " + name + ": " + exception.Message);
    }
}

void Expect(bool condition, string message)
{
    if (!condition) throw new InvalidOperationException(message);
}

Check("boot receiver accepts standard, direct-boot and quick-boot signals", () =>
{
    Expect(BootSignalPolicy.IsBootSignal("android.intent.action.BOOT_COMPLETED"),
        "Standard boot signal was rejected.");
    Expect(BootSignalPolicy.IsBootSignal("android.intent.action.MY_PACKAGE_REPLACED"),
        "Package-updated retry signal was rejected.");
    Expect(BootSignalPolicy.IsBootSignal("android.intent.action.LOCKED_BOOT_COMPLETED"),
        "Direct-boot signal was rejected.");
    Expect(BootSignalPolicy.IsBootSignal("android.intent.action.QUICKBOOT_POWERON"),
        "Quick-boot signal was rejected.");
    Expect(BootSignalPolicy.IsBootSignal("com.htc.intent.action.QUICKBOOT_POWERON"),
        "OEM quick-boot signal was rejected.");
});

Check("boot receiver rejects unrelated actions", () =>
{
    Expect(!BootSignalPolicy.IsBootSignal(null), "Null action was accepted.");
    Expect(!BootSignalPolicy.IsBootSignal("android.intent.action.SCREEN_ON"),
        "An unrelated screen signal was accepted as boot.");
});

Check("credential storage is used only after unlock is explicitly confirmed", () =>
{
    Expect(BootSignalPolicy.IsConfirmedUnlocked(true),
        "A confirmed unlock did not permit credential storage.");
    Expect(!BootSignalPolicy.IsConfirmedUnlocked(false),
        "A locked user was treated as unlocked.");
    Expect(!BootSignalPolicy.IsConfirmedUnlocked(null),
        "An unavailable unlock state was treated as unlocked.");
});

Check("system restart continues the restore host only while auto-scale is desired", () =>
{
    Expect(BootRecoveryCommandPolicy.ShouldHandle(null, true, "start", "takeover"),
        "A desired sticky restart was rejected.");
    Expect(!BootRecoveryCommandPolicy.ShouldHandle(null, false, "start", "takeover"),
        "A sticky restart without auto-scale restore was accepted.");
    Expect(BootRecoveryCommandPolicy.ShouldHandle("start", false, "start", "takeover"),
        "An explicit boot request was rejected when only other features were enabled.");
    Expect(BootRecoveryCommandPolicy.ShouldHandle("takeover", false, "start", "takeover"),
        "An explicit takeover request was rejected.");
    Expect(!BootRecoveryCommandPolicy.ShouldHandle("unknown", true, "start", "takeover"),
        "An unrelated service command was accepted.");
});

Console.WriteLine($"RESULT {passed} passed, {failed} failed");
return failed == 0 ? 0 : 1;
