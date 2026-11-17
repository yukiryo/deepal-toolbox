package dev.deepal.toolbox.installer;

import java.io.*;
import java.util.UUID;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

/** One explicit install, with independent operation and cleanup deadlines. No Android API lives here. */
final class DirectInstallEngine {
    interface Source extends Closeable {long size();InputStream open()throws Exception;}
    interface Callback {void result(int sessionId,int status,String message);}
    interface Events {void event(String operationId,String stage,String detail);}
    interface Session extends Closeable {OutputStream openWrite(long size)throws Exception;void fsync(OutputStream stream)throws Exception;void commit(Callback callback)throws Exception;}
    interface Port {int createSession(long size,int user)throws Exception;Session openSession(int id)throws Exception;void abandonSession(int id)throws Exception;}
    static final class Snapshot {
        String id="",phase="idle",status="准备安装到本机",error="",output="";
        boolean accepted,busy,cleanupComplete=true,commitStarted;Integer exitCode;
    }
    private static final class Operation {
        final String id=UUID.randomUUID().toString();
        final long size,deadline;final int user;
        Source source;InputStream input;OutputStream output;Session session;
        int sessionId=-1;Integer exitCode;
        boolean busy=true,cleaning,workDone,createStarted,commitStarted,systemSettled,finalCallback;
        boolean awaitingUserAction,pendingActionRejected;
        boolean cleanupScheduled,abandonAttempted,abandonSucceeded,sessionCloseClaimed,closeFailed,cleanupComplete;
        long cleanupDeadline;
        String phase="installing",status="正在创建系统安装会话",error="",log="";
        String resultPhase="failed",resultStatus="安装未完成";
        Operation(Source source,int user,long now){this.source=source;this.size=source.size();this.user=user;this.deadline=now+120000;}
    }
    private static final class Stopped extends Exception {}
    private final Port port;private final LongSupplier clock;
    private final ThreadPoolExecutor worker=executor("deepal-direct-install"),cleaner=executor("deepal-direct-cleanup");
    private final Events events;private final ThreadPoolExecutor eventWorker;
    private final Set<Operation> unresolvedSessions=new LinkedHashSet<>(),cleanupBacklog=new LinkedHashSet<>();
    private Operation current;private int workCount,cleanupCount;
    DirectInstallEngine(Port port,LongSupplier clock){this(port,clock,null);}
    DirectInstallEngine(Port port,LongSupplier clock,Events events){
        this.port=port;this.clock=clock;this.events=events;
        eventWorker=events==null?null:new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<Runnable>(24),r->{Thread t=new Thread(r,"deepal-direct-events");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    }
    void note(String stage,String detail){emit(null,stage,detail);}
    private void emit(Operation op,String stage,String detail){
        if(eventWorker==null)return;String id=op==null?"":op.id;
        // Never run disk-writing or a caller-supplied logger under the engine/clock locks.
        try{eventWorker.execute(()->{try{events.event(id,stage,detail);}catch(Throwable ignored){}});}catch(RejectedExecutionException full){/* diagnostic events may be dropped; installation may not block */}
    }
    private static ThreadPoolExecutor executor(String name){
        return new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<Runnable>(1),r->{Thread t=new Thread(r,name);t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    }
    Snapshot begin(Source source,int user){
        Snapshot response;boolean accepted=false;
        synchronized(this){
            if(source==null || source.size()<=0 || user<0)response=snapshot(false,"安装文件或本机用户无效。");
            else if(current!=null && current.busy)response=snapshot(false,"已有安装正在进行，请等待完成或取消。");
            else if(!canStart())response=snapshot(false,"上次安装会话尚未确认清理或系统调用仍未退出，请先检查系统安装状态。");
            else {
                Operation op=new Operation(source,user,clock.getAsLong());current=op;workCount++;
                emit(op,"request","user="+user+" bytes="+op.size);
                try{worker.execute(()->run(op));accepted=true;response=snapshot(true,"");}
                catch(RejectedExecutionException refused){workCount--;op.workDone=true;beginCleanup(op,"failed","安装未完成","系统安装工作线程暂不可用。",false);response=snapshot(false,op.error);}
            }
        }
        if(!accepted && source!=null)try{source.close();}catch(Exception ignored){}
        return response;
    }
    synchronized Snapshot state(){return snapshot(true,"");}
    synchronized boolean canStart(){return (current==null || !current.busy) && unresolvedSessions.isEmpty() && workCount==0 && cleanupCount==0;}
    synchronized Snapshot cancel(String id){
        Operation op=current;
        if(op==null || !op.busy || op.cleaning || id==null || !op.id.equals(id))return snapshot(false,"该安装请求已结束。");
        emit(op,"cancel","commitStarted="+op.commitStarted);
        beginCleanup(op,"cancelled","已停止本次安装请求",op.commitStarted?"已请求取消；安装可能已完成，请检查应用列表后再决定是否重试。":"已取消本次安装，未提交安装。",false);
        return snapshot(true,"");
    }
    synchronized void tick(){
        Operation op=current;if(op==null || !op.busy)return;
        long now=clock.getAsLong();
        if(op.cleaning){if(now>=op.cleanupDeadline)finish(op,false);}
        else if(now>=op.deadline)timeout(op);
    }
    private void timeout(Operation op){
        emit(op,"timeout","commitStarted="+op.commitStarted);
        beginCleanup(op,"failed","安装未完成",op.commitStarted?"安装超过 120 秒；安装可能已完成，请检查应用列表后再决定是否重试。":"安装超过 120 秒，未提交安装。",false);
    }
    private synchronized void check(Operation op)throws Stopped{
        if(current!=op || !op.busy || op.cleaning)throw new Stopped();
        if(clock.getAsLong()>=op.deadline){timeout(op);throw new Stopped();}
    }
    private void run(Operation op){
        try {
            check(op);
            synchronized(this){op.createStarted=true;}
            emit(op,"create","user="+op.user);
            int id;
            // Allocate and record the id atomically with respect to id-based old-session cleanup.
            synchronized(port){
                id=port.createSession(op.size,op.user);
                if(id<0)throw new IOException("系统未返回有效安装会话编号");
                synchronized(this){op.sessionId=id;notifyAll();}
            }
            emit(op,"created","session="+id);
            check(op);
            Session session=port.openSession(id);
            if(session==null)throw new IOException("系统未返回安装会话");
            synchronized(this){op.session=session;op.status="正在写入系统安装会话";notifyAll();}
            check(op);
            Source source; synchronized(this){source=op.source;}
            if(source==null)throw new Stopped();
            InputStream input=source.open();if(input==null)throw new IOException("安装文件无法读取");
            synchronized(this){op.input=input;notifyAll();}
            check(op);
            emit(op,"write","session="+id+" bytes="+op.size);
            OutputStream output=session.openWrite(op.size);
            if(output==null)throw new IOException("系统未返回安装写入流");
            synchronized(this){op.output=output;notifyAll();}
            check(op);
            byte[] buffer=new byte[65536];long remaining=op.size;
            while(remaining>0){
                check(op);int count=input.read(buffer,0,(int)Math.min(buffer.length,remaining));check(op);
                if(count<0)throw new IOException("安装文件提前结束");if(count==0)continue;
                output.write(buffer,0,count);remaining-=count;
            }
            check(op);if(input.read()!=-1)throw new IOException("安装文件大小发生变化");
            check(op);session.fsync(output);check(op);
            closeStreams(op);check(op);
            synchronized(this){
                if(op.closeFailed)throw new IOException("写入流或安装文件未确认关闭，未提交安装");
                // Cancellation and this irreversible boundary share the same lock.
                check(op);op.commitStarted=true;op.status="正在提交系统安装，等待系统结果";
            }
            emit(op,"commit","session="+id);
            session.commit((sessionId,status,message)->result(op,sessionId,status,message));
            // A successful Binder return is not a successful installation. Await the system callback.
        }catch(Stopped stopped){/* the independent clock/cancel path already owns the result */}
        catch(Throwable failure){synchronized(this){if(current==op && op.busy && !op.cleaning){
            emit(op,"failure","type="+failure.getClass().getSimpleName());
            String error=message(failure)+(op.commitStarted?"；安装可能已完成，请检查应用列表后再决定是否重试。":"");
            beginCleanup(op,"failed","安装未完成",error,false);
        }}}
        finally {
            closeStreams(op);closeSession(op);
            synchronized(this){
                op.workDone=true;workCount--;notifyAll();
                // create/open can reply after the five-second UI cleanup deadline.
                if(op.cleaning && !op.cleanupScheduled)queueCleanup(op);
            }
        }
    }
    private synchronized void result(Operation op,int sessionId,int status,String message){
        if(!op.commitStarted || sessionId!=op.sessionId || op.finalCallback || status<-1)return;
        if(!op.busy || current!=op){
            // Terminal UI results stay immutable, but a late resource-bearing callback still has an owner.
            if(status==-1){
                if(op.abandonSucceeded || conflictsWithCurrent(op))return;
                op.awaitingUserAction=true;op.pendingActionRejected=true;unresolvedSessions.add(op);
                emit(op,"late_pending","session="+sessionId);
                if(!op.cleanupScheduled)queueCleanup(op);
            }else{op.finalCallback=true;op.systemSettled=true;op.awaitingUserAction=false;unresolvedSessions.remove(op);}
            return;
        }
        emit(op,"callback","session="+sessionId+" status="+status);
        String detail=limit(message==null?"":message,4096);
        op.exitCode=status;op.log="[系统安装结果]\nsession="+sessionId+", status="+status+(detail.isEmpty()?"":"\n"+detail);
        if(status==0){op.finalCallback=true;op.awaitingUserAction=false;unresolvedSessions.remove(op);beginCleanup(op,"succeeded","安装成功","",true);}
        else if(status==-1){
            op.awaitingUserAction=true;op.pendingActionRejected=true;unresolvedSessions.add(op);
            beginCleanup(op,"failed","系统要求额外确认","系统要求额外确认，正在取消本次待确认会话。",false);
        }
        else {op.finalCallback=true;op.awaitingUserAction=false;unresolvedSessions.remove(op);beginCleanup(op,"failed","安装失败",detail.isEmpty()?"系统安装失败（状态 "+status+"）。":detail,true);}
    }
    private void beginCleanup(Operation op,String phase,String status,String error,boolean systemSettled){
        if(!op.busy)return;
        // A matching final system result may resolve an earlier cancellation/timeout while still cleaning.
        if(op.cleaning && !systemSettled)return;
        op.resultPhase=phase;op.resultStatus=status;op.error=error;op.systemSettled=systemSettled;
        if(!op.cleaning){op.cleaning=true;op.cleanupDeadline=clock.getAsLong()+5000;op.status="正在结束并清理安装请求";}
        if(!op.cleanupScheduled)queueCleanup(op);
    }
    private void queueCleanup(Operation op){
        cleanupBacklog.add(op);if(needsAbandon(op))unresolvedSessions.add(op);
        op.cleanupScheduled=true;cleanupCount++;
        try{cleaner.execute(()->cleanup(op));}
        catch(RejectedExecutionException refused){op.cleanupScheduled=false;cleanupCount--;if(op.busy)finish(op,false);}
    }
    private void cleanup(Operation op){
        try {
            emit(op,"cleanup","session="+op.sessionId+" commitStarted="+op.commitStarted);
            for(;;){
                closeStreams(op);closeSession(op);
                int abandon=-1;
                synchronized(this){
                    if(needsAbandon(op) && !op.abandonAttempted){op.abandonAttempted=true;abandon=op.sessionId;}
                }
                if(abandon>=0){
                    emit(op,"abandon","session="+abandon+" pendingUserAction="+op.awaitingUserAction);
                    try{synchronized(port){
                        boolean stale;synchronized(this){stale=conflictsWithCurrent(op);if(stale){op.awaitingUserAction=false;unresolvedSessions.remove(op);}}
                        if(!stale){port.abandonSession(abandon);synchronized(this){op.abandonSucceeded=true;unresolvedSessions.remove(op);}}
                    }}
                    catch(Throwable failure){synchronized(this){op.closeFailed=true;}}
                }
                synchronized(this){
                    if(op.workDone){
                        boolean confirmed=!op.closeFailed && (op.commitStarted?op.systemSettled || op.awaitingUserAction && op.abandonSucceeded:!op.createStarted || op.sessionId>=0 && op.abandonSucceeded);
                        if(op.busy)finish(op,confirmed);return;
                    }
                    if(!op.busy || clock.getAsLong()>=op.cleanupDeadline){if(op.busy)finish(op,false);return;}
                    try{wait(30);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();if(op.busy)finish(op,false);return;}
                }
            }
        }finally{synchronized(this){
            op.cleanupScheduled=false;cleanupCount--;notifyAll();
            // Cover an id arriving between the cleanup loop's last decision and this finally block.
            if(op.workDone && needsAbandon(op) && !op.abandonAttempted){cleanupBacklog.add(op);unresolvedSessions.add(op);}else cleanupBacklog.remove(op);
            // Rejected bounded submissions retain their owner; a returning cleaner drains one queued owner.
            for(Operation waiting:cleanupBacklog)if(!waiting.cleanupScheduled && !waiting.abandonAttempted){queueCleanup(waiting);break;}
        }}
    }
    private boolean needsAbandon(Operation op){return op.sessionId>=0 && (!op.commitStarted || op.awaitingUserAction) && !op.abandonSucceeded && !op.systemSettled;}
    private boolean conflictsWithCurrent(Operation op){return current!=null && current!=op && current.sessionId>=0 && current.sessionId==op.sessionId;}
    private void closeStreams(Operation op){
        OutputStream output;InputStream input;Source source;
        synchronized(this){output=op.output;op.output=null;input=op.input;op.input=null;source=op.source;op.source=null;}
        close(op,output);close(op,input);close(op,source);
    }
    private void closeSession(Operation op){
        Session session;
        synchronized(this){session=op.session;if(session==null || op.sessionCloseClaimed)return;op.sessionCloseClaimed=true;}
        // Retain the closed Session object until the operation ends: it owns the result Binder.
        close(op,session);
    }
    private void close(Operation op,Closeable resource){
        if(resource==null)return;try{resource.close();}catch(Throwable failure){synchronized(this){op.closeFailed=true;}}
    }
    private void finish(Operation op,boolean clean){
        if(!op.busy)return;op.busy=false;op.phase=op.resultPhase;op.status=op.resultStatus;op.cleanupComplete=clean;
        if(op.pendingActionRejected && op.abandonSucceeded && !op.phase.equals("succeeded")){
            op.status="已取消系统确认步骤";op.error="系统要求额外确认，本次安装会话已取消，未安装。";
        }
        if(!clean)op.error+=(op.error.isEmpty()?"":"\n")+"部分安装资源或会话的清理结果未确认，请检查系统安装状态后重试。";
        emit(op,"cleanup_finished","phase="+op.phase+" confirmed="+clean);
    }
    private Snapshot snapshot(boolean accepted,String rejection){
        Snapshot result=new Snapshot();result.accepted=accepted;Operation op=current;
        if(op!=null){result.id=op.id;result.busy=op.busy;result.phase=op.phase;result.status=op.status;result.error=op.error;result.output=op.log;result.exitCode=op.exitCode;result.cleanupComplete=op.cleanupComplete;result.commitStarted=op.commitStarted;}
        if(!rejection.isEmpty())result.error=rejection;return result;
    }
    private static String message(Throwable error){while(error.getCause()!=null)error=error.getCause();String text=error.getMessage();return error.getClass().getSimpleName()+(text==null?"":": "+limit(text,4096));}
    private static String limit(String text,int max){String value=text.replaceAll("[\\p{Cc}&&[^\\n\\r\\t]]","");return value.length()<=max?value:value.substring(0,max)+"\n[输出已截断]";}
}
