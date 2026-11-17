package rikka.shizuku.server.util;
public final class HandlerUtil {
    public static Handler getMainHandler(){return new Handler();}
    public static class Handler {public void postDelayed(Runnable runnable,long delay){}public void removeCallbacks(Runnable runnable){}}
}
