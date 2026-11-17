package dev.deepal.toolbox.diagnostics;
import android.content.Context;
import java.util.concurrent.CountDownLatch;
import java.util.*;
/** Deliberately broken optional external logger; never part of production sources. */
public final class ToolboxDiagnostics {
    public static final List<String> entries=Collections.synchronizedList(new ArrayList<String>());
    public static void init(Context context){
        System.setProperty("direct.logger.called","true");
        if("records".equals(System.getProperty("direct.logger.mode")))return;
        if("hangs".equals(System.getProperty("direct.logger.mode")))for(;;)try{new CountDownLatch(1).await();}catch(InterruptedException ignored){}
        throw new IllegalStateException("deliberately failing optional diagnostics");
    }
    public static void event(String component,String stage,String detail){if("records".equals(System.getProperty("direct.logger.mode"))){entries.add(component+":"+stage+":"+detail);return;}throw new AssertionError("init was meant to fail first");}
    public static int count(String stage){int count=0;synchronized(entries){for(String entry:entries)if(entry.startsWith("installer-direct:"+stage+":"))count++;}return count;}
    public static boolean contains(String value){synchronized(entries){for(String entry:entries)if(entry.contains(value))return true;}return false;}
}
