package dev.deepal.toolbox.privilege

import android.content.SharedPreferences
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.json.JSONObject
import java.security.MessageDigest
import java.util.IdentityHashMap

enum class PrivilegeRestoreState { UNKNOWN, PENDING, CONFIRMED }
enum class PrivilegeSwitchStatus { CLEAR, PENDING, CORRUPT }

data class PrivilegeSwitchRecord(
    val oldBackend: PrivilegeBackend,
    val targetBackend: PrivilegeBackend,
    val generation: Long,
    val oldInstanceId: String?,
    val restoreState: PrivilegeRestoreState,
    val exitConfirmed: Boolean = false
) {
    init {
        require(oldBackend != targetBackend && generation > 0)
        require(oldInstanceId == null || oldInstanceId.matches(Regex("[a-f0-9]{24}")))
    }
}

data class PrivilegeSwitchRecovery(val status: PrivilegeSwitchStatus, val record: PrivilegeSwitchRecord? = null) {
    val blocksAutoScale: Boolean get() = status != PrivilegeSwitchStatus.CLEAR
}

/** 停止旧实例前落盘；未知/损坏记录保持屏障，不把 Binder 死亡等同于恢复完成。 */
class PrivilegeSwitchJournal(private val preferences: SharedPreferences) {
    val generation: Long get() = preferences.getLong(KEY_GENERATION, 0L)

    fun read(): PrivilegeSwitchRecovery = synchronized(lock) {
        failedCommits[preferences]?.let { return@synchronized PrivilegeSwitchRecovery(PrivilegeSwitchStatus.PENDING, it) }
        runCatching {
            val checkpoint = generation
            check(checkpoint >= 0)
            if (!preferences.contains(KEY_ENTRY)) return@synchronized PrivilegeSwitchRecovery(PrivilegeSwitchStatus.CLEAR)
            val json = JSONObject(preferences.getString(KEY_ENTRY, null) ?: error("Missing entry"))
            check(json.getInt("schema") == 1)
            val record = PrivilegeSwitchRecord(
                oldBackend = PrivilegeBackend.valueOf(json.getString("oldBackend")),
                targetBackend = PrivilegeBackend.valueOf(json.getString("targetBackend")),
                generation = json.getLong("generation"),
                oldInstanceId = if (json.isNull("oldInstanceId")) null else json.getString("oldInstanceId"),
                restoreState = PrivilegeRestoreState.valueOf(json.getString("restoreState")),
                exitConfirmed = json.getBoolean("exitConfirmed")
            )
            check(record.generation == checkpoint)
            PrivilegeSwitchRecovery(PrivilegeSwitchStatus.PENDING, record)
        }.getOrElse {
            log("journal_invalid", false)
            PrivilegeSwitchRecovery(PrivilegeSwitchStatus.CORRUPT)
        }
    }

    fun begin(record: PrivilegeSwitchRecord): Boolean = synchronized(lock) {
        if (read().blocksAutoScale) return@synchronized false
        val previous = runCatching { generation }.getOrElse { return@synchronized false }
        if (record.generation <= previous) return@synchronized false
        write(record, "journal_begin")
    }

    fun update(record: PrivilegeSwitchRecord): Boolean = synchronized(lock) {
        val old = read().record ?: return@synchronized false
        if (old.copy(restoreState = record.restoreState, exitConfirmed = record.exitConfirmed) != record ||
            record.restoreState.ordinal < old.restoreState.ordinal || (old.exitConfirmed && !record.exitConfirmed)) {
            return@synchronized false
        }
        write(record, "journal_update")
    }

    fun complete(generation: Long): Boolean = synchronized(lock) {
        val record = read().record ?: return@synchronized false
        if (record.generation != generation || record.restoreState != PrivilegeRestoreState.CONFIRMED || !record.exitConfirmed) {
            return@synchronized false
        }
        val saved = runCatching { preferences.edit().remove(KEY_ENTRY).commit() }.getOrDefault(false)
        rememberCommit(saved, record)
        log("journal_complete", saved, record)
        saved
    }

    private fun write(record: PrivilegeSwitchRecord, stage: String): Boolean {
        val saved = runCatching {
            val json = JSONObject()
                .put("schema", 1)
                .put("oldBackend", record.oldBackend.name)
                .put("targetBackend", record.targetBackend.name)
                .put("generation", record.generation)
                .put("oldInstanceId", record.oldInstanceId ?: JSONObject.NULL)
                .put("restoreState", record.restoreState.name)
                .put("exitConfirmed", record.exitConfirmed)
            preferences.edit().putString(KEY_ENTRY, json.toString()).putLong(KEY_GENERATION, record.generation).commit()
        }.getOrDefault(false)
        rememberCommit(saved, record)
        log(stage, saved, record)
        return saved
    }

    /** commit(false) 仍会改内存；跨 Journal 对象保留屏障，直到同步提交真正成功。 */
    private fun rememberCommit(saved: Boolean, record: PrivilegeSwitchRecord) {
        if (saved) failedCommits.remove(preferences) else failedCommits[preferences] = record
    }

    private fun log(stage: String, saved: Boolean, record: PrivilegeSwitchRecord? = null) {
        ToolboxDiagnostics.event("privilege", stage, if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "old=${record?.oldBackend} target=${record?.targetBackend} generation=${record?.generation} " +
                "restore=${record?.restoreState} exit_confirmed=${record?.exitConfirmed}")
    }

    companion object {
        const val PREFS = "privilege-switch-v1"
        private const val KEY_ENTRY = "entry"
        private const val KEY_GENERATION = "generation"
        private val lock = Any()
        private val failedCommits = IdentityHashMap<SharedPreferences, PrivilegeSwitchRecord>()

        /** 仅用于匹配候选实例，不能作为 PID 强杀依据；不落盘原始进程/启动身份。 */
        fun instanceId(rawIdentity: String): String {
            require(rawIdentity.isNotBlank())
            return MessageDigest.getInstance("SHA-256").digest(rawIdentity.toByteArray(Charsets.UTF_8))
                .take(12).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
