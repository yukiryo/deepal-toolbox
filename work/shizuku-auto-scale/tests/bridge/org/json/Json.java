package org.json;
/** Small strict parser used only to transport nested host-test JSON. */
final class Json {
    final String input;int offset;
    Json(String input){this.input=input;}
    static Object parse(String text){if(text==null)throw new IllegalArgumentException("Null JSON");Json p=new Json(text);Object v=p.value();p.space();if(p.offset!=text.length())throw p.error();return v;}
    IllegalArgumentException error(){return new IllegalArgumentException("Invalid JSON at "+offset);}
    void space(){while(offset<input.length() && Character.isWhitespace(input.charAt(offset)))offset++;}
    boolean take(char c){space();if(offset<input.length() && input.charAt(offset)==c){offset++;return true;}return false;}
    void need(char c){if(!take(c))throw error();}
    Object value(){
        space();if(offset>=input.length())throw error();char c=input.charAt(offset);
        if(c=='"')return string();
        if(c=='{'){offset++;JSONObject o=new JSONObject();if(take('}'))return o;do{space();if(input.charAt(offset)!='"')throw error();String key=string();need(':');o.put(key,value());}while(take(','));need('}');return o;}
        if(c=='['){offset++;JSONArray a=new JSONArray();if(take(']'))return a;do{a.put(value());}while(take(','));need(']');return a;}
        for(String word:new String[]{"true","false","null"})if(input.startsWith(word,offset)){offset+=word.length();return word.equals("null")?null:Boolean.valueOf(word);}
        int start=offset;if(c=='-')offset++;while(offset<input.length() && Character.isDigit(input.charAt(offset)))offset++;
        boolean fraction=false;if(offset<input.length() && input.charAt(offset)=='.'){fraction=true;offset++;while(offset<input.length() && Character.isDigit(input.charAt(offset)))offset++;}
        if(offset<input.length() && (input.charAt(offset)=='e'||input.charAt(offset)=='E')){fraction=true;offset++;if(offset<input.length() && (input.charAt(offset)=='+'||input.charAt(offset)=='-'))offset++;while(offset<input.length() && Character.isDigit(input.charAt(offset)))offset++;}
        if(start==offset)throw error();String n=input.substring(start,offset);if(fraction)return Double.valueOf(n);return Long.valueOf(n);
    }
    String string(){need('"');StringBuilder out=new StringBuilder();while(offset<input.length()){char c=input.charAt(offset++);if(c=='"')return out.toString();if(c=='\\'){if(offset>=input.length())throw error();c=input.charAt(offset++);switch(c){case '"':case '\\':case '/':out.append(c);break;case 'b':out.append('\b');break;case 'f':out.append('\f');break;case 'n':out.append('\n');break;case 'r':out.append('\r');break;case 't':out.append('\t');break;case 'u':if(offset+4>input.length())throw error();out.append((char)Integer.parseInt(input.substring(offset,offset+4),16));offset+=4;break;default:throw error();}}else{if(c<32)throw error();out.append(c);}}throw error();}
    static String print(Object v){return v instanceof String?quote((String)v):String.valueOf(v);}
    static String quote(String text){StringBuilder out=new StringBuilder("\"");for(int i=0;i<text.length();i++){char c=text.charAt(i);switch(c){case '\\':out.append("\\\\");break;case '"':out.append("\\\"");break;case '\n':out.append("\\n");break;case '\r':out.append("\\r");break;case '\t':out.append("\\t");break;default:if(c<32)out.append(String.format("\\u%04x",(int)c));else out.append(c);}}return out.append('"').toString();}
}
