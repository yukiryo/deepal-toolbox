using Android.App;
using Android.Content;
using Android.Runtime;

namespace Deepal.Toolbox.Android.Modules;

internal static class AutoScaleBridge
{
    private const string ClassName = "dev/deepal/toolbox/autoscale/AutoScaleBridge";

    public static AutoScaleState GetState(Context context)
        => AutoScaleJson.ParseState(Read("state", "(Landroid/content/Context;)Ljava/lang/String;", [new(context)]));

    public static IReadOnlyList<AutoScaleApp> GetApps(Context context)
        => AutoScaleJson.ParseApps(Read("apps", "(Landroid/content/Context;)Ljava/lang/String;", [new(context)]));

    public static void RequestPermission(Activity activity)
    {
        var type = JNIEnv.FindClass(ClassName);
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, "requestPermission", "(Landroid/app/Activity;)V");
            JNIEnv.CallStaticVoidMethod(type, method, [new JValue(activity)]);
        }
        // JNIEnv.FindClass returns an owned global reference in .NET for Android.
        finally { JNIEnv.DeleteGlobalRef(type); }
    }

    public static AutoScaleState Configure(Context context, string packageName, string appLabel,
        int scalePercent, bool enabled)
    {
        var package = JNIEnv.NewString(packageName);
        var label = JNIEnv.NewString(appLabel);
        try
        {
            return AutoScaleJson.ParseState(Read("configure",
                "(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;IZ)Ljava/lang/String;",
                [new(context), new(package), new(label), new(scalePercent), new(enabled)]));
        }
        finally
        {
            JNIEnv.DeleteLocalRef(label);
            JNIEnv.DeleteLocalRef(package);
        }
    }

    public static AutoScaleState Restore(Context context)
        => AutoScaleJson.ParseState(Read("restore", "(Landroid/content/Context;)Ljava/lang/String;", [new(context)]));

    public static void RetryConnection(Context context)
    {
        var type = JNIEnv.FindClass(ClassName);
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, "bootRetry", "(Landroid/content/Context;)V");
            JNIEnv.CallStaticVoidMethod(type, method, [new JValue(context)]);
        }
        finally { JNIEnv.DeleteGlobalRef(type); }
    }

    public static AutoScaleState ConfigureRules(Context context, IReadOnlyList<AutoScaleRule> rules, bool enabled)
    {
        var json = JNIEnv.NewString(AutoScaleJson.SerializeRules(rules));
        try
        {
            return AutoScaleJson.ParseState(Read("configureRules",
                "(Landroid/content/Context;Ljava/lang/String;Z)Ljava/lang/String;",
                [new(context), new(json), new(enabled)]));
        }
        finally { JNIEnv.DeleteLocalRef(json); }
    }

    private static string Read(string name, string signature, JValue[] arguments)
    {
        var type = JNIEnv.FindClass(ClassName);
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, name, signature);
            var value = JNIEnv.CallStaticObjectMethod(type, method, arguments);
            return JNIEnv.GetString(value, JniHandleOwnership.TransferLocalRef)
                ?? throw new InvalidOperationException("自动缩放组件没有返回数据，请重新打开此工具。");
        }
        finally { JNIEnv.DeleteGlobalRef(type); }
    }
}
