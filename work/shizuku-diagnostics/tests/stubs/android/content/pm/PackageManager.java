package android.content.pm;
public class PackageManager {
    public static final int PERMISSION_GRANTED = 0;
    public static final int PERMISSION_DENIED = -1;
    public PackageInfo getPackageInfo(String name, int flags) throws NameNotFoundException {
        if (!name.equals("dev.deepal.toolbox") && !name.equals("moe.shizuku.privileged.api")) throw new NameNotFoundException();
        PackageInfo info = new PackageInfo();
        info.versionName = name.equals("dev.deepal.toolbox") ? "0.4.11" : "13.6.0";
        info.versionCode = name.equals("dev.deepal.toolbox") ? 21 : 1086;
        return info;
    }
    public static class NameNotFoundException extends Exception { }
}
