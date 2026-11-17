package android.os;
import java.util.*;
public class Parcel {
    final List<Object> values=new ArrayList<>();int position;String token="";
    public static Parcel obtain(){return new Parcel();}
    public void writeInterfaceToken(String token){this.token=token;}
    public void enforceInterface(String expected){if(!token.equals(expected))throw new SecurityException("bad descriptor");}
    public void writeString(String value){values.add(value);}public String readString(){return (String)values.get(position++);}
    public void writeInt(int value){values.add(value);}public int readInt(){return (Integer)values.get(position++);}
    public void writeLong(long value){values.add(value);}public long readLong(){return (Long)values.get(position++);}
    public void writeStrongBinder(IBinder value){values.add(value);}public IBinder readStrongBinder(){return (IBinder)values.get(position++);}
    public void writeObject(Object value){values.add(value);}public Object readObject(){return values.get(position++);}
    public void writeNoException(){}public void readException(){}public void recycle(){}
}
