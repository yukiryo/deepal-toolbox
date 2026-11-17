package dev.deepal.toolbox.autoscale;
import android.app.ActivityManager;
import java.util.*;
import java.lang.reflect.*;
/** Calls the production adapter discovery methods without creating its Android journal directory. */
public final class PortDiscoveryTests {
    static int assertions;
    static void check(boolean value,String message){if(!value)throw new AssertionError(message);assertions++;}
    public static final class TaskManager {
        final List<ActivityManager.RunningTaskInfo> tasks=new ArrayList<>();int lastLimit;
        public List<ActivityManager.RunningTaskInfo> getTasks(int limit,boolean filter,boolean keep,int display){lastLimit=limit;return tasks.subList(0,Math.min(tasks.size(),limit));}
    }
    public static void main(String[] args)throws Exception {
        Class<?> unsafeType=Class.forName("sun.misc.Unsafe");Field singleton=unsafeType.getDeclaredField("theUnsafe");singleton.setAccessible(true);Object unsafe=singleton.get(null);
        AndroidTaskPort port=(AndroidTaskPort)unsafeType.getMethod("allocateInstance",Class.class).invoke(unsafe,AndroidTaskPort.class);
        TaskManager manager=new TaskManager();Field atm=AndroidTaskPort.class.getDeclaredField("atm"),type=AndroidTaskPort.class.getDeclaredField("atmInterface");atm.setAccessible(true);type.setAccessible(true);atm.set(port,manager);type.set(port,TaskManager.class);
        ActivityManager.RunningTaskInfo focused=new ActivityManager.RunningTaskInfo(),background=new ActivityManager.RunningTaskInfo();focused.taskId=7;background.taskId=8;manager.tasks.add(focused);manager.tasks.add(background);
        check(port.front()==focused && manager.lastLimit==1,"250ms foreground read must request only the first focused task, rather than transferring 256 entries");
        check(port.tasks().size()==2 && manager.lastLimit==256,"Full identity lookup must retain background tasks for restoration");
        focused.isFocused=false;check(port.front()==null,"A visible nonfocused task cannot become an active scaling target");
        focused.isFocused=true;focused.isSleeping=true;check(port.front()==null,"Sleeping tasks remain excluded");
        manager.tasks.clear();check(port.front()==null,"An empty focus snapshot safely returns no target");
        System.out.println("PASS production task discovery: "+assertions+" assertions");
    }
}
