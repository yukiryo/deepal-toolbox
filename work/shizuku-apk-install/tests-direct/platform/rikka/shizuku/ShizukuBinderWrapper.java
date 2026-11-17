package rikka.shizuku;
import android.os.*;
public final class ShizukuBinderWrapper extends Binder {
    public final IBinder original;
    public ShizukuBinderWrapper(IBinder original){this.original=original;}
}
