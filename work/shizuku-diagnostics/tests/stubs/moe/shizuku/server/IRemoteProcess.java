package moe.shizuku.server;
import android.os.ParcelFileDescriptor;
public interface IRemoteProcess {
    ParcelFileDescriptor getInputStream() throws Exception;
    ParcelFileDescriptor getErrorStream() throws Exception;
    ParcelFileDescriptor getOutputStream() throws Exception;
    void destroy() throws Exception;
}
