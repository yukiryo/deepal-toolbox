namespace Deepal.Toolbox.Android.Modules;

internal interface IUserIntentStore
{
    bool HasValue();
    bool Read();
    bool Write(bool value);
}

internal sealed class BootAutoScaleDesired
{
    private readonly IUserIntentStore store;
    private bool? desired;

    public BootAutoScaleDesired(IUserIntentStore store)
    {
        this.store = store ?? throw new ArgumentNullException(nameof(store));
        desired = store.HasValue() ? store.Read() : null;
    }

    public bool HasValue => desired.HasValue;

    public bool Load(bool fallback) => desired ?? fallback;

    public bool Save(bool value)
    {
        if (!store.Write(value))
            throw new IOException("未能保存应用自动缩放的用户意图。");

        desired = value;
        return value;
    }
}

internal readonly record struct BootAutoScaleDesiredDecision(
    bool Desired,
    bool RulesNonEmpty,
    bool RuntimeEnabled)
{
    public bool ShouldReassert => Desired && RulesNonEmpty && !RuntimeEnabled;
    public bool ShouldOfferStop => Desired || RuntimeEnabled;
    public bool ShouldOfferEnable => !Desired && !RuntimeEnabled;
}

internal static class BootAutoScaleReassertPolicy
{
    public const int MaxAttempts = 3;

    public static bool ShouldAttempt(bool shouldReassert, int attempts, bool intervalElapsed)
        => shouldReassert && attempts < MaxAttempts && intervalElapsed;
}
