package android.content.pm;
public class PackageManager {
    public static final int PERMISSION_GRANTED=0;
    public static boolean installed=true;
    public ApplicationInfo getApplicationInfo(String name,int flags)throws Exception{if(!installed)throw new Exception("not installed");return new ApplicationInfo();}
}
