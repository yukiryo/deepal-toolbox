package android.content;
import android.os.*;
public interface IIntentSender {
    int send(int code,Intent intent,String type,IIntentReceiver receiver,String permission,Bundle options);
    void send(int code,Intent intent,String type,IBinder token,IIntentReceiver receiver,String permission,Bundle options);
    abstract class Stub extends Binder implements IIntentSender {}
}
