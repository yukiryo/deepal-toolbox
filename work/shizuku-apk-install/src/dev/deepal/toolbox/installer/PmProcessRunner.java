package dev.deepal.toolbox.installer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

final class PmProcessRunner implements InstallSession.Runner {
    interface Launcher {Process start(String[] args)throws Exception;}
    private final Launcher launcher;
    PmProcessRunner(){this(args->new ProcessBuilder(args).start());}
    PmProcessRunner(Launcher launcher){this.launcher=launcher;}
    static ExecutorService threads(int count,String name){return Executors.newFixedThreadPool(count,r->{Thread thread=new Thread(r,name);thread.setDaemon(true);return thread;});}
    static final class Capture {
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream();boolean truncated;
        synchronized void append(byte[] data,int count){int kept=Math.min(count,16384-bytes.size());if(kept>0)bytes.write(data,0,kept);if(kept<count)truncated=true;}
        synchronized String text(){return new String(bytes.toByteArray(),StandardCharsets.UTF_8)+(truncated?"\n[输出已截断]":"");}
        synchronized boolean complete(){return !truncated;}
    }
    public InstallSession.CommandResult run(String[] args,InputStream input,long size,InstallSession.Control stop,long deadline)throws Exception{
        stop.check(deadline);
        final Process process=launcher.start(args.clone());
        // The transaction may be irreversible only once the real command process exists.
        stop.commandStarted();
        final Capture stdout=new Capture(),stderr=new Capture();
        final ExecutorService io=threads(3,"deepal-install-pipe");
        Future<?> output=io.submit(()->{drain(process.getInputStream(),stdout);return null;});
        Future<?> errors=io.submit(()->{drain(process.getErrorStream(),stderr);return null;});
        Future<?> writer=io.submit(()->{copy(input,size,process.getOutputStream());return null;});
        Exception failure=null;Integer exit=null;
        try {
            for(;;){
                stop.check(deadline);
                if(writer.isDone())await(writer,stop,deadline);
                long remaining=deadline-System.nanoTime();
                if(remaining<=0)stop.check(deadline);
                if(process.waitFor(Math.max(1,Math.min(remaining,TimeUnit.MILLISECONDS.toNanos(40))),TimeUnit.NANOSECONDS))break;
            }
            exit=process.exitValue();
            await(writer,stop,deadline);await(output,stop,deadline);await(errors,stop,deadline);
        }catch(Exception problem){failure=problem;}
        boolean clean=cleanup(process,io,new Future<?>[]{writer,output,errors},Math.min(System.nanoTime()+TimeUnit.SECONDS.toNanos(1),deadline+TimeUnit.SECONDS.toNanos(5)));
        if(exit==null){try{exit=process.exitValue();}catch(IllegalThreadStateException stillRunning){}}
        InstallSession.CommandResult result=exit==null?null:new InstallSession.CommandResult(exit,stdout.text(),stderr.text(),clean,stdout.complete() && stderr.complete());
        if(failure instanceof InstallSession.Stopped){InstallSession.Stopped stopped=(InstallSession.Stopped)failure;throw new InstallSession.Stopped(stopped.reason,stopped.getMessage(),result,clean);}
        if(failure!=null)throw failure;
        if(result==null)throw new IOException("安装进程退出状态未确认");
        return result;
    }
    static void copy(InputStream input,long expected,OutputStream output)throws IOException{
        try(OutputStream sink=output){
            if(input==null)return;
            byte[] buffer=new byte[65536];long remaining=expected;
            while(remaining>0){int count=input.read(buffer,0,(int)Math.min(buffer.length,remaining));if(count<0)throw new IOException("安装文件提前结束");if(count==0)continue;sink.write(buffer,0,count);remaining-=count;}
            if(input.read()!=-1)throw new IOException("安装文件大小发生变化");sink.flush();
        }
    }
    static void drain(InputStream input,Capture capture)throws IOException{try(InputStream source=input){byte[] buffer=new byte[8192];int count;while((count=source.read(buffer))!=-1)capture.append(buffer,count);}}
    static void await(Future<?> future,InstallSession.Control stop,long deadline)throws Exception{
        for(;;){
            stop.check(deadline);
            try{future.get(Math.max(1,Math.min(deadline-System.nanoTime(),TimeUnit.MILLISECONDS.toNanos(40))),TimeUnit.NANOSECONDS);return;}
            catch(TimeoutException wait){/* the operation clock, not a blocking stream, owns the deadline */}
            catch(ExecutionException failed){Throwable cause=failed.getCause();if(cause instanceof Exception)throw (Exception)cause;throw new IOException("安装管道失败",cause);}
        }
    }
    static boolean cleanup(Process process,ExecutorService io,Future<?>[] futures,long deadline){
        ExecutorService closer=threads(1,"deepal-install-cleanup");
        Future<Boolean> task=closer.submit(()->{
            if(process.isAlive()){process.destroyForcibly();process.waitFor(Math.max(1,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);}
            close(process.getOutputStream());close(process.getInputStream());close(process.getErrorStream());
            for(Future<?> future:futures)if(!future.isDone())future.cancel(true);
            io.shutdownNow();long remaining=deadline-System.nanoTime();boolean stopped=io.isTerminated() || remaining>0 && io.awaitTermination(remaining,TimeUnit.NANOSECONDS);
            return !process.isAlive() && stopped;
        });
        try{return task.get(Math.max(1,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);}
        catch(Exception notConfirmed){io.shutdownNow();return false;}
        finally{closer.shutdown();}
    }
    static void close(Closeable stream){try{stream.close();}catch(Exception ignored){}}
}
