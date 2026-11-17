package dev.deepal.toolbox.autoscale;

/** Single-writer transactional state machine; platform and durable storage are narrow boundaries. */
public final class TransactionEngine {
    public interface Port {
        void save(Record record) throws Exception;
        void apply(WmProto.Task task,int[] values,boolean restoring) throws Exception;
        WmProto.Task read(int taskId) throws Exception;
        String boot();
        void conflict(Record record,int[] actual) throws Exception;
    }
    public static final class Record {
        public int taskId,hash,user,display,baseDensity;
        public String boot,identity;
        public int[] original,written;
    }
    public Record pending;
    public boolean active;
    public String status="等待目标应用",error="";
    private final Port port;
    public TransactionEngine(Port p,Record r){port=p;pending=r;}
    private boolean same(WmProto.Task t,Record r) {
        return sameContainer(t,r) && t.display==r.display;
    }
    private boolean sameContainer(WmProto.Task t,Record r) {
        return t!=null && t.id==r.taskId && t.hash==r.hash && t.user==r.user
                && t.identity.equals(r.identity) && port.boot().equals(r.boot);
    }
    private void clear() throws Exception {port.save(null);pending=null;active=false;error="";}
    public boolean restore() throws Exception {
        active=false;
        if(pending==null)return true;
        WmProto.Task t=port.read(pending.taskId);
        if(t==null || t.id!=pending.taskId || t.hash!=pending.hash || !port.boot().equals(pending.boot)) {
            clear();status="原任务已结束，恢复记录已清理";return true;
        }
        if(!sameContainer(t,pending)) {
            status="任务身份无法确认";error="已保留待恢复记录，未修改当前任务";return false;
        }
        boolean moved=t.display!=pending.display;
        if(ScalePolicy.owns(t.raw,pending.original)){clear();status="已恢复";return true;}
        if(!ScalePolicy.owns(t.raw,pending.written)) {
            port.conflict(pending,t.raw);clear();
            status="检测到其他来源修改，已停止监测";error="已放弃该任务所有权，未覆盖其他来源配置；可重新启用";return false;
        }
        port.apply(t,pending.original,true);
        WmProto.Task after=port.read(pending.taskId);
        if(!sameContainer(after,pending) || !ScalePolicy.owns(after.raw,pending.original)) {
            status="恢复未确认";error="系统未确认原始任务覆盖配置";return false;
        }
        clear();status=moved?"窗口移屏，已恢复":"已恢复";return true;
    }
    public void apply(WmProto.Task task,int percent) throws Exception {
        if(pending!=null) {
            if(!restore())return;
            task=port.read(task.id);
            if(task==null)throw new IllegalStateException("Task disappeared");
        }
        if(percent==100){status="100% 跟随窗口基准";return;}
        int[] written=ScalePolicy.layout(task.density,percent,task.widthDp,task.heightDp,task.smallestDp);
        Record r=new Record();r.taskId=task.id;r.hash=task.hash;r.user=task.user;r.display=task.display;
        r.identity=task.identity;r.boot=port.boot();r.baseDensity=task.density;
        r.original=task.raw.clone();r.written=written;
        // Durable intent precedes Binder mutation, including interruption between these two lines.
        port.save(r);pending=r;
        WmProto.Task fresh=port.read(task.id);
        if(!same(fresh,r) || !ScalePolicy.owns(fresh.raw,r.original)) {
            status="任务变化，已取消写入";throw new IllegalStateException("Task changed before transaction");
        }
        port.apply(fresh,written,false);
        WmProto.Task after=port.read(task.id);
        if(!same(after,r) || !ScalePolicy.owns(after.raw,written)) {
            if(same(after,r)) {
                boolean known=true;
                for(int i=0;i<4;i++)if(after.raw[i]!=r.original[i] && after.raw[i]!=r.written[i])known=false;
                if(ScalePolicy.owns(after.raw,r.original))clear();
                else if(known) {
                    // Immediately observed partial acceptance by the system, before any later tick.
                    // Journal this exact observed result before attempting its rollback.
                    Record observed=new Record();observed.taskId=r.taskId;observed.hash=r.hash;observed.user=r.user;
                    observed.display=r.display;observed.baseDensity=r.baseDensity;observed.boot=r.boot;observed.identity=r.identity;
                    observed.original=r.original.clone();observed.written=after.raw.clone();
                    port.save(observed);pending=observed;
                }
            }
            status="系统不支持任务缩放";throw new IllegalStateException("Requested override verification failed");
        }
        active=true;status="正在缩放目标窗口";error="";
    }
}
