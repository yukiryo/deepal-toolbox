namespace Deepal.Toolbox.Android.Modules;

internal interface IBootStartPreferenceStore
{
    bool Read();
    bool Write(bool enabled);
}

internal sealed class BootStartPreference(IBootStartPreferenceStore store)
{
    public bool Value { get; private set; } = store.Read();

    public void Save(bool enabled)
    {
        if (!store.Write(enabled)) throw new IOException("未能保存开机自启设置。");
        Value = enabled;
    }
}
