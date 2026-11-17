package android.content.pm;
import android.content.Intent;
import java.util.*;
public final class PackageManager {
    public static final int PERMISSION_GRANTED=0;
    public ApplicationInfo getApplicationInfo(String name,int flags){return new ApplicationInfo();}
    public Intent getLaunchIntentForPackage(String name){return new Intent("launch");}
    public List<ResolveInfo> queryIntentActivities(Intent intent,int flags){return Collections.emptyList();}
}
