package android.content.pm;
import android.os.IBinder;
public interface IPackageInstaller {
    IBinder asBinder();
    int createSession(PackageInstaller.SessionParams params,String installer,String tag,int user);
    IPackageInstallerSession openSession(int id);
    void abandonSession(int id);
    final class Stub {public static IPackageInstaller asInterface(IBinder binder){return FakeSystem.installer(binder);}}
}
