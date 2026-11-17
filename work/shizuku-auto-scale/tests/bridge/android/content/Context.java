package android.content;
import android.content.pm.PackageManager;
import java.util.*;
public class Context {
    public static final int MODE_PRIVATE=0;
    private final SharedPreferences prefs=new MemoryPreferences();
    public Context getApplicationContext(){return this;}
    public SharedPreferences getSharedPreferences(String name,int mode){return prefs;}
    public PackageManager getPackageManager(){return new PackageManager();}
    public android.content.pm.ApplicationInfo getApplicationInfo(){android.content.pm.ApplicationInfo app=new android.content.pm.ApplicationInfo();app.uid=10042;return app;}
    public String getPackageName(){return "dev.deepal.qa.connection";}
    static final class MemoryPreferences implements SharedPreferences,SharedPreferences.Editor {
        final Map<String,Object> values=new HashMap<>();
        public String getString(String key,String fallback){return (String)values.getOrDefault(key,fallback);}
        public int getInt(String key,int fallback){return (Integer)values.getOrDefault(key,fallback);}
        public boolean getBoolean(String key,boolean fallback){return (Boolean)values.getOrDefault(key,fallback);}
        public SharedPreferences.Editor edit(){return this;}
        public SharedPreferences.Editor putString(String key,String value){values.put(key,value);return this;}
        public SharedPreferences.Editor putInt(String key,int value){values.put(key,value);return this;}
        public SharedPreferences.Editor putBoolean(String key,boolean value){values.put(key,value);return this;}
        public void apply(){}
    }
}
