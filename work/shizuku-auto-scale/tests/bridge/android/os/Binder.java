package android.os;
import java.util.*;
public class Binder implements IBinder {
    public static int callingUid=10042;
    public static int getCallingUid(){return callingUid;}
    public void attachInterface(Object owner,String descriptor){}
    protected boolean onTransact(int code,Parcel in,Parcel out,int flags)throws RemoteException{return false;}
    public boolean alive=true,failLink;
    public int links;
    public final List<DeathRecipient> deaths=new ArrayList<>();
    public void linkToDeath(DeathRecipient recipient,int flags)throws RemoteException {links++;if(failLink)throw new RemoteException("linkToDeath injected failure");deaths.add(recipient);}
    public boolean unlinkToDeath(DeathRecipient recipient,int flags){return deaths.remove(recipient);}
    public boolean transact(int code,Parcel in,Parcel out,int flags)throws RemoteException {return true;}
    public boolean isBinderAlive(){return alive;}
    public void die(){alive=false;for(DeathRecipient death:deaths)death.binderDied();}
}
