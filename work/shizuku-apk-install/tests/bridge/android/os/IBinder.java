package android.os;
public interface IBinder {
    int INTERFACE_TRANSACTION=1598968902;
    interface DeathRecipient {void binderDied();}
    boolean transact(int code,Parcel input,Parcel output,int flags)throws RemoteException;
    void linkToDeath(DeathRecipient recipient,int flags)throws RemoteException;
    boolean unlinkToDeath(DeathRecipient recipient,int flags);
    String getInterfaceDescriptor();boolean pingBinder();
}
