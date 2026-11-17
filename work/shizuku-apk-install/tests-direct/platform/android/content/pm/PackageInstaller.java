package android.content.pm;
import android.content.IntentSender;
import java.io.*;
public final class PackageInstaller {
    public static final String EXTRA_SESSION_ID="android.content.pm.extra.SESSION_ID",EXTRA_STATUS="android.content.pm.extra.STATUS",EXTRA_STATUS_MESSAGE="android.content.pm.extra.STATUS_MESSAGE";
    final IPackageInstaller installer;final String name,tag;final int user;
    public PackageInstaller(IPackageInstaller installer,String name,String tag,int user){this.installer=installer;this.name=name;this.tag=tag;this.user=user;}
    public int createSession(SessionParams params){return installer.createSession(params,name,tag,user);}
    public static final class SessionParams {
        public static final int MODE_FULL_INSTALL=1;public int installFlags;public final int mode;public long size;
        public SessionParams(int mode){this.mode=mode;}public void setSize(long size){this.size=size;}
    }
    public static final class Session {
        final IPackageInstallerSession session;
        public Session(IPackageInstallerSession session){this.session=session;}
        public OutputStream openWrite(String name,long offset,long size)throws IOException{return session.openWrite(name,offset,size);}
        public void fsync(OutputStream stream)throws IOException{session.fsync(stream);}
        public void commit(IntentSender sender){session.commit(sender);}
        public void close(){session.close();}
    }
}
