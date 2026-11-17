namespace Deepal.Toolbox.Android.Modules;

internal interface IForceLandscapePreferenceStore
{
    bool Read();
    bool Write(bool enabled);
}

internal sealed class ForceLandscapePreference(IForceLandscapePreferenceStore store)
{
    public bool Value { get; private set; } = store.Read();

    public void Save(bool enabled)
    {
        if (!store.Write(enabled)) throw new IOException("未能保存横屏设置。");
        Value = enabled;
    }
}
