package android.system;
import java.io.*;
import android.os.ParcelFileDescriptor;
public final class Os {public static StructStat fstat(FileDescriptor fd){File file=ParcelFileDescriptor.FILES.get(fd);if(file==null)throw new IllegalStateException("bad fd");StructStat stat=new StructStat();stat.st_size=file.length();return stat;}}
