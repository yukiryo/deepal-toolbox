package org.json;
import java.util.*;
import java.util.regex.*;
/** Flat wire-format support for host testing. Android itself supplies the runtime JSON implementation. */
public final class JSONObject {
    public static final Object NULL=null;
    final Map<String,Object> values=new LinkedHashMap<>();
    public JSONObject(){}
    public JSONObject(String json){
        if(json==null || !json.trim().startsWith("{"))throw new IllegalArgumentException("Invalid JSON");
        Matcher matcher=Pattern.compile("\"([^\"]+)\"\\s*:\\s*(\"(?:\\\\.|[^\"\\\\])*\"|true|false|-?[0-9]+|null)").matcher(json);
        while(matcher.find()){
            String value=matcher.group(2);Object parsed;
            if(value.startsWith("\""))parsed=value.substring(1,value.length()-1).replace("\\\"","\"").replace("\\n","\n").replace("\\\\","\\");
            else if(value.equals("true")||value.equals("false"))parsed=Boolean.valueOf(value);
            else if(value.equals("null"))parsed=null;else parsed=Long.valueOf(value);
            values.put(matcher.group(1),parsed);
        }
    }
    public JSONObject put(String key,Object value){values.put(key,value);return this;}
    public boolean has(String key){return values.containsKey(key);}
    public boolean isNull(String key){return values.get(key)==null;}
    public String optString(String key){return optString(key,"");}
    public String optString(String key,String fallback){Object value=values.get(key);return value instanceof String?(String)value:fallback;}
    public boolean optBoolean(String key,boolean fallback){Object value=values.get(key);return value instanceof Boolean?(Boolean)value:fallback;}
    public int optInt(String key,int fallback){Object value=values.get(key);return value instanceof Number?((Number)value).intValue():fallback;}
    public String toString(){
        StringBuilder result=new StringBuilder("{");
        for(Map.Entry<String,Object> entry:values.entrySet()){
            if(result.length()>1)result.append(',');result.append(quote(entry.getKey())).append(':');
            Object value=entry.getValue();result.append(value instanceof String?quote((String)value):String.valueOf(value));
        }
        return result.append('}').toString();
    }
    static String quote(String value){return "\""+value.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n")+"\"";}
}
