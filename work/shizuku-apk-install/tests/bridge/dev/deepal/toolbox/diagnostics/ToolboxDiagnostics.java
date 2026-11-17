package dev.deepal.toolbox.diagnostics;

import android.content.Context;
import java.util.*;

/** Only replaces the external diagnostics library; the exercised bridge is production code. */
public final class ToolboxDiagnostics {
    public static final List<String> entries=Collections.synchronizedList(new ArrayList<String>());
    public static void init(Context context){entries.add("diagnostics:init");}
    public static void event(String component,String event,String detail){entries.add(component+":"+event+":"+detail);}
    public static void error(String component,String event,Throwable error){entries.add(component+":"+event+":"+error.getClass().getSimpleName());}
    public static int count(String component,String event){int count=0;synchronized(entries){for(String value:entries)if(value.startsWith(component+":"+event+":"))count++;}return count;}
    public static boolean contains(String text){synchronized(entries){for(String value:entries)if(value.contains(text))return true;}return false;}
}
