package dev.deepal.toolbox.installer;

import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Host tests execute the production transaction coordinator, with only the OS command boundary replaced. */
public final class InstallSessionTests {
    static int assertions;
    static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    static final class Source extends ByteArrayInputStream {
        boolean closed;
        Source(){super(new byte[]{1,2,3});}
        @Override public void close()throws IOException{closed=true;super.close();}
    }
    static final class Commands implements InstallSession.Runner {
        final List<String[]> calls=new ArrayList<>();
        final Queue<InstallSession.CommandResult> results=new ArrayDeque<>();
        InstallSession.Control control;
        int cancelAfter=-1,throwAt=-1;
        boolean sawPrivateInput;
        Commands add(int exit,String text){results.add(new InstallSession.CommandResult(exit,text,"",true));return this;}
        public InstallSession.CommandResult run(String[] args,InputStream input,long size,InstallSession.Control stop,long deadline)throws Exception{
            calls.add(args.clone());
            if(input!=null){sawPrivateInput=Arrays.equals(new byte[]{1,2,3},read(input));check(size==3,"the fd's exact byte count accompanies stdin");}
            stop.commandStarted();
            if(calls.size()==throwAt)throw new InstallSession.Stopped("timeout","timed out",null,true);
            InstallSession.CommandResult result=results.isEmpty()?new InstallSession.CommandResult(0,"Success\n","",true):results.remove();
            if(calls.size()==cancelAfter)control.cancel("cancelled");
            return result;
        }
        static byte[] read(InputStream in)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8];int n;while((n=in.read(b))!=-1)out.write(b,0,n);return out.toByteArray();}
    }
    static InstallSession.Result run(Commands commands,Source source){
        InstallSession.Control stop=new InstallSession.Control();commands.control=stop;
        return new InstallSession(commands).install(source,3,7,stop,TimeUnit.SECONDS.toNanos(120));
    }
    static Commands normal(){return new Commands().add(0,"Success: created install session [42]\n").add(0,"Success: streamed 3 bytes\n").add(0,"Success\n");}
    public static void main(String[] args)throws Exception{
        Source source=new Source();Commands commands=normal();InstallSession.Result result=run(commands,source);
        check(result.phase.equals("succeeded"),"all three exact pm results are required for success");
        check(result.exitCode!=null && result.exitCode==0,"success contains the actual commit exit status");
        check(source.closed && result.cleanupComplete,"the supplied private source is always closed");
        check(commands.sawPrivateInput,"APK bytes are streamed to install-write");
        check(Arrays.equals(commands.calls.get(0),new String[]{"/system/bin/cmd","package","install-create","-r","--user","7","-S","3"}),"create argv directly owns cmd, is fixed and scoped to the calling user");
        check(Arrays.equals(commands.calls.get(1),new String[]{"/system/bin/cmd","package","install-write","-S","3","42","base.apk","-"}),"write uses stdin and no file path");
        check(Arrays.equals(commands.calls.get(2),new String[]{"/system/bin/cmd","package","install-commit","42"}),"only the parsed numeric session is committed");

        commands=new Commands().add(0,"Success: created install session [42];echo injected\n");source=new Source();result=run(commands,source);
        check(result.phase.equals("failed") && commands.calls.size()==1,"malformed session output cannot reach commit");
        check(!result.cleanupComplete && source.closed,"unknown session ids preserve the cleanup uncertainty");

        commands=new Commands().add(0,"Success: created install session [2147483648]\n");result=run(commands,new Source());
        check(result.phase.equals("failed") && commands.calls.size()==1,"overflowing session ids are refused");
        commands=new Commands().add(0,"Success: created install session [1]\nSuccess: created install session [2]\n");result=run(commands,new Source());
        check(result.phase.equals("failed") && commands.calls.size()==1,"ambiguous session ids are refused");

        commands=new Commands().add(1,"Success: created install session [42]\n");result=run(commands,new Source());
        check(result.phase.equals("failed") && result.exitCode==1 && commands.calls.size()==1,"nonzero create cannot be called success");
        commands=new Commands().add(0,"Success: created install session [42]\n").add(0,"Success: streamed 2 bytes\n");result=run(commands,new Source());
        check(result.phase.equals("failed") && commands.calls.size()==3,"wrong streamed byte count triggers abandon");
        check(commands.calls.get(2)[2].equals("install-abandon"),"failed write does not commit");

        commands=normal();commands.cancelAfter=1;result=run(commands,new Source());
        check(result.phase.equals("cancelled"),"cancellation before the write is reported");
        check(commands.calls.size()==2 && commands.calls.get(1)[2].equals("install-abandon"),"created session is abandoned after cancellation");
        commands=normal();commands.cancelAfter=2;result=run(commands,new Source());
        check(result.phase.equals("cancelled") && commands.calls.size()==3 && commands.calls.get(2)[2].equals("install-abandon"),"cancel after copy cannot race into commit");

        commands=normal();commands.throwAt=2;result=run(commands,new Source());
        check(result.phase.equals("failed") && result.error.contains("超时"),"copy timeout is bounded and explicit");
        check(commands.calls.size()==3 && commands.calls.get(2)[2].equals("install-abandon"),"copy timeout abandons the known session");
        commands=normal();commands.throwAt=3;result=run(commands,new Source());
        check(result.phase.equals("failed") && result.error.contains("可能已完成"),"timeout after commit preserves unknown installation result");
        check(commands.calls.size()==3,"an uncertain commit is never automatically retried or abandoned");

        commands=new Commands().add(0,"Success: created install session [42]\n").add(0,"Success: streamed 3 bytes\n").add(1,"Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]\n");result=run(commands,new Source());
        check(result.phase.equals("failed") && result.output.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") && result.exitCode==1,"actual PackageInstaller failure is retained");
        commands=new Commands().add(0,"Success: created install session [42]\n").add(0,"Success: streamed 3 bytes\n").add(0,"Installation Success maybe\n");result=run(commands,new Source());
        check(result.phase.equals("failed"),"a substring containing Success does not confirm installation");
        commands=new Commands().add(0,"Success: created install session [42]\n").add(0,"Success: streamed 3 bytes\n").add(0,"Success\nFailure [broken]\n");result=run(commands,new Source());
        check(result.phase.equals("failed"),"conflicting failure output cannot confirm installation");

        commands=new Commands().add(0,"Success: created install session [42]\n").add(1,"Failure [write]\n").add(1,"Failure [abandon]\n");result=run(commands,new Source());
        check(!result.cleanupComplete && result.error.contains("清理"),"unconfirmed abandon is visible");
        check(result.exitCode==1,"cleanup does not overwrite the primary command result");

        check(InstallSession.success(new InstallSession.CommandResult(0,"Success\r\n","",true)),"CRLF success is supported");
        check(!InstallSession.success(new InstallSession.CommandResult(0,"Success\n","Error: denied\n",true)),"stderr failures override success output");
        check(InstallSession.sessionId(new InstallSession.CommandResult(0,"Success: created install session [0]\n","",true))==0,"numeric session zero is safe");
        System.out.println("InstallSession: "+assertions+" assertions passed");
    }
}
