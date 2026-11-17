package android.os;
import java.util.*;
/** Controlled Android scheduler boundary: no host wall-clock waits or worker threads. */
public final class Handler {
    public final List<Runnable> ready=new ArrayList<>(),delayed=new ArrayList<>();
    public long lastDelay;
    public Handler(Looper looper){}
    public boolean post(Runnable r){ready.add(r);return true;}
    public boolean postDelayed(Runnable r,long delay){delayed.add(r);lastDelay=delay;return true;}
    public void removeCallbacks(Runnable r){ready.removeIf(v->v==r);delayed.removeIf(v->v==r);}
    public void runReady(){int limit=100;while(!ready.isEmpty()){if(--limit==0)throw new AssertionError("Unbounded posts");ready.remove(0).run();}}
}
