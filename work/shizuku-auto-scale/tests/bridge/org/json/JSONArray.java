package org.json;
import java.util.*;
public final class JSONArray {
    final List<Object> values=new ArrayList<>();
    public JSONArray(){}
    public JSONArray(String json){Object parsed=Json.parse(json);if(!(parsed instanceof JSONArray))throw new IllegalArgumentException("Array required");values.addAll(((JSONArray)parsed).values);}
    public JSONArray put(Object value){values.add(value);return this;}
    public int length(){return values.size();}
    public Object get(int index){return values.get(index);}
    public JSONObject getJSONObject(int index){Object v=get(index);if(!(v instanceof JSONObject))throw new IllegalArgumentException("Object required");return (JSONObject)v;}
    public int getInt(int index){Object v=get(index);if(!(v instanceof Number))throw new IllegalArgumentException("Integer required");return ((Number)v).intValue();}
    public String toString(){StringBuilder out=new StringBuilder("[");for(Object value:values){if(out.length()>1)out.append(',');out.append(Json.print(value));}return out.append(']').toString();}
}
