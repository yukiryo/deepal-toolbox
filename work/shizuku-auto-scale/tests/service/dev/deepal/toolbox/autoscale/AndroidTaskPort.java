package dev.deepal.toolbox.autoscale;
import android.app.ActivityManager;
import java.util.*;
import java.io.IOException;
/** Replaces only privileged Android I/O; service monitoring and transaction engine are production. */
final class AndroidTaskPort implements TransactionEngine.Port {
    static AndroidTaskPort latest;
    final Map<Integer,WmProto.Task> tasks=new HashMap<>();
    final List<String> writes=new ArrayList<>();
    ActivityManager.RunningTaskInfo foreground;String targetPackage="";boolean keyguard,failRestore,ignoreRestore,failRead,failReadRetryable;
    int reads,fronts;Runnable duringRead;
    TransactionEngine.Record saved;
    AndroidTaskPort(String owner,int uid){latest=this;}
    boolean locked(){return keyguard;}
    ActivityManager.RunningTaskInfo front(){fronts++;return foreground;}
    static String top(ActivityManager.RunningTaskInfo t){return t==null || t.topActivity==null?"":t.topActivity.getPackageName();}
    static int integer(Object t,String key)throws Exception{return t.getClass().getField(key).getInt(t);}
    String signature(ActivityManager.RunningTaskInfo t){WmProto.Task v=tasks.get(t.taskId);return Arrays.toString(v.raw)+":"+v.widthPx+":"+v.heightPx;}
    boolean knownToken(ActivityManager.RunningTaskInfo t){return tasks.containsKey(t.taskId);}
    public WmProto.Task read(int id)throws Exception {reads++;if(failRead)throw new IOException("injected read failure");if(failReadRetryable)throw new RetryableTaskException("injected task transition");if(duringRead!=null){Runnable r=duringRead;duringRead=null;r.run();}return tasks.get(id);}
    public void apply(WmProto.Task t,int[] v,boolean restoring)throws Exception{
        if(saved==null)throw new AssertionError("Mutation before durable intent");
        if(restoring && failRestore)throw new IOException("injected restore failure");
        if(!restoring && (keyguard || foreground==null || foreground.taskId!=t.id || !top(foreground).equals(targetPackage)))throw new IOException("Target left foreground before transaction");
        writes.add((restoring?"restore:":"apply:")+t.id+":"+v[0]);if(!restoring || !ignoreRestore)t.raw=v.clone();
    }
    public void save(TransactionEngine.Record r){saved=r;}
    public String boot(){return "boot-1";}
    public void conflict(TransactionEngine.Record r,int[] actual){}
    TransactionEngine.Record load(){return null;}
}
