package dev.deepal.toolbox.autoscale;

import java.io.File;
import java.io.FileOutputStream;

/** Same-directory journal commit; platform rename and directory sync must propagate failure. */
final class DurableFile {
    interface Commit {
        void privateFile(File file)throws Exception;
        void rename(File from,File to)throws Exception;
        void syncDirectory(File directory)throws Exception;
    }
    static void write(File target,byte[] content,Commit commit)throws Exception {
        File temporary=new File(target.getPath()+".new");
        try(FileOutputStream out=new FileOutputStream(temporary)) {
            commit.privateFile(temporary);out.write(content);out.getFD().sync();
        }
        commit.rename(temporary,target);
        commit.syncDirectory(target.getParentFile());
    }
}
