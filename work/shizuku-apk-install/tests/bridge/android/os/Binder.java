package android.os;
public class Binder implements IBinder {
    public static int caller=10007;
    public static final int FLAG_ONEWAY=1;
    String descriptor="";
    public static int getCallingUid(){return caller;}
    public void attachInterface(Object owner,String descriptor){this.descriptor=descriptor;}
    public String getInterfaceDescriptor(){return descriptor;}public boolean pingBinder(){return true;}
    public boolean transact(int code,Parcel input,Parcel output,int flags)throws RemoteException{return onTransact(code,input,output,flags);}
    protected boolean onTransact(int code,Parcel input,Parcel output,int flags)throws RemoteException{return false;}
    public void linkToDeath(DeathRecipient recipient,int flags)throws RemoteException{}
    public boolean unlinkToDeath(DeathRecipient recipient,int flags){return true;}
}
