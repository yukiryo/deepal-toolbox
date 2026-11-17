package android.system;
import java.io.FileDescriptor;
/** Unused filesystem methods fail loudly. Discovery tests call production task Binder reads only. */
public final class Os {
    public static StructStat lstat(String path){throw new UnsupportedOperationException();}
    public static void chmod(String path,int mode){throw new UnsupportedOperationException();}
    public static void rename(String from,String to){throw new UnsupportedOperationException();}
    public static FileDescriptor open(String path,int flags,int mode){throw new UnsupportedOperationException();}
    public static void fsync(FileDescriptor fd){throw new UnsupportedOperationException();}
    public static void close(FileDescriptor fd){throw new UnsupportedOperationException();}
}
