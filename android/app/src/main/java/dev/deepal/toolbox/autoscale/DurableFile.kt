package dev.deepal.toolbox.autoscale

import java.io.File
import java.io.FileOutputStream

/** Same-directory journal commit; platform rename and directory sync must propagate failure. */
internal object DurableFile {
    interface Commit {
        fun privateFile(file: File)
        fun rename(from: File, to: File)
        fun syncDirectory(directory: File)
    }

    fun write(target: File, content: ByteArray, commit: Commit) {
        val temporary = File(target.path + ".new")
        FileOutputStream(temporary).use { output ->
            commit.privateFile(temporary)
            output.write(content)
            output.fd.sync()
        }
        commit.rename(temporary, target)
        commit.syncDirectory(checkNotNull(target.parentFile) { "Journal target has no parent" })
    }
}
