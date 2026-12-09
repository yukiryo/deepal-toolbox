package dev.deepal.toolbox.autoscale

import java.io.File

/**
 * 旧版 Shizuku root 服务把账本写在无后缀目录；新版 root 使用 `-root` 目录。
 * 仅 root 身份、且旧目录属主确为 root 时迁移；shell 永不读写或覆盖 root 账本。
 */
internal object LegacyRootLedger {
    const val JOURNAL = "journal.json"

    enum class Result {
        NOT_APPLICABLE,
        NOTHING_TO_MIGRATE,
        TARGET_PRESENT,
        UNSAFE_LEGACY,
        MIGRATED,
        WRITE_FAILED
    }

    fun migrate(
        executionUid: Int,
        legacyDirectory: File,
        targetDirectory: File,
        ownerOf: (File) -> Int?,
        copyJournal: (File, File) -> Boolean
    ): Result {
        if (executionUid != 0) return Result.NOT_APPLICABLE
        if (!legacyDirectory.exists()) return Result.NOTHING_TO_MIGRATE
        if (!legacyDirectory.isDirectory) return Result.UNSAFE_LEGACY
        // 属主不是 root 的旧目录属于 shell 或他人，root 不接管。
        if (ownerOf(legacyDirectory) != 0) return Result.NOT_APPLICABLE
        val legacyJournal = File(legacyDirectory, JOURNAL)
        if (!legacyJournal.isFile) return Result.NOTHING_TO_MIGRATE
        val targetJournal = File(targetDirectory, JOURNAL)
        if (targetJournal.exists()) return Result.TARGET_PRESENT
        return if (copyJournal(legacyJournal, targetJournal)) {
            Result.MIGRATED
        } else {
            Result.WRITE_FAILED
        }
    }
}
