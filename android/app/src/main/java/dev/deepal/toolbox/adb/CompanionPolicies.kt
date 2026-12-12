package dev.deepal.toolbox.adb

import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

data class ApkSessionPiece(val file: File, val remotePath: String)

/** QuickCarInstallCoordinator 与手机伴侣共用的进程级互斥门。 */
internal object AdbCompanionOperationGate {
    private val holder = AtomicReference<Any?>(null)
    fun tryBegin(owner: Any): Boolean = holder.compareAndSet(null, owner)
    fun end(owner: Any) { holder.compareAndSet(owner, null) }
}

object MultiApkInstallPolicy {
    fun temporaryPath(): String = "/data/local/tmp/deepal-split-${UUID.randomUUID().toString().replace("-", "")}.apk"

    fun validatePieces(pieces: List<File>): Result<List<File>> {
        if (pieces.isEmpty()) return Result.failure(IllegalArgumentException("请选择至少一个 APK 分片。"))
        val valid = pieces.map { it.absoluteFile }
        val invalid = valid.firstOrNull { !it.isFile || it.length() <= 0L || !it.name.endsWith(".apk", true) }
        return if (invalid == null) Result.success(valid) else
            Result.failure(IllegalArgumentException("APK 分片不可用：${invalid.name.take(80)}"))
    }

    fun createCommand(): String = "setprop vecentek.model 1 >/dev/null 2>&1; pm install-create -r"
    fun writeCommand(sessionId: String, remotePath: String, index: Int, length: Long): String {
        require(sessionId.isNotEmpty() && sessionId.all { it in '0'..'9' }) { "安装会话编号无效。" }
        require(index >= 0) { "分片序号无效。" }
        require(remotePath.isNotBlank() && !remotePath.contains('\'') && !remotePath.contains('\n'))
        require(length >= 0L) { "分片大小无效。" }
        return "pm install-write -S $length $sessionId $index '$remotePath'"
    }
    fun commitCommand(sessionId: String): String {
        require(sessionId.isNotEmpty() && sessionId.all { it in '0'..'9' }) { "安装会话编号无效。" }
        return "pm install-commit $sessionId"
    }
    fun abandonCommand(sessionId: String): String {
        require(sessionId.isNotEmpty() && sessionId.all { it in '0'..'9' }) { "安装会话编号无效。" }
        return "pm install-abandon $sessionId"
    }
    fun cleanupCommand(paths: List<String>): String = paths
        .filter { it.isNotBlank() && !it.contains('\'') && !it.contains('\n') }
        .joinToString("; ") { "rm -f -- '${it.replace("'", "'\\''")}'" }
}

enum class FileConflictAction { OVERWRITE, KEEP_BOTH, CANCEL }

object FilePushConflictPolicy {
    fun choose(exists: Boolean, action: FileConflictAction): FileConflictAction =
        if (!exists) FileConflictAction.OVERWRITE else action

    fun keepBothName(name: String, existingNames: Set<String>): String {
        val clean = name.substringAfterLast('/').ifBlank { "文件" }
        if (clean !in existingNames) return clean
        val dot = clean.lastIndexOf('.')
        val base = if (dot > 0) clean.substring(0, dot) else clean
        val ext = if (dot > 0) clean.substring(dot) else ""
        var index = 2
        while ("$base ($index)$ext" in existingNames) index++
        return "$base ($index)$ext"
    }
}

object CarAppManagementPolicy {
    private val packageNamePattern = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*$")

    fun validatePackageName(packageName: String): Boolean = packageNamePattern.matches(packageName.trim())

    fun requirePackageName(packageName: String): String = packageName.trim().also {
        require(validatePackageName(it)) { "应用包名格式无效。" }
    }

    fun listUserPackagesCommand(includeSystem: Boolean = false): String =
        if (includeSystem) "pm list packages" else "pm list packages -3"

    fun openCommand(packageName: String): String {
        val safe = requirePackageName(packageName)
        return "monkey -p $safe -c android.intent.category.LAUNCHER 1"
    }
    fun forceStopCommand(packageName: String): String = "am force-stop ${requirePackageName(packageName)}"
    fun uninstallCommand(packageName: String): String = "pm uninstall ${requirePackageName(packageName)}"
}

object ScreenshotPolicy {
    const val MAX_BYTES = 32L * 1024 * 1024
    private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

    fun isValidPng(bytes: ByteArray): Boolean = bytes.size >= PNG_MAGIC.size && bytes.copyOf(PNG_MAGIC.size).contentEquals(PNG_MAGIC)
    fun validate(file: File): Result<File> = runCatching {
        require(file.isFile && file.length() in PNG_MAGIC.size.toLong()..MAX_BYTES) { "截屏文件大小无效。" }
        require(isValidPng(file.inputStream().use { it.readNBytes(PNG_MAGIC.size) })) { "车机返回的不是有效 PNG 截屏。" }
        file
    }
}

object ShizukuActivationPolicy {
    const val PACKAGE = "moe.shizuku.privileged.api"

    fun pathCommand(): String = "pm path $PACKAGE"
    fun starterCommand(libPath: String, packagePath: String): String {
        require(libPath.startsWith("/data/") && !libPath.contains('\''))
        require(packagePath.startsWith("/data/") && !packagePath.contains('\''))
        return "'$libPath' --apk='$packagePath'"
    }
    fun verifyCommand(): String = "pidof shizuku_server"
}

object AdbFailureCodeMapper {
    fun describe(code: String): String = when (code.trim()) {
        "INSTALL_FAILED_UPDATE_INCOMPATIBLE" -> "签名不一致：可先卸载车机上的旧版应用，再重新安装。"
        "INSTALL_FAILED_VERSION_DOWNGRADE" -> "车机已有更高版本，请先卸载旧版或使用更高版本安装包。"
        "INSTALL_FAILED_INSUFFICIENT_STORAGE" -> "车机存储空间不足，请清理空间后重试。"
        "INSTALL_FAILED_INVALID_APK" -> "APK 文件损坏或格式无效，请重新获取完整安装包。"
        "INSTALL_FAILED_NO_MATCHING_ABIS" -> "APK 不支持车机处理器架构。"
        else -> "车机安装失败（$code），请检查安装包、签名和剩余空间。"
    }
}
