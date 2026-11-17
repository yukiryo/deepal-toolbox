package android.os;
import java.io.IOException;
import java.io.InputStream;
public class ParcelFileDescriptor implements java.io.Closeable {
    public final InputStream input;
    public ParcelFileDescriptor(InputStream input) { this.input = input; }
    public void close() throws IOException { input.close(); }
    public static class AutoCloseInputStream extends InputStream {
        private final ParcelFileDescriptor descriptor;
        public AutoCloseInputStream(ParcelFileDescriptor descriptor) { this.descriptor = descriptor; }
        public int read() throws IOException { return descriptor.input.read(); }
        public int read(byte[] b, int off, int len) throws IOException { return descriptor.input.read(b, off, len); }
        public void close() throws IOException { descriptor.close(); }
    }
}
