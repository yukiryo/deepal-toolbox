using Android.Content;
using Android.Runtime;

namespace Deepal.Toolbox.Android.Modules;

internal static class DiagnosticBridge
{
    private const string ClassName = "dev/deepal/toolbox/diagnostics/ToolboxDiagnostics";

    public static void Initialize(Context context)
    {
        try { InvokeVoid("init", "(Landroid/content/Context;)V", [new(context)]); }
        catch (Exception) { /* Diagnostic failures must never prevent normal app use. */ }
    }

    public static void Event(string component, string action, string detail = "")
    {
        try
        {
            var first = JNIEnv.NewString(component);
            try
            {
                var second = JNIEnv.NewString(action);
                try
                {
                    var third = JNIEnv.NewString(detail);
                    try { InvokeVoid("event", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V", [new(first), new(second), new(third)]); }
                    finally { JNIEnv.DeleteLocalRef(third); }
                }
                finally { JNIEnv.DeleteLocalRef(second); }
            }
            finally { JNIEnv.DeleteLocalRef(first); }
        }
        catch (Exception) { }
    }

    public static string Export(Context context)
    {
        var type = JNIEnv.FindClass(ClassName);
        string? returned;
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, "export", "(Landroid/content/Context;)Ljava/lang/String;");
            var value = JNIEnv.CallStaticObjectMethod(type, method, [new JValue(context)]);
            returned = JNIEnv.GetString(value, JniHandleOwnership.TransferLocalRef);
        }
        finally { JNIEnv.DeleteGlobalRef(type); }
        if (string.IsNullOrWhiteSpace(returned)) throw new IOException("诊断日志未能生成。");
        var cache = Path.GetFullPath(context.CacheDir?.AbsolutePath ?? throw new IOException("日志缓存不可用。"))
            .TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar;
        var path = Path.GetFullPath(returned);
        if (!path.StartsWith(cache, StringComparison.Ordinal) || !File.Exists(path)) throw new IOException("诊断日志缓存不可用。");
        return path;
    }

    private static void InvokeVoid(string name, string signature, JValue[] arguments)
    {
        var type = JNIEnv.FindClass(ClassName);
        try
        {
            var method = JNIEnv.GetStaticMethodID(type, name, signature);
            JNIEnv.CallStaticVoidMethod(type, method, arguments);
        }
        finally { JNIEnv.DeleteGlobalRef(type); }
    }
}
