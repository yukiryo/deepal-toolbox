package android.content;
import java.io.File;
import android.content.pm.*;
public class Context {
    public Context getApplicationContext(){return this;}
    public String getPackageName(){return "dev.deepal.toolbox";}
    public File getCacheDir(){return new File(System.getProperty("installer.test.dir"));}
    public ApplicationInfo getApplicationInfo(){return new ApplicationInfo();}
    public PackageManager getPackageManager(){return new PackageManager();}
}
