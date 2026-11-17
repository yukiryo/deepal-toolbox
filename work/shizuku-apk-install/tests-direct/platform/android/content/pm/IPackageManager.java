package android.content.pm;
import android.os.IBinder;
public interface IPackageManager {
    IPackageInstaller getPackageInstaller();
    final class Stub {public static IPackageManager asInterface(IBinder binder){return FakeSystem.packageManager(binder);}}
}
