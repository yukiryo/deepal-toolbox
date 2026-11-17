package dev.deepal.toolbox.autoscale;

import android.app.Activity;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import org.json.*;
import rikka.shizuku.Shizuku;
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics;
import java.util.*;
import java.util.concurrent.*;

/** Small static JNI ABI. All service connection/IPC and recovery work runs off the UI thread. */
public final class AutoScaleBridge {
    private AutoScaleBridge(){}
    static final Object LOCK=new Object();
    static final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"autoscale-client");t.setDaemon(true);return t;});
    static final ConnectionState connectionState=new ConnectionState(SystemClock::elapsedRealtime);
    static final Binder life=new Binder();
    static Context context;
    static SharedPreferences prefs;
    static volatile IBinder remote;
    static volatile boolean running,granted;
    static final class ServiceSnapshot {
        final long generation;final String json;
        ServiceSnapshot(long generation,String json){this.generation=generation;this.json=json;}
    }
    static volatile ServiceSnapshot cached=new ServiceSnapshot(-1,"{}");
    static volatile String lastError="",sent="";
    static volatile ClientConnection connection;
    static Shizuku.UserServiceArgs serviceArgs;
    static final Map<String,String> diagnosticValues=new HashMap<>();
    static volatile String restoreRevision="";
    static void event(String name,String detail){ToolboxDiagnostics.event("autoscale",name,detail);}
    static boolean changed(String name,String detail){synchronized(diagnosticValues){return !detail.equals(diagnosticValues.put(name,detail));}}
    static void change(String name,String detail){if(changed(name,detail))event(name,detail);}
    static void failure(String name,Throwable error){ClientConnection attempt=connection;if(changed(name,(attempt==null?0:attempt.generation)+":"+error.getClass().getName()+":"+error.getMessage()))ToolboxDiagnostics.error("autoscale",name,error);}
    static String shortRevision(String value){return value==null?"":value.substring(0,Math.min(8,value.length()));}
    static void connectionError(String error,ClientConnection attempt){
        if(!error.isEmpty())change(error.startsWith("独立监测服务在 35 秒")?"bind_timeout":"connection_failed","attempt="+(attempt==null?0:attempt.generation)+" error="+error);
    }
    static void ensure(Context c) {
        synchronized(LOCK){
            if(context!=null)return;
            context=c.getApplicationContext();prefs=context.getSharedPreferences("shizuku-auto-scale-v1",Context.MODE_PRIVATE);
            ToolboxDiagnostics.init(context);event("bridge_initialized","android_api="+Build.VERSION.SDK_INT+" service_version=26");
            serviceArgs=new Shizuku.UserServiceArgs(new ComponentName(context,AutoScaleUserService.class)).daemon(true).tag("deepal-auto-scale-v1").version(26).processNameSuffix("auto_scale").debuggable(false);
            Shizuku.addBinderReceivedListenerSticky(()->{event("shizuku_binder_received","");worker.execute(AutoScaleBridge::refresh);});
            Shizuku.addBinderDeadListener(()->worker.execute(()->{event("shizuku_binder_died","");running=false;granted=false;connectionState.reset();clearRemote();lastError="Shizuku 已断开；待连接后检查恢复";}));
            Shizuku.addRequestPermissionResultListener((request,result)->{event("permission_result","request="+request+" result="+result);worker.execute(AutoScaleBridge::refresh);});
            worker.scheduleWithFixedDelay(AutoScaleBridge::refresh,0,1200,TimeUnit.MILLISECONDS);
        }
    }
    static void clearRemote(){remote=null;cached=new ServiceSnapshot(-1,"{}");sent="";}
    static final class ClientConnection implements ServiceConnection {
        final long generation;
        ClientConnection(long generation){this.generation=generation;}
        public void onServiceConnected(ComponentName name,IBinder binder){
            worker.execute(()->{
                if(connection!=this || !connectionState.canBind(generation))return;
                event("bind_callback","attempt="+generation+" binder_null="+(binder==null));
                try {
                    if(binder==null)throw new IllegalStateException("监测服务未返回 Binder");
                    event("link_to_death","attempt="+generation);
                    binder.linkToDeath(()->worker.execute(()->{event("service_binder_died","attempt="+generation);lost("监测服务中断，待恢复记录将在重连后检查");}),0);
                    if(!connectionState.connected(generation))return;
                    event("bind_connected","attempt="+generation);
                    cached=new ServiceSnapshot(-1,"{}");remote=binder;sent="";lastError="";refresh();
                }catch(Throwable e){
                    failure("bind_failed",e);
                    if(connection==this && connectionState.fail(generation,"监测服务连接失败："+AutoScaleUserService.message(e)+"。请点击“重新连接监测服务”。"))clearRemote();
                }
            });
        }
        void lost(String why){if(connection==this && connectionState.lost(generation,why)){event("connection_lost","attempt="+generation+" reason="+why);clearRemote();lastError="";}}
        public void onServiceDisconnected(ComponentName name){worker.execute(()->lost("监测服务已断开，请点击“重新连接监测服务”。"));}
    }
    static void beginConnection(int serverVersion) {
        ClientConnection previous=connection;
        long generation=connectionState.begin(serverVersion);
        ClientConnection next=new ClientConnection(generation);connection=next;
        clearRemote();lastError="";
        if(!connectionState.canBind(generation)){connectionError(connectionState.error(),next);return;}
        try {
            // Remove only this client's old callbacks; never destroy the daemon or its journal.
            if(previous!=null){event("unbind_callbacks","attempt="+previous.generation+" remove=false");Shizuku.unbindUserService(serviceArgs,previous,false);}
            if(connectionState.canBind(generation)){event("bind_request","attempt="+generation+" server_api="+serverVersion+" service_version=26");Shizuku.bindUserService(serviceArgs,next);event("bind_returned","attempt="+generation);}
        }catch(Throwable e){failure("bind_failed",e);connectionState.fail(generation,"监测服务连接失败："+AutoScaleUserService.message(e)+"。请点击“重新连接监测服务”。");}
    }
    static SettingsSnapshot settings()throws Exception {
        synchronized(LOCK) {
            SettingsSnapshot.Source source=new SettingsSnapshot.Source(){
            public String string(String key,String fallback){return prefs.getString(key,fallback);}
            public int integer(String key,int fallback){return prefs.getInt(key,fallback);}
            public boolean bool(String key,boolean fallback){return prefs.getBoolean(key,fallback);}
            };
            SettingsSnapshot snapshot=SettingsSnapshot.read(LOCK,source);
            if(snapshot.rulesJson==null) {
                AutoScaleRules migrated=AutoScaleRules.single(snapshot.packageName,snapshot.appLabel,snapshot.scalePercent);
                // Persist even []: deleting the last app must never revive the old scalar preference.
                prefs.edit().putString("rulesJson",migrated.json().toString()).putBoolean("enabled",snapshot.enabled && !migrated.isEmpty()).apply();
                snapshot=SettingsSnapshot.read(LOCK,source);
            }
            return snapshot;
        }
    }
    static String configJson()throws Exception {
        SettingsSnapshot s=settings();AutoScaleRules rules=AutoScaleRules.parse(s.rulesJson);AutoScaleRules.Rule first=rules.first();
        return new JSONObject().put("rules",rules.json()).put("packageName",first==null?"":first.packageName).put("appLabel",first==null?"":first.appLabel)
            .put("scalePercent",first==null?100:first.scalePercent).put("enabled",s.enabled && !rules.isEmpty()).put("revision",s.revision).toString();
    }
    static String transact(int code,String json)throws Exception {
        IBinder target=remote;if(target==null)throw new IllegalStateException("监测服务尚未连接");
        Parcel in=Parcel.obtain(),out=Parcel.obtain();
        try {
            in.writeInterfaceToken(AutoScaleUserService.DESCRIPTOR);
            if(code==AutoScaleUserService.CONFIGURE){in.writeString(json);in.writeStrongBinder(life);in.writeStrongBinder(Shizuku.getBinder());}
            if(!target.transact(code,in,out,0))throw new RemoteException("Unknown autoscale IPC");
            out.readException();return code==AutoScaleUserService.STATE?out.readString():"";
        }finally{in.recycle();out.recycle();}
    }
    static void refresh() {
        if(context==null || Build.VERSION.SDK_INT<34)return;
        try {
            running=Shizuku.pingBinder();granted=running && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED;
            change("permission_state","running="+running+" granted="+granted);
            if(!granted) {
                if(remote!=null){try{event("restore_request","reason=permission_lost");transact(AutoScaleUserService.RESTORE,null);event("restore_sent","reason=permission_lost");}catch(Exception ignored){failure("restore_failed",ignored);}
                    synchronized(LOCK){prefs.edit().putBoolean("enabled",false).apply();}}
                connectionState.reset();clearRemote();return;
            }
            if(remote==null) {
                if(connectionState.needsStart())beginConnection(Shizuku.getVersion());
                connectionError(connectionState.error(),connection);
                return;
            }
            String config=configJson();
            if(!config.equals(sent)){transact(AutoScaleUserService.CONFIGURE,config);sent=config;event("configure_sent","attempt="+connection.generation);}
            String snapshot=transact(AutoScaleUserService.STATE,null);
            cached=new ServiceSnapshot(connection.generation,snapshot);
            JSONObject j=new JSONObject(snapshot);
            prefs.edit().putBoolean("pendingRestore",j.optBoolean("pendingRestore",true)).apply();
            synchronized(LOCK){
                if(j.optString("revision").equals(prefs.getString("revision","initial")) && j.optBoolean("stopped",false))
                    prefs.edit().putBoolean("enabled",false).apply();
            }
            String revision=j.optString("revision");
            if(revision.equals(prefs.getString("revision","initial"))){
                change("configure_confirmed","attempt="+connection.generation+" revision="+shortRevision(revision));
                if(revision.equals(restoreRevision) && !j.optBoolean("enabled",false) && !j.optBoolean("pendingRestore",true))change("restore_confirmed","revision="+shortRevision(revision));
            }
            change("service_state","revision="+shortRevision(revision)+" enabled="+j.optBoolean("enabled",false)+" active="+j.optBoolean("active",false)+" pending_restore="+j.optBoolean("pendingRestore",true)+" status="+j.optString("status")+" error="+j.optString("error"));
            lastError="";
        }catch(Throwable e){failure("refresh_failed",e);lastError=AutoScaleUserService.message(e);if(remote!=null && !remote.isBinderAlive()){ClientConnection current=connection;if(current!=null)current.lost("监测服务已断开，待恢复记录将在重连后检查");}}
    }
    public static String state(Context c) {
        ensure(c);
        try {
            ClientConnection current=connection;ServiceSnapshot snapshot=cached;IBinder target=remote;
            JSONObject service=new JSONObject(current!=null && snapshot.generation==current.generation?snapshot.json:"{}"),j=new JSONObject();
            boolean connected=current!=null && connectionState.ready(current.generation) && target!=null && running && granted && target.isBinderAlive();
            boolean installed=false;try{context.getPackageManager().getApplicationInfo("moe.shizuku.privileged.api",0);installed=true;}catch(Exception ignored){}
            SettingsSnapshot requested=settings();AutoScaleRules rules=AutoScaleRules.parse(requested.rulesJson);AutoScaleRules.Rule first=rules.first();
            boolean ack=connected && service.optString("revision").equals(requested.revision);
            boolean enabled=ack?service.optBoolean("enabled",false):requested.enabled;
            boolean active=connected && ack && granted && service.optBoolean("active",false);
            String status=Build.VERSION.SDK_INT<34?"需要 Android 14 或更高版本":!installed && !running?"请先安装并启动 Shizuku":!running?"请先启动 Shizuku":!granted?"请授权 Shizuku":!connected?"正在连接独立监测服务":service.optString("status","正在连接");
            String connectionError=connectionState.error();
            connectionError(connectionError,current);
            if(running && granted && !connected && !connectionError.isEmpty())status="独立监测服务连接失败";
            StateFeedback feedback=StateFeedback.select(connected,ack,service.optBoolean("runtimeReady",false),service.optBoolean("pendingRestore",true),
                enabled,status,service.optString("error",""),running && granted && !connected && !connectionError.isEmpty()?connectionError:lastError);
            return j.put("supported",Build.VERSION.SDK_INT>=34 && !(connected && service.optBoolean("capabilityChecked",false) && !service.optBoolean("runtimeReady",false))).put("shizukuInstalled",installed || running)
                .put("shizukuRunning",running).put("permissionGranted",granted).put("enabled",enabled).put("connected",connected)
                .put("rules",rules.json()).put("packageName",first==null?"":first.packageName).put("appLabel",first==null?"":first.appLabel)
                .put("scalePercent",first==null?100:first.scalePercent).put("status",feedback.status)
                .put("error",feedback.error)
                .put("pendingRestore",connected?service.optBoolean("pendingRestore",true):prefs.getBoolean("pendingRestore",false))
                .put("active",active).put("activePackageName",active?service.optString("activePackageName",""):"")
                .put("activeAppLabel",active?service.optString("activeAppLabel",""):"")
                .put("activeScalePercent",active?service.optInt("activeScalePercent",100):100).toString();
        }catch(Exception e){
            failure("state_failed",e);
            try {
                JSONObject failed=new JSONObject().put("supported",false).put("active",false).put("status","状态读取失败")
                    .put("error",AutoScaleUserService.message(e)).put("pendingRestore",true);
                try {
                    SettingsSnapshot requested=settings();AutoScaleRules rules=AutoScaleRules.parse(requested.rulesJson);AutoScaleRules.Rule first=rules.first();
                    failed.put("rules",rules.json()).put("packageName",first==null?"":first.packageName).put("appLabel",first==null?"":first.appLabel)
                        .put("scalePercent",first==null?100:first.scalePercent).put("enabled",requested.enabled);
                }catch(Exception unavailable){} // No invented [] when the persisted settings themselves cannot be read.
                return failed.toString();
            }catch(Exception unavailable){return "{\"supported\":false,\"active\":false,\"status\":\"状态读取失败\",\"error\":\"状态读取失败，请重试\"}";}
        }
    }
    public static String apps(Context c) {
        ensure(c);JSONArray out=new JSONArray();
        try {
            Intent intent=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> found=context.getPackageManager().queryIntentActivities(intent,0);
            Map<String,String> unique=new TreeMap<>();
            for(ResolveInfo r:found)if(r.activityInfo!=null && r.activityInfo.enabled && r.activityInfo.applicationInfo.enabled
                && !r.activityInfo.packageName.equals(context.getPackageName()))
                unique.put(r.activityInfo.packageName,r.loadLabel(context.getPackageManager()).toString());
            for(Map.Entry<String,String> e:unique.entrySet())out.put(new JSONObject().put("packageName",e.getKey()).put("label",e.getValue()));
        }catch(Exception e){failure("apps_failed",e);lastError=AutoScaleUserService.message(e);}return out.toString();
    }
    public static void requestPermission(Activity activity) {
        ensure(activity);
        event("permission_action","android_api="+Build.VERSION.SDK_INT);
        if(Build.VERSION.SDK_INT<34){lastError="需要 Android 14 或更高版本";return;}
        try{
            if(!Shizuku.pingBinder()){lastError="请先启动 Shizuku";return;}
            if(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED){
                worker.execute(()->{
                    try {
                        running=Shizuku.pingBinder();granted=running && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED;
                        ClientConnection current=connection;
                        if(!granted){refresh();return;}
                        if(current!=null && connectionState.ready(current.generation) && remote!=null && remote.isBinderAlive()){refresh();return;}
                        beginConnection(Shizuku.getVersion());
                    }catch(Throwable e){failure("permission_failed",e);lastError=AutoScaleUserService.message(e);}
                });
            }else {event("permission_request","request=6104");Shizuku.requestPermission(6104);}
        }
        catch(Exception e){failure("permission_failed",e);lastError=AutoScaleUserService.message(e);}
    }
    public static void bootRetry(Context c) {
        ensure(c);
        worker.execute(()->{
            try {
                running=Shizuku.pingBinder();
                granted=running && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED;
                ClientConnection current=connection;
                IBinder target=remote;
                if(!running || !granted)return;
                if(current!=null && target!=null && target.isBinderAlive() && connectionState.ready(current.generation))return;
                // Only a terminal connection failure is reset here. An in-flight
                // bind keeps its original generation and 35-second deadline.
                if(connectionState.error().isEmpty())return;
                event("boot_retry","attempt="+(current==null?0:current.generation));
                connectionState.reset();
                clearRemote();
                beginConnection(Shizuku.getVersion());
            }catch(Throwable e){failure("boot_retry_failed",e);lastError=AutoScaleUserService.message(e);}
        });
    }
    public static String configure(Context c,String pkg,String label,int percent,boolean enabled) {
        ensure(c);
        try {
            if(enabled && (pkg==null || pkg.isEmpty()))throw new IllegalArgumentException("请选择要缩放的应用");
            return configureRules(c,AutoScaleRules.single(pkg,label,percent).json().toString(),enabled);
        }catch(Exception e){failure("configure_failed",e);lastError=AutoScaleUserService.message(e);return state(c);}
    }
    public static String configureRules(Context c,String rulesJson,boolean enabled) {
        ensure(c);
        event("configure_request","enabled="+enabled);
        try {
            AutoScaleRules rules=AutoScaleRules.parse(rulesJson);rules.rejectOwner(context.getPackageName());
            boolean requestedEnabled=enabled && !rules.isEmpty();
            if(requestedEnabled) {
                if(Build.VERSION.SDK_INT<34)throw new IllegalStateException("需要 Android 14 或更高版本");
                for(AutoScaleRules.Rule rule:rules.values) {
                    ApplicationInfo app=context.getPackageManager().getApplicationInfo(rule.packageName,0);
                    if(!app.enabled || context.getPackageManager().getLaunchIntentForPackage(rule.packageName)==null)throw new IllegalArgumentException("目标应用不可启动："+rule.appLabel);
                }
                if(!Shizuku.pingBinder() || Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED)throw new IllegalStateException("请先启动并授权 Shizuku");
            }
            AutoScaleRules.Rule first=rules.first();
            synchronized(LOCK){prefs.edit().putString("rulesJson",rules.json().toString()).putString("packageName",first==null?"":first.packageName).putString("appLabel",first==null?"":first.appLabel)
                .putInt("scalePercent",first==null?100:first.scalePercent).putBoolean("enabled",requestedEnabled).putBoolean("pendingRestore",prefs.getBoolean("pendingRestore",false)||requestedEnabled)
                .putString("revision",UUID.randomUUID().toString()).apply();}
            event("configure_saved","revision="+shortRevision(prefs.getString("revision","")));
            lastError="";worker.execute(AutoScaleBridge::refresh);
        }catch(Exception e){failure("configure_failed",e);lastError=AutoScaleUserService.message(e);}return state(c);
    }
    public static String restore(Context c) {
        ensure(c);
        event("restore_request","reason=user");
        synchronized(LOCK){prefs.edit().putBoolean("enabled",false).putString("revision",UUID.randomUUID().toString()).apply();restoreRevision=prefs.getString("revision","");}
        worker.execute(()->{try{if(remote!=null){transact(AutoScaleUserService.RESTORE,null);event("restore_sent","revision="+shortRevision(restoreRevision));}}catch(Exception e){failure("restore_failed",e);lastError=AutoScaleUserService.message(e);}sent="";refresh();});
        return state(c);
    }
}
