package dev.deepal.toolbox.privilege

import android.content.SharedPreferences
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import org.json.JSONObject
import java.security.MessageDigest
import java.util.IdentityHashMap

enum class PrivilegeRestoreState { UNKNOWN, PENDING, CONFIRMED }
enum class PrivilegeSwitchStatus { CLEAR, PENDING, CORRUPT, WRITE_FAILED }

data class PrivilegeSwitchRecord(
    val oldBackend: PrivilegeBackend,
    val targetBackend: PrivilegeBackend,
    val generation: Long,
    val oldInstanceId: String?,
    val restoreState: PrivilegeRestoreState,
    val exitConfirmed: Boolean = false,
    val bootCount: Int = -1,
    val oldExecutionUid: Int = -1,
    val reconnect: Boolean = false
) {
    init {
        require((oldBackend != targetBackend || reconnect) && generation > 0)
        require(bootCount >= -1 && oldExecutionUid in listOf(-1, 0, 2000))
        require(oldInstanceId == null || oldInstanceId.matches(Regex("[a-f0-9]{24}")))
    }
}

data class PrivilegeSwitchRecovery(val status: PrivilegeSwitchStatus, val record: PrivilegeSwitchRecord? = null) {
    val blocksAutoScale: Boolean get() = status != PrivilegeSwitchStatus.CLEAR
}

/** 停止旧实例前落盘；未知/损坏记录保持屏障，不把 Binder 死亡等同于恢复完成。 */
class PrivilegeSwitchJournal(
    private val preferences: SharedPreferences,
    private val diagnostics: PrivilegeDiagnostics = PrivilegeDiagnostics.DEFAULT
) {
    /** 无效代次不冒充 0；失败写入后只暴露上一次可靠的代次。 */
    val generation: Long? get() = synchronized(lock) {
        failedCommits[preferences]?.generation ?: runCatching { storedGeneration() }.getOrElse {
            log("generation_invalid", false, error = it)
            null
        }
    }

    fun read(): PrivilegeSwitchRecovery = synchronized(lock) {
        failedCommits[preferences]?.let { return@synchronized it.recovery }
        runCatching {
            val checkpoint = storedGeneration()
            if (!preferences.contains(KEY_ENTRY)) return@synchronized PrivilegeSwitchRecovery(PrivilegeSwitchStatus.CLEAR)
            val json = JSONObject(preferences.getString(KEY_ENTRY, null) ?: error("Missing entry"))
            check(json.getInt("schema") == 1)
            val record = PrivilegeSwitchRecord(
                oldBackend = PrivilegeBackend.valueOf(json.getString("oldBackend")),
                targetBackend = PrivilegeBackend.valueOf(json.getString("targetBackend")),
                generation = json.getLong("generation"),
                oldInstanceId = if (json.isNull("oldInstanceId")) null else json.getString("oldInstanceId"),
                restoreState = PrivilegeRestoreState.valueOf(json.getString("restoreState")),
                exitConfirmed = json.getBoolean("exitConfirmed"),
                bootCount = json.optInt("bootCount", -1),
                oldExecutionUid = json.optInt("oldExecutionUid", -1),
                reconnect = json.optBoolean("reconnect", false)
            )
            check(record.generation == checkpoint)
            PrivilegeSwitchRecovery(PrivilegeSwitchStatus.PENDING, record)
        }.getOrElse {
            log("journal_invalid", false, error = it)
            PrivilegeSwitchRecovery(PrivilegeSwitchStatus.CORRUPT)
        }
    }

    fun begin(record: PrivilegeSwitchRecord): Boolean = synchronized(lock) {
        val rollback = failedCommits[preferences]?.takeIf { it.recovery.status == PrivilegeSwitchStatus.WRITE_FAILED }
        if (rollback != null && !rollbackBegin(rollback.generation)) return@synchronized reject("begin", "rollback_unconfirmed", record)
        if (read().blocksAutoScale) return@synchronized reject("begin", "recovery_pending", record)
        val previous = generation ?: return@synchronized reject("begin", "invalid_generation", record)
        if (record.generation <= previous) return@synchronized reject("begin", "stale_generation", record)
        val saved = write(record, "journal_begin")
        if (saved) failedCommits.remove(preferences) else rollbackBegin(previous)
        saved
    }

    fun update(record: PrivilegeSwitchRecord): Boolean = synchronized(lock) {
        val old = read().record ?: return@synchronized reject("update", "no_valid_record", record)
        if (old.copy(restoreState = record.restoreState, exitConfirmed = record.exitConfirmed) != record ||
            record.restoreState.ordinal < old.restoreState.ordinal || (old.exitConfirmed && !record.exitConfirmed)) {
            return@synchronized reject("update", "stale_or_regressing_record", record)
        }
        val saved = write(record, "journal_update")
        rememberPersisted(saved, old)
        saved
    }

    fun complete(generation: Long): Boolean = synchronized(lock) {
        val record = read().record ?: return@synchronized reject("complete", "no_valid_record")
        if (record.generation != generation || record.restoreState != PrivilegeRestoreState.CONFIRMED || !record.exitConfirmed) {
            return@synchronized reject("complete", "restore_or_exit_unconfirmed", record)
        }
        val result = runCatching { preferences.edit().remove(KEY_ENTRY).commit() }
        val saved = result.getOrDefault(false)
        rememberPersisted(saved, record)
        log("journal_complete", saved, record, result.exceptionOrNull(), failureReason(result))
        saved
    }

    private fun write(record: PrivilegeSwitchRecord, stage: String): Boolean {
        val result = runCatching {
            val json = JSONObject()
                .put("schema", 1)
                .put("oldBackend", record.oldBackend.name)
                .put("targetBackend", record.targetBackend.name)
                .put("generation", record.generation)
                .put("oldInstanceId", record.oldInstanceId ?: JSONObject.NULL)
                .put("restoreState", record.restoreState.name)
                .put("exitConfirmed", record.exitConfirmed)
                .put("bootCount", record.bootCount)
                .put("oldExecutionUid", record.oldExecutionUid)
                .put("reconnect", record.reconnect)
            preferences.edit().putString(KEY_ENTRY, json.toString()).putLong(KEY_GENERATION, record.generation).commit()
        }
        val saved = result.getOrDefault(false)
        log(stage, saved, record, result.exceptionOrNull(), failureReason(result))
        return saved
    }

    private fun storedGeneration(): Long {
        val value = preferences.all[KEY_GENERATION] ?: 0L
        check(value is Long && value >= 0) { "Invalid journal generation" }
        return value
    }

    /** begin 未生效时撤回内存污染；回滚失败显式保留可重试的写入故障，而非虚假的 PENDING。 */
    private fun rollbackBegin(previous: Long): Boolean {
        val result = runCatching { preferences.edit().remove(KEY_ENTRY).putLong(KEY_GENERATION, previous).commit() }
        val saved = result.getOrDefault(false)
        if (saved) failedCommits.remove(preferences) else failedCommits[preferences] = FailedCommit(
            PrivilegeSwitchRecovery(PrivilegeSwitchStatus.WRITE_FAILED), previous)
        log("journal_begin_rollback", saved, error = result.exceptionOrNull(), reason = failureReason(result))
        return saved
    }

    /** update/complete 失败，只记住最后已落盘的旧状态。 */
    private fun rememberPersisted(saved: Boolean, old: PrivilegeSwitchRecord) {
        if (saved) failedCommits.remove(preferences) else failedCommits[preferences] = FailedCommit(
            PrivilegeSwitchRecovery(PrivilegeSwitchStatus.PENDING, old), old.generation)
    }

    private fun failureReason(result: Result<Boolean>): String =
        if (result.isFailure) "exception" else if (result.getOrDefault(false)) "none" else "commit_false"

    private fun reject(action: String, reason: String, record: PrivilegeSwitchRecord? = null): Boolean {
        log("journal_${action}_rejected", false, record, reason = reason)
        return false
    }

    private fun log(stage: String, saved: Boolean, record: PrivilegeSwitchRecord? = null,
                    error: Throwable? = null, reason: String = "none") {
        diagnostics.event(stage, if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "old=${record?.oldBackend} target=${record?.targetBackend} generation=${record?.generation} " +
                "restore=${record?.restoreState} exit_confirmed=${record?.exitConfirmed} reason=$reason", error)
    }

    companion object {
        const val PREFS = "privilege-switch-v1"
        private const val KEY_ENTRY = "entry"
        private const val KEY_GENERATION = "generation"
        private val lock = Any()
        private data class FailedCommit(val recovery: PrivilegeSwitchRecovery, val generation: Long)
        private val failedCommits = IdentityHashMap<SharedPreferences, FailedCommit>()

        /** 仅用于匹配候选实例，不能作为 PID 强杀依据；不落盘原始进程/启动身份。 */
        fun instanceId(rawIdentity: String): String {
            require(rawIdentity.isNotBlank())
            return MessageDigest.getInstance("SHA-256").digest(rawIdentity.toByteArray(Charsets.UTF_8))
                .take(12).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
