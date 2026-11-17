package dev.deepal.toolbox.autoscale;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.os.IBinder;
import android.system.Os;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

/** Shell-only Android 14 adapter. No display-level configuration API is used. */
final class AndroidTaskPort implements TransactionEngine.Port {
    final File directory;
    final File journal;
    final String bootId;
    final Object atm,wm;
    final Class<?> atmInterface,wmInterface,tokenClass,transactionClass;
    final ExecutorService dumpReader=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"autoscale-dump");t.setDaemon(true);return t;});
    final Map<Integer,Object> tokens=new HashMap<>();
    String targetPackage="";
    AndroidTaskPort(String owner,int uid)throws Exception {
        directory=new File("/data/local/tmp/deepal-autoscale-"+uid);
        if(!directory.exists() && !directory.mkdir())throw new IOException("Cannot create journal directory");
        android.system.StructStat stat=Os.lstat(directory.getPath());
        if(!android.system.OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid!=android.os.Process.myUid())throw new IOException("Unsafe journal directory");
        Os.chmod(directory.getPath(),0700);
        journal=new File(directory,"journal.json");
        bootId=new String(Files.readAllBytes(new File("/proc/sys/kernel/random/boot_id").toPath()),StandardCharsets.US_ASCII).trim();
        if(bootId.length()<16)throw new IOException("Boot identity unavailable");
        atm=Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        wm=Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null);
        atmInterface=Class.forName("android.app.IActivityTaskManager");wmInterface=Class.forName("android.view.IWindowManager");
        tokenClass=Class.forName("android.window.WindowContainerToken");
        transactionClass=Class.forName("android.window.WindowContainerTransaction");
        // Probe the complete write path's methods before allowing any mutation.
        transactionClass.getMethod("setDensityDpi",tokenClass,int.class);
        transactionClass.getMethod("setScreenSizeDp",tokenClass,int.class,int.class);
        transactionClass.getMethod("setSmallestScreenWidthDp",tokenClass,int.class);
        Class.forName("android.window.WindowOrganizer").getMethod("applyTransaction",transactionClass);
    }
    List<ActivityManager.RunningTaskInfo> tasks()throws Exception {return tasks(256);}
    @SuppressWarnings("unchecked") List<ActivityManager.RunningTaskInfo> tasks(int limit)throws Exception {
        return (List<ActivityManager.RunningTaskInfo>)atmInterface.getMethod("getTasks",int.class,boolean.class,boolean.class,int.class).invoke(atm,limit,false,false,-1);
    }
    boolean locked()throws Exception {return (Boolean)wmInterface.getMethod("isKeyguardLocked").invoke(wm);}
    ActivityManager.RunningTaskInfo front()throws Exception {
        List<ActivityManager.RunningTaskInfo> list=tasks(1);
        if(list.isEmpty())return null;
        // getTasks is in z/focus order; never select a merely visible nonfocused split task.
        ActivityManager.RunningTaskInfo t=list.get(0);
        if(t.getClass().getField("isSleeping").getBoolean(t))return null;
        try{if(!t.getClass().getField("isFocused").getBoolean(t))return null;}catch(NoSuchFieldException e){throw new IOException("Focused task flag unavailable");}
        return t;
    }
    static int integer(Object o,String field)throws Exception{return o.getClass().getField(field).getInt(o);}
    static String top(ActivityManager.RunningTaskInfo t){return t==null || t.topActivity==null?"":t.topActivity.getPackageName();}
    String signature(ActivityManager.RunningTaskInfo t)throws Exception {
        Object config=t.getClass().getField("configuration").get(t);
        android.content.res.Configuration c=(android.content.res.Configuration)config;
        Object wc=config.getClass().getField("windowConfiguration").get(config);
        Object appBounds=wc.getClass().getMethod("getAppBounds").invoke(wc);
        Object bounds=wc.getClass().getMethod("getBounds").invoke(wc);
        return c.densityDpi+":"+c.screenWidthDp+":"+c.screenHeightDp+":"+c.smallestScreenWidthDp+":"+appBounds+":"+bounds;
    }
    boolean knownToken(ActivityManager.RunningTaskInfo t)throws Exception {
        Object token=t.getClass().getField("token").get(t);
        return token!=null && token.equals(tokens.get(t.taskId));
    }
    byte[] dump()throws Exception {
        Process p=new ProcessBuilder("/system/bin/dumpsys","window","--proto").redirectErrorStream(true).start();
        Future<byte[]> f=dumpReader.submit(()->{
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n;
            try(InputStream in=p.getInputStream()){while((n=in.read(buffer))!=-1){if(out.size()+n>16*1024*1024)throw new IOException("WM dump too large");out.write(buffer,0,n);}}
            return out.toByteArray();
        });
        try {
            byte[] bytes=f.get(4,TimeUnit.SECONDS);
            if(!p.waitFor(500,TimeUnit.MILLISECONDS) || p.exitValue()!=0)throw new IOException("WM dump failed");
            return bytes;
        }finally{p.destroy();f.cancel(true);}
    }
    public WmProto.Task read(int id)throws Exception {
        List<ActivityManager.RunningTaskInfo> list=tasks();
        Map<Integer,WmProto.Task> all=WmProto.read(dump());
        WmProto.Task task=all.get(id);if(task==null)return null;
        for(ActivityManager.RunningTaskInfo t:list)if(t.taskId==id){
            if(integer(t,"userId")!=task.user || integer(t,"displayId")!=task.display)throw new IOException("Task snapshot changed");
            Object token=t.getClass().getField("token").get(t);
            if(token==null)throw new IOException("No task window token");
            tokens.put(id,token);return task;
        }
        throw new RetryableTaskException("Task token temporarily unavailable; retry after task transition");
    }
    public void apply(WmProto.Task task,int[] values,boolean restoring)throws Exception {
        if(!restoring){
            ActivityManager.RunningTaskInfo front=front();
            if(locked() || front==null || front.taskId!=task.id || !top(front).equals(targetPackage)
                || integer(front,"userId")!=task.user || integer(front,"displayId")!=task.display || !knownToken(front))
                throw new RetryableTaskException("Target left foreground before transaction");
        }
        Object token=tokens.get(task.id);if(token==null)throw new IOException("Missing validated token");
        Object wct=transactionClass.getConstructor().newInstance();
        transactionClass.getMethod("setDensityDpi",tokenClass,int.class).invoke(wct,token,values[0]);
        transactionClass.getMethod("setScreenSizeDp",tokenClass,int.class,int.class).invoke(wct,token,values[1],values[2]);
        transactionClass.getMethod("setSmallestScreenWidthDp",tokenClass,int.class).invoke(wct,token,values[3]);
        Class<?> organizerClass=Class.forName("android.window.WindowOrganizer");
        organizerClass.getMethod("applyTransaction",transactionClass).invoke(organizerClass.getConstructor().newInstance(),wct);
    }
    public String boot(){return bootId;}
    static JSONArray arr(int[] a){JSONArray j=new JSONArray();for(int x:a)j.put(x);return j;}
    static int[] arr(JSONArray j)throws Exception {
        if(j.length()!=4)throw new IOException("Invalid journal values");int[] a=new int[4];
        for(int i=0;i<4;i++){a[i]=j.getInt(i);if(a[i]<0 || a[i]>65535)throw new IOException("Invalid journal number");}return a;
    }
    static JSONObject json(TransactionEngine.Record r)throws Exception {
        return new JSONObject().put("version",1).put("taskId",r.taskId).put("hash",r.hash).put("user",r.user).put("display",r.display)
            .put("baseDensity",r.baseDensity).put("boot",r.boot).put("identity",r.identity).put("original",arr(r.original)).put("written",arr(r.written));
    }
    TransactionEngine.Record load()throws Exception {
        File legacyBackup=new File(journal.getPath()+".bak");
        if(legacyBackup.exists()){Os.rename(legacyBackup.getPath(),journal.getPath());syncDirectory(directory);}
        if(!journal.exists())return null;
        if(journal.length()>8192)throw new IOException("Journal too large");
        byte[] bytes=Files.readAllBytes(journal.toPath());if(bytes.length>8192)throw new IOException("Journal too large");
        JSONObject j=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        if(j.getInt("version")!=1)throw new IOException("Unknown journal version");
        if(j.optBoolean("cleared",false))return null;
        TransactionEngine.Record r=new TransactionEngine.Record();r.taskId=j.getInt("taskId");r.hash=j.getInt("hash");
        r.user=j.getInt("user");r.display=j.getInt("display");r.baseDensity=j.getInt("baseDensity");
        r.boot=j.getString("boot");r.identity=j.getString("identity");r.original=arr(j.getJSONArray("original"));r.written=arr(j.getJSONArray("written"));
        if(r.taskId<=0 || r.hash==0 || r.user<0 || r.display<0 || r.baseDensity<72 || r.baseDensity>2560)throw new IOException("Invalid journal identity");
        return r;
    }
    static void syncDirectory(File directory)throws Exception {
        java.io.FileDescriptor parent=Os.open(directory.getPath(),android.system.OsConstants.O_RDONLY,0);
        try{Os.fsync(parent);}finally{Os.close(parent);}
    }
    static void atomic(File target,JSONObject json)throws Exception {
        DurableFile.write(target,json.toString().getBytes(StandardCharsets.UTF_8),new DurableFile.Commit(){
            public void privateFile(File file)throws Exception{Os.chmod(file.getPath(),0600);}
            public void rename(File from,File to)throws Exception{Os.rename(from.getPath(),to.getPath());}
            public void syncDirectory(File directory)throws Exception{AndroidTaskPort.syncDirectory(directory);}
        });
    }
    public void save(TransactionEngine.Record r)throws Exception {
        // A synced tombstone is safer than unlink: power loss cannot resurrect an old .bak journal.
        atomic(journal,r==null?new JSONObject().put("version",1).put("cleared",true):json(r));
    }
    public void conflict(TransactionEngine.Record r,int[] actual)throws Exception {
        atomic(new File(directory,"last-conflict.json"),json(r).put("actual",arr(actual)).put("reason","external override changed; ownership abandoned"));
    }
}
