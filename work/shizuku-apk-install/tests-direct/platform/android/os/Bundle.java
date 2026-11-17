package android.os;
import java.util.*;
public class Bundle {
    final Map<String,Object> values;
    public Bundle(){values=new HashMap<>();}
    public Bundle(Map<String,Object> values){this.values=new HashMap<>(values);}
    public Object get(String name){return values.get(name);}
}
