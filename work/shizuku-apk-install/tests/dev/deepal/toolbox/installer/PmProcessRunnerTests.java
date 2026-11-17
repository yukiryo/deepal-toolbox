package dev.deepal.toolbox.installer;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Real child processes exercise the production stdin/output/deadline code without Android or ADB. */
public final class PmProcessRunnerTests {
    static int assertions;
    static final List<Process> children=Collections.synchronizedList(new ArrayList<Process>());
    static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    static PmProcessRunner runner(final String mode){
        return new PmProcessRunner(args->{
            String java=new File(System.getProperty("java.home"),"bin/java").getPath();
            Process child=new ProcessBuilder(java,"-cp",System.getProperty("java.class.path"),PmProcessRunnerTests.class.getName(),"child",mode).start();children.add(child);return child;
        });
    }
    static long deadline(long millis){return System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(millis);}
    public static void main(String[] args)throws Exception{
        if(args.length>0){child(args[1]);return;}
        byte[] bytes=new byte[65536];Arrays.fill(bytes,(byte)0x5a);
        InstallSession.CommandResult result=runner("copy").run(new String[]{"fixed"},new ByteArrayInputStream(bytes),bytes.length,new InstallSession.Control(),deadline(5000));
        check(result.exitCode==0 && result.stdout.contains("bytes=65536"),"all APK bytes cross the real child stdin");
        check(result.stderr.length()<20000 && result.stderr.contains("截断"),"stderr is drained concurrently and storage is bounded");
        check(result.cleanupComplete,"normal child streams are closed and process exited");

        result=runner("failure").run(new String[]{"fixed"},null,0,new InstallSession.Control(),deadline(5000));
        check(result.exitCode==7 && result.stderr.contains("INSTALL_FAILED_TEST"),"real nonzero exit and stderr are preserved");
        boolean shortInput=false;
        try{runner("copy").run(new String[]{"fixed"},new ByteArrayInputStream(new byte[]{1}),2,new InstallSession.Control(),deadline(5000));}catch(IOException expected){shortInput=true;}
        check(shortInput,"an incomplete private file cannot be reported as fully copied");
        boolean extraInput=false;
        try{runner("copy").run(new String[]{"fixed"},new ByteArrayInputStream(new byte[]{1,2}),1,new InstallSession.Control(),deadline(5000));}catch(IOException expected){extraInput=true;}
        check(extraInput,"a changing private file cannot silently exceed its announced size");

        long started=System.nanoTime();boolean timedOut=false;
        try{runner("sleep").run(new String[]{"fixed"},null,0,new InstallSession.Control(),deadline(250));}
        catch(InstallSession.Stopped expected){timedOut=expected.reason.equals("timeout");}
        check(timedOut && TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)<2500,"a blocked pm process is bounded by its deadline");

        InstallSession.Control control=new InstallSession.Control();
        ScheduledExecutorService cancel=Executors.newSingleThreadScheduledExecutor();cancel.schedule(()->control.cancel("cancelled"),250,TimeUnit.MILLISECONDS);
        started=System.nanoTime();boolean cancelled=false;
        try{runner("noread").run(new String[]{"fixed"},new ByteArrayInputStream(new byte[8*1024*1024]),8*1024*1024,control,deadline(5000));}
        catch(InstallSession.Stopped expected){cancelled=expected.reason.equals("cancelled");}
        finally{cancel.shutdownNow();}
        check(cancelled && TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)<2500,"cancel stops a child with its stdin pipe blocked");
        for(Process child:children)check(!child.isAlive(),"the owned host child was reaped");
        System.out.println("PmProcessRunner: "+assertions+" assertions passed");
    }
    static void child(String mode)throws Exception{
        if(mode.equals("failure")){System.err.println("Failure [INSTALL_FAILED_TEST]");System.exit(7);}
        if(mode.equals("sleep") || mode.equals("noread")){Thread.sleep(10000);return;}
        byte[] output=new byte[128*1024];Arrays.fill(output,(byte)'x');System.err.write(output);System.err.flush();
        int total=0,n;byte[] bytes=new byte[8192];while((n=System.in.read(bytes))!=-1)total+=n;
        System.out.println("bytes="+total);System.out.println("Success");
    }
}
