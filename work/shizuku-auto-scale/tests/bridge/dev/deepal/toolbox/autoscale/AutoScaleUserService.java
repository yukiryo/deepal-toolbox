package dev.deepal.toolbox.autoscale;
/** Only the unchanged IPC ABI; the system-window backend is deliberately outside this host test. */
public final class AutoScaleUserService {
    static final String DESCRIPTOR="dev.deepal.toolbox.autoscale.UserService.v1";
    static final int STATE=1,CONFIGURE=2,RESTORE=3;
    static String message(Throwable t){while(t.getCause()!=null)t=t.getCause();return t.getClass().getSimpleName()+": "+t.getMessage();}
}
