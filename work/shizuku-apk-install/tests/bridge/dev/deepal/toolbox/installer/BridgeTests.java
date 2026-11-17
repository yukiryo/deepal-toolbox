package dev.deepal.toolbox.installer;

import android.app.Activity;
import android.content.ServiceConnection;
import android.os.*;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

public final class BridgeTests {
    static int assertions;
    static final Activity context=new Activity();
    static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    static void waitFor(BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(!condition.getAsBoolean() && System.nanoTime()<end)Thread.sleep(5);check(condition.getAsBoolean(),"bounded host boundary reached its expected state");}
    static JSONObject state(){return new JSONObject(ApkInstallBridge.state(context));}
    static int clientWorkers(){int count=0;for(Thread thread:Thread.getAllStackTraces().keySet())if(thread.isAlive() && (thread.getName().equals("deepal-install-client-ipc") || thread.getName().equals("deepal-install-client-cleanup")))count++;return count;}
    static JSONObject begin(File file){return new JSONObject(ApkInstallBridge.begin(context,file.getPath()));}
    static final class Remote extends Binder {
        volatile int starts,cancels;volatile String id="",phase="installing";volatile boolean busy=true,completeOnCancel;volatile String output="",error="";volatile Integer exit;
        CountDownLatch blockCancel;final CountDownLatch cancelEntered=new CountDownLatch(1);
        protected boolean onTransact(int code,Parcel input,Parcel reply,int flags)throws RemoteException{
            input.enforceInterface(InstallerUserService.DESCRIPTOR);
            if(code==InstallerUserService.START){
                starts++;id=input.readString();long size=input.readLong();int user=input.readInt();input.readInt();ParcelFileDescriptor file=ParcelFileDescriptor.CREATOR.createFromParcel(input);input.readStrongBinder();
                check(size==3 && user==0,"the app's own user and exact source length cross Binder");
                try{check(file.getFileDescriptor().valid(),"the transferred private file descriptor is usable");file.close();}catch(IOException failure){throw new RuntimeException(failure);}
            }
            if(code==InstallerUserService.CANCEL){
                check(input.readString().equals(id),"cancellation targets the exact operation id");cancels++;cancelEntered.countDown();
                CountDownLatch gate=blockCancel;if(gate!=null)for(;;)try{gate.await();break;}catch(InterruptedException ignored){}
                busy=false;phase=completeOnCancel?"succeeded":"cancelled";if(completeOnCancel){exit=0;output="Success\n";}
            }
            reply.writeNoException();reply.writeString(new JSONObject().put("accepted",true).put("operationId",id).put("busy",busy).put("phase",phase).put("status",phase).put("error",error).put("output",output).put("exitCode",exit).put("cleanupComplete",!busy).toString());return true;
        }
    }
    static Remote connect()throws Exception{
        waitFor(()->Shizuku.connection==ApkInstallBridge.current.connection);Remote remote=new Remote();Shizuku.connection.onServiceConnected(null,remote);waitFor(()->remote.starts==1);return remote;
    }
    public static void main(String[] args)throws Exception{
        boolean diagnostics=args.length>0 && args[0].equals("diagnostics");
        File root=context.getCacheDir();root.mkdirs();File apk=new File(root,"own-fixture.apk"),empty=new File(root,"empty.apk"),outside=new File(root.getParentFile(),"outside-fixture.apk");
        Files.write(apk.toPath(),new byte[]{1,2,3});Files.write(empty.toPath(),new byte[0]);Files.write(outside.toPath(),new byte[]{1,2,3});
        try {
            check(!state().optBoolean("busy",true) && Shizuku.binds==0,"reading state does not bind any UserService");
            Shizuku.granted=false;ApkInstallBridge.requestPermission(context);
            check(Shizuku.permissionCode==6204 && Shizuku.binds==0,"requesting install authorization is independent of monitoring");
            check(!begin(apk).optBoolean("accepted",true) && Shizuku.binds==0,"no installation starts without authorization");
            Shizuku.granted=true;Shizuku.version=12;
            check(!state().optBoolean("supported",true) && !begin(apk).optBoolean("accepted",true),"old Shizuku API cannot start the Context-based service");Shizuku.version=13;
            check(!begin(outside).optBoolean("accepted",true),"an APK outside app cache is refused");
            check(!begin(empty).optBoolean("accepted",true),"an empty file cannot start a session");
            JSONObject first=begin(apk);String id=first.optString("operationId");waitFor(()->Shizuku.binds==1);
            check(first.optBoolean("accepted",false) && first.optBoolean("busy",false),"begin reserves one asynchronous operation");
            check(!begin(apk).optBoolean("accepted",true) && state().optString("operationId").equals(id) && Shizuku.binds==1,"duplicate begin preserves the one active operation");
            ServiceConnection old=Shizuku.connection;SystemClock.offset+=35001;ApkInstallBridge.tick(ApkInstallBridge.current);waitFor(()->!state().optBoolean("busy",true));
            check(state().optString("phase").equals("failed") && Shizuku.binds==1 && Shizuku.removed,"no-callback timeout terminates and removes only this install service");
            check(Shizuku.detached,"cleanup also clears the official API's retained client connection record");
            if(diagnostics){
                check(ToolboxDiagnostics.count("installer","bind_timeout")==1,"real connection deadline is recorded");
                check(ToolboxDiagnostics.count("installer","terminal")>=1,"failed install terminal result is recorded");
                check(ToolboxDiagnostics.contains("phase=failed"),"failure phase crosses the production diagnostics boundary");
            }
            Remote late=new Remote();old.onServiceConnected(null,late);Thread.sleep(30);check(late.starts==0,"late callback from the expired operation cannot send a file");

            begin(apk);Remote remote=connect();ServiceConnection connection=Shizuku.connection;connection.onServiceConnected(null,remote);Thread.sleep(30);
            check(remote.starts==1,"duplicate service callbacks do not repeat installation");
            check(ApkInstallBridge.current.file==null,"the client closes its local fd after the Binder transfer");
            remote.busy=false;remote.phase="succeeded";remote.output="Success\n";remote.exit=0;ApkInstallBridge.tick(ApkInstallBridge.current);waitFor(()->!state().optBoolean("busy",true));
            check(state().optString("phase").equals("succeeded") && state().optInt("exitCode",-1)==0 && state().optBoolean("cleanupComplete",false),"actual terminal success is retained after helper cleanup");
            if(diagnostics){
                check(ToolboxDiagnostics.count("installer","bind_connected")==1 && ToolboxDiagnostics.count("installer","start_request")==1,"actual connection and START request are recorded once");
                check(ToolboxDiagnostics.contains("exit=0"),"successful service exit code is recorded");
                int responses=ToolboxDiagnostics.count("installer","service_response");
                for(int n=0;n<5;n++){state();ApkInstallBridge.tick(ApkInstallBridge.current);}
                check(ToolboxDiagnostics.count("installer","service_response")==responses,"terminal polling cannot repeat service responses");
                check(!ToolboxDiagnostics.contains(apk.getPath()) && !ToolboxDiagnostics.contains("Success"),"logs omit private APK paths and command output");
            }

            begin(apk);remote=connect();String active=state().optString("operationId");
            check(!new JSONObject(ApkInstallBridge.cancel(context,"old-operation")).optBoolean("accepted",true) && remote.cancels==0,"an old cancel cannot affect a newer installation");
            ApkInstallBridge.cancel(context,active);waitFor(()->!state().optBoolean("busy",true));
            check(remote.cancels==1 && state().optString("phase").equals("cancelled") && state().optBoolean("cleanupComplete",false),"cancel waits for the service's cleanup acknowledgment");

            begin(apk);remote=connect();remote.completeOnCancel=true;active=state().optString("operationId");ApkInstallBridge.cancel(context,active);waitFor(()->!state().optBoolean("busy",true));
            check(state().optString("phase").equals("succeeded") && state().optInt("exitCode",-1)==0,"confirmed success wins a cancellation request that arrived after commit");

            CountDownLatch blocked=new CountDownLatch(1);Shizuku.blockBind=blocked;int before=Shizuku.binds;
            try {
                begin(apk);waitFor(()->Shizuku.binds==before+1);
                SystemClock.offset+=35001;ApkInstallBridge.tick(ApkInstallBridge.current);waitFor(()->!state().optBoolean("busy",true));
                check(Shizuku.binds==before+1,"a blocked bind worker cannot hide the external connection deadline");
                for(int attempt=0;attempt<20;attempt++)check(!begin(apk).optBoolean("accepted",true),"a nonreturning old Binder call rejects retries instead of adding executors or queue entries");
                check(clientWorkers()<=2 && Shizuku.binds==before+1,"repeated begin cannot increase the fixed client worker count");
                check(state().optBoolean("granted",false) && !state().optBoolean("busy",true),"permissions and the prior terminal result remain readable while Binder is blocked");
            }finally{
                blocked.countDown();Shizuku.blockBind=null;
                if(state().optBoolean("busy",false))ApkInstallBridge.cancel(context,state().optString("operationId"));
            }
            Thread.sleep(80);

            begin(apk);remote=connect();Remote blockedRemote=remote;blockedRemote.blockCancel=new CountDownLatch(1);
            try {
                ApkInstallBridge.cancel(context,state().optString("operationId"));waitFor(()->blockedRemote.cancelEntered.getCount()==0);
                SystemClock.offset+=5001;ApkInstallBridge.tick(ApkInstallBridge.current);waitFor(()->!state().optBoolean("busy",true));
                for(int attempt=0;attempt<20;attempt++)check(!begin(apk).optBoolean("accepted",true),"a nonreturning cleanup Binder call also rejects retries");
                check(clientWorkers()<=2 && state().optBoolean("granted",false),"cleanup blocking cannot grow workers or prevent permission reads");
            }finally{blockedRemote.blockCancel.countDown();}
            Thread.sleep(80);

            InstallerUserService service=new InstallerUserService(context);Parcel in=Parcel.obtain(),out=Parcel.obtain();in.writeInterfaceToken(InstallerUserService.DESCRIPTOR);Binder.caller=10008;boolean denied=false;
            try{service.onTransact(InstallerUserService.STATE,in,out,0);}catch(SecurityException expected){denied=true;}finally{Binder.caller=10007;}
            check(denied,"a different app UID cannot control the privileged helper");
            ParcelFileDescriptor wrongUser=ParcelFileDescriptor.open(apk,ParcelFileDescriptor.MODE_READ_ONLY);boolean refused=false;
            try{service.start(java.util.UUID.randomUUID().toString(),wrongUser,3,1,new Binder());}catch(IllegalArgumentException expected){refused=true;}
            check(refused && wrongUser.closed,"a caller-supplied user mismatch is refused and its descriptor closed");
            ParcelFileDescriptor wrongSize=ParcelFileDescriptor.open(apk,ParcelFileDescriptor.MODE_READ_ONLY);refused=false;
            try{service.start(java.util.UUID.randomUUID().toString(),wrongSize,4,0,new Binder());}catch(IllegalArgumentException expected){refused=true;}
            check(refused && wrongSize.closed,"the privileged helper independently validates exact regular-file size");
            // Execute the official Shizuku server's actual destroy code against the production service.
            ParcelFileDescriptor held=ParcelFileDescriptor.open(apk,ParcelFileDescriptor.MODE_READ_ONLY);
            InstallerUserService.Job pending=new InstallerUserService.Job(java.util.UUID.randomUUID().toString(),held,3,new Binder());service.current=pending;
            rikka.shizuku.server.UserServiceRecord record=new rikka.shizuku.server.UserServiceRecord(14,false){public void removeSelf(){}};
            record.service=service;Binder.caller=2000;android.os.Process.uid=2000;
            try{record.destroy();}finally{Binder.caller=10007;android.os.Process.uid=10007;held.close();}
            check(service.destroying && pending.control.reason().equals("client-dead"),"the official token-bearing destroy transaction reaches cleanup in the production helper");
            Shizuku.running=false;ApkInstallBridge.requestPermission(context);
            check(state().optString("error").contains("启动 Shizuku"),"a fresh authorization action is not hidden by historical terminal errors");Shizuku.running=true;
            check(ParcelFileDescriptor.FILES.isEmpty(),"all host-side source and transferred descriptors were closed");
            if(diagnostics){
                check(ToolboxDiagnostics.count("installer","cancel_request")>=2,"explicit cancellation is recorded");
                check(ToolboxDiagnostics.count("installer","cleanup_timeout")>=1,"blocked cleanup deadline is recorded");
                check(ToolboxDiagnostics.count("installer","permission_request")==1,"permission action is recorded once");
                check(ToolboxDiagnostics.count("installer","environment_changed")<25,"permission/environment polling is deduplicated");
            }
            System.out.println("ApkInstallBridge/InstallerUserService: "+assertions+" assertions passed");
        }finally{Files.deleteIfExists(apk.toPath());Files.deleteIfExists(empty.toPath());Files.deleteIfExists(outside.toPath());}
    }
}
