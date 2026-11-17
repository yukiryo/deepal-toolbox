namespace Deepal.Toolbox.Android.Modules;

internal interface IBackgroundPreferenceStore
{
    bool Read();
    bool Write(bool enabled);
}

internal sealed class BackgroundProtectionPreference(IBackgroundPreferenceStore store)
{
    // Android may change SharedPreferences memory before Commit reports a disk
    // failure. Only a confirmed write may replace this process's policy value.
    public bool Value { get; private set; } = store.Read();

    public void Save(bool value)
    {
        if (!store.Write(value)) throw new IOException("未能保存保持后台设置。");
        Value = value;
    }
}
