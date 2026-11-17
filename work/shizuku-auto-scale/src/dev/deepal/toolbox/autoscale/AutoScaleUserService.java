package dev.deepal.toolbox.autoscale;

import android.app.ActivityManager;
import android.content.Context;
import android.os.*;
import org.json.JSONObject;

/** Shizuku daemon UserService: Activity navigation does not own this service. */
public final class AutoScaleUserService extends Binder {
    static final String DESCRIPTOR="dev.deepal.toolbox.autoscale.UserService.v1";
    static final int STATE=1,CONFIGURE=2,RESTORE=3,DESTROY=16777115;
    final int ownerUid;
    final String ownerPackage;
    final Handler handler;
    AndroidTaskPort port;
    TransactionEngine engine;
    volatile String snapshot="{\"enabled\":false,\"active\":false,\"pendingRestore\":true,\"status\":\"正在检查恢复记录\"}";
    AutoScaleRules rules=AutoScaleRules.empty();
    String packageName="",label="",revision="",error="",status="正在连接",lastSignature="";
    String activePackageName="",activeAppLabel="";
    int percent=100,activeScalePercent=100,appliedWidth,appliedHeight;
    boolean enabled,ready,stopped,capabilityChecked,startupConflict;
    long missingSince;
    IBinder client,shizuku;
    final IBinder.DeathRecipient clientDeath,shizukuDeath;
    public AutoScaleUserService(Context context) {
        ownerUid=context.getApplicationInfo().uid;
        ownerPackage=context.getPackageName();
        HandlerThread worker=new HandlerThread("deepal-auto-scale");worker.start();handler=new Handler(worker.getLooper());
        clientDeath=()->handler.post(()->stop("工具箱进程结束，已请求恢复"));
        shizukuDeath=()->handler.post(()->stop("Shizuku 已停止，已请求恢复"));
        attachInterface(null,DESCRIPTOR);
        handler.post(()->{
            try {
                if(Build.VERSION.SDK_INT<34)throw new IllegalStateException("需要 Android 14 或更高版本");
                port=new AndroidTaskPort(context.getPackageName(),ownerUid);
                engine=new TransactionEngine(port,port.load());
                if(!engine.restore()){stopped=true;startupConflict=true;ready=true;status=engine.status;error=engine.error;}
                else {ready=true;status="已连接，等待启用";}
            }catch(Exception e){error=message(e);status="无法安全初始化任务缩放";}
            capabilityChecked=true;publish();handler.postDelayed(tick,1200);
        });
    }
    static String message(Throwable t) {
        while(t.getCause()!=null)t=t.getCause();String s=t.getMessage();
        return t.getClass().getSimpleName()+(s==null?"":": "+s);
    }
    void publish() {
        try {
            boolean active=enabled && engine!=null && engine.active;
            snapshot=new JSONObject().put("enabled",enabled).put("rules",rules.json()).put("packageName",packageName).put("appLabel",label)
                .put("scalePercent",percent).put("status",status).put("error",error).put("revision",revision)
                .put("active",active).put("activePackageName",active?activePackageName:"").put("activeAppLabel",active?activeAppLabel:"")
                .put("activeScalePercent",active?activeScalePercent:100).put("pendingRestore",engine==null || engine.pending!=null)
                .put("stopped",stopped).put("runtimeReady",ready).put("capabilityChecked",capabilityChecked).toString();
        }catch(Exception ignored){}
    }
    void clearActive(){activePackageName="";activeAppLabel="";activeScalePercent=100;lastSignature="";}
    boolean restoreOwned()throws Exception {
        try{return engine.restore();}finally{if(!engine.active)clearActive();}
    }
    void stop(String why) {
        enabled=false;stopped=true;
        try {
            if(engine!=null){boolean ok=restoreOwned();status=ok?why:engine.status;error=engine.error;}
            else status=why;
        }catch(Exception e){status="恢复待重试";error=message(e);}
        publish();
    }
    void configure(String json,IBinder clientBinder,IBinder shizukuBinder) {
        try {
            JSONObject j=new JSONObject(json);
            String rev=j.getString("revision");
            AutoScaleRules next=j.has("rules")?AutoScaleRules.parse(j.getJSONArray("rules").toString())
                :AutoScaleRules.single(j.getString("packageName"),j.optString("appLabel",j.getString("packageName")),j.getInt("scalePercent"));
            next.rejectOwner(ownerPackage);
            boolean requestedEnabled=j.getBoolean("enabled") && !next.isEmpty();
            if(clientBinder!=client){if(client!=null)client.unlinkToDeath(clientDeath,0);client=clientBinder;if(client!=null)client.linkToDeath(clientDeath,0);}
            if(shizukuBinder!=shizuku){if(shizuku!=null)shizuku.unlinkToDeath(shizukuDeath,0);shizuku=shizukuBinder;if(shizuku!=null)shizuku.linkToDeath(shizukuDeath,0);}
            if(rev.equals(revision))return;
            revision=rev;
            enabled=false;
            // A persisted enabled preference cannot automatically resume over a newly discovered conflict.
            if(startupConflict){startupConflict=false;publish();return;}
            if(engine==null)throw new IllegalStateException("安全初始化未完成，请重新连接 Shizuku");
            if(!restoreOwned()){stopped=true;status=engine.status;error=engine.error;revision=rev;publish();return;}
            rules=next;AutoScaleRules.Rule first=rules.first();
            packageName=first==null?"":first.packageName;label=first==null?"":first.appLabel;percent=first==null?100:first.scalePercent;revision=rev;
            enabled=requestedEnabled;stopped=false;ready=true;error="";
            if(enabled && (client==null || shizuku==null))throw new IllegalStateException("连接身份不可用");
            missingSince=0;status=enabled?"等待列表应用进入前台":"已关闭并恢复";
        }catch(Exception e){enabled=false;stopped=true;clearActive();error=message(e);status="无法启用自动缩放";}
        publish();
        // A saved configuration must not wait behind an already scheduled 1200ms disabled tick.
        if(enabled){handler.removeCallbacks(tick);handler.post(tick);}
    }
    final Runnable tick=new Runnable(){public void run(){
        boolean retryLater=false;
        try {
            if(engine!=null && !enabled && engine.pending!=null) {
                if(restoreOwned()){status="已补恢复";error="";ready=true;}
                else{status=engine.status;error=engine.error;stopped=true;}
            }
            if(enabled)monitor();
        }catch(RetryableTaskException e){
            // Closing/switching the target removes its task token before the restore read.
            // This is a normal transition, not a reason to persist enabled=false and make
            // the user switch the whole feature back on.
            if(engine!=null)engine.active=false;
            clearActive();appliedWidth=0;appliedHeight=0;
            status="目标应用切换中，已保留恢复记录";error="";retryLater=true;
        }catch(Exception e){enabled=false;stopped=true;if(engine!=null)engine.active=false;clearActive();status=engine!=null && engine.pending!=null?"监测中断，恢复待重试":"无法安全应用缩放";error=message(e);}
        publish();handler.removeCallbacks(this);handler.postDelayed(this,retryLater?1200:(enabled?250:1200));
    }};
    void monitor()throws Exception {
        long now=SystemClock.elapsedRealtime();
        if(port.locked()){if(!restoreOwned()){enabled=false;stopped=true;}status=engine.error.isEmpty()?"锁屏，已恢复":engine.status;error=engine.error;return;}
        ActivityManager.RunningTaskInfo front=port.front();String top=AndroidTaskPort.top(front);
        if(front==null || top.isEmpty()) {
            if(missingSince==0)missingSince=now;
            if(now-missingSince<1800)return; // density-induced Activity rebuild can briefly hide the top activity
        }else missingSince=0;
        AutoScaleRules.Rule rule=rules.find(top);
        if(rule==null) {
            if(!restoreOwned()){enabled=false;stopped=true;}
            status=engine.error.isEmpty()?"列表应用已离开前台，已恢复":engine.status;error=engine.error;return;
        }
        if(engine.pending!=null && (engine.pending.taskId!=front.taskId || !activePackageName.equals(rule.packageName) || activeScalePercent!=rule.scalePercent)) {
            if(!restoreOwned()){enabled=false;stopped=true;status=engine.status;error=engine.error;return;}
        }
        port.targetPackage=rule.packageName;
        if(rule.scalePercent==100){status=rule.appLabel+"：100% 跟随窗口基准";return;}
        String signature=port.signature(front);
        if(engine.pending!=null && engine.active && signature.equals(lastSignature) && port.knownToken(front)
            && AndroidTaskPort.integer(front,"userId")==engine.pending.user && AndroidTaskPort.integer(front,"displayId")==engine.pending.display)
            return; // unchanged TaskInfo configuration: no full dump, and no mutation
        WmProto.Task current=port.read(front.taskId);
        if(current==null)return;
        if(engine.pending!=null) {
            TransactionEngine.Record r=engine.pending;
            if(current.display!=r.display) {
                enabled=false;stopped=true;restoreOwned();status=engine.status;error=engine.error;return;
            }
            if(current.hash!=r.hash || current.user!=r.user || current.display!=r.display || !current.identity.equals(r.identity)
                || !ScalePolicy.owns(current.raw,r.written)) {
                stop("任务所有权已变化，已停止监测");return;
            }
            if(Math.abs(current.widthPx-appliedWidth)<2 && Math.abs(current.heightPx-appliedHeight)<2) {
                status=engine.status;lastSignature=signature;return;
            }
            // Restore before deriving a new baseline after rotation/split resizing.
        }
        // Focus can precede the first usable layout. Retry the next sample without a fixed delay;
        // malformed proto, identity conflicts and recovery errors still follow their fail-closed paths.
        if(current.density<=0 || current.widthDp<=0 || current.heightDp<=0 || current.smallestDp<=0
            || current.widthPx<=0 || current.heightPx<=0) {
            status="等待应用窗口布局就绪";return;
        }
        // Recheck focus/lock after the bounded dump and immediately before the transaction.
        ActivityManager.RunningTaskInfo latest=port.front();
        if(port.locked() || latest==null || latest.taskId!=front.taskId || !AndroidTaskPort.top(latest).equals(rule.packageName)) {
            if(!restoreOwned()){enabled=false;stopped=true;}
            status=engine.status;error=engine.error;return;
        }
        engine.apply(current,rule.scalePercent);appliedWidth=current.widthPx;appliedHeight=current.heightPx;
        if(engine.active){activePackageName=rule.packageName;activeAppLabel=rule.appLabel;activeScalePercent=rule.scalePercent;}else clearActive();
        lastSignature=""; // next sample captures the actual resulting merged configuration
        status=engine.status;error=engine.error;
        if(!engine.active && !engine.error.isEmpty()){enabled=false;stopped=true;}
    }
    @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags)throws RemoteException {
        if(code==INTERFACE_TRANSACTION){reply.writeString(DESCRIPTOR);return true;}
        if(!ScalePolicy.authorized(code,Binder.getCallingUid(),ownerUid,android.os.Process.myUid()))throw new SecurityException("Only owning application may control scaling");
        data.enforceInterface(DESCRIPTOR);
        if(code==STATE){reply.writeNoException();reply.writeString(snapshot);return true;}
        if(code==CONFIGURE){String j=data.readString();IBinder c=data.readStrongBinder(),s=data.readStrongBinder();handler.post(()->configure(j,c,s));reply.writeNoException();return true;}
        if(code==RESTORE){handler.post(()->stop("已关闭并请求恢复"));reply.writeNoException();return true;}
        if(code==DESTROY){handler.post(()->{stop("服务已关闭");System.exit(0);});if(reply!=null)reply.writeNoException();return true;}
        return super.onTransact(code,data,reply,flags);
    }
}
