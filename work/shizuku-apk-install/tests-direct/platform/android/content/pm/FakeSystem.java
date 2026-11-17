package android.content.pm;
import android.content.*;
import android.os.*;
import org.lsposed.hiddenapibypass.HiddenApiBypass;
import rikka.shizuku.ShizukuBinderWrapper;
import java.io.*;

/** Raw returned binders intentionally lose their parent's privileged identity, as real Binder does. */
public final class FakeSystem {
    public static final IBinder PACKAGE=new Binder(),INSTALLER=new Binder(),SESSION=new Binder();
    public static int creates,opens,abandons,sessionCalls,flags,user,fsyncs,closes,commits;public static long size;
    public static String installer,tag,entry;public static ByteArrayOutputStream bytes=new ByteArrayOutputStream();
    public static boolean autoResult;public static IntentSender receiver;
    static boolean wrapped(IBinder binder,IBinder expected){return binder instanceof ShizukuBinderWrapper && ((ShizukuBinderWrapper)binder).original==expected;}
    static void permission(boolean wrapped){if(!wrapped || !HiddenApiBypass.enabled)throw new SecurityException("ordinary app uid cannot use shell's package sessions");}
    public static IPackageManager packageManager(IBinder binder){boolean privileged=wrapped(binder,PACKAGE);return ()->{permission(privileged);return installer(INSTALLER);};}
    public static IPackageInstaller installer(IBinder binder){final boolean privileged=wrapped(binder,INSTALLER);return new IPackageInstaller(){
        public IBinder asBinder(){return INSTALLER;}
        public int createSession(PackageInstaller.SessionParams params,String name,String attribution,int androidUser){
            permission(privileged);if(!"com.android.shell".equals(name) || attribution!=null)throw new SecurityException("installer identity mismatch");
            creates++;flags=params.installFlags;size=params.size;user=androidUser;installer=name;tag=attribution;bytes=new ByteArrayOutputStream();return 811;
        }
        public IPackageInstallerSession openSession(int id){permission(privileged);if(id!=811)throw new IllegalArgumentException("wrong session");opens++;return session(SESSION);}
        public void abandonSession(int id){permission(privileged);if(id!=811)throw new IllegalArgumentException("wrong cleanup session");abandons++;}
    };}
    public static IPackageInstallerSession session(IBinder binder){final boolean privileged=wrapped(binder,SESSION);return new IPackageInstallerSession(){
        public IBinder asBinder(){return SESSION;}
        public OutputStream openWrite(String name,long offset,long count){permission(privileged);if(offset!=0 || count!=size)throw new IllegalArgumentException("wrong write range");sessionCalls++;entry=name;return bytes;}
        public void fsync(OutputStream output){permission(privileged);if(output!=bytes)throw new IllegalArgumentException("wrong stream");fsyncs++;}
        public void commit(IntentSender sender){permission(privileged);commits++;receiver=sender;if(autoResult)send(811,0,"Success");}
        public void close(){permission(privileged);closes++;}
    };}
    public static void send(int id,int status,String message){send(new Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID,id).putExtra(PackageInstaller.EXTRA_STATUS,status).putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE,message));}
    public static void send(Intent result){receiver.target.send(0,result,null,null,null,null,null);}
}
