package dev.deepal.toolbox.installer;

import android.content.Context;
import android.content.IIntentReceiver;
import android.content.IIntentSender;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.IPackageInstaller;
import android.content.pm.IPackageInstallerSession;
import android.content.pm.IPackageManager;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import org.lsposed.hiddenapibypass.HiddenApiBypass;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;
import rikka.shizuku.SystemServiceHelper;
import java.io.*;
import java.lang.reflect.Field;
import java.util.function.BiConsumer;

/** Android 14+ adaptation of the official Shizuku API demo's direct PackageInstaller route. */
final class AndroidDirectInstallPort implements DirectInstallEngine.Port {
    private final int ownUser=Process.myUid()/100000;
    private IPackageInstaller remoteInstaller;
    private final BiConsumer<String,String> diagnostics;
    AndroidDirectInstallPort(Context context){this(context,null);}
    AndroidDirectInstallPort(Context context,BiConsumer<String,String> diagnostics){this.diagnostics=diagnostics;}
    private static void note(BiConsumer<String,String> events,String stage,String detail){if(events!=null)try{events.accept(stage,detail);}catch(Throwable ignored){}}
    private void note(String stage,String detail){note(diagnostics,stage,detail);}

    public int createSession(long size,int user)throws Exception{
        note("installer_connect_request","user="+user);
        if(user!=ownUser)throw new SecurityException("只能安装到工具箱所在的本机用户");
        if(!Shizuku.pingBinder() || Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED)throw new SecurityException("Shizuku 已断开或未授权");
        int uid=Shizuku.getUid();
        if(uid!=0 && uid!=2000)throw new SecurityException("Shizuku 安装身份不受支持");
        // Restrict exemptions to the exact framework classes needed for this route.
        if(!HiddenApiBypass.addHiddenApiExemptions(
            "Landroid/os/ServiceManager;","Landroid/content/pm/IPackageManager",
            "Landroid/content/pm/IPackageInstaller","Landroid/content/pm/PackageInstaller;",
            "Landroid/content/pm/PackageInstaller$Session;","Landroid/content/pm/PackageInstaller$SessionParams;",
            "Landroid/content/IIntentSender","Landroid/content/IIntentReceiver","Landroid/content/IntentSender;"))
            throw new IllegalStateException("系统未开放直接安装所需接口");
        IBinder packageBinder=SystemServiceHelper.getSystemService("package");
        if(packageBinder==null)throw new IllegalStateException("系统安装器不可用");
        IPackageManager manager=IPackageManager.Stub.asInterface(new ShizukuBinderWrapper(packageBinder));
        IPackageInstaller original=manager.getPackageInstaller();
        if(original==null)throw new IllegalStateException("系统没有返回安装器");
        remoteInstaller=IPackageInstaller.Stub.asInterface(new ShizukuBinderWrapper(original.asBinder()));
        note("package_installer_connected","uid="+uid+" user="+user);
        // Android 12+ has the attribution-tag constructor. A null tag avoids attributing our app's tag to shell.
        PackageInstaller installer=PackageInstaller.class.getConstructor(IPackageInstaller.class,String.class,String.class,int.class)
            .newInstance(remoteInstaller,"com.android.shell",null,user);
        PackageInstaller.SessionParams params=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setSize(size);
        Field flags=PackageInstaller.SessionParams.class.getDeclaredField("installFlags");
        flags.setAccessible(true);flags.setInt(params,flags.getInt(params)|0x00000002/*INSTALL_REPLACE_EXISTING, same as the previous -r*/);
        int id=installer.createSession(params);note("package_session_created","session="+id);return id;
    }
    public DirectInstallEngine.Session openSession(int id)throws Exception{
        note("package_session_open","session="+id);
        IPackageInstallerSession original=remoteInstaller.openSession(id);
        if(original==null)throw new IllegalStateException("系统没有返回安装会话");
        // Returned Binder objects do not inherit the wrapper on their parent object.
        IPackageInstallerSession wrapped=IPackageInstallerSession.Stub.asInterface(new ShizukuBinderWrapper(original.asBinder()));
        PackageInstaller.Session session=PackageInstaller.Session.class.getConstructor(IPackageInstallerSession.class).newInstance(wrapped);
        note("package_session_opened","session="+id);return new DirectSession(session,diagnostics,id);
    }
    public void abandonSession(int id)throws Exception{
        note("abandon_request","session="+id);
        if(remoteInstaller==null)throw new IllegalStateException("安装会话的清理连接不可用");
        remoteInstaller.abandonSession(id);
        note("abandon_returned","session="+id);
    }
    private static final class DirectSession implements DirectInstallEngine.Session {
        final PackageInstaller.Session session;
        final BiConsumer<String,String> diagnostics;final int id;
        IIntentSender receiver;IntentSender sender;
        DirectSession(PackageInstaller.Session session,BiConsumer<String,String> diagnostics,int id){this.session=session;this.diagnostics=diagnostics;this.id=id;}
        public OutputStream openWrite(long size)throws IOException{note(diagnostics,"write_open","session="+id+" bytes="+size);return session.openWrite("base.apk",0,size);}
        public void fsync(OutputStream output)throws IOException{note(diagnostics,"fsync_request","session="+id);session.fsync(output);note(diagnostics,"fsync_returned","session="+id);}
        public void commit(DirectInstallEngine.Callback callback)throws Exception{
            note(diagnostics,"commit_request","session="+id);receiver=new ResultReceiver(callback,diagnostics);
            sender=IntentSender.class.getConstructor(IIntentSender.class).newInstance(receiver);
            session.commit(sender);
            note(diagnostics,"commit_returned","session="+id);
        }
        public void close(){note(diagnostics,"session_close_request","session="+id);session.close();note(diagnostics,"session_closed","session="+id);}
    }
    /** Both framework signatures match the official demo's compatibility adaptor. */
    private static final class ResultReceiver extends IIntentSender.Stub {
        final DirectInstallEngine.Callback callback;
        final BiConsumer<String,String> diagnostics;
        ResultReceiver(DirectInstallEngine.Callback callback,BiConsumer<String,String> diagnostics){this.callback=callback;this.diagnostics=diagnostics;}
        private void receive(Intent intent){
            if(intent==null)return;
            Bundle extras=intent.getExtras();if(extras==null)return;
            Object id=extras.get(PackageInstaller.EXTRA_SESSION_ID),status=extras.get(PackageInstaller.EXTRA_STATUS);
            if(!(id instanceof Integer) || !(status instanceof Integer))return;
            Object detail=extras.get(PackageInstaller.EXTRA_STATUS_MESSAGE);
            note(diagnostics,"system_callback","session="+id+" status="+status);
            callback.result((Integer)id,(Integer)status,detail instanceof String?(String)detail:"");
        }
        @Override public int send(int code,Intent intent,String resolvedType,IIntentReceiver finishedReceiver,String permission,Bundle options){receive(intent);return 0;}
        @Override public void send(int code,Intent intent,String resolvedType,IBinder whitelistToken,IIntentReceiver finishedReceiver,String permission,Bundle options){receive(intent);}
    }
    static DirectInstallEngine.Source source(Context context,String path)throws Exception{
        File root=context.getCacheDir().getCanonicalFile();File apk=new File(path).getCanonicalFile();
        if(!apk.getPath().startsWith(root.getPath()+File.separator) || !apk.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".apk"))throw new IllegalArgumentException("安装文件必须来自工具箱本次私有缓存。");
        ParcelFileDescriptor descriptor=ParcelFileDescriptor.open(apk,ParcelFileDescriptor.MODE_READ_ONLY);
        boolean transferred=false;
        try {
            StructStat stat=Os.fstat(descriptor.getFileDescriptor());
            if(!OsConstants.S_ISREG(stat.st_mode) || stat.st_size<=0)throw new IllegalArgumentException("安装来源必须是非空的普通 APK 文件。");
            DirectInstallEngine.Source source=new FdSource(descriptor,stat.st_size);transferred=true;return source;
        }finally{if(!transferred)descriptor.close();}
    }
    private static final class FdSource implements DirectInstallEngine.Source {
        final ParcelFileDescriptor descriptor;final long size;
        InputStream raw;boolean closed,opened;
        FdSource(ParcelFileDescriptor descriptor,long size){this.descriptor=descriptor;this.size=size;}
        public long size(){return size;}
        public synchronized InputStream open()throws IOException{
            if(closed || opened)throw new IOException("安装文件已关闭或已读取");opened=true;
            raw=new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
            return new FilterInputStream(raw){@Override public void close()throws IOException{FdSource.this.close();}};
        }
        public void close()throws IOException{
            InputStream stream;synchronized(this){if(closed)return;closed=true;stream=raw;}
            if(stream!=null)stream.close();else descriptor.close();
        }
    }
}
