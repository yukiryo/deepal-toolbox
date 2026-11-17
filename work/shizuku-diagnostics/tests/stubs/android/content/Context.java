package android.content;
import android.content.pm.PackageManager;
import java.io.File;
public class Context {
    private final File root;
    public Context(File directory) { root = directory; }
    public Context getApplicationContext() { return this; }
    public File getFilesDir() { File file = new File(root, "files"); file.mkdirs(); return file; }
    public File getCacheDir() { File file = new File(root, "cache"); file.mkdirs(); return file; }
    public String getPackageName() { return "dev.deepal.toolbox"; }
    public PackageManager getPackageManager() { return new PackageManager(); }
    public int checkSelfPermission(String permission) { return PackageManager.PERMISSION_DENIED; }
}
