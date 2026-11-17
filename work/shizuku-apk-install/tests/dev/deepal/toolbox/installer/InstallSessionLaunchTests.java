package dev.deepal.toolbox.installer;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Real process-launch boundaries distinguish a requested commit from one actually started. */
public final class InstallSessionLaunchTests {
    static int assertions;
    static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    static final class Boundary {
        final List<String> launched=new ArrayList<>();final List<Process> children=new ArrayList<>();
        final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        boolean failCommit,cancelAtEntry,cancelAfterLaunch;
        InstallSession.Result run(){
            InstallSession.Control control=new InstallSession.Control();
            PmProcessRunner process=new PmProcessRunner(args->{
                String command=args[1].equals("package")?args[2]:args[1];launched.add(command);
                if(command.equals("install-commit") && failCommit)throw new IOException("commit executable did not start");
                String java=new File(System.getProperty("java.home"),"bin/java").getPath();
                Process child=new ProcessBuilder(java,"-cp",System.getProperty("java.class.path"),InstallSessionLaunchTests.class.getName(),"child",command,cancelAfterLaunch?"sleep":"normal").start();children.add(child);
                if(command.equals("install-commit") && cancelAfterLaunch)timer.schedule(()->control.cancel("cancelled"),200,TimeUnit.MILLISECONDS);
                return child;
            });
            InstallSession.Runner boundary=(args,input,size,stop,deadline)->{
                String command=args[1].equals("package")?args[2]:args[1];
                if(command.equals("install-commit") && cancelAtEntry)stop.cancel("cancelled");
                return process.run(args,input,size,stop,deadline);
            };
            try{return new InstallSession(boundary).install(new ByteArrayInputStream(new byte[]{1,2,3}),3,0,control,TimeUnit.SECONDS.toNanos(8));}
            finally{timer.shutdownNow();for(Process child:children)check(!child.isAlive(),"the launched host command was reaped");}
        }
    }
    public static void main(String[] args)throws Exception{
        if(args.length>0){
            String command=args[1];
            if(command.equals("install-create"))System.out.println("Success: created install session [42]");
            else if(command.equals("install-write")){int count=0;while(System.in.read()!=-1)count++;System.out.println("Success: streamed "+count+" bytes");}
            else if(command.equals("install-commit") && args[2].equals("sleep"))Thread.sleep(10000);
            else System.out.println("Success");return;
        }
        Boundary boundary=new Boundary();boundary.failCommit=true;InstallSession.Result result=boundary.run();
        check(!result.commitStarted && result.phase.equals("failed"),"an IOException before the real commit launch does not mark the session committed");
        check(boundary.launched.equals(Arrays.asList("install-create","install-write","install-commit","install-abandon")),"a commit launch failure abandons the known uncommitted session");
        check(result.cleanupComplete && !result.error.contains("可能已完成"),"a never-started commit does not invent an uncertain installed result");

        boundary=new Boundary();boundary.cancelAtEntry=true;result=boundary.run();
        check(!result.commitStarted && result.phase.equals("cancelled") && result.error.contains("未提交"),"cancel at the production commit runner entry is still pre-commit");
        check(boundary.launched.equals(Arrays.asList("install-create","install-write","install-abandon")),"cancel before launcher entry skips commit and abandons");

        boundary=new Boundary();boundary.cancelAfterLaunch=true;result=boundary.run();
        check(result.commitStarted && result.phase.equals("cancelled") && result.error.contains("可能已完成"),"a real started commit interrupted later preserves the unknown-result boundary");
        check(boundary.launched.equals(Arrays.asList("install-create","install-write","install-commit")),"a started commit is not automatically abandoned or repeated");
        System.out.println("InstallSessionLaunch: "+assertions+" assertions passed");
    }
}
