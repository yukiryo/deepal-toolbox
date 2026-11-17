package android.os;
public interface IBinder {
    int INTERFACE_TRANSACTION=1598968902;
    interface DeathRecipient {void binderDied();}
    void linkToDeath(DeathRecipient recipient,int flags)throws RemoteException;
    boolean unlinkToDeath(DeathRecipient recipient,int flags);
    boolean transact(int code,Parcel in,Parcel out,int flags)throws RemoteException;
    boolean isBinderAlive();
}
