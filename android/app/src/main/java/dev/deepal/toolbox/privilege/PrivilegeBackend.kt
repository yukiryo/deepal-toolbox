package dev.deepal.toolbox.privilege

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException

enum class PrivilegeBackend {
    LOCAL_ADB, SHIZUKU;

    val label: String get() = if (this == LOCAL_ADB) "本机 ADB" else "Shizuku"

    companion object {
        fun parse(value: String?): PrivilegeBackend? = entries.firstOrNull { it.name == value }
    }
}

/** 在能力初始化前冻结证据，避免初始化写入的默认值改变迁移结论。 */
data class PrivilegeMigrationEvidence(
    val savedBackend: PrivilegeBackend?,
    val labPackage: Boolean,
    val localAdbConfigured: Boolean,
    val legacyLocalAdbInstall: Boolean,
    val autoScaleUsed: Boolean,
    val landscapeUsed: Boolean
)

object PrivilegeBackendPolicy {
    fun choose(evidence: PrivilegeMigrationEvidence): PrivilegeBackend = when {
        evidence.savedBackend != null -> evidence.savedBackend
        evidence.labPackage || evidence.localAdbConfigured || evidence.legacyLocalAdbInstall -> PrivilegeBackend.LOCAL_ADB
        evidence.autoScaleUsed || evidence.landscapeUsed -> PrivilegeBackend.SHIZUKU
        else -> PrivilegeBackend.LOCAL_ADB
    }
}

/** 后端选择只路由到所选实现；选中实现失败时由业务调用方报告，不会暗中改走另一实现。 */
object PrivilegeBackendRouter {
    fun <T> runSession(
        gate: PrivilegeOperationGate,
        parent: PrivilegeOperationGate.Lease? = null,
        localAdb: (PrivilegeOperationGate.Lease) -> T,
        shizuku: (PrivilegeOperationGate.Lease) -> T
    ): T = (gate.tryAcquire(PrivilegeOperation.SHELL, parent) ?: throw PrivilegeBusyException()).use { lease ->
        route(lease.session.backend, { localAdb(lease) }, { shizuku(lease) })
    }

    inline fun <T> route(
        backend: PrivilegeBackend,
        localAdb: () -> T,
        shizuku: () -> T
    ): T = when (backend) {
        PrivilegeBackend.LOCAL_ADB -> localAdb()
        PrivilegeBackend.SHIZUKU -> shizuku()
    }

    suspend inline fun <T> routeSuspending(
        backend: PrivilegeBackend,
        crossinline localAdb: suspend () -> T,
        crossinline shizuku: suspend () -> T
    ): T = when (backend) {
        PrivilegeBackend.LOCAL_ADB -> localAdb()
        PrivilegeBackend.SHIZUKU -> shizuku()
    }
}

/** 两启动入口和 AndroidTaskPort 共用；不允许 shell 修复或覆盖 root 的旧目录。 */
object AutoScaleDirectoryPolicy {
    const val PRIVATE_MODE = 448 // 0700

    fun path(ownerUid: Int, executionUid: Int): String {
        require(ownerUid > 0) { "Invalid owner UID" }
        requireExecutionUid(executionUid)
        return "/data/local/tmp/deepal-autoscale-$ownerUid" + if (executionUid == 0) "-root" else ""
    }

    fun validateOwner(executionUid: Int, actualUid: Int, isDirectory: Boolean) {
        requireExecutionUid(executionUid)
        if (!isDirectory || actualUid != executionUid) throw IOException("Unsafe autoscale directory owner or type")
    }

    /** 在 app_process 启动及输出重定向前也检查身份，不能先 chmod 一个旧 root 目录。 */
    fun prepareShellCommand(ownerUid: Int): String {
        val shell = path(ownerUid, 2000)
        val root = path(ownerUid, 0)
        return "umask 077 && autoscale_uid=\$(id -u) && case \"\$autoscale_uid\" in " +
            "2000) autoscale_dir='$shell' ;; 0) autoscale_dir='$root' ;; *) false ;; esac && " +
            "[ ! -L \"\$autoscale_dir\" ] && ([ -d \"\$autoscale_dir\" ] || mkdir -m 700 \"\$autoscale_dir\") && " +
            "[ \"\$(stat -c %u \"\$autoscale_dir\")\" = \"\$autoscale_uid\" ] && chmod 700 \"\$autoscale_dir\" && " +
            "[ ! -L \"\$autoscale_dir/daemon.out\" ] && " +
            "([ ! -e \"\$autoscale_dir/daemon.out\" ] || ([ -f \"\$autoscale_dir/daemon.out\" ] && " +
            "[ \"\$(stat -c %u \"\$autoscale_dir/daemon.out\")\" = \"\$autoscale_uid\" ]))"
    }

    /** lstat 拒绝符号链接与跨身份目录，再设置权限；错误必须留给恢复屏障处理。 */
    fun prepare(ownerUid: Int): File {
        val executionUid = android.os.Process.myUid()
        val directory = File(path(ownerUid, executionUid))
        if (!directory.exists()) Os.mkdir(directory.path, PRIVATE_MODE)
        val stat = Os.lstat(directory.path)
        validateOwner(executionUid, stat.st_uid, OsConstants.S_ISDIR(stat.st_mode))
        Os.chmod(directory.path, PRIVATE_MODE)
        val secured = Os.lstat(directory.path)
        validateOwner(executionUid, secured.st_uid, OsConstants.S_ISDIR(secured.st_mode))
        if (secured.st_mode and 511 != PRIVATE_MODE) throw IOException("Unsafe autoscale directory permissions")
        return directory
    }

    private fun requireExecutionUid(uid: Int) {
        require(uid == 0 || uid == 2000) { "Autoscale requires root or shell identity" }
    }
}
