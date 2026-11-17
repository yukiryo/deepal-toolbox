package rikka.shizuku;
import android.content.*;
import android.os.*;
import java.util.concurrent.*;
/** External boundary: controls whether/when Shizuku hands the production client a Binder. */
public final class Shizuku {
    public interface BinderListener {void call();}
    public interface PermissionListener {void result(int request,int result);}
    public static boolean running=true,granted=true,removedService;
    public static int version=13,binds,unbinds,permissionRequests;
    public static ServiceConnection firstConnection,lastConnection;
    public static final CountDownLatch bindEntered=new CountDownLatch(1);
    public static CountDownLatch releaseBind;
    public static BinderListener receivedListener,deadListener;
    public static PermissionListener permissionListener;
    public static final Binder binder=new Binder();
    public static final class UserServiceArgs {
        public UserServiceArgs(ComponentName name){}public UserServiceArgs daemon(boolean value){return this;}
        public UserServiceArgs tag(String value){return this;}public UserServiceArgs version(int value){return this;}
        public UserServiceArgs processNameSuffix(String value){return this;}public UserServiceArgs debuggable(boolean value){return this;}
    }
    public static void addBinderReceivedListenerSticky(BinderListener listener){receivedListener=listener;}
    public static void addBinderDeadListener(BinderListener listener){deadListener=listener;}
    public static void addRequestPermissionResultListener(PermissionListener listener){permissionListener=listener;}
    public static boolean pingBinder(){return running;}public static int checkSelfPermission(){return granted?0:-1;}
    public static int getVersion(){return version;}public static IBinder getBinder(){return binder;}
    public static void requestPermission(int request){permissionRequests++;}
    public static void bindUserService(UserServiceArgs args,ServiceConnection connection){
        binds++;if(firstConnection==null)firstConnection=connection;lastConnection=connection;bindEntered.countDown();
        if(releaseBind!=null)try{releaseBind.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){throw new RuntimeException(e);}
    }
    public static void unbindUserService(UserServiceArgs args,ServiceConnection connection,boolean remove){unbinds++;removedService|=remove;if(remove)throw new AssertionError("Reconnect must never destroy daemon");}
}
