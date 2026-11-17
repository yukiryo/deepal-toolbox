package dev.deepal.toolbox.autoscale;

import java.util.Arrays;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

public final class RuntimeTests {
    static int count;
    static void equal(int[] want, int[] got) {
        if (!Arrays.equals(want, got)) throw new AssertionError(Arrays.toString(got));
        count++;
    }
    static void check(boolean b) { if (!b) throw new AssertionError("condition"); count++; }
    public static void main(String[] args) throws Exception {
        // Catches inverted percentages and pixel/dp mismatch, including the stated 1280 baseline.
        equal(new int[]{1280,320,180,180}, ScalePolicy.layout(1280,100,320,180,180));
        equal(new int[]{2560,160,90,90}, ScalePolicy.layout(1280,200,320,180,180));
        equal(new int[]{320,1280,720,720}, ScalePolicy.layout(1280,25,320,180,180));
        equal(new int[]{480,360,640,360}, ScalePolicy.layout(320,150,540,960,540));
        equal(new int[]{480,640,360,360}, ScalePolicy.layout(320,150,960,540,540));
        equal(new int[]{480,180,640,180}, ScalePolicy.layout(320,150,270,960,270));
        for (int bad : new int[]{0,24,201}) {
            try { ScalePolicy.layout(320,bad,540,960,540); throw new AssertionError("accepted invalid scale"); }
            catch (IllegalArgumentException expected) { count++; }
        }
        check(ScalePolicy.owns(new int[]{0,0,0,0},new int[]{0,0,0,0}));
        check(!ScalePolicy.owns(new int[]{480,360,640,360},new int[]{480,360,641,360}));
        check(ScalePolicy.authorized(16777115,2000,10042,2000));
        check(ScalePolicy.authorized(16777115,0,10042,2000));
        check(ScalePolicy.authorized(2,10042,10042,2000));
        check(!ScalePolicy.authorized(2,2000,10042,2000));
        check(!ScalePolicy.authorized(1,10043,10042,2000));
        check(!ScalePolicy.authorized(16777115,10043,10042,2000));
        // Raw requested override is empty (inherit), merged config deliberately has 999.
        WmProto.Task task=WmProto.read(dump(7,123,0,new int[]{0,0,0,0})).get(7);
        equal(new int[]{0,0,0,0},task.raw);
        check(task.density==320 && task.widthPx==1080 && task.heightPx==1920);
        check(task.hash==123 && task.user==0 && task.display==0);
        equal(new int[]{480,360,640,360},WmProto.read(dump(7,123,0,new int[]{480,360,640,360})).get(7).raw);
        try { WmProto.read(new byte[]{18,127,1}); throw new AssertionError("truncated accepted"); }
        catch(IOException expected){count++;}
        try { WmProto.read(dump(7,123,0,null)); throw new AssertionError("missing requested config accepted"); }
        catch(IOException expected){count++;}
        byte[] d=dump(7,123,0,new int[]{0,0,0,0});
        try { WmProto.read(msg(2,concat(field(d,2),field(d,2)))); throw new AssertionError("duplicate accepted"); }
        catch(IOException expected){count++;}
        recoveryTests();
        ReviewTests.settings();
        ReviewTests.journal();
        ReviewTests.layout();
        ReviewTests.feedback();
        System.out.println("PASS " + count + " host assertions");
    }
    static class Port implements TransactionEngine.Port {
        WmProto.Task task; TransactionEngine.Record saved; boolean failSave,failApply,partial; int writes;
        Port() throws Exception {task=WmProto.read(dump(7,123,0,new int[]{0,0,0,0})).get(7);}
        public String boot(){return "boot-1";}
        public void conflict(TransactionEngine.Record r,int[] actual){}
        public void save(TransactionEngine.Record r)throws Exception {if(failSave)throw new IOException("disk full");saved=r;}
        public WmProto.Task read(int id){return task!=null && task.id==id?task:null;}
        public void apply(WmProto.Task t,int[] values,boolean restoring)throws Exception {
            if(saved==null)throw new AssertionError("write before journal");
            if(failApply)throw new IOException("binder failure");writes++;
            if(partial && !restoring){task.raw[0]=values[0];return;}
            task.raw=values.clone();
        }
    }
    static void recoveryTests() throws Exception {
        Port p=new Port();TransactionEngine e=new TransactionEngine(p,null);
        e.apply(p.task,150);equal(new int[]{480,360,640,360},p.task.raw);
        check(p.saved!=null && e.active);check(e.restore());equal(new int[]{0,0,0,0},p.task.raw);
        check(p.saved==null && !e.active);
        // Crash after journal, before write: no mutation needed on recovery.
        p=new Port();e=new TransactionEngine(p,null);p.failApply=true;
        try{e.apply(p.task,150);throw new AssertionError("write succeeded");}catch(IOException expected){count++;}
        p.failApply=false;TransactionEngine recovered=new TransactionEngine(p,p.saved);
        check(recovered.restore());check(p.writes==0 && p.saved==null);
        // Durable save must succeed before any mutation.
        p=new Port();e=new TransactionEngine(p,null);p.failSave=true;
        try{e.apply(p.task,150);throw new AssertionError("save succeeded");}catch(IOException expected){count++;}
        check(p.writes==0);
        // Third-party change: abandon ownership, retain a diagnostic, and allow later configuration.
        p=new Port();e=new TransactionEngine(p,null);e.apply(p.task,150);p.task.raw[0]=500;
        check(!e.restore());check(p.task.raw[0]==500 && e.pending==null && e.error.length()>0);
        // Task id reuse: different container identity must not receive restoration.
        p=new Port();e=new TransactionEngine(p,null);e.apply(p.task,150);p.task.hash=456;
        check(e.restore());check(p.writes==1);
        // Moving the same owned container to another display must not strand our override.
        p=new Port();e=new TransactionEngine(p,null);e.apply(p.task,150);p.task.display=2;
        check(e.restore());equal(new int[]{0,0,0,0},p.task.raw);check(e.status.equals("窗口移屏，已恢复"));
        // A same-hash identity ambiguity is not proof that the owned task has ended.
        p=new Port();e=new TransactionEngine(p,null);e.apply(p.task,150);p.task.identity="other/.Main";
        check(!e.restore());check(e.pending!=null && p.writes==1);
        // New boot/container cannot retain prior overrides.
        p=new Port();e=new TransactionEngine(p,null);e.apply(p.task,150);e.pending.boot="previous-boot";
        check(e.restore());check(p.writes==1);
        // Existing explicit overrides are restored exactly, not inferred from full config.
        p=new Port();p.task.raw=new int[]{400,432,768,432};e=new TransactionEngine(p,null);
        e.apply(p.task,150);check(e.restore());equal(new int[]{400,432,768,432},p.task.raw);
        // An OEM accepting density but filtering dp must be restored, never reported active.
        p=new Port();p.partial=true;e=new TransactionEngine(p,null);
        try{e.apply(p.task,150);throw new AssertionError("partial accepted");}catch(IllegalStateException expected){count++;}
        check(e.restore());equal(new int[]{0,0,0,0},p.task.raw);
    }
    static byte[] field(byte[] a,int f){ // test fixture reader: root message is one length-delimited field
        int i=1,n=0,s=0,b; do{b=a[i++]&255;n|=(b&127)<<s;s+=7;}while(b>127);
        return Arrays.copyOfRange(a,i,i+n);
    }
    static byte[] concat(byte[]... a){ ByteArrayOutputStream o=new ByteArrayOutputStream(); for(byte[] b:a)o.write(b,0,b.length); return o.toByteArray(); }
    static byte[] var(long v){ByteArrayOutputStream o=new ByteArrayOutputStream();do{int b=(int)(v&127);v>>>=7;o.write(v==0?b:b|128);}while(v!=0);return o.toByteArray();}
    static byte[] num(int f,int v){return concat(var(f*8),var(v));}
    static byte[] msg(int f,byte[] b){return concat(var(f*8+2),var(b.length),b);}
    static byte[] config(int[] v){return concat(num(18,v[0]),num(15,v[1]),num(16,v[2]),num(17,v[3]));}
    static byte[] dump(int id,int hash,int user,int[] raw){
        return dump(id,hash,user,raw,new int[]{320,540,960,540},1080,1920);
    }
    static byte[] dump(int id,int hash,int user,int[] raw,int[] effective,int appWidth,int appHeight){
        byte[] rect=concat(num(1,0),num(2,0),num(3,appWidth),num(4,appHeight));
        byte[] full=concat(config(effective),msg(19,msg(1,rect)));
        byte[] cc=concat(raw==null?new byte[0]:msg(1,config(raw)),msg(2,full),msg(3,config(new int[]{999,1,2,3})));
        byte[] wc=concat(msg(1,cc),msg(6,concat(num(1,hash),num(2,user))));
        byte[] task=concat(num(2,id),msg(13,"demo/.Main".getBytes()),msg(31,concat(msg(1,wc),num(2,0))));
        byte[] rootwc=msg(5,msg(5,task));
        return msg(2,msg(1,rootwc));
    }
}
