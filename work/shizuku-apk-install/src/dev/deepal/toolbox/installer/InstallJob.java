package dev.deepal.toolbox.installer;

final class InstallJob {
    final String id;
    volatile boolean busy=true,cleanupComplete,cleaning;
    volatile String phase="connecting",status="正在连接安装服务",error="",output="";
    volatile Integer exitCode;
    final long connectionDeadline;
    long installDeadline,cleanupDeadline;
    boolean bindStarted;
    String cancelled="";
    InstallJob(String id,long now){this.id=id;connectionDeadline=now+35000;}
    synchronized boolean markBindStarted(){if(!busy || cleaning || bindStarted)return false;bindStarted=true;return true;}
    synchronized boolean beginInstall(long now){
        if(!busy || cleaning || !phase.equals("connecting") || !stopReason(now).isEmpty())return false;
        phase="installing";status="正在安装到本机";installDeadline=now+120000;return true;
    }
    synchronized String stopReason(long now){
        if(!busy || cleaning)return "";
        if(!cancelled.isEmpty())return cancelled;
        if(phase.equals("connecting") && now>=connectionDeadline)return "connect-timeout";
        if(phase.equals("installing") && now>=installDeadline)return "install-timeout";
        return "";
    }
    synchronized boolean requestCancel(String reason){if(!busy || cleaning)return false;if(cancelled.isEmpty())cancelled=reason;return true;}
    synchronized boolean beginCleanup(long now){if(!busy || cleaning)return false;cleaning=true;cleanupDeadline=now+5000;return true;}
    synchronized boolean cleanupExpired(long now){return busy && cleaning && now>=cleanupDeadline;}
    synchronized void finish(String phase,String status,String error,Integer exit,String output,boolean clean){
        if(!busy)return;
        this.phase=phase;this.status=status;this.error=error;this.exitCode=exit;this.output=output;cleanupComplete=clean;busy=false;
    }
}
