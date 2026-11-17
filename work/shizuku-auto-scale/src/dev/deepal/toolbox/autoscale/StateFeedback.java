package dev.deepal.toolbox.autoscale;

/** Chooses UI feedback without presenting an old revision's completed failure as a new failure. */
final class StateFeedback {
    final String status,error;
    private StateFeedback(String status,String error){this.status=status;this.error=error;}
    static StateFeedback select(boolean connected,boolean acknowledged,boolean runtimeReady,boolean pendingRestore,
            boolean requestedEnabled,String serviceStatus,String serviceError,String localError) {
        boolean awaiting=connected && !acknowledged && runtimeReady;
        boolean unresolvedRestore=pendingRestore && !serviceError.isEmpty();
        boolean updating=awaiting && !unresolvedRestore;
        String status=updating?(requestedEnabled?"正在应用设置":"正在停用并恢复"):serviceStatus;
        String error=!localError.isEmpty()?localError:connected && !updating?serviceError:"";
        return new StateFeedback(status,error);
    }
}
