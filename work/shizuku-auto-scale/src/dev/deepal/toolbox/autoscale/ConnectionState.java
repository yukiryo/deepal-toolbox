package dev.deepal.toolbox.autoscale;

/** Monotonic connection attempt state, shared by the worker and nonblocking UI snapshots. */
final class ConnectionState {
    interface Clock {long now();}
    static final long TIMEOUT_MS=35000;
    private static final int IDLE=0,WAITING=1,CONNECTED=2,FAILED=3;
    private final Clock clock;
    private long generation,startedAt;
    private int phase=IDLE;
    private String failure="";
    ConnectionState(Clock clock){this.clock=clock;}
    synchronized long begin(int version){
        generation++;startedAt=clock.now();phase=WAITING;failure="";
        if(version<13){
            phase=FAILED;
            failure=version>0?"Shizuku 服务版本过旧（API "+version+"），需要 v13 或更高版本。请更新并重新启动 Shizuku，然后点击“重新连接监测服务”。"
                :"暂时无法读取 Shizuku 服务版本。请重新启动 Shizuku，然后点击“重新连接监测服务”。";
        }
        return generation;
    }
    private void expire(){
        if(phase==WAITING && clock.now()-startedAt>=TIMEOUT_MS){
            phase=FAILED;
            failure="独立监测服务在 35 秒内未能连接。请在 Shizuku 中重新启动服务，然后点击“重新连接监测服务”。";
        }
    }
    synchronized boolean canBind(long attempt){expire();return attempt==generation && phase==WAITING;}
    synchronized boolean connected(long attempt){if(!canBind(attempt))return false;phase=CONNECTED;failure="";return true;}
    synchronized boolean fail(long attempt,String message){
        expire();if(attempt!=generation || phase==IDLE || phase==FAILED)return false;
        phase=FAILED;failure=message;return true;
    }
    synchronized boolean lost(long attempt,String message){
        expire();if(attempt!=generation || phase==IDLE || phase==FAILED)return false;
        if(phase==CONNECTED){generation++;phase=IDLE;}else phase=FAILED;
        failure=message;return true;
    }
    synchronized void reset(){generation++;phase=IDLE;failure="";}
    synchronized boolean ready(long attempt){expire();return attempt==generation && phase==CONNECTED;}
    synchronized boolean needsStart(){expire();return phase==IDLE;}
    synchronized String error(){expire();return failure;}
}
