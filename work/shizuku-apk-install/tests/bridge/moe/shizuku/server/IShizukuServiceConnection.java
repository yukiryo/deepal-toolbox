package moe.shizuku.server;
import android.os.IBinder;
public interface IShizukuServiceConnection {void connected(IBinder binder);void died();}
