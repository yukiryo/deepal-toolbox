package dev.deepal.toolbox.autoscale;

/** Real connection lifecycle with a controllable monotonic clock; no Android runtime required. */
public final class ConnectionStateTests {
    static int assertions;
    static final class Clock implements ConnectionState.Clock {
        long now;
        public long now(){return now;}
    }
    static void check(boolean result,String message){if(!result)throw new AssertionError(message);assertions++;}
    static void contains(String actual,String part){check(actual.contains(part),"Expected "+part+", got "+actual);}
    public static void main(String[] args) {
        noCallbackExpiresWithoutWorker();
        retryCanReuseService();
        oldCallbacksCannotChangeNewAttempt();
        versionGate();
        failureAndDeath();
        System.out.println("PASS "+assertions+" connection lifecycle assertions");
    }
    static void noCallbackExpiresWithoutWorker() {
        Clock clock=new Clock();ConnectionState state=new ConnectionState(clock);
        check(state.needsStart(),"Fresh client must be able to start");
        long attempt=state.begin(13);
        check(state.canBind(attempt),"Supported server must bind once");
        clock.now=34999;
        check(state.error().isEmpty(),"Do not report timeout before its deadline");
        clock.now=35000; // No refresh/worker activity: UI state alone must detect the timeout.
        contains(state.error(),"35 秒");
        check(!state.canBind(attempt),"Expired attempt cannot keep binding");
        check(!state.needsStart(),"Timeout requires explicit retry, not an infinite automatic loop");
        check(!state.connected(attempt),"Late callback after timeout cannot hide failure");
        clock.now=350000;
        contains(state.error(),"重新连接");
        check(!state.needsStart(),"Time passing alone must not reset the original deadline");
    }
    static void retryCanReuseService() {
        Clock clock=new Clock();ConnectionState state=new ConnectionState(clock);
        long first=state.begin(13);clock.now=35000;state.error();
        long retry=state.begin(13);
        check(retry!=first && state.canBind(retry),"Explicit retry must create a new generation");
        clock.now=69999;
        check(state.connected(retry),"Service returned before new deadline must connect");
        clock.now=1000000;
        check(state.ready(retry) && state.error().isEmpty(),"Connected daemon must not time out later");
        check(!state.connected(retry),"Duplicate connected callback must not replace current Binder");
    }
    static void oldCallbacksCannotChangeNewAttempt() {
        Clock clock=new Clock();ConnectionState state=new ConnectionState(clock);
        long old=state.begin(13),current=state.begin(13);
        check(!state.connected(old),"Old connection callback must be ignored");
        check(!state.fail(old,"old failure"),"Old link failure must be ignored");
        check(!state.lost(old,"old death"),"Old death must not reset new attempt");
        check(state.connected(current),"Current callback must connect");
        check(!state.lost(old,"late old death"),"Old death after new connect must be ignored");
        check(state.ready(current) && state.error().isEmpty(),"New connected state must survive stale callbacks");
    }
    static void versionGate() {
        Clock clock=new Clock();ConnectionState state=new ConnectionState(clock);
        long old=state.begin(12);
        check(!state.canBind(old),"Pre-v13 server cannot construct Context UserService");
        contains(state.error(),"v13");
        check(!state.needsStart(),"Old server must not bind again on every refresh");
        long unknown=state.begin(-1);
        check(!state.canBind(unknown),"Unknown API version must not bind unsafely");
        contains(state.error(),"无法读取");
        check(!state.error().contains("过旧"),"Unknown API must not be falsely labeled old");
        long current=state.begin(13);
        check(state.canBind(current) && state.connected(current),"Updated/restarted server must recover");
    }
    static void failureAndDeath() {
        Clock clock=new Clock();ConnectionState state=new ConnectionState(clock);
        long first=state.begin(13);
        check(state.fail(first,"linkToDeath failed"),"Current connection failure must be recorded");
        contains(state.error(),"linkToDeath failed");
        check(!state.connected(first) && !state.needsStart(),"Link failure must stay visible until retry");
        long retry=state.begin(13);state.connected(retry);
        check(state.lost(retry,"Binder died"),"Current Binder death must invalidate ownership");
        check(!state.ready(retry) && state.needsStart(),"Established Binder death may start a fresh round");
        long replacement=state.begin(13);
        check(state.connected(replacement) && state.error().isEmpty(),"Replacement may reconnect safely");
        state.reset();
        check(!state.ready(replacement) && !state.connected(replacement),"Shizuku reset invalidates queued callbacks");
        check(state.needsStart(),"Restarted Shizuku may open another round");
        long starting=state.begin(13);
        check(state.lost(starting,"Startup failed"),"Start-time disconnect must be recorded");
        check(!state.needsStart(),"Repeated failed startup must not loop forever");
        contains(state.error(),"Startup failed");
    }
}
