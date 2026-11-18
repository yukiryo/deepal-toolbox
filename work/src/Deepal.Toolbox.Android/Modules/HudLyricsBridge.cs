using Android.App;
using Android.Content;
using Android.Runtime;

namespace Deepal.Toolbox.Android.Modules;

internal static class HudLyricsBridge
{
    private const string ClassName = "dev/deepal/toolbox/hud/HudLyricsBridge";

    public static HudLyricsState GetState(Context context)
        => HudLyricsJson.ParseState(Read("state", "(Landroid/content/Context;)Ljava/lang/String;", [new(context)]));

    public static HudLyricsState SetEnabled(Context context, bool enabled)
        => HudLyricsJson.ParseState(Read("setEnabled",
            "(Landroid/content/Context;Z)Ljava/lang/String;", [new(context), new(enabled)]));

    public static HudLyricsState Ensure(Context context)
        => HudLyricsJson.ParseState(Read("ensure", "(Landroid/content/Context;)Ljava/lang/String;", [new(context)]));

    public static bool Restore(Context context)
    {
        var type = JNIEnv.FindClass(ClassName);
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, "restore", "(Landroid/content/Context;)Z");
            return JNIEnv.CallStaticBooleanMethod(type, method, [new JValue(context)]);
        }
        finally { JNIEnv.DeleteGlobalRef(type); }
    }

    public static void OpenAccessSettings(Activity activity)
    {
        var type = JNIEnv.FindClass(ClassName);
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, "openAccessSettings", "(Landroid/app/Activity;)V");
            JNIEnv.CallStaticVoidMethod(type, method, [new JValue(activity)]);
        }
        finally { JNIEnv.DeleteGlobalRef(type); }
    }

    private static string Read(string name, string signature, JValue[] arguments)
    {
        var type = JNIEnv.FindClass(ClassName);
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, name, signature);
            var value = JNIEnv.CallStaticObjectMethod(type, method, arguments);
            return JNIEnv.GetString(value, JniHandleOwnership.TransferLocalRef)
                ?? throw new InvalidOperationException("HUD 歌词桥没有返回状态，请重试。");
        }
        finally { JNIEnv.DeleteGlobalRef(type); }
    }
}
