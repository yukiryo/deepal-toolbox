package dev.deepal.toolbox.autoscale;
import java.io.IOException;
import java.util.Map;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Arrays;
/** Reads Android 14 WM proto, selecting requested overrides, never merged config. */
public final class WmProto {
    public static final class Task {
        public int id, user, display, hash, density, widthPx, heightPx,widthDp,heightDp,smallestDp;
        public String identity;
        public int[] raw;
    }
    public static Map<Integer,Task> read(byte[] bytes) throws IOException {
        if(bytes.length==0 || bytes.length>16*1024*1024) throw new IOException("Invalid WM dump size");
        Node root=Node.parse(bytes);
        Node rwc=root.node(2,true);
        Map<Integer,Task> out=new HashMap<>();
        walk(rwc.node(1,true),out,0);
        return out;
    }
    static void walk(Node wc,Map<Integer,Task> out,int depth) throws IOException {
        if(depth>48) throw new IOException("WM tree too deep");
        for(byte[] bytes:wc.messages(5)) {
            Node child=Node.parse(bytes); int variants=0;
            for(int f=2;f<=9;f++) if(child.has(f)) variants++;
            if(variants!=1) throw new IOException("Unknown/ambiguous WM child");
            if(child.has(2)) walk(child.node(2,true),out,depth+1);
            else if(child.has(3)) walk(child.node(3,true).node(21,true).node(1,true),out,depth+1);
            else if(child.has(4)) walk(child.node(4,true).node(1,true),out,depth+1);
            else if(child.has(5)) {
                Node t=child.node(5,true),tf=t.node(31,true), twc=tf.node(1,true);
                Node cc=twc.node(1,true),raw=cc.node(1,true),full=cc.node(2,true),ident=twc.node(6,true);
                Task task=new Task();
                task.id=t.number(2,0); task.hash=ident.number(1,0); task.user=ident.number(2,0);
                task.display=tf.number(2,0);task.identity=t.text(13);
                if(task.id<=0 || task.hash==0 || task.user<0 || task.display<0)
                    throw new IOException("Missing task identity");
                task.raw=values(raw); task.density=full.number(18,0);
                task.widthDp=full.number(15,0);task.heightDp=full.number(16,0);task.smallestDp=full.number(17,0);
                Node win=full.node(19,false), rect=win.node(1,false);
                task.widthPx=rect.number(3,0)-rect.number(1,0);
                task.heightPx=rect.number(4,0)-rect.number(2,0);
                if(task.widthPx<=0 || task.heightPx<=0) {
                    task.widthPx=Math.round(task.widthDp*task.density/160f);
                    task.heightPx=Math.round(task.heightDp*task.density/160f);
                }
                if(out.put(task.id,task)!=null) throw new IOException("Duplicate task id");
                walk(twc,out,depth+1);
            } else if(child.has(9)) walk(child.node(9,true).node(1,true),out,depth+1);
            // Activity/window/token children contain no task containers in the AOSP tree.
        }
    }
    static int[] values(Node n) throws IOException {
        int[] v={n.number(18,0),n.number(15,0),n.number(16,0),n.number(17,0)};
        for(int x:v) if(x<0 || x>65535) throw new IOException("Invalid override value");
        return v;
    }
    static final class Field {
        int wire;long number;byte[] bytes;
    }
    static final class Node {
        final Map<Integer,List<Field>> fields=new HashMap<>();
        static Node parse(byte[] bytes) throws IOException {
            Node n=new Node();int[] p={0};
            while(p[0]<bytes.length) {
                long tag=var(bytes,p);int id=(int)(tag>>>3),wire=(int)(tag&7);
                if(id<=0) throw new IOException("Invalid proto tag");
                Field f=new Field();f.wire=wire;
                if(wire==0) f.number=var(bytes,p);
                else if(wire==2) {
                    long len=var(bytes,p);if(len<0 || len>bytes.length-p[0]) throw new IOException("Truncated proto");
                    f.bytes=Arrays.copyOfRange(bytes,p[0],p[0]+(int)len);p[0]+=(int)len;
                } else if(wire==1 || wire==5) {
                    int len=wire==1?8:4;if(len>bytes.length-p[0])throw new IOException("Truncated scalar");p[0]+=len;
                } else throw new IOException("Unsupported proto wire type");
                if(!n.fields.containsKey(id))n.fields.put(id,new ArrayList<Field>());
                n.fields.get(id).add(f);
            }return n;
        }
        static long var(byte[] b,int[] p)throws IOException {
            long v=0;for(int s=0;s<64;s+=7){if(p[0]>=b.length)throw new IOException("Truncated varint");int x=b[p[0]++]&255;v|=(long)(x&127)<<s;if(x<128)return v;}throw new IOException("Varint overflow");
        }
        boolean has(int id){return fields.containsKey(id);}
        Field one(int id,int wire,boolean required)throws IOException {
            List<Field> fs=fields.get(id);if(fs==null){if(required)throw new IOException("Missing proto field "+id);return null;}
            if(fs.size()!=1 || fs.get(0).wire!=wire)throw new IOException("Ambiguous proto field "+id);return fs.get(0);
        }
        int number(int id,int fallback)throws IOException {Field f=one(id,0,false);return f==null?fallback:(int)f.number;}
        String text(int id)throws IOException {Field f=one(id,2,false);return f==null?"":new String(f.bytes,"UTF-8");}
        Node node(int id,boolean required)throws IOException {Field f=one(id,2,required);return f==null?new Node():parse(f.bytes);}
        List<byte[]> messages(int id)throws IOException {
            List<byte[]> out=new ArrayList<>();if(fields.containsKey(id))for(Field f:fields.get(id)){if(f.wire!=2)throw new IOException("Wrong message wire");out.add(f.bytes);}return out;
        }
    }
}
