package android.os;
import java.io.*;
import java.util.*;
public class ParcelFileDescriptor implements Closeable {
    public static final int MODE_READ_ONLY=268435456;
    public static final Map<FileDescriptor,File> FILES=Collections.synchronizedMap(new IdentityHashMap<FileDescriptor,File>());
    final File file;final FileInputStream input;public boolean closed;
    ParcelFileDescriptor(File file)throws IOException{this.file=file;input=new FileInputStream(file);FILES.put(input.getFD(),file);}
    public static ParcelFileDescriptor open(File file,int mode)throws IOException{return new ParcelFileDescriptor(file);}
    public FileDescriptor getFileDescriptor(){try{return input.getFD();}catch(IOException failure){throw new RuntimeException(failure);}}
    public void writeToParcel(Parcel parcel,int flags){try{parcel.writeObject(new ParcelFileDescriptor(file));}catch(IOException failure){throw new RuntimeException(failure);}}
    public void close()throws IOException{closed=true;FILES.remove(getFileDescriptor());input.close();}
    public static final Creator CREATOR=new Creator();
    public static class Creator {public ParcelFileDescriptor createFromParcel(Parcel parcel){return (ParcelFileDescriptor)parcel.readObject();}}
    public static class AutoCloseInputStream extends InputStream {
        final ParcelFileDescriptor file;
        public AutoCloseInputStream(ParcelFileDescriptor file){this.file=file;}
        public int read()throws IOException{return file.input.read();}
        public int read(byte[] bytes,int offset,int count)throws IOException{return file.input.read(bytes,offset,count);}
        public void close()throws IOException{file.close();}
    }
}
