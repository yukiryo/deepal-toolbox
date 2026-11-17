package android.content;
import java.util.*;
public final class Intent {
    final Map<String,Object> extras=new HashMap<>();
    public Intent putExtra(String key,int value){extras.put(key,value);return this;}
    public Intent putExtra(String key,String value){extras.put(key,value);return this;}
    public int getIntExtra(String key,int fallback){Object value=extras.get(key);return value instanceof Integer?(Integer)value:fallback;}
    public String getStringExtra(String key){Object value=extras.get(key);return value instanceof String?(String)value:null;}
    public android.os.Bundle getExtras(){return new android.os.Bundle(extras);}
}
