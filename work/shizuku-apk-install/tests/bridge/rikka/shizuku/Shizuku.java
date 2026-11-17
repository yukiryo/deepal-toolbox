package rikka.shizuku;
import android.content.*;
import java.util.concurrent.*;
/** Only the official Shizuku boundary is replaced; all install bridge code is the production source. */
public final class Shizuku {
    public static volatile boolean running=true,granted=true,removed,detached;
    public static volatile int version=13,binds,unbinds,permissionCode;
    public static volatile ServiceConnection connection;
    public static volatile CountDownLatch blockBind;
    public static final class UserServiceArgs {
        public String tag;public boolean daemon;public int version;
        public UserServiceArgs(ComponentName name){}public UserServiceArgs daemon(boolean value){daemon=value;return this;}
        public UserServiceArgs tag(String value){tag=value;return this;}public UserServiceArgs version(int value){version=value;return this;}
        public UserServiceArgs processNameSuffix(String value){return this;}public UserServiceArgs debuggable(boolean value){return this;}
    }
    public static boolean pingBinder(){return running;}public static int checkSelfPermission(){return granted?0:-1;}
    public static int getVersion(){return version;}public static void requestPermission(int code){permissionCode=code;}
    public static void bindUserService(UserServiceArgs args,ServiceConnection value){
        binds++;connection=value;
        CountDownLatch gate=blockBind;
        if(gate!=null)for(;;)try{gate.await();break;}catch(InterruptedException ignored){/* models a synchronous Binder call that ignores Java interruption */}
    }
    public static void unbindUserService(UserServiceArgs args,ServiceConnection value,boolean remove){unbinds++;removed|=remove;detached|=!remove;}
}
