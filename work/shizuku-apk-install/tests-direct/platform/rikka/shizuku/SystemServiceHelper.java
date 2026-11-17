package rikka.shizuku;
import android.os.IBinder;
import android.content.pm.FakeSystem;
public final class SystemServiceHelper {public static IBinder getSystemService(String name){if(!"package".equals(name))throw new IllegalArgumentException("unexpected system service");return FakeSystem.PACKAGE;}}
