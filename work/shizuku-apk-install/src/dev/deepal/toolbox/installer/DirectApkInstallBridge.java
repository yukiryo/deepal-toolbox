package dev.deepal.toolbox.installer;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;
import java.util.concurrent.*;

/** Stable four-method JNI ABI. Older Android versions never initialize the hidden-API route. */
public final class DirectApkInstallBridge {
    private DirectApkInstallBridge(){}
    public static String state(Context context){return Build.VERSION.SDK_INT<34?ApkInstallBridge.state(context):Api34.state(context);}
    public static void requestPermission(Activity activity){if(Build.VERSION.SDK_INT<34)ApkInstallBridge.requestPermission(activity);else Api34.permission(activity);}
    public static String begin(Context context,String path){return Build.VERSION.SDK_INT<34?ApkInstallBridge.begin(context,path):Api34.begin(context,path);}
    public static String cancel(Context context,String id){return Build.VERSION.SDK_INT<34?ApkInstallBridge.cancel(context,id):Api34.cancel(context,id);}

    private static final class Environment {
        boolean installed,running,granted,supported=true;String status="准备安装到本机";
    }
    private static final class Api34 {
        static Context context;static DirectInstallEngine engine;static volatile String permissionError="";
        static boolean diagnosticLookup;static java.lang.reflect.Method diagnosticInit,diagnosticEvent;
        static final java.util.Map<String,String> diagnosticValues=new java.util.HashMap<>();
        static final ScheduledExecutorService clock=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"deepal-direct-install-clock");t.setDaemon(true);return t;});
        static synchronized void ensure(Context value){
            if(context!=null)return;
            context=value.getApplicationContext();engine=new DirectInstallEngine(new AndroidDirectInstallPort(context,(stage,detail)->engine.note(stage,detail)),SystemClock::elapsedRealtime,Api34::diagnostic);
            engine.note("bridge_initialized","android_api="+Build.VERSION.SDK_INT+" route=direct");
            clock.scheduleAtFixedRate(engine::tick,0,100,TimeUnit.MILLISECONDS);
        }
        // Runs only on the engine's bounded diagnostic worker. The optional logging module may be absent.
        static void diagnostic(String operation,String stage,String detail)throws RuntimeException{
            try {
                if(!diagnosticLookup){
                    diagnosticLookup=true;
                    Class<?> type=Class.forName("dev.deepal.toolbox.diagnostics.ToolboxDiagnostics");
                    diagnosticInit=type.getMethod("init",Context.class);diagnosticEvent=type.getMethod("event",String.class,String.class,String.class);
                }
                if(diagnosticInit==null || diagnosticEvent==null)return;
                diagnosticInit.invoke(null,context);diagnosticEvent.invoke(null,"installer-direct",stage,"op="+operation+" "+detail);
            }catch(Throwable ignored){/* Diagnostics never owns installation control or its result. */}
        }
        static void changed(String stage,String detail){synchronized(diagnosticValues){if(detail.equals(diagnosticValues.put(stage,detail)))return;}engine.note(stage,detail);}
        static Environment environment(){
            Environment e=new Environment();
            try{context.getPackageManager().getApplicationInfo("moe.shizuku.privileged.api",0);e.installed=true;}catch(Exception ignored){}
            try {
                e.running=Shizuku.pingBinder();e.installed|=e.running;
                e.supported=!e.running || Shizuku.getVersion()>=13;
                e.granted=e.running && e.supported && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED;
                e.status=!e.supported?"需要 Shizuku 服务 API 13 或更高版本":!e.installed?"请先安装并启动 Shizuku":!e.running?"请先启动 Shizuku":!e.granted?"请授权 Shizuku":"准备安装到本机";
            }catch(Throwable failure){e.running=false;e.granted=false;e.status="暂时无法连接 Shizuku";}
            changed("environment_changed","installed="+e.installed+" running="+e.running+" granted="+e.granted+" supported="+e.supported+" status="+e.status);
            return e;
        }
        static String state(Context value){ensure(value);return json(environment(),engine.state(),"");}
        static void permission(Activity activity){
            ensure(activity);engine.note("permission_action","");try{
                Environment e=environment();if(!e.running || !e.supported){permissionError=e.status;return;}
                permissionError="";if(!e.granted){engine.note("permission","requestCode=6204");Shizuku.requestPermission(6204);}
            }catch(Throwable failure){engine.note("permission_failed","error="+message(failure));permissionError=message(failure);}
        }
        static String begin(Context value,String path){
            ensure(value);engine.note("begin_request","");Environment e=environment();
            if(!e.running || !e.granted || !e.supported)return json(e,engine.state(),e.status);
            if(!engine.canStart())return json(e,engine.state(),"上次安装尚未结束或系统调用仍未退出，请等待完成后重试。");
            try {
                DirectInstallEngine.Source source=AndroidDirectInstallPort.source(context,path);
                DirectInstallEngine.Snapshot state=engine.begin(source,Process.myUid()/100000);
                if(state.accepted)permissionError="";return json(e,state,"");
            }catch(Throwable failure){engine.note("begin_failed","error="+message(failure));return json(e,engine.state(),message(failure));}
        }
        static String cancel(Context value,String id){ensure(value);engine.note("cancel_action","");return json(environment(),engine.cancel(id),"");}
        static String json(Environment e,DirectInstallEngine.Snapshot state,String rejection){
            try {
                if(!rejection.isEmpty())changed("request_rejected","reason="+rejection);
                if(!state.id.isEmpty() && !state.busy)changed("terminal","op="+state.id.substring(0,Math.min(8,state.id.length()))+" phase="+state.phase+" status="+state.status+" error="+state.error+" exit="+(state.exitCode==null?"none":state.exitCode)+" cleanup_complete="+state.cleanupComplete);
                return new JSONObject().put("installed",e.installed).put("running",e.running).put("granted",e.granted).put("supported",e.supported)
                    .put("busy",state.busy).put("operationId",state.id).put("phase",state.phase).put("status",state.id.isEmpty()?e.status:state.status)
                    .put("error",!rejection.isEmpty()?rejection:!permissionError.isEmpty()?permissionError:state.error)
                    .put("exitCode",state.exitCode==null?JSONObject.NULL:state.exitCode).put("output",state.output).put("cleanupComplete",state.cleanupComplete)
                    .put("accepted",rejection.isEmpty() && state.accepted).put("packageName","").toString();
            }catch(Exception failure){throw new IllegalStateException(failure);}
        }
        static String message(Throwable failure){while(failure.getCause()!=null)failure=failure.getCause();String text=failure.getMessage();return failure.getClass().getSimpleName()+(text==null?"":": "+text);}
    }
}
