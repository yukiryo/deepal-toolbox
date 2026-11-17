package dev.deepal.toolbox.installer;

import java.io.InputStream;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class InstallSession {
    interface Runner {CommandResult run(String[] args,InputStream input,long size,Control stop,long deadline)throws Exception;}
    static final class CommandResult {
        final int exitCode;final String stdout,stderr;final boolean cleanupComplete,outputComplete;
        CommandResult(int exitCode,String stdout,String stderr,boolean cleanupComplete){this(exitCode,stdout,stderr,cleanupComplete,true);}
        CommandResult(int exitCode,String stdout,String stderr,boolean cleanupComplete,boolean outputComplete){this.exitCode=exitCode;this.stdout=stdout;this.stderr=stderr;this.cleanupComplete=cleanupComplete;this.outputComplete=outputComplete;}
    }
    static final class Control {
        private volatile String reason="";
        private volatile boolean commitPending,commitStarted;
        synchronized void cancel(String value){if(reason.isEmpty())reason=value;}
        String reason(){return reason;}
        void prepareCommit(){commitPending=true;commitStarted=false;}
        void commandStarted(){if(commitPending)commitStarted=true;}
        boolean commitStarted(){return commitStarted;}
        void check(long deadline)throws Stopped{
            if(!reason.isEmpty())throw new Stopped(reason,"Stop requested",null,true);
            if(System.nanoTime()>=deadline)throw new Stopped("timeout","Deadline reached",null,true);
        }
    }
    static final class Stopped extends Exception {
        final String reason;final CommandResult result;final boolean cleanupComplete;
        Stopped(String reason,String text,CommandResult result,boolean cleanupComplete){super(text);this.reason=reason;this.result=result;this.cleanupComplete=cleanupComplete;}
    }
    static final class Result {
        String phase="failed",status="安装未完成",error="",output="";
        Integer exitCode;
        boolean cleanupComplete=true,commitStarted;
    }
    private static final Pattern CREATED=Pattern.compile("(?m)^Success: created install session \\[([0-9]+)\\]\\r?$");
    private static final Pattern FAILED=Pattern.compile("(?im)^\\s*(Failure\\b|Error\\s*:)");
    private final Runner runner;
    InstallSession(Runner runner){this.runner=runner;}
    Result install(InputStream input,long size,int user,Control stop,long timeout){
        Result result=new Result();int session=-1;boolean success=false,createAttempted=false;String stage="创建安装会话";
        long deadline=System.nanoTime()+timeout;
        try {
            if(input==null || size<=0 || user<0)throw new IllegalArgumentException("安装文件或用户无效");
            stop.check(deadline);
            createAttempted=true;
            CommandResult created=runner.run(command("install-create","-r","--user",Integer.toString(user),"-S",Long.toString(size)),null,0,stop,deadline);
            record(result,stage,created);
            session=sessionId(created);
            if(session<0){
                if(created.exitCode==0)result.cleanupComplete=false;
                throw new IllegalStateException(created.exitCode==0?"系统未返回可确认的安装会话编号，清理结果未确认":"创建安装会话失败");
            }
            stop.check(deadline);stage="写入安装包";
            CommandResult written=runner.run(command("install-write","-S",Long.toString(size),Integer.toString(session),"base.apk","-"),input,size,stop,deadline);
            record(result,stage,written);
            if(written.exitCode!=0 || failed(written) || !hasLine(written.stdout,"Success: streamed "+size+" bytes"))throw new IllegalStateException("系统未确认完整写入安装包");
            stop.check(deadline);stage="提交安装";stop.prepareCommit();
            CommandResult committed;
            try{committed=runner.run(command("install-commit",Integer.toString(session)),null,0,stop,deadline);}
            finally{result.commitStarted=stop.commitStarted();}
            record(result,stage,committed);
            if(!success(committed))throw new IllegalStateException("系统未确认安装成功");
            success=true;result.phase="succeeded";result.status="安装成功";
        }catch(Stopped stopped){
            if(stopped.result!=null){record(result,stage,stopped.result);if(session<0)session=sessionId(stopped.result);}else result.exitCode=null;
            result.cleanupComplete&=stopped.cleanupComplete;
            result.phase="cancelled".equals(stopped.reason)?"cancelled":"failed";
            result.status="cancelled".equals(result.phase)?"已停止本次安装请求":"安装未完成";
            String why="timeout".equals(stopped.reason)?"安装超时":"cancelled".equals(stopped.reason)?"已请求取消安装":"安装连接已中断";
            result.error=result.commitStarted?why+"；安装可能已完成，请检查应用列表后再决定是否重试。":why+"，未提交安装。";
            if(session<0 && createAttempted && stage.equals("创建安装会话"))result.cleanupComplete=false;
        }catch(Exception failure){
            result.phase="failed";result.status="安装失败";result.error=message(failure);
        }finally{
            try{if(input!=null)input.close();}catch(Exception close){result.cleanupComplete=false;}
            if(!success && session>=0 && !result.commitStarted){
                long cleanupDeadline=Math.min(System.nanoTime()+TimeUnit.SECONDS.toNanos(5),deadline+TimeUnit.SECONDS.toNanos(5));
                try {
                    CommandResult abandoned=runner.run(command("install-abandon",Integer.toString(session)),null,0,new Control(),cleanupDeadline);
                    append(result,"清理安装会话",abandoned);result.cleanupComplete&=success(abandoned) && abandoned.cleanupComplete;
                }catch(Exception cleanup){result.cleanupComplete=false;}
            }
            if(!result.cleanupComplete){result.error+=(result.error.isEmpty()?"":"\n")+"部分安装资源或会话的清理结果未确认，请检查系统安装状态后重试。";}
        }
        return result;
    }
    static boolean success(CommandResult result){return result!=null && result.exitCode==0 && !failed(result) && hasLine(result.stdout,"Success");}
    static String[] command(String... arguments){String[] command=new String[arguments.length+2];command[0]="/system/bin/cmd";command[1]="package";System.arraycopy(arguments,0,command,2,arguments.length);return command;}
    static int sessionId(CommandResult result){
        if(result==null || result.exitCode!=0 || failed(result))return -1;
        Matcher match=CREATED.matcher(result.stdout);if(!match.find())return -1;
        String value=match.group(1);if(match.find())return -1;
        try{return Integer.parseInt(value);}catch(NumberFormatException invalid){return -1;}
    }
    static boolean failed(CommandResult result){return !result.outputComplete || FAILED.matcher(result.stdout).find() || FAILED.matcher(result.stderr).find();}
    static boolean hasLine(String text,String line){for(String value:text.split("\\r?\\n",-1))if(value.trim().equals(line))return true;return false;}
    private static void record(Result result,String stage,CommandResult command){result.exitCode=command.exitCode;result.cleanupComplete&=command.cleanupComplete;append(result,stage,command);}
    private static void append(Result result,String stage,CommandResult command){
        result.output=limit(result.output+(result.output.isEmpty()?"":"\n")+"["+stage+"]\n"+command.stdout+(command.stderr.isEmpty()?"":"\n"+command.stderr));
    }
    static String limit(String text){
        String safe=text==null?"":text.replaceAll("[\\p{Cc}&&[^\\n\\r\\t]]","");
        return safe.length()<=32768?safe:safe.substring(0,32768)+"\n[输出已截断]";
    }
    static String message(Throwable error){while(error.getCause()!=null)error=error.getCause();String message=error.getMessage();return error.getClass().getSimpleName()+(message==null?"":": "+message);}
}
