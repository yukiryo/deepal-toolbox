package dev.deepal.toolbox.installer;
import android.app.Activity;
import android.content.*;
import android.content.pm.*;
import android.os.Build;
import org.json.JSONObject;
import org.lsposed.hiddenapibypass.HiddenApiBypass;
import rikka.shizuku.Shizuku;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

public final class DirectPlatformTests {
    static int assertions;
    static void check(boolean condition,String why){assertions++;if(!condition)throw new AssertionError(why);}
    static void await(BooleanSupplier condition,String why)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);while(!condition.getAsBoolean() && System.nanoTime()<end)Thread.sleep(5);check(condition.getAsBoolean(),why);}
    static final Activity context=new Activity();
    static JSONObject state(){return new JSONObject(DirectApkInstallBridge.state(context));}
    static int logged(String stage){try{return (Integer)Class.forName("dev.deepal.toolbox.diagnostics.ToolboxDiagnostics").getMethod("count",String.class).invoke(null,stage);}catch(Exception failure){throw new AssertionError(failure);}}
    static boolean loggedText(String text){try{return (Boolean)Class.forName("dev.deepal.toolbox.diagnostics.ToolboxDiagnostics").getMethod("contains",String.class).invoke(null,text);}catch(Exception failure){throw new AssertionError(failure);}}
    public static void main(String[] args)throws Exception{
        // A wrong API gate would initialize/call the unsupported direct backend on older Android.
        Build.VERSION.SDK_INT=26;check(DirectApkInstallBridge.state(context).equals("legacy-state"),"API26 preserves the original state interface");
        DirectApkInstallBridge.requestPermission(context);check(ApkInstallBridge.permissions==1,"API26 preserves the original permission request");
        check(DirectApkInstallBridge.begin(context,"same-private-file").equals("legacy-begin:same-private-file"),"API26 passes the chosen input to the original backend");
        check(DirectApkInstallBridge.cancel(context,"same-operation").equals("legacy-cancel:same-operation"),"API26 preserves operation-specific cancellation");
        Build.VERSION.SDK_INT=33;DirectApkInstallBridge.state(context);check(ApkInstallBridge.states==2 && HiddenApiBypass.calls==0 && FakeSystem.creates==0,"API33 still delegates without hidden-API initialization or session creation");

        Build.VERSION.SDK_INT=34;
        check(state().optBoolean("granted",false) && !state().optBoolean("busy",true) && FakeSystem.creates==0,"reading Android14 state never creates or binds an installation");
        Shizuku.granted=false;DirectApkInstallBridge.requestPermission(context);check(Shizuku.permissionCode==6204 && FakeSystem.creates==0,"Android14 authorization is the original official request, with no installation");Shizuku.granted=true;
        File cache=context.getCacheDir();cache.mkdirs();File apk=new File(cache,"owned-direct-fixture.apk"),outside=new File(cache.getParentFile(),"outside-direct.apk");
        Files.write(apk.toPath(),new byte[]{2,4,6});Files.write(outside.toPath(),new byte[]{3});
        try {
            JSONObject refused=new JSONObject(DirectApkInstallBridge.begin(context,outside.getPath()));
            check(!refused.optBoolean("accepted",true) && FakeSystem.creates==0,"an outside source is rejected before any system session");
            FakeSystem.autoResult=true;
            JSONObject begin=new JSONObject(DirectApkInstallBridge.begin(context,apk.getPath()));
            check(begin.optBoolean("accepted",false),"explicit Android14 install is accepted");await(()->!state().optBoolean("busy",true),"Android14 direct port reaches the actual engine terminal result");
            check(state().optString("phase").equals("succeeded") && state().optBoolean("cleanupComplete",false),"the system's matching callback produces success through the complete direct path");
            check(Arrays.equals(FakeSystem.bytes.toByteArray(),new byte[]{2,4,6}) && FakeSystem.fsyncs==1,"the private source fd writes only the selected bytes and is fsynced");
            check(FakeSystem.user==0 && "com.android.shell".equals(FakeSystem.installer) && FakeSystem.tag==null,"the shell installer identity and caller's own user reach the Android boundary");
            check(FakeSystem.flags==2 && FakeSystem.size==3 && "base.apk".equals(FakeSystem.entry),"existing replace-only semantics and the exact session length are retained");
            check(FakeSystem.opens==1 && FakeSystem.commits==1 && FakeSystem.sessionCalls==1 && FakeSystem.closes==1,"all three Binder layers were privileged and the session is closed once");
            for(String prefix:HiddenApiBypass.prefixes)check(!prefix.equals("L") && !prefix.isEmpty(),"hidden-API exemptions are scoped to installation framework classes");
            check(android.os.ParcelFileDescriptor.FILES.isEmpty(),"private file descriptors are all closed after direct installation");
            if("records".equals(System.getProperty("direct.logger.mode"))){
                await(()->logged("package_installer_connected")==1,"real direct package-installer connection is recorded");
                await(()->logged("commit_returned")==1 && logged("system_callback")==1,"actual commit return and system callback are recorded");
                await(()->logged("terminal")>=1,"the direct terminal result reaches the logger");
                int environment=logged("environment_changed");for(int n=0;n<10;n++)state();
                check(logged("environment_changed")==environment,"unchanged environment polling must not flood diagnostics");
                check(!loggedText(apk.getPath()) && !loggedText("Success"),"direct diagnostics omit private paths and installation output");
            }

            FakeSystem.autoResult=false;
            check(new JSONObject(DirectApkInstallBridge.begin(context,apk.getPath())).optBoolean("accepted",false),"a later direct operation starts after all original worker calls returned");
            await(()->FakeSystem.commits==2,"the callback-type fixture waits for system completion");
            FakeSystem.send(new Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID,811).putExtra(PackageInstaller.EXTRA_STATUS,"0"));
            FakeSystem.send(new Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID,"811").putExtra(PackageInstaller.EXTRA_STATUS,0));
            FakeSystem.send(new Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID,811));
            check(state().optBoolean("busy",false),"missing and wrong-type callback fields are ignored instead of ending this operation");
            FakeSystem.send(811,0,"Success after malformed callbacks");await(()->!state().optBoolean("busy",true),"a later correctly typed system callback is still accepted");
            check(state().optString("phase").equals("succeeded"),"malformed callback fields cannot poison the real matching success");

            AndroidDirectInstallPort port=new AndroidDirectInstallPort(context);boolean denied=false;
            try{port.createSession(3,1);}catch(SecurityException expected){denied=true;}
            check(denied && FakeSystem.creates==2,"a caller-selected different Android user is refused before creation");
            Shizuku.uid=10007;denied=false;try{port.createSession(3,0);}catch(SecurityException expected){denied=true;}finally{Shizuku.uid=2000;}
            check(denied && FakeSystem.creates==2,"an unexpected Shizuku uid cannot impersonate the shell installer");
            HiddenApiBypass.allowed=false;boolean failed=false;try{port.createSession(3,0);}catch(IllegalStateException expected){failed=true;}finally{HiddenApiBypass.allowed=true;}
            check(failed && FakeSystem.creates==2,"a refused hidden-API setup safely fails before creating an unknown transaction");
            if("records".equals(System.getProperty("direct.logger.mode"))){
                HiddenApiBypass.allowed=false;
                try{
                    check(new JSONObject(DirectApkInstallBridge.begin(context,apk.getPath())).optBoolean("accepted",false),"a diagnostic failure exercise uses the real selected-source direct path");
                    await(()->!state().optBoolean("busy",true),"the real direct interface failure reaches its bounded terminal result");
                    await(()->logged("failure")>=1 && loggedText("系统未开放直接安装所需接口"),"the production engine failure and actual terminal error are recorded");
                    check(state().optString("phase").equals("failed") && FakeSystem.creates==2,"logging cannot change a rejected system-interface operation into an installation");
                }finally{HiddenApiBypass.allowed=true;}
            }
        }finally{Files.deleteIfExists(apk.toPath());Files.deleteIfExists(outside.toPath());}
        String loggerMode=System.getProperty("direct.logger.mode");
        if(loggerMode!=null)await(()->Boolean.getBoolean("direct.logger.called"),"the optional logger was invoked, and its "+loggerMode+" behavior did not alter installation");
        System.out.println("Direct Android port/JNI dispatch (logger="+(loggerMode==null?"absent":loggerMode)+"): "+assertions+" assertions passed");
    }
}
