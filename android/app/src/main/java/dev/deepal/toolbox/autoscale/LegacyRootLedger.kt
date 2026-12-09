package dev.deepal.toolbox.autoscale

import java.io.File

/**
 * 旧版 Shizuku root 服务把账本写在无后缀目录；新版 root 使用 `-root` 目录。
 * 仅 root 身份、且旧目录属主确为 root 时迁移；shell 永不读写或覆盖 root 账本。
 */
internal object LegacyRootLedger {
    const val JOURNAL = "journal.json"
    const val JOURNAL_BAK = "journal.json.bak"

    /** 与 AndroidTaskPort.load 相同：有效 json 优先，否则使用备份，无法确认则返回 null。 */
    fun selectSource(directory: File): File? {
        val json = File(directory, JOURNAL)
        val bak = File(directory, JOURNAL_BAK)
        fun valid(file: File): Boolean = file.isFile && runCatching {
            org.json.JSONObject(file.readText()).has("version")
        }.getOrDefault(false)
        return when {
            valid(json) -> json
            valid(bak) -> bak
            else -> null
        }
    }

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
        // 已知是 shell/他人则不接管；属主未知时必须暂停，不能把旧账本当作不存在。
        val legacyOwner = ownerOf(legacyDirectory) ?: return Result.UNSAFE_LEGACY
        if (legacyOwner != 0) return Result.NOT_APPLICABLE
        val legacyJournal = selectSource(legacyDirectory) ?: return Result.NOTHING_TO_MIGRATE
        val targetJournal = File(targetDirectory, JOURNAL)
        if (targetJournal.exists()) return Result.TARGET_PRESENT
        return if (copyJournal(legacyJournal, targetJournal)) {
            Result.MIGRATED
        } else {
            Result.WRITE_FAILED
        }
    }
}
