package dev.deepal.toolbox.autoscale;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;

final class ReviewTests {
    static void feedback() {
        String conflict="已放弃该任务所有权，未覆盖其他来源配置；可重新启用";
        feedbackCase(true,false,true,false,true,"已停止监测",conflict,"","正在应用设置","");
        feedbackCase(true,false,true,false,false,"已停止监测",conflict,"","正在停用并恢复","");
        feedbackCase(true,true,true,false,true,"已停止监测",conflict,"","已停止监测",conflict);
        feedbackCase(true,false,false,true,true,"无法安全初始化","初始化失败","","无法安全初始化","初始化失败");
        feedbackCase(true,false,true,true,false,"恢复待重试","恢复权限不足","","恢复待重试","恢复权限不足");
        feedbackCase(true,false,true,false,true,"已停止监测",conflict,"请选择其他应用","正在应用设置","请选择其他应用");
        feedbackCase(false,false,true,false,true,"正在连接独立监测服务",conflict,"","正在连接独立监测服务","");
        feedbackCase(true,false,true,true,false,"正在缩放目标窗口","","","正在停用并恢复","");
    }
    static void feedbackCase(boolean connected,boolean ack,boolean ready,boolean pending,boolean enabled,String status,String error,String local,String wantStatus,String wantError) {
        StateFeedback f=StateFeedback.select(connected,ack,ready,pending,enabled,status,error,local);
        if(!wantStatus.equals(f.status) || !wantError.equals(f.error))throw new AssertionError("Unexpected feedback: "+f.status+" / "+f.error);
        RuntimeTests.count++;
    }
    static final class Values {
        final String pkg,label,revision,rulesJson;final int percent;final boolean enabled;
        Values(String pkg,String label,int percent,boolean enabled,String revision){this(pkg,label,percent,enabled,revision,null);}
        Values(String pkg,String label,int percent,boolean enabled,String revision,String rulesJson){this.pkg=pkg;this.label=label;this.percent=percent;this.enabled=enabled;this.revision=revision;this.rulesJson=rulesJson;}
    }
    static void settings()throws Exception {
        settingsInterleave(new Values("old.app","Old",150,false,"disabled-revision"));
        settingsInterleave(new Values("new.app","New",75,true,"new-target-revision"));
        settingsInterleave(new Values("old.app","Old",150,true,"new-list-revision","[{\"packageName\":\"old.app\",\"scalePercent\":150},{\"packageName\":\"other.app\",\"scalePercent\":75}]"));
    }
    static void settingsInterleave(Values replacement)throws Exception {
        final Object lock=new Object();
        final Values original=new Values("old.app","Old",150,true,"old-revision");
        final String trigger=replacement.enabled?"packageName":"enabled";
        class Source implements SettingsSnapshot.Source {
            volatile Values value=original;boolean first=true;Thread writer;
            void interleave(){
                if(first){first=false;writer=new Thread(()->{synchronized(lock){value=replacement;}},"settings-writer");writer.start();
                    long end=System.nanoTime()+4_000_000_000L;
                    while(writer.getState()!=Thread.State.BLOCKED && writer.getState()!=Thread.State.TERMINATED && System.nanoTime()<end)Thread.yield();
                    if(writer.getState()!=Thread.State.BLOCKED && writer.getState()!=Thread.State.TERMINATED)throw new AssertionError("Writer did not reach an interleave point");
                }
            }
            public String string(String key,String fallback){
                if(key.equals("packageName")){
                    String captured=value.pkg;
                    if(trigger.equals(key))interleave();return captured;
                }
                if(key.equals("appLabel"))return value.label;
                if(key.equals("revision"))return value.revision;if(key.equals("rulesJson"))return value.rulesJson;return fallback;
            }
            public int integer(String key,int fallback){return value.percent;}
            public boolean bool(String key,boolean fallback){boolean captured=value.enabled;if(trigger.equals(key))interleave();return captured;}
        }
        Source source=new Source();SettingsSnapshot read=SettingsSnapshot.read(lock,source);
        source.writer.join(4000);RuntimeTests.check(!source.writer.isAlive());
        verify(original,read);verify(replacement,SettingsSnapshot.read(lock,source));
    }
    static void verify(Values v,SettingsSnapshot s){
        if(!v.pkg.equals(s.packageName)||!v.label.equals(s.appLabel)||v.percent!=s.scalePercent||v.enabled!=s.enabled||!v.revision.equals(s.revision)||!java.util.Objects.equals(v.rulesJson,s.rulesJson))
            throw new AssertionError("Mixed settings acknowledged: "+s.packageName+"/"+s.scalePercent+"/"+s.enabled+"/"+s.revision);
        RuntimeTests.count++;
    }
    static final class JournalPort extends RuntimeTests.Port {
        final File target;boolean failRename,failDirectorySync;
        JournalPort(File target)throws Exception{this.target=target;}
        @Override public void save(TransactionEngine.Record r)throws Exception {
            DurableFile.write(target,(r==null?"cleared":"new-intent").getBytes(StandardCharsets.UTF_8),new DurableFile.Commit(){
                public void privateFile(File file){}
                public void rename(File from,File to)throws Exception {
                    if(failRename)throw new IOException("injected rename failure");
                    Files.move(from.toPath(),to.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                }
                public void syncDirectory(File directory)throws Exception{if(failDirectorySync)throw new IOException("injected directory fsync failure");}
            });
            super.save(r);
        }
    }
    static void journal()throws Exception {
        Path root=Paths.get(System.getProperty("autoscale.testRoot"));
        Path dir=Files.createTempDirectory(root,"journal-review-");File target=dir.resolve("journal.json").toFile();
        try {
            Files.write(target.toPath(),"old-tombstone".getBytes(StandardCharsets.UTF_8));
            JournalPort p=new JournalPort(target);p.failRename=true;TransactionEngine e=new TransactionEngine(p,null);
            try{e.apply(p.task,150);throw new AssertionError("Silent rename failure permitted a task mutation");}
            catch(IOException expected){RuntimeTests.count++;}
            RuntimeTests.check(p.writes==0);
            RuntimeTests.check(new String(Files.readAllBytes(target.toPath()),StandardCharsets.UTF_8).equals("old-tombstone"));
            p=new JournalPort(target);p.failDirectorySync=true;e=new TransactionEngine(p,null);
            try{e.apply(p.task,150);throw new AssertionError("Failed directory sync permitted a task mutation");}
            catch(IOException expected){RuntimeTests.count++;}
            RuntimeTests.check(p.writes==0);
            p=new JournalPort(target);e=new TransactionEngine(p,null);e.apply(p.task,150);
            RuntimeTests.check(p.writes==1 && e.active);
            RuntimeTests.check(new String(Files.readAllBytes(target.toPath()),StandardCharsets.UTF_8).equals("new-intent"));
        }finally{Files.deleteIfExists(dir.resolve("journal.json.new"));Files.deleteIfExists(target.toPath());Files.deleteIfExists(dir);}
    }
    static void layout()throws Exception {
        // Portrait appBounds includes 48px more than the stable status/navigation-bar dp region.
        stableLayout(new int[]{320,540,936,540},1080,1920,new int[]{480,360,624,360});
        // In landscape the non-decor appBounds includes a 48px side bar outside stable width.
        stableLayout(new int[]{320,936,540,540},1920,1080,new int[]{480,624,360,360});
        // Smallest width describes the system baseline across rotations, not min(current w,h).
        stableLayout(new int[]{320,936,510,540},1920,1080,new int[]{480,624,340,360});
        RuntimeTests.Port rotating=new RuntimeTests.Port(){
            @Override public void apply(WmProto.Task t,int[] v,boolean restoring)throws Exception {
                super.apply(t,v,restoring);
                if(restoring){t.density=320;t.widthDp=936;t.heightDp=510;t.smallestDp=540;}
            }
        };
        TransactionEngine e=new TransactionEngine(rotating,null);e.apply(rotating.task,150);
        rotating.task.widthPx=1920;rotating.task.heightPx=1080;
        rotating.task.density=480;rotating.task.widthDp=640;rotating.task.heightDp=360;rotating.task.smallestDp=360;
        e.apply(rotating.task,150);
        RuntimeTests.equal(new int[]{480,624,340,360},rotating.task.raw);
    }
    static void stableLayout(int[] full,int widthPx,int heightPx,int[] expected)throws Exception {
        RuntimeTests.Port p=new RuntimeTests.Port();
        p.task=WmProto.read(RuntimeTests.dump(7,123,0,new int[]{0,0,0,0},full,widthPx,heightPx)).get(7);
        TransactionEngine e=new TransactionEngine(p,null);e.apply(p.task,150);
        RuntimeTests.equal(expected,p.task.raw);
    }
}
