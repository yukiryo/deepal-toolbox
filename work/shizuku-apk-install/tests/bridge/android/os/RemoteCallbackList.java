package android.os;
public class RemoteCallbackList<T> {
    public void onCallbackDied(T value){}public int getRegisteredCallbackCount(){return 0;}
    public int beginBroadcast(){return 0;}public T getBroadcastItem(int index){return null;}
    public void finishBroadcast(){}public void kill(){}
}
