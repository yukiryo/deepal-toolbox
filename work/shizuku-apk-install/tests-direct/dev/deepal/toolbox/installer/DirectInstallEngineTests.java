package dev.deepal.toolbox.installer;

import java.io.*;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** Only Android Binder/IO boundaries are replaced. The production coordinator runs unchanged. */
public final class DirectInstallEngineTests {
    static int assertions;
    static final AtomicLong now=new AtomicLong(1000);
    static final Port port=new Port();
    static final DirectInstallEngine engine=new DirectInstallEngine(port,now::get);
    static void check(boolean value,String why){assertions++;if(!value)throw new AssertionError(why);}
    static void await(BooleanSupplier condition,String why)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(!condition.getAsBoolean() && System.nanoTime()<end)Thread.sleep(4);
        check(condition.getAsBoolean(),why);
    }
    static void gate(CountDownLatch latch){if(latch!=null)for(;;)try{latch.await();return;}catch(InterruptedException ignored){}}
    static final class Source implements DirectInstallEngine.Source {
        final byte[] bytes;final long size;final CountDownLatch readGate;volatile boolean closed;
        Source(byte... bytes){this(bytes,bytes.length,null);}
        Source(byte[] bytes,long size,CountDownLatch readGate){this.bytes=bytes;this.size=size;this.readGate=readGate;}
        public long size(){return size;}
        public InputStream open(){return new ByteArrayInputStream(bytes){
            public synchronized int read(byte[] buffer,int offset,int count){gate(readGate);if(closed)return -1;return super.read(buffer,offset,count);}
        };}
        public void close(){closed=true;if(readGate!=null)readGate.countDown();}
    }
    static final class Session implements DirectInstallEngine.Session {
        final int id;final ByteArrayOutputStream bytes=new ByteArrayOutputStream(){public void close()throws IOException{if(failWriteClose)throw new IOException("file bridge close failed");}};
        volatile DirectInstallEngine.Callback callback;volatile int writes,fsyncs,commits,closes;
        volatile boolean failFsync,failWriteClose;volatile CountDownLatch commitGate;
        Session(int id){this.id=id;}
        public OutputStream openWrite(long size){writes++;return bytes;}
        public void fsync(OutputStream output)throws IOException{fsyncs++;if(failFsync)throw new IOException("fsync failed");}
        public void commit(DirectInstallEngine.Callback callback){this.callback=callback;commits++;gate(commitGate);}
        public void close(){closes++;}
        void result(int session,int status,String message){callback.result(session,status,message);}
    }
    static final class Port implements DirectInstallEngine.Port {
        volatile int next=41,creates,opens,abandons,lastAbandoned=-1,lastUser=-1;volatile long lastSize;
        volatile Session session;volatile CountDownLatch createGate,openGate,abandonGate;
        volatile boolean failCreate,failAbandon;
        final List<Integer> abandonedIds=new CopyOnWriteArrayList<>();
        public int createSession(long size,int user)throws IOException{
            creates++;lastSize=size;lastUser=user;gate(createGate);if(failCreate)throw new IOException("create failed before reply");return next;
        }
        public DirectInstallEngine.Session openSession(int id){opens++;gate(openGate);Session value=session;return value;}
        public void abandonSession(int id)throws IOException{abandons++;lastAbandoned=id;abandonedIds.add(id);gate(abandonGate);if(failAbandon)throw new IOException("abandon failed");}
        void reset()throws Exception{
            await(engine::canStart,"previous operation releases fixed worker slots");
            next++;session=new Session(next);createGate=openGate=abandonGate=null;failCreate=failAbandon=false;
        }
    }
    static DirectInstallEngine.Snapshot begin(Source source)throws Exception{return engine.begin(source,0);}
    static Session committed()throws Exception{Session session=port.session;await(()->session.commits==1,"the real engine writes and commits exactly once");return session;}
    static void terminal()throws Exception{await(()->!engine.state().busy,"operation reaches a bounded terminal state");}
    static void success(Session session)throws Exception{session.result(session.id,0,"Success");terminal();check(engine.state().phase.equals("succeeded"),"matching system success is the only success source");}
    static int workers(){int count=0;for(Thread thread:Thread.getAllStackTraces().keySet())if(thread.isAlive() && (thread.getName().equals("deepal-direct-install") || thread.getName().equals("deepal-direct-cleanup")))count++;return count;}
    public static void main(String[] args)throws Exception{
        // A regression that removes direct session creation or treats commit return as success fails here.
        port.reset();Source source=new Source((byte)1,(byte)2,(byte)3);
        DirectInstallEngine.Snapshot accepted=begin(source);
        check(accepted.accepted && !accepted.id.isEmpty(),"Android14 direct install accepts an explicit valid request");
        Session first=committed();
        check(Arrays.equals(first.bytes.toByteArray(),new byte[]{1,2,3}) && port.lastSize==3 && port.lastUser==0,"the private source is streamed exactly, for the caller's Android user");
        check(engine.state().busy && !engine.state().phase.equals("succeeded"),"commit return alone never reports success");
        Source duplicate=new Source((byte)8);check(!begin(duplicate).accepted && duplicate.closed,"a duplicate begin is rejected and its unused source closed");
        first.result(first.id+1,0,"unrelated success");Thread.sleep(25);check(engine.state().busy,"a callback for a different session cannot finish this request");
        success(first);check(source.closed && first.closes==1 && first.fsyncs==1 && engine.state().cleanupComplete,"success closes the private fd and session and fsyncs the complete stream");

        port.reset();begin(new Source((byte)4));Session current=committed();
        first.result(current.id,0,"old operation, reused session number");Thread.sleep(25);check(engine.state().busy,"an old callback cannot complete a new operation even with its session id");
        current.result(current.id,1,"INSTALL_FAILED_UPDATE_INCOMPATIBLE");terminal();
        check(engine.state().phase.equals("failed") && engine.state().exitCode==1 && engine.state().error.contains("UPDATE_INCOMPATIBLE"),"a real system rejection remains an installation failure");

        port.reset();begin(new Source((byte)5));Session pending=committed();int abandoned=port.abandons;
        pending.result(pending.id,-1,"additional confirmation required");terminal();
        check(engine.state().phase.equals("failed") && engine.state().cleanupComplete && engine.state().commitStarted && engine.state().error.contains("未安装"),"pending user action is cancelled without launching its Intent and its known waiting session is cleaned");
        check(port.abandons==abandoned+1,"the exact known waiting session is abandoned instead of accumulating across explicit retries");

        port.reset();int creates=port.creates;
        Source empty=new Source(new byte[0],0,null);check(!begin(empty).accepted && empty.closed && port.creates==creates,"empty input cannot create a system session");
        Source invalidUser=new Source((byte)6);check(!engine.begin(invalidUser,-1).accepted && invalidUser.closed && port.creates==creates,"an invalid user cannot cross the system boundary");

        // Keep the creation Binder call blocked past cancellation. Its returned id must still be abandoned.
        port.reset();CountDownLatch createGate=new CountDownLatch(1);port.createGate=createGate;
        creates=port.creates;int opens=port.opens;source=new Source((byte)7);accepted=begin(source);
        final int creating=creates;await(()->port.creates==creating+1,"create Binder boundary entered");
        engine.cancel(accepted.id);now.addAndGet(5001);engine.tick();terminal();
        check(engine.state().phase.equals("cancelled") && !engine.state().cleanupComplete,"cancelling a still-unknown session id reports unconfirmed cleanup");
        int beforeWorkers=workers();for(int i=0;i<20;i++)check(!begin(new Source((byte)1)).accepted,"a blocked old Binder call refuses repeated requests");
        check(workers()<=2 && workers()<=Math.max(2,beforeWorkers),"retries cannot grow the fixed install/cleanup worker pool");
        int lateId=port.next;createGate.countDown();await(engine::canStart,"late creation and its cleanup finally release the worker slots");
        check(port.lastAbandoned==lateId && port.opens==opens && source.closed,"a late session id is abandoned without opening or committing it");

        // An openSession reply can arrive after cancellation, too.
        port.reset();CountDownLatch openGate=new CountDownLatch(1);port.openGate=openGate;opens=port.opens;
        accepted=begin(new Source((byte)9));final int opening=opens;await(()->port.opens==opening+1,"open Binder boundary entered");
        engine.cancel(accepted.id);now.addAndGet(5001);engine.tick();terminal();Session late=port.session;openGate.countDown();await(engine::canStart,"late open session cleanup finishes");
        check(late.closes==1 && late.writes==0 && late.commits==0 && port.lastAbandoned==late.id,"a late open reply is closed and cannot write or commit");

        port.reset();CountDownLatch readGate=new CountDownLatch(1);source=new Source(new byte[]{1,2},2,readGate);
        begin(source);Session writing=port.session;await(()->writing.writes==1,"write boundary entered");
        now.addAndGet(120001);engine.tick();terminal();
        check(engine.state().phase.equals("failed") && !engine.state().commitStarted && engine.state().cleanupComplete && writing.commits==0,"the total deadline stops a blocked source before commit and abandons its session");

        // Once commit has started, timeout cannot claim that nothing was installed.
        port.reset();CountDownLatch commitGate=new CountDownLatch(1);port.session.commitGate=commitGate;
        begin(new Source((byte)3));Session committing=committed();abandoned=port.abandons;
        now.addAndGet(120001);engine.tick();now.addAndGet(5001);engine.tick();terminal();
        check(engine.state().phase.equals("failed") && engine.state().commitStarted && !engine.state().cleanupComplete && engine.state().error.contains("可能已完成"),"a hung commit times out with an explicitly unknown installation result");
        check(!begin(new Source((byte)1)).accepted && port.abandons==abandoned,"hung commit rejects another begin and does not abandon a possibly committed transaction");
        committing.result(committing.id,0,"late success after terminal");check(!engine.state().phase.equals("succeeded"),"a callback after the bounded terminal result cannot rewrite it");
        commitGate.countDown();await(engine::canStart,"hung commit returning eventually frees its fixed worker");

        port.reset();begin(new Source(new byte[]{1},2,null));Session shortInput=port.session;terminal();
        check(shortInput.commits==0 && port.lastAbandoned==shortInput.id && engine.state().cleanupComplete,"truncated private input is never submitted and its session is abandoned");
        port.reset();begin(new Source(new byte[]{1,2},1,null));Session longInput=port.session;terminal();
        check(longInput.commits==0 && port.lastAbandoned==longInput.id,"a growing input is rejected before commit");
        port.reset();port.session.failFsync=true;begin(new Source((byte)1));Session unsynced=port.session;terminal();
        check(unsynced.commits==0 && port.lastAbandoned==unsynced.id,"fsync failure prevents submission and abandons the session");

        port.reset();port.session.failWriteClose=true;begin(new Source((byte)1));Session unclosed=port.session;
        await(()->unclosed.commits>0 || !engine.state().busy,"the close-failure fixture reaches an observable result");
        check(unclosed.commits==0,"a FileBridge close failure must prevent commit after a successful fsync");terminal();
        check(engine.state().phase.equals("failed") && port.lastAbandoned==unclosed.id && !engine.state().cleanupComplete,"a close failure abandons the unsubmitted session and reports the unresolved resource");

        port.reset();begin(new Source((byte)1));Session cancelled=committed();String operation=engine.state().id;
        check(!engine.cancel("different-operation").accepted && engine.state().busy,"a stale cancel cannot affect the current request");
        engine.cancel(operation);terminal();check(engine.state().phase.equals("cancelled") && !engine.state().cleanupComplete && engine.state().error.contains("可能已完成"),"post-commit cancellation is reported as unknown, even when its Binder call returned");
        String cancelledError=engine.state().error;
        cancelled.result(cancelled.id,-1,"late pending after bounded cancellation");
        await(()->port.lastAbandoned==cancelled.id,"a late PENDING callback retains cleanup responsibility after the terminal UI result");
        await(engine::canStart,"late pending cleanup completes before another explicit request");
        check(engine.state().phase.equals("cancelled") && engine.state().error.equals(cancelledError),"resource cleanup from a late callback does not rewrite the bounded terminal UI result");

        // A callback for an older operation may arrive while the next operation is already active.
        port.reset();begin(new Source((byte)1));Session older=committed();engine.cancel(engine.state().id);terminal();
        port.reset();DirectInstallEngine.Snapshot newerBegin=begin(new Source((byte)2));Session newer=committed();
        older.result(older.id,-1,"late old pending while new install is active");
        await(()->port.lastAbandoned==older.id,"old pending cleanup targets only its original system session");
        check(engine.state().busy && engine.state().id.equals(newerBegin.id) && newer.commits==1,"an old pending callback cannot cancel or complete the newer operation");
        success(newer);

        // Session numbers can be reused after system cleanup: never abandon a known newer owner.
        port.reset();begin(new Source((byte)1));Session reusedOld=committed();engine.cancel(engine.state().id);terminal();
        port.reset();port.next=reusedOld.id;port.session=new Session(port.next);begin(new Source((byte)2));Session reusedNew=committed();
        int beforeStale=port.abandons;reusedOld.result(reusedOld.id,-1,"stale old pending for a reused session number");Thread.sleep(25);
        check(engine.state().busy && port.abandons==beforeStale,"a stale callback cannot abandon a newer operation with a reused session number");
        success(reusedNew);

        // A cleanup Binder call may hang independently of the installation worker.
        port.reset();CountDownLatch cleanupGate=new CountDownLatch(1);port.abandonGate=cleanupGate;
        readGate=new CountDownLatch(1);begin(new Source(new byte[]{1},1,readGate));Session heldCleanup=port.session;
        await(()->heldCleanup.writes==1,"the cleanup-hang fixture reaches the write stage");
        int abandoning=port.abandons;engine.cancel(engine.state().id);final int expectedAbandons=abandoning+1;
        await(()->port.abandons==expectedAbandons,"the real cleanup task enters abandonSession");
        now.addAndGet(5001);engine.tick();terminal();
        check(!engine.state().cleanupComplete && !begin(new Source((byte)1)).accepted && workers()<=2,"a hung cleanup still lets UI finish and rejects resource-accumulating retries");
        cleanupGate.countDown();await(engine::canStart,"a returning cleanup call releases its original worker slot");

        port.reset();begin(new Source((byte)1));Session malformed=committed();
        malformed.result(-1,0,"success without the current session id");Thread.sleep(20);check(engine.state().busy,"a malformed callback with no session id is ignored");
        malformed.result(malformed.id,Integer.MIN_VALUE,"missing or wrong-type system status");Thread.sleep(20);
        check(engine.state().busy,"a malformed status cannot poison the result before the real system callback");
        success(malformed);

        port.reset();port.failCreate=true;begin(new Source((byte)1));terminal();
        check(engine.state().phase.equals("failed") && !engine.state().cleanupComplete,"a create failure with no session id never claims an unproved cleanup");
        await(engine::canStart,"all real coordinator work has returned");check(workers()<=2,"the complete suite uses at most two operation workers");

        Port pendingPort=new Port();pendingPort.session=new Session(pendingPort.next);pendingPort.failAbandon=true;
        DirectInstallEngine pendingEngine=new DirectInstallEngine(pendingPort,now::get);
        pendingEngine.begin(new Source((byte)1),0);await(()->pendingPort.session.commits==1,"pending-cleanup-failure fixture is committed");
        pendingEngine.cancel(pendingEngine.state().id);await(()->!pendingEngine.state().busy,"the late-pending failure fixture first reaches its bounded terminal result");
        pendingPort.session.result(pendingPort.session.id,-1,"late confirmation");await(()->pendingPort.abandons==1,"late pending still attempts its exact session cleanup");
        await(()->!pendingEngine.canStart(),"late pending failure closes the new-request gate");
        check(!pendingEngine.state().cleanupComplete && !pendingEngine.canStart(),"an uncleaned known pending session prevents accumulating another session");
        for(int i=0;i<10;i++)check(!pendingEngine.begin(new Source((byte)2),0).accepted,"explicit retries cannot accumulate an unresolved waiting session");
        check(pendingPort.creates==1,"pending cleanup failure has a one-session cap");

        // More old system callbacks than the cleaner's bounded queue must retain their resource owners.
        Port backlogPort=new Port();DirectInstallEngine backlogEngine=new DirectInstallEngine(backlogPort,now::get);
        List<Session> oldSessions=new ArrayList<>();
        for(int i=0;i<3;i++){
            backlogPort.next++;Session oldSession=new Session(backlogPort.next);backlogPort.session=oldSession;oldSessions.add(oldSession);
            backlogEngine.begin(new Source((byte)1),0);await(()->oldSession.commits==1,"queued-cleanup fixture reaches a separate committed session");
            backlogEngine.cancel(backlogEngine.state().id);await(()->!backlogEngine.state().busy,"each unknown result has a bounded UI result");await(backlogEngine::canStart,"ordinary workers return before the next explicit request");
        }
        backlogPort.abandonGate=new CountDownLatch(1);
        oldSessions.get(0).result(oldSessions.get(0).id,-1,"old pending 1");await(()->backlogPort.abandons==1,"one old cleanup call is deliberately held");
        oldSessions.get(1).result(oldSessions.get(1).id,-1,"old pending 2");oldSessions.get(2).result(oldSessions.get(2).id,-1,"old pending 3");
        check(!backlogEngine.canStart(),"bounded queue saturation closes the new-request gate instead of dropping an old pending owner");
        backlogPort.abandonGate.countDown();await(backlogEngine::canStart,"returning fixed cleaner drains retained old owners without creating more workers");
        check(backlogPort.abandons==3 && backlogPort.abandonedIds.contains(42) && backlogPort.abandonedIds.contains(43) && backlogPort.abandonedIds.contains(44),"each exact old session is abandoned once despite the one-item worker queue");

        // Logging is untrusted and may block or throw. Neither the engine lock nor clock waits for it.
        Port logPort=new Port();logPort.session=new Session(logPort.next);
        CountDownLatch loggerEntered=new CountDownLatch(1),loggerRelease=new CountDownLatch(1);
        DirectInstallEngine logEngine=new DirectInstallEngine(logPort,now::get,(id,stage,detail)->{loggerEntered.countDown();gate(loggerRelease);throw new IllegalStateException("diagnostics unavailable");});
        logEngine.begin(new Source((byte)7),0);await(()->loggerEntered.getCount()==0,"the diagnostic sink is deliberately blocked");
        await(()->logPort.session.commits==1,"a blocked logger cannot delay write or commit");logPort.session.result(logPort.session.id,0,"Success");
        await(()->!logEngine.state().busy,"a blocked logger cannot delay result or cleanup");check(logEngine.state().phase.equals("succeeded"),"diagnostic failure cannot change a system-confirmed install result");
        await(logEngine::canStart,"ordinary workers are independent of the blocked diagnostic worker");
        logPort.next++;logPort.session=new Session(logPort.next);logPort.createGate=new CountDownLatch(1);
        logEngine.begin(new Source((byte)8),0);await(()->logPort.creates==2,"a later explicit request still starts while diagnostic delivery is blocked");
        now.addAndGet(120001);logEngine.tick();now.addAndGet(5001);logEngine.tick();check(!logEngine.state().busy && logEngine.state().phase.equals("failed"),"the independent timeout and cleanup clock cannot be blocked by a logger");
        loggerRelease.countDown();logPort.createGate.countDown();await(logEngine::canStart,"logger exceptions are swallowed and late session cleanup remains functional");
        System.out.println("DirectInstallEngine: "+assertions+" assertions passed");
    }
}
