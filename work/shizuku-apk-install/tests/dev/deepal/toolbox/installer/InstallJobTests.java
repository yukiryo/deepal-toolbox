package dev.deepal.toolbox.installer;

/** The production client clock is separate from its Binder worker, so a blocked bind cannot hide a timeout. */
public final class InstallJobTests {
    static int assertions;
    static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    public static void main(String[] args){
        InstallJob job=new InstallJob("one",100);
        check(job.busy && !job.cleanupComplete && job.phase.equals("connecting"),"new jobs reserve the only inflight slot");
        check(job.markBindStarted() && !job.markBindStarted(),"only one bind is sent per operation");
        check(job.stopReason(35099).isEmpty(),"connection may remain pending before its deadline");
        check(job.stopReason(35100).equals("connect-timeout"),"a bind with no callback expires at 35 seconds");
        check(!job.beginInstall(35100),"a late connection callback cannot begin installation");
        job=new InstallJob("two",100);
        check(job.beginInstall(150),"a current connection can start installation");
        check(!job.beginInstall(151),"duplicate Binder callbacks cannot start another installation");
        check(job.stopReason(120149).isEmpty() && job.stopReason(120150).equals("install-timeout"),"the entire install phase is bounded by 120 seconds");
        check(job.requestCancel("cancelled"),"cancel is accepted while busy");
        check(job.stopReason(160).equals("cancelled"),"explicit cancellation is not lost behind the install clock");
        check(job.beginCleanup(200) && !job.beginCleanup(201),"cleanup is started exactly once");
        check(job.busy && !job.cleanupComplete,"cancel still owns the inflight slot while resources close");
        check(!job.cleanupExpired(5199) && job.cleanupExpired(5200),"cleanup has an independent five second limit");
        job.finish("cancelled","cancelled","",null,"",true);
        check(!job.busy && job.cleanupComplete && job.phase.equals("cancelled"),"only cleanup completion releases the busy slot");
        check(!job.requestCancel("cancelled") && !job.beginInstall(250),"old terminal callbacks cannot reactivate a finished job");
        System.out.println("InstallJob: "+assertions+" assertions passed");
    }
}
