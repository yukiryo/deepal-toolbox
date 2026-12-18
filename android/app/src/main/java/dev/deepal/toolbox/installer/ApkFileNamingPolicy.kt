package dev.deepal.toolbox.installer

import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** 面向用户的安装包校验受控异常：不透传底层路径或 URI。 */
class ApkInvalidInputException(
    val reasonCode: String,
    userMessage: String,
    cause: Throwable? = null
) : IllegalArgumentException(userMessage, cause)

sealed class ApkValidationResult {
    data class Valid(val sizeBytes: Long) : ApkValidationResult()
    data class Invalid(val reasonCode: String, val userMessage: String) : ApkValidationResult()
}

/**
 * QQ / 微信等应用保存安装包时会自动把 `xxx.apk` 改名为 `xxx.apk.1`（再次保存或转发可能变为 `.apk.2`、`.apk.1.1`…）。
 * 这里统一判定可接受的安装包文件名、选择器 MIME、真 APK 预检、「修改 APK」导出名与脱敏日志字段。
 */
object ApkFileNamingPolicy {
    const val MAX_INSTALL_APK_BYTES: Long = 2L * 1024 * 1024 * 1024
    val PICKER_MIME_TYPES: Array<String> = arrayOf("*/*")

    private val supportedName = Regex("(?i)^.+\\.apk(\\.\\d+)*$")
    private val trailingApkSuffix = Regex("(?i)(?:\\.apk(?:\\.\\d+)*)$")
    private val zipMagic = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    fun isSupportedApkName(displayName: String?): Boolean {
        val name = displayName?.trim().orEmpty()
        return name.isNotEmpty() && supportedName.matches(name)
    }

    fun isNumberedApkName(displayName: String?): Boolean {
        val name = displayName?.trim().orEmpty()
        return isSupportedApkName(name) && !name.endsWith(".apk", ignoreCase = true)
    }

    fun displayNameForUi(rawDisplayName: String?, fallback: String = "安装包.apk"): String {
        val clean = rawDisplayName.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .filter { !it.isISOControl() }
            .trim()
            .take(120)
        return clean.takeUnless { it.isBlank() || it == "." || it == ".." } ?: fallback
    }

    /** 只用于脱敏诊断的类型标签，不记录原始文件名。 */
    fun kindLabel(displayName: String?): String {
        val name = displayName?.trim().orEmpty()
        return when {
            name.isEmpty() -> "unknown"
            name.endsWith(".apk", ignoreCase = true) -> "apk"
            isSupportedApkName(name) -> "apk_numbered"
            else -> "other"
        }
    }

    fun modifiedOutputName(displayName: String): String {
        val base = displayName.trim().replace(trailingApkSuffix, "").trim().ifBlank { "安装包" }
        return "$base-修改.apk"
    }

    fun validateApkFile(file: File): ApkValidationResult {
        if (!file.isFile) {
            return ApkValidationResult.Invalid("missing_file", "所选安装包不存在或无法读取。")
        }
        val length = file.length()
        if (length <= 0L) {
            return ApkValidationResult.Invalid("empty_file", "所选文件为空，不是有效的 APK 安装包。")
        }
        if (length > MAX_INSTALL_APK_BYTES) {
            return ApkValidationResult.Invalid("too_large", "所选文件超过安全大小限制，无法安装。")
        }
        val headerValid = try {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < zipMagic.size.toLong()) {
                    false
                } else {
                    val header = ByteArray(zipMagic.size)
                    raf.readFully(header)
                    header.contentEquals(zipMagic)
                }
            }
        } catch (_: IOException) {
            return ApkValidationResult.Invalid("read_failed", "无法读取所选文件，请重新选择或检查文件权限。")
        }
        if (!headerValid) {
            return ApkValidationResult.Invalid("not_zip", "所选文件不是有效的 APK 安装包（文件格式不符）。")
        }
        val hasManifest = try {
            ZipFile(file).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
        } catch (_: ZipException) {
            return ApkValidationResult.Invalid("corrupt_zip", "所选文件已损坏或不是完整的 APK 安装包。")
        } catch (_: IOException) {
            return ApkValidationResult.Invalid("corrupt_zip", "所选文件已损坏或不是完整的 APK 安装包。")
        }
        if (!hasManifest) {
            return ApkValidationResult.Invalid("missing_manifest", "所选文件不是 APK 安装包（缺少 AndroidManifest.xml）。")
        }
        return ApkValidationResult.Valid(length)
    }

    fun copyStreamAndValidateApk(
        openInput: () -> InputStream?,
        destination: File,
        maxBytes: Long = MAX_INSTALL_APK_BYTES,
        checkCancelled: () -> Unit = {}
    ): ApkValidationResult {
        destination.parentFile?.mkdirs()
        var exceeded = false
        try {
            val input = openInput() ?: run {
                runCatching { destination.delete() }
                return ApkValidationResult.Invalid("unreadable_stream", "无法读取所选文件，请重新选择或检查文件权限。")
            }
            input.use { source ->
                destination.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        checkCancelled()
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > maxBytes) {
                            exceeded = true
                            break
                        }
                        out.write(buffer, 0, count)
                    }
                    out.flush()
                }
            }
        } catch (cancelled: CancellationException) {
            runCatching { destination.delete() }
            throw cancelled
        } catch (_: IOException) {
            runCatching { destination.delete() }
            return ApkValidationResult.Invalid("read_failed", "无法读取所选文件，请重新选择或检查文件权限。")
        } catch (_: SecurityException) {
            runCatching { destination.delete() }
            return ApkValidationResult.Invalid("read_failed", "无法读取所选文件，请重新选择或检查文件权限。")
        }
        if (exceeded) {
            runCatching { destination.delete() }
            return ApkValidationResult.Invalid("too_large", "所选文件超过安全大小限制，无法安装。")
        }
        val validation = validateApkFile(destination)
        if (validation is ApkValidationResult.Invalid) {
            runCatching { destination.delete() }
        }
        return validation
    }

    fun formatDiagnosticDetail(
        entry: String,
        kind: String,
        sizeBytes: Long = 0L,
        reason: String = "",
        target: String = ""
    ): String = listOfNotNull(
        "entry=${entry.trim().ifBlank { "unknown" }}",
        "kind=${kind.trim().ifBlank { "unknown" }}",
        sizeBytes.takeIf { it > 0L }?.let { "size_bytes=$it" },
        target.trim().takeIf { it.isNotEmpty() }?.let { "target=$it" },
        reason.trim().takeIf { it.isNotEmpty() }?.let { "reason=$it" }
    ).joinToString(" ")
}
