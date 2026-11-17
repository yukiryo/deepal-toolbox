package android.app;
import android.content.ComponentName;
public final class ActivityManager {
    public static class RunningTaskInfo {public int taskId,userId,displayId;public boolean isFocused=true,isSleeping;public ComponentName topActivity;}
}
