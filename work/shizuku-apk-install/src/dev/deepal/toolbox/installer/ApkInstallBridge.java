package dev.deepal.toolbox.installer;

import android.app.Activity;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics;
import java.io.File;
import java.util.UUID;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Static JNI ABI; the connection clock never waits on the worker that performs Binder calls. */
public final class ApkInstallBridge {
    private ApkInstallBridge(){}
    static final Object LOCK=new Object();
    static final ScheduledExecutorService clock=Executors.newSingleThreadScheduledExecutor(r->{Thread thread=new Thread(r,"deepal-install-client-clock");thread.setDaemon(true);return thread;});
    static final ThreadPoolExecutor ipc=bounded("deepal-install-client-ipc"),cleanup=bounded("deepal-install-client-cleanup");
    static final AtomicInteger ipcTasks=new AtomicInteger(),cleanupTasks=new AtomicInteger();
    static volatile Context context;
    static volatile Operation current;
    static volatile String environmentError="";
    static final Map<String,String> diagnosticValues=new HashMap<>();
    static String operationId(Operation op){return op==null?"none":op.state.id.substring(0,8);}
    static void event(Operation op,String name,String detail){ToolboxDiagnostics.event("installer",name,"op="+operationId(op)+" "+detail);}
    static void failure(Operation op,String name,Throwable error){ToolboxDiagnostics.error("installer",name,new IllegalStateException("op="+operationId(op),error));}
    static void change(Operation op,String name,String detail){String value="op="+operationId(op)+" "+detail;boolean changed;synchronized(diagnosticValues){changed=!value.equals(diagnosticValues.put(name,value));}if(changed)ToolboxDiagnostics.event("installer",name,value);}
    static void response(Operation op,JSONObject value){change(op,"service_response","phase="+value.optString("phase")+" busy="+value.optBoolean("busy",false)+" status="+value.optString("status")+" error="+value.optString("error")+" exit="+(value.isNull("exitCode")?"none":value.optInt("exitCode",Integer.MIN_VALUE))+" cleanup_complete="+value.optBoolean("cleanupComplete",false));}
    static final class Environment {
        boolean installed,running,granted,supported=true;String status="准备安装到本机";
    }
    static final class Operation {
        final InstallJob state;
        final int user=android.os.Process.myUid()/100000;
        final long size;
        final Binder life=new Binder();
        final AtomicBoolean pollPending=new AtomicBoolean();
        final Shizuku.UserServiceArgs args;
        final ServiceConnection connection;
        volatile ParcelFileDescriptor file;
        volatile IBinder remote;
        IBinder.DeathRecipient death;
        ScheduledFuture<?> timer;
        Operation(ParcelFileDescriptor file,long size){
            this.file=file;this.size=size;state=new InstallJob(UUID.randomUUID().toString(),SystemClock.elapsedRealtime());
            args=new Shizuku.UserServiceArgs(new ComponentName(context,InstallerUserService.class)).daemon(false)
                .tag("deepal-apk-install-"+state.id).version(InstallerUserService.VERSION).processNameSuffix("apk_install").debuggable(false);
            connection=new ServiceConnection(){
                public void onServiceConnected(ComponentName name,IBinder binder){submit(Operation.this,()->connected(Operation.this,binder));}
                public void onServiceDisconnected(ComponentName name){event(Operation.this,"service_disconnected","");state.requestCancel("disconnected");}
            };
        }
    }
    static ThreadPoolExecutor bounded(String name){return new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<Runnable>(2),r->{Thread thread=new Thread(r,name);thread.setDaemon(true);return thread;},new ThreadPoolExecutor.AbortPolicy());}
    static void ensure(Context value){synchronized(LOCK){if(context==null){context=value.getApplicationContext();ToolboxDiagnostics.init(context);event(null,"bridge_initialized","android_api="+Build.VERSION.SDK_INT+" service_version="+InstallerUserService.VERSION);}}}
    static Environment environment(){
        Environment result=new Environment();
        try{context.getPackageManager().getApplicationInfo("moe.shizuku.privileged.api",0);result.installed=true;}catch(Exception ignored){}
        try {
            result.running=Shizuku.pingBinder();result.installed|=result.running;
            result.supported=Build.VERSION.SDK_INT>=26 && (!result.running || Shizuku.getVersion()>=13);
            result.granted=result.running && result.supported && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED;
            result.status=!result.supported?"需要 Shizuku 服务 API 13 或更高版本":!result.installed?"请先安装并启动 Shizuku":!result.running?"请先启动 Shizuku":!result.granted?"请授权 Shizuku":"准备安装到本机";
        }catch(Exception failure){result.running=false;result.granted=false;result.status="暂时无法连接 Shizuku";}
        change(null,"environment_changed","installed="+result.installed+" running="+result.running+" granted="+result.granted+" supported="+result.supported+" status="+result.status);
        return result;
    }
    public static String state(Context value){ensure(value);return json(environment(),current,true,"");}
    public static void requestPermission(Activity activity){
        ensure(activity);
        event(null,"permission_action","");
        try {
            Environment e=environment();
            if(!e.running || !e.supported){environmentError=e.status;return;}
            environmentError="";if(!e.granted){event(null,"permission_request","request=6204");Shizuku.requestPermission(6204);}
        }catch(Exception failure){failure(null,"permission_failed",failure);environmentError=InstallSession.message(failure);}
    }
    public static String begin(Context value,String privateCacheApkPath){
        ensure(value);Environment e=environment();
        synchronized(LOCK){
            if(current!=null && current.state.busy)return json(e,current,false,"已有安装正在进行，请等待完成或取消。");
            if(ipcTasks.get()!=0 || cleanupTasks.get()!=0)return json(e,current,false,"上次安装的连接调用仍未退出，请稍后重试；若持续出现，请重启 Shizuku 或工具箱后再安装。");
            if(!e.running || !e.granted || !e.supported)return json(e,current,false,e.status);
            ParcelFileDescriptor file=null;
            try {
                File root=context.getCacheDir().getCanonicalFile();File apk=new File(privateCacheApkPath).getCanonicalFile();
                if(!apk.getPath().startsWith(root.getPath()+File.separator) || !apk.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".apk"))throw new IllegalArgumentException("安装文件必须来自工具箱本次私有缓存。");
                file=ParcelFileDescriptor.open(apk,ParcelFileDescriptor.MODE_READ_ONLY);
                StructStat stat=Os.fstat(file.getFileDescriptor());
                if(!OsConstants.S_ISREG(stat.st_mode) || stat.st_size<=0)throw new IllegalArgumentException("安装来源必须是非空的普通 APK 文件。");
                Operation op=new Operation(file,stat.st_size);file=null;current=op;environmentError="";
                event(op,"begin","bytes="+stat.st_size+" user="+op.user);
                op.timer=clock.scheduleAtFixedRate(()->tick(op),0,100,TimeUnit.MILLISECONDS);
                submit(op,()->{
                    if(!active(op) || !op.state.markBindStarted())return;
                    try{event(op,"bind_request","service_version="+InstallerUserService.VERSION);Shizuku.bindUserService(op.args,op.connection);event(op,"bind_returned","");}
                    catch(Throwable failure){failure(op,"bind_failed",failure);stop(op,"failed","安装服务连接失败",InstallSession.message(failure),false);}
                });
                return json(e,op,true,"");
            }catch(Exception failure){failure(current,"begin_failed",failure);return json(e,current,false,InstallSession.message(failure));}
            finally{if(file!=null)try{file.close();}catch(Exception ignored){}}
        }
    }
    public static String cancel(Context value,String operationId){
        ensure(value);Operation op=current;
        if(op==null || operationId==null || !op.state.id.equals(operationId) || !op.state.requestCancel("cancelled"))return json(environment(),op,false,"该安装请求已结束。");
        event(op,"cancel_request","reason=user");
        tick(op);return json(environment(),op,true,"");
    }
    static boolean active(Operation op){return current==op && op.state.busy && !op.state.cleaning;}
    static void submit(Operation op,Runnable work){
        if(!op.state.busy)return;
        ipcTasks.incrementAndGet();
        try{ipc.execute(()->{try{work.run();}finally{ipcTasks.decrementAndGet();}});}
        catch(RejectedExecutionException refused){failure(op,"ipc_queue_refused",refused);ipcTasks.decrementAndGet();op.pollPending.set(false);}
    }
    static String transact(Operation op,int code)throws Exception{
        IBinder remote=op.remote;if(remote==null)throw new IllegalStateException("安装服务尚未连接");
        Parcel in=Parcel.obtain(),out=Parcel.obtain();
        try {
            in.writeInterfaceToken(InstallerUserService.DESCRIPTOR);
            if(code==InstallerUserService.START){
                in.writeString(op.state.id);in.writeLong(op.size);in.writeInt(op.user);
                ParcelFileDescriptor file=op.file;if(file==null)throw new IllegalStateException("安装文件已关闭");
                in.writeInt(1);file.writeToParcel(in,0);in.writeStrongBinder(op.life);
            }else if(code==InstallerUserService.CANCEL)in.writeString(op.state.id);
            if(!remote.transact(code,in,out,0))throw new RemoteException("Unknown install IPC");
            out.readException();return out.readString();
        }finally{in.recycle();out.recycle();}
    }
    static void connected(Operation op,IBinder binder){
        if(!active(op) || !op.state.beginInstall(SystemClock.elapsedRealtime()))return;
        event(op,"bind_callback","binder_null="+(binder==null));
        try {
            if(binder==null)throw new IllegalStateException("安装服务未返回 Binder");
            op.remote=binder;op.death=()->{event(op,"service_binder_died","");op.state.requestCancel("disconnected");};event(op,"link_to_death","");binder.linkToDeath(op.death,0);
            event(op,"bind_connected","");event(op,"start_request","");
            JSONObject response=new JSONObject(transact(op,InstallerUserService.START));
            event(op,"start_returned","accepted="+response.optBoolean("accepted",false));
            if(!response.optBoolean("accepted",false))throw new IllegalStateException(response.optString("error","安装服务拒绝了本次请求"));
            receive(op,response);
        }catch(Throwable failure){failure(op,"start_failed",failure);stop(op,"failed","无法启动本机安装",InstallSession.message(failure),true);}
        finally{closeFile(op);}
    }
    static void tick(Operation op){
        if(current!=op || !op.state.busy)return;
        long now=SystemClock.elapsedRealtime();
        if(op.state.cleanupExpired(now)){
            change(op,"cleanup_timeout","limit_ms=5000");
            finish(op,op.state.phase.equals("cancelled")?"cancelled":"failed",op.state.status,op.state.error+"\n清理等待超时，安装状态未确认；请检查应用列表后重试。",op.state.exitCode,op.state.output,false);return;
        }
        if(op.state.cleaning)return;
        String reason=op.state.stopReason(now);
        if(!reason.isEmpty()){
            change(op,reason.equals("connect-timeout")?"bind_timeout":reason.equals("install-timeout")?"install_timeout":"stop_observed","reason="+reason);
            boolean cancelled=reason.equals("cancelled");
            boolean wasInstalling=!op.state.phase.equals("connecting");
            String error=reason.equals("connect-timeout")?"35 秒内未能连接安装服务，请重试。":reason.equals("install-timeout")?"安装超过 120 秒，安装可能已完成，请检查应用列表后重试。":cancelled?wasInstalling?"已请求取消；若系统已经提交，应用仍可能安装完成。":"已取消连接安装服务。":"Shizuku 或安装服务已断开，安装结果未确认。";
            stop(op,cancelled?"cancelled":"failed",cancelled?"正在取消并清理":"正在结束并清理",error,wasInstalling);return;
        }
        if(op.remote==null || !op.pollPending.compareAndSet(false,true))return;
        submit(op,()->{
            try {
                if(!active(op))return;
                if(!Shizuku.pingBinder() || Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED){event(op,"permission_lost","");op.state.requestCancel("disconnected");return;}
                receive(op,new JSONObject(transact(op,InstallerUserService.STATE)));
            }catch(Throwable failure){failure(op,"poll_failed",failure);op.state.requestCancel("disconnected");}
            finally{op.pollPending.set(false);}
        });
    }
    static void receive(Operation op,JSONObject response){
        if(!active(op) || !response.optString("operationId").equals(op.state.id))return;
        response(op,response);
        if(response.optBoolean("busy",false))return;
        String phase=response.optString("phase","failed");
        Integer exit=response.has("exitCode") && !response.isNull("exitCode")?response.optInt("exitCode",Integer.MIN_VALUE):null;
        if(exit!=null && exit==Integer.MIN_VALUE)exit=null;
        final Integer finalExit=exit;
        if(!op.state.beginCleanup(SystemClock.elapsedRealtime()))return;
        event(op,"cleanup_started","reason=service_terminal phase="+phase);
        op.state.phase=phase;op.state.status=response.optString("status","安装结束");op.state.error=response.optString("error");op.state.output=response.optString("output");op.state.exitCode=exit;
        release(op,()->finish(op,phase,op.state.status,op.state.error,finalExit,op.state.output,response.optBoolean("cleanupComplete",false)),false);
    }
    static void stop(Operation op,String phase,String status,String error,boolean requestRemoteCancel){
        if(current!=op || !op.state.beginCleanup(SystemClock.elapsedRealtime()))return;
        event(op,"cleanup_started","phase="+phase+" status="+status+" error="+error);
        op.state.phase=phase;op.state.status=status;op.state.error=error;
        release(op,()->finish(op,phase,phase.equals("cancelled")?"已停止本次安装请求":"安装未完成",op.state.error,op.state.exitCode,op.state.output,op.remote==null),requestRemoteCancel);
    }
    static void release(Operation op,Runnable completed,boolean requestRemoteCancel){
        // Binder may itself be blocked. This independent task is bounded by tick's cleanup clock.
        event(op,"cleanup_request","remote_cancel="+requestRemoteCancel);
        cleanupTasks.incrementAndGet();
        try{cleanup.execute(()->{
          try {
            boolean clean=closeFile(op);boolean remoteFinished=op.remote==null;
            try {
                if(requestRemoteCancel && op.remote!=null){
                    event(op,"cancel_remote_request","");
                    transact(op,InstallerUserService.CANCEL);
                    event(op,"cancel_remote_returned","");
                    while(op.state.busy && !op.state.cleanupExpired(SystemClock.elapsedRealtime())){
                        JSONObject response=new JSONObject(transact(op,InstallerUserService.STATE));
                        if(response.optString("operationId").equals(op.state.id))response(op,response);
                        if(response.optString("operationId").equals(op.state.id) && !response.optBoolean("busy",true)){
                            remoteFinished=response.optBoolean("cleanupComplete",false);
                            op.state.output=response.optString("output");
                            if(response.has("exitCode") && !response.isNull("exitCode"))op.state.exitCode=response.optInt("exitCode",0);
                            if(!response.optString("error").isEmpty())op.state.error=response.optString("error");
                            if(response.optString("phase").equals("succeeded")){op.state.phase="succeeded";op.state.status="安装成功";op.state.error=response.optString("error");}
                            break;
                        }
                        Thread.sleep(40);
                    }
                }
                if(op.remote!=null && op.death!=null)try{op.remote.unlinkToDeath(op.death,0);}catch(Exception ignored){}
                try{event(op,"unbind_remove","remove=true");Shizuku.unbindUserService(op.args,op.connection,true);}
                finally{
                    // remove=true destroys the remote record but API 13.1.5 retains its local
                    // ShizukuServiceConnection. Clear that callback record as a separate step.
                    event(op,"unbind_callbacks","remove=false");Shizuku.unbindUserService(op.args,op.connection,false);
                }
                if(requestRemoteCancel && !remoteFinished)clean=false;
            }catch(Throwable failure){failure(op,"cleanup_failed",failure);clean=false;}
            if(!clean){op.state.error+=(op.state.error.isEmpty()?"":"\n")+"部分安装资源的清理未确认。";}
            if(op.state.busy){
                if(!clean){finish(op,op.state.phase,op.state.phase.equals("cancelled")?"已停止本次安装请求":"安装结束，清理待确认",op.state.error,op.state.exitCode,op.state.output,false);}
                else if(requestRemoteCancel){finish(op,op.state.phase,op.state.phase.equals("succeeded")?"安装成功":op.state.phase.equals("cancelled")?"已停止本次安装请求":"安装未完成",op.state.error,op.state.exitCode,op.state.output,remoteFinished);}
                else completed.run();
            }
          }finally{cleanupTasks.decrementAndGet();}
        });}catch(RejectedExecutionException refused){
            failure(op,"cleanup_queue_refused",refused);
            cleanupTasks.decrementAndGet();closeFile(op);
            finish(op,op.state.phase,op.state.status,op.state.error+"\n上次安装清理调用仍未退出，请重启 Shizuku 或工具箱后重试。",op.state.exitCode,op.state.output,false);
        }
    }
    static boolean closeFile(Operation op){synchronized(op){ParcelFileDescriptor file=op.file;op.file=null;if(file==null)return true;try{file.close();return true;}catch(Exception failure){failure(op,"file_close_failed",failure);return false;}}}
    static void finish(Operation op,String phase,String status,String error,Integer exit,String output,boolean clean){
        synchronized(op.state){op.state.finish(phase,status,error,exit,output,clean);}
        change(op,"terminal","phase="+op.state.phase+" status="+op.state.status+" error="+op.state.error+" exit="+(op.state.exitCode==null?"none":op.state.exitCode)+" cleanup_complete="+op.state.cleanupComplete);
        if(op.timer!=null)op.timer.cancel(false);
    }
    static String json(Environment e,Operation op,boolean accepted,String rejection){
        try {
            if(!accepted)change(op,"request_rejected","reason="+rejection);
            InstallJob state=op==null?null:op.state;
            return new JSONObject().put("installed",e.installed).put("running",e.running).put("granted",e.granted).put("supported",e.supported)
                .put("busy",state!=null && state.busy).put("operationId",state==null?"":state.id).put("phase",state==null?"idle":state.phase)
                .put("status",state==null?e.status:state.status).put("error",!rejection.isEmpty()?rejection:!environmentError.isEmpty()?environmentError:state==null?"":state.error)
                .put("exitCode",state==null || state.exitCode==null?JSONObject.NULL:state.exitCode).put("output",state==null?"":state.output)
                .put("cleanupComplete",state==null || state.cleanupComplete).put("accepted",accepted).put("packageName","").toString();
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }
}
