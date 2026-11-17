package dev.deepal.toolbox.installer;

import android.content.Context;
import android.os.*;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import org.json.JSONObject;
import java.io.InputStream;
import java.util.concurrent.*;

/** Dedicated, non-daemon Shizuku service. It never reads a user-supplied filesystem path. */
public final class InstallerUserService extends Binder {
    static final String DESCRIPTOR="dev.deepal.toolbox.installer.UserService.v1";
    static final int VERSION=21;
    static final int STATE=1,START=2,CANCEL=3,DESTROY=16777115;
    final Object lock=new Object();
    final int ownerUid,userId;
    final ExecutorService worker=PmProcessRunner.threads(1,"deepal-apk-install");
    final ScheduledExecutorService watchdog=Executors.newSingleThreadScheduledExecutor(r->{Thread thread=new Thread(r,"deepal-install-service-clock");thread.setDaemon(true);return thread;});
    volatile boolean destroying;
    Job current;
    static final class Job {
        final String id;final ParcelFileDescriptor file;final long size;final IBinder client;
        final InstallSession.Control control=new InstallSession.Control();
        IBinder.DeathRecipient death;ScheduledFuture<?> timeout;
        volatile boolean busy=true;
        volatile String phase="installing",status="正在安装到本机";
        volatile InstallSession.Result result;
        Job(String id,ParcelFileDescriptor file,long size,IBinder client){this.id=id;this.file=file;this.size=size;this.client=client;}
    }
    public InstallerUserService(Context context){
        ownerUid=context.getApplicationInfo().uid;userId=ownerUid/100000;
        attachInterface(null,DESCRIPTOR);
    }
    String state(boolean accepted,String error){
        synchronized(lock){
            Job job=current;InstallSession.Result result=job==null?null:job.result;
            try{return new JSONObject().put("accepted",accepted).put("operationId",job==null?"":job.id)
                .put("busy",job!=null && job.busy).put("phase",job==null?"idle":result==null?job.phase:result.phase)
                .put("status",job==null?"安装服务已连接":result==null?job.status:result.status)
                .put("error",error.isEmpty()?result==null?"":result.error:error)
                .put("exitCode",result==null || result.exitCode==null?JSONObject.NULL:result.exitCode)
                .put("output",result==null?"":result.output).put("cleanupComplete",job==null || result!=null && result.cleanupComplete)
                .put("commitStarted",result!=null && result.commitStarted).toString();
            }catch(Exception failure){throw new IllegalStateException(failure);}
        }
    }
    String start(String id,ParcelFileDescriptor file,long size,int requestedUser,IBinder client)throws Exception{
        boolean transferred=false;
        try {
            if(id==null || !id.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))throw new IllegalArgumentException("安装请求编号无效");
            if(file==null || size<=0 || requestedUser!=userId || client==null)throw new IllegalArgumentException("安装文件或调用方身份无效");
            StructStat stat=Os.fstat(file.getFileDescriptor());
            if(!OsConstants.S_ISREG(stat.st_mode) || stat.st_size!=size)throw new IllegalArgumentException("安装来源必须是大小固定的普通文件");
            synchronized(lock){
                if(destroying)return state(false,"安装服务正在关闭，请重试。");
                if(current!=null && current.busy)return state(false,"已有安装正在进行，请等待完成或取消。");
                Job job=new Job(id,file,size,client);
                job.death=()->job.control.cancel("client-dead");
                client.linkToDeath(job.death,0);
                current=job;transferred=true;
                job.timeout=watchdog.schedule(()->job.control.cancel("timeout"),120,TimeUnit.SECONDS);
                worker.execute(()->install(job));
                return state(true,"");
            }
        }finally{if(!transferred && file!=null)try{file.close();}catch(Exception ignored){}}
    }
    void install(Job job){
        InstallSession.Result result;
        try {
            InputStream input=new ParcelFileDescriptor.AutoCloseInputStream(job.file);
            result=new InstallSession(new PmProcessRunner()).install(input,job.size,userId,job.control,TimeUnit.SECONDS.toNanos(120));
        }catch(Throwable failure){result=new InstallSession.Result();result.status="安装失败";result.error=InstallSession.message(failure);}
        try{job.file.close();}catch(Exception failure){result.cleanupComplete=false;}
        if(job.timeout!=null)job.timeout.cancel(false);
        try{job.client.unlinkToDeath(job.death,0);}catch(Exception ignored){}
        synchronized(lock){job.result=result;job.busy=false;}
        if(destroying)System.exit(0);
    }
    String cancel(String id){
        synchronized(lock){
            if(current==null || !current.id.equals(id) || !current.busy)return state(false,"该安装请求已结束。");
            current.phase="cancelling";current.status="正在停止并清理安装请求";current.control.cancel("cancelled");
            return state(true,"");
        }
    }
    void destroy(){
        synchronized(lock){destroying=true;if(current!=null && current.busy)current.control.cancel("client-dead");else{System.exit(0);return;}}
        // A broken OS call cannot retain this dedicated helper forever; no other module runs here.
        watchdog.schedule(()->System.exit(0),5,TimeUnit.SECONDS);
    }
    @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags)throws RemoteException{
        if(code==INTERFACE_TRANSACTION){if(reply!=null)reply.writeString(DESCRIPTOR);return true;}
        int caller=Binder.getCallingUid();
        if(caller!=ownerUid && !(code==DESTROY && (caller==android.os.Process.myUid() || caller==0)))throw new SecurityException("Only the owning application may install APKs");
        data.enforceInterface(DESCRIPTOR);
        try {
            String response;
            if(code==STATE)response=state(true,"");
            else if(code==START){
                String id=data.readString();long size=data.readLong();int user=data.readInt();
                ParcelFileDescriptor file=data.readInt()==0?null:ParcelFileDescriptor.CREATOR.createFromParcel(data);
                IBinder client;
                try{client=data.readStrongBinder();}catch(Throwable failure){if(file!=null)try{file.close();}catch(Exception ignored){}throw failure;}
                response=start(id,file,size,user,client);
            }else if(code==CANCEL)response=cancel(data.readString());
            else if(code==DESTROY){destroy();if(reply!=null)reply.writeNoException();return true;}
            else return super.onTransact(code,data,reply,flags);
            if(reply!=null){reply.writeNoException();reply.writeString(response);}return true;
        }catch(Exception failure){throw new IllegalStateException(InstallSession.message(failure),failure);}
    }
}
