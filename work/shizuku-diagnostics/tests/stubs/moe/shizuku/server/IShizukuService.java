package moe.shizuku.server;
import android.os.IBinder;
public interface IShizukuService {
    IRemoteProcess newProcess(String[] command, String[] environment, String directory) throws Exception;
    final class Stub {
        public static IShizukuService service;
        public static IShizukuService asInterface(IBinder binder) { return service; }
    }
}
