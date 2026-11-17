package rikka.shizuku;
import android.os.IBinder;
public final class Shizuku {
    public static int permission = -1;
    public static int version = 13;
    public static IBinder binder = () -> true;
    public static IBinder getBinder() { return binder; }
    public static int getVersion() { return version; }
    public static int getServerPatchVersion() { return 6; }
    public static int checkSelfPermission() { return permission; }
}
