package android.os;
import java.util.concurrent.TimeUnit;
public final class SystemClock {public static volatile long offset;public static long elapsedRealtime(){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime())+offset;}}
