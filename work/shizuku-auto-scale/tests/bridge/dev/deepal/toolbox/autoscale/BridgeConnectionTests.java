package dev.deepal.toolbox.autoscale;

import android.app.Activity;
import android.content.*;
import android.os.*;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics;
import java.util.concurrent.*;

/** Tests the actual production bridge with only the external Android/Shizuku boundary replaced. */
public final class BridgeConnectionTests {
    static final Activity activity=new Activity();
    static int assertions;
    static void check(boolean result,String message){if(!result)throw new AssertionError(message);assertions++;}
    static void drain()throws Exception{AutoScaleBridge.worker.submit(()->{}).get(2,TimeUnit.SECONDS);AutoScaleBridge.worker.submit(()->{}).get(2,TimeUnit.SECONDS);}
    static void refresh()throws Exception{AutoScaleBridge.worker.submit(AutoScaleBridge::refresh).get(2,TimeUnit.SECONDS);}
    static JSONObject state(){return new JSONObject(AutoScaleBridge.state(activity));}
    static void connect(ServiceConnection connection,Service service)throws Exception{connection.onServiceConnected(null,service);drain();}
    static final class Service extends Binder {
        int restores;
        String snapshot="{\"revision\":\"initial\",\"runtimeReady\":true,\"capabilityChecked\":true,\"status\":\"ready\",\"enabled\":false,\"active\":false,\"pendingRestore\":false}";
        public boolean transact(int code,Parcel in,Parcel out,int flags){if(code==1)out.writeString(snapshot);if(code==3)restores++;return true;}
    }
    public static void main(String[] args)throws Exception {
        // Initialize the exact production context/prefs without starting its real-time polling timer.
        AutoScaleBridge.context=activity;AutoScaleBridge.prefs=activity.getSharedPreferences("qa",0);
        AutoScaleBridge.serviceArgs=new Shizuku.UserServiceArgs(new ComponentName(activity,AutoScaleUserService.class));
        switch(args[0]){
            case "timeout":timeout();break;
            case "blocked-worker":blockedWorker();break;
            case "retry":retry();break;
            case "boot-retry":bootRetry();break;
            case "stale-callback":staleCallback();break;
            case "link-failure":linkFailure();break;
            case "old-server":oldServer();break;
            case "permission-cache":permissionCache();break;
            case "diagnostic-timeout":diagnosticTimeout();break;
            case "diagnostic-link":diagnosticLink();break;
            case "diagnostic-ack":diagnosticAck();break;
            case "diagnostic-permission":diagnosticPermission();break;
            default:throw new IllegalArgumentException(args[0]);
        }
        System.out.println("PASS "+args[0]+": "+assertions+" production bridge assertions");
    }
    static void timeout()throws Exception {
        refresh();check(Shizuku.binds==1,"Initial refresh must bind once");
        SystemClock.now=35000;
        check(state().optString("error").contains("35 秒"),"UI state must report no-callback timeout at 35 seconds");
        for(int n=0;n<4;n++){SystemClock.now+=20000;refresh();}
        check(Shizuku.binds==1,"Timed out client must stop automatic repeated binds");
        check(state().optString("status").contains("失败"),"Timeout must leave waiting status");
        check(!state().optBoolean("active",true),"Timed out service cannot be active");
        Service late=new Service();connect(Shizuku.lastConnection,late);
        check(late.links==0 && !state().optBoolean("connected",true),"Late callback must be ignored after timeout");
    }
    static void blockedWorker()throws Exception {
        Shizuku.releaseBind=new CountDownLatch(1);
        Future<?> pending=AutoScaleBridge.worker.submit(AutoScaleBridge::refresh);
        check(Shizuku.bindEntered.await(2,TimeUnit.SECONDS),"Bind must reach controlled external boundary");
        SystemClock.now=35000;
        long before=System.nanoTime();JSONObject result=state();
        check(result.optString("error").contains("35 秒"),"UI deadline must work while single worker is blocked");
        check(System.nanoTime()-before<TimeUnit.SECONDS.toNanos(1),"UI deadline must not wait for worker");
        Shizuku.releaseBind.countDown();pending.get(2,TimeUnit.SECONDS);
    }
    static void retry()throws Exception {
        refresh();SystemClock.now=35000;state();ServiceConnection old=Shizuku.lastConnection;
        AutoScaleBridge.requestPermission(activity);drain();
        check(Shizuku.unbinds==1 && !Shizuku.removedService,"Retry must detach callback with remove=false");
        check(Shizuku.binds==2 && Shizuku.lastConnection!=old,"Retry must create a new callback instance");
        check(Shizuku.permissionRequests==0,"Authorized retry must not reopen permission request");
        connect(Shizuku.lastConnection,new Service());
        check(state().optBoolean("connected",false) && state().optString("error").isEmpty(),"Explicit retry must connect existing daemon and clear timeout");
    }
    static void bootRetry()throws Exception {
        refresh();check(Shizuku.binds==1,"Initial boot wait binds once");
        AutoScaleBridge.bootRetry(activity);drain();
        check(Shizuku.binds==1,"Boot retry must not replace an in-flight attempt");
        SystemClock.now=35000;state();
        AutoScaleBridge.bootRetry(activity);drain();
        check(Shizuku.binds==2,"Boot retry must start one fresh attempt after a terminal failure");
        Service recovered=new Service();connect(Shizuku.lastConnection,recovered);
        check(state().optBoolean("connected",false),"Boot retry must reconnect the existing daemon");
        AutoScaleBridge.bootRetry(activity);drain();
        check(Shizuku.binds==2,"Boot retry must leave an established connection untouched");
        check(Shizuku.permissionRequests==0,"Boot retry must never request Shizuku permission");
    }
    static void staleCallback()throws Exception {
        refresh();ServiceConnection old=Shizuku.lastConnection;Service first=new Service();connect(old,first);
        first.die();drain();refresh();ServiceConnection current=Shizuku.lastConnection;
        check(current!=old && Shizuku.unbinds==1,"Binder death must start a fresh generation safely");
        Service second=new Service();connect(current,second);
        first.die();old.onServiceDisconnected(null);Service late=new Service();connect(old,late);
        check(state().optBoolean("connected",false),"Old death/disconnect must not clear replacement Binder");
        check(AutoScaleBridge.remote==second && late.links==0,"Old connected callback must not replace current remote");
    }
    static void linkFailure()throws Exception {
        refresh();Service failed=new Service();failed.failLink=true;connect(Shizuku.lastConnection,failed);
        check(state().optString("error").contains("linkToDeath"),"Death registration failure must remain visible");
        refresh();check(Shizuku.binds==1,"Link failure must not be hidden by periodic rebind");
        AutoScaleBridge.requestPermission(activity);drain();connect(Shizuku.lastConnection,new Service());
        check(state().optBoolean("connected",false),"Explicit retry must recover link failure");
    }
    static void oldServer()throws Exception {
        Shizuku.version=12;refresh();refresh();
        check(Shizuku.binds==0,"Old server must never attempt Context service construction");
        check(state().optString("error").contains("v13"),"Old server must explain update requirement");
        Shizuku.version=13;AutoScaleBridge.requestPermission(activity);drain();connect(Shizuku.lastConnection,new Service());
        check(state().optBoolean("connected",false),"Version update plus retry must recover");
    }
    static void permissionCache()throws Exception {
        AutoScaleBridge.prefs.edit().putBoolean("enabled",true).apply();
        refresh();Service active=new Service();active.snapshot="{\"revision\":\"initial\",\"runtimeReady\":true,\"enabled\":true,\"active\":true,\"pendingRestore\":true}";
        connect(Shizuku.lastConnection,active);check(state().optBoolean("active",false),"Fixture must start with actual acknowledged active cache");
        Shizuku.granted=false;refresh();
        check(active.restores==1 && !state().optBoolean("active",true),"Permission loss must request restore and stop reporting active");
        check(state().optBoolean("pendingRestore",false),"Connection reset must retain persisted recovery warning");
        Shizuku.granted=true;refresh();
        check(!state().optBoolean("active",true),"New attempt must never reuse old active snapshot");
        connect(Shizuku.lastConnection,new Service());
        check(state().optBoolean("connected",false) && !state().optBoolean("active",true),"Replacement Binder needs its own state acknowledgement");
    }
    static void diagnosticTimeout()throws Exception {
        refresh();SystemClock.now=35000;state();
        check(ToolboxDiagnostics.count("autoscale","bind_request")==1,"a real bind request is recorded");
        check(ToolboxDiagnostics.count("autoscale","bind_timeout")==1,"a real no-callback timeout is recorded");
        for(int n=0;n<5;n++){state();refresh();}
        check(ToolboxDiagnostics.count("autoscale","bind_timeout")==1,"polling must not repeat the same timeout record");
        AutoScaleBridge.requestPermission(activity);drain();connect(Shizuku.lastConnection,new Service());
        check(ToolboxDiagnostics.count("autoscale","bind_connected")==1,"successful retry records the real Binder boundary");
        check(!ToolboxDiagnostics.contains("qa.connection"),"connection logs omit unrelated app identity");
    }
    static void diagnosticLink()throws Exception {
        refresh();Service failed=new Service();failed.failLink=true;connect(Shizuku.lastConnection,failed);
        check(ToolboxDiagnostics.count("autoscale","bind_callback")==1,"callback arrival is recorded before link registration");
        check(ToolboxDiagnostics.count("autoscale","bind_failed")==1,"real linkToDeath failure is recorded");
        check(ToolboxDiagnostics.count("autoscale","bind_connected")==0,"failed link cannot produce a connection success event");
    }
    static void diagnosticAck()throws Exception {
        refresh();Service service=new Service();connect(Shizuku.lastConnection,service);
        AutoScaleBridge.configure(activity,"","",100,false);drain();
        String revision=AutoScaleBridge.prefs.getString("revision","");
        service.snapshot=new JSONObject().put("revision",revision).put("runtimeReady",true).put("enabled",false).put("pendingRestore",false).toString();refresh();
        check(ToolboxDiagnostics.count("autoscale","configure_request")==1,"configuration request is recorded");
        check(ToolboxDiagnostics.count("autoscale","configure_confirmed")>=1,"actual matching revision is recorded");
        int confirms=ToolboxDiagnostics.count("autoscale","configure_confirmed");refresh();refresh();
        check(ToolboxDiagnostics.count("autoscale","configure_confirmed")==confirms,"an unchanged revision must not log every poll");
        AutoScaleBridge.restore(activity);drain();revision=AutoScaleBridge.prefs.getString("revision","");
        service.snapshot=new JSONObject().put("revision",revision).put("enabled",false).put("pendingRestore",false).toString();refresh();
        check(ToolboxDiagnostics.count("autoscale","restore_request")==1 && ToolboxDiagnostics.count("autoscale","restore_confirmed")==1,"restore logs request and actual acknowledgment");
    }
    static void diagnosticPermission()throws Exception {
        AutoScaleBridge.context=null;AutoScaleBridge.ensure(activity);drain();
        check(ToolboxDiagnostics.entries.contains("diagnostics:init"),"real ensure initializes the external diagnostic boundary");
        Shizuku.granted=false;AutoScaleBridge.requestPermission(activity);
        check(ToolboxDiagnostics.count("autoscale","permission_request")==1,"the actual authorization action is recorded");
        Shizuku.permissionListener.result(6104,-1);drain();
        check(ToolboxDiagnostics.count("autoscale","permission_result")==1,"the official permission callback is recorded");
        Shizuku.receivedListener.call();drain();
        check(ToolboxDiagnostics.count("autoscale","shizuku_binder_received")==1,"the actual received-listener boundary is recorded");
        Shizuku.deadListener.call();drain();
        check(ToolboxDiagnostics.count("autoscale","shizuku_binder_died")==1,"the actual death-listener boundary is recorded");
    }
}
