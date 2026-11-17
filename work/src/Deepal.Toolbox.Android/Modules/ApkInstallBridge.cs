using Android.App;
using Android.Content;
using Android.Runtime;

namespace Deepal.Toolbox.Android.Modules;

internal static class ApkInstallBridge
{
    private const string ClassName = "dev/deepal/toolbox/installer/DirectApkInstallBridge";

    public static ShizukuInstallState GetState(Context context)
        => ShizukuInstallJson.ParseState(Read("state", "(Landroid/content/Context;)Ljava/lang/String;", [new(context)]));

    public static void RequestPermission(Activity activity)
    {
        var type = JNIEnv.FindClass(ClassName);
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, "requestPermission", "(Landroid/app/Activity;)V");
            JNIEnv.CallStaticVoidMethod(type, method, [new JValue(activity)]);
        }
        finally { JNIEnv.DeleteGlobalRef(type); }
    }

    public static ShizukuInstallState Begin(Context context, string path)
        => CallWithString(context, "begin", path);

    public static ShizukuInstallState Cancel(Context context, string operationId)
        => CallWithString(context, "cancel", operationId);

    private static ShizukuInstallState CallWithString(Context context, string method, string text)
    {
        var value = JNIEnv.NewString(text);
        try
        {
            return ShizukuInstallJson.ParseState(Read(method,
                "(Landroid/content/Context;Ljava/lang/String;)Ljava/lang/String;", [new(context), new(value)]));
        }
        finally { JNIEnv.DeleteLocalRef(value); }
    }

    private static string Read(string name, string signature, JValue[] arguments)
    {
        var type = JNIEnv.FindClass(ClassName);
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, name, signature);
            var value = JNIEnv.CallStaticObjectMethod(type, method, arguments);
            return JNIEnv.GetString(value, JniHandleOwnership.TransferLocalRef)
                ?? throw new InvalidOperationException("安装组件没有返回状态，请重新打开安装页。");
        }
        finally { JNIEnv.DeleteGlobalRef(type); }
    }
}
