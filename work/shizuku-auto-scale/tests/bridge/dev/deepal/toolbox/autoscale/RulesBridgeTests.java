package dev.deepal.toolbox.autoscale;
import android.app.Activity;
import android.content.ComponentName;
import android.os.Binder;
import org.json.*;
import rikka.shizuku.Shizuku;
public final class RulesBridgeTests {
    static final Activity context=new Activity();static int assertions;
    static void check(boolean result,String message){if(!result)throw new AssertionError(message);assertions++;}
    static JSONObject state(){return new JSONObject(AutoScaleBridge.state(context));}
    static final String TWO="[{\"packageName\":\"qa.app.a\",\"appLabel\":\"应用A\",\"scalePercent\":150},{\"packageName\":\"qa.app.b\",\"appLabel\":\"应用B\",\"scalePercent\":75}]";
    static JSONObject configure(String rules,boolean enabled)throws Exception{
        try{return new JSONObject((String)AutoScaleBridge.class.getMethod("configureRules",android.content.Context.class,String.class,boolean.class).invoke(null,context,rules,enabled));}
        catch(NoSuchMethodException e){throw new AssertionError("Production bridge lacks the multi-app configureRules contract",e);}
    }
    public static void main(String[] args)throws Exception{
        AutoScaleBridge.context=context;AutoScaleBridge.prefs=context.getSharedPreferences("rules-qa",0);
        AutoScaleBridge.serviceArgs=new Shizuku.UserServiceArgs(new ComponentName(context,AutoScaleUserService.class));
        if(args[0].equals("contract")){
            JSONObject result=configure(TWO,false);
            check(result.getJSONArray("rules").length()==2,"Both rules persist");check(result.getJSONArray("rules").getJSONObject(1).getInt("scalePercent")==75,"B keeps 75%, independently from A");
            check(new JSONObject(AutoScaleBridge.configJson()).getJSONArray("rules").getJSONObject(0).getInt("scalePercent")==150,"Service payload uses complete persisted rules");
        }else if(args[0].equals("migration")){
            AutoScaleBridge.prefs.edit().putString("packageName","qa.app.old").putString("appLabel","旧应用").putInt("scalePercent",137).putBoolean("enabled",true).putString("revision","legacy-revision").apply();
            JSONObject migrated=state();check(migrated.getJSONArray("rules").length()==1,"Old single app migrates");check(migrated.getJSONArray("rules").getJSONObject(0).getInt("scalePercent")==137,"Old custom percentage is lossless");check(migrated.getBoolean("enabled"),"Old enabled request survives migration");
            check(new JSONObject(AutoScaleBridge.configJson()).getString("revision").equals("legacy-revision"),"Migration retains the corresponding revision");
            configure("[]",true);AutoScaleBridge.prefs.edit().putString("packageName","qa.app.old").putInt("scalePercent",137).apply();JSONObject empty=state();check(empty.getJSONArray("rules").length()==0 && !empty.getBoolean("enabled"),"Removing final item disables and cannot resurrect legacy settings");check(new JSONObject(AutoScaleBridge.configJson()).getJSONArray("rules").length()==0,"Empty persisted array wins over deliberately stale old scalar fields");
        }else if(args[0].equals("validation")){
            configure(TWO,false);String original=AutoScaleBridge.prefs.getString("revision","");
            for(String invalid:new String[]{"{}","[null]","[{\"packageName\":\"qa.app.a\",\"scalePercent\":24}]","[{\"packageName\":\"qa.app.a\",\"scalePercent\":201}]","[{\"packageName\":\"qa.app.a\",\"scalePercent\":100.5}]","[{\"packageName\":\"qa.app.a\",\"scalePercent\":\"100\"}]","[{\"packageName\":\"qa.app.a\",\"scalePercent\":100},{\"packageName\":\"qa.app.a\",\"scalePercent\":120}]","[{\"packageName\":\"invalid\",\"scalePercent\":100}]","[{\"packageName\":\"dev.deepal.qa.connection\",\"scalePercent\":100}]"}){
                JSONObject rejected=configure(invalid,false);check(!rejected.optString("error").isEmpty(),"Invalid rules return a user-visible error: "+invalid);check(AutoScaleBridge.prefs.getString("revision","").equals(original),"Invalid input never partially saves a new revision");check(state().getJSONArray("rules").length()==2,"Invalid input retains both saved rules");
            }
            JSONObject defaults=configure("[{\"packageName\":\"qa.app.c\"}]",false);check(defaults.getJSONArray("rules").getJSONObject(0).getInt("scalePercent")==100,"New item defaults to 100, not another app's ratio");
        }else if(args[0].equals("legacy")){
            JSONObject saved=new JSONObject(AutoScaleBridge.configure(context,"qa.app.old","Old",143,false));check(saved.getJSONArray("rules").length()==1,"Legacy configure remains a single-rule wrapper");check(saved.getJSONArray("rules").getJSONObject(0).getInt("scalePercent")==143,"Legacy exact ratio persists");
            AutoScaleBridge.restore(context);check(state().getJSONArray("rules").length()==1,"Stop retains all saved rules");check(!state().getBoolean("enabled"),"Stop disables monitoring");
        }else if(args[0].equals("active")){
            configure(TWO,false);String revision=AutoScaleBridge.prefs.getString("revision","");
            long generation=AutoScaleBridge.connectionState.begin(13);AutoScaleBridge.connectionState.connected(generation);AutoScaleBridge.connection=new AutoScaleBridge.ClientConnection(generation);AutoScaleBridge.remote=new Binder();AutoScaleBridge.running=true;AutoScaleBridge.granted=true;
            AutoScaleBridge.cached=new AutoScaleBridge.ServiceSnapshot(generation,"{\"revision\":\""+revision+"\",\"enabled\":true,\"active\":true,\"activePackageName\":\"qa.app.b\",\"activeAppLabel\":\"应用B\",\"activeScalePercent\":75}");
            JSONObject active=state();check(active.getBoolean("active") && active.getString("activePackageName").equals("qa.app.b") && active.getInt("activeScalePercent")==75,"B actual activity is distinct from first legacy rule A");
            AutoScaleBridge.granted=false;JSONObject lost=state();check(!lost.getBoolean("active") && lost.optString("activePackageName").isEmpty(),"Permission loss clears active identity");
            AutoScaleBridge.granted=true;AutoScaleBridge.cached=new AutoScaleBridge.ServiceSnapshot(generation,"{\"revision\":\"stale\",\"active\":true,\"activePackageName\":\"qa.app.a\",\"activeScalePercent\":150}");
            check(!state().getBoolean("active") && state().optString("activePackageName").isEmpty(),"Unacknowledged old snapshot cannot name a new active app");
        }else if(args[0].equals("state-error")){
            AutoScaleBridge.prefs.edit().putString("rulesJson","broken").apply();JSONObject broken=state();check(!broken.optString("error").isEmpty(),"Unreadable settings must report a real error, not a successful empty list");check(!broken.has("rules"),"Failed settings decoding must not fabricate an empty saved array");
        }else throw new IllegalArgumentException(args[0]);
        System.out.println("PASS rules "+args[0]+": "+assertions+" assertions");
    }
}
