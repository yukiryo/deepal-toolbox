package android.os;
public final class Parcel {
    String text;
    public static Parcel obtain(){return new Parcel();}
    public void writeInterfaceToken(String token){}public void writeStrongBinder(IBinder binder){}
    public void enforceInterface(String token){}public IBinder readStrongBinder(){return null;}
    public void writeNoException(){}
    public void writeString(String value){text=value;}public String readString(){return text;}
    public void readException(){}public void recycle(){}
}
