package org.json;
import java.util.*;
/** JSON wire boundary for host tests. Android supplies the production implementation. */
public final class JSONObject {
    final Map<String,Object> values=new LinkedHashMap<>();
    public JSONObject(){}
    public JSONObject(String json){Object parsed=Json.parse(json);if(!(parsed instanceof JSONObject))throw new IllegalArgumentException("Object required");values.putAll(((JSONObject)parsed).values);}
    public JSONObject put(String key,Object value){values.put(key,value);return this;}
    public Object get(String key){if(!values.containsKey(key))throw new IllegalArgumentException("Missing "+key);return values.get(key);}
    public boolean has(String key){return values.containsKey(key);}
    public String getString(String key){Object v=get(key);if(!(v instanceof String))throw new IllegalArgumentException("String required");return (String)v;}
    public int getInt(String key){Object v=get(key);if(!(v instanceof Number))throw new IllegalArgumentException("Integer required");return ((Number)v).intValue();}
    public boolean getBoolean(String key){Object v=get(key);if(!(v instanceof Boolean))throw new IllegalArgumentException("Boolean required");return (Boolean)v;}
    public JSONArray getJSONArray(String key){Object v=get(key);if(!(v instanceof JSONArray))throw new IllegalArgumentException("Array required");return (JSONArray)v;}
    public JSONArray optJSONArray(String key){Object v=values.get(key);return v instanceof JSONArray?(JSONArray)v:null;}
    public String optString(String key){return optString(key,"");}
    public String optString(String key,String fallback){Object v=values.get(key);return v instanceof String?(String)v:fallback;}
    public boolean optBoolean(String key,boolean fallback){Object v=values.get(key);return v instanceof Boolean?(Boolean)v:fallback;}
    public int optInt(String key,int fallback){Object v=values.get(key);return v instanceof Number?((Number)v).intValue():fallback;}
    public String toString(){StringBuilder out=new StringBuilder("{");for(Map.Entry<String,Object> e:values.entrySet()){if(out.length()>1)out.append(',');out.append(Json.quote(e.getKey())).append(':').append(Json.print(e.getValue()));}return out.append('}').toString();}
}
