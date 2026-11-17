package android.content.pm;
import android.os.IBinder;
import android.content.IntentSender;
import java.io.*;
public interface IPackageInstallerSession {
    IBinder asBinder();
    OutputStream openWrite(String name,long offset,long size);
    void fsync(OutputStream stream);
    void commit(IntentSender sender);
    void close();
    final class Stub {public static IPackageInstallerSession asInterface(IBinder binder){return FakeSystem.session(binder);}}
}
