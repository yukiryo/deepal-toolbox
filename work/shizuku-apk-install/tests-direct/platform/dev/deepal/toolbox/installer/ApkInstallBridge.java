package dev.deepal.toolbox.installer;
import android.content.Context;
import android.app.Activity;
/** Only the old JNI target is replaced to observe API26–33 dispatch without starting UserService. */
public final class ApkInstallBridge {
    static int states,permissions,begins,cancels;
    public static String state(Context context){states++;return "legacy-state";}
    public static void requestPermission(Activity activity){permissions++;}
    public static String begin(Context context,String path){begins++;return "legacy-begin:"+path;}
    public static String cancel(Context context,String id){cancels++;return "legacy-cancel:"+id;}
}
