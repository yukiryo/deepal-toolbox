package dev.deepal.toolbox.adb

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class CarOverview(
    val model: String,
    val androidVersion: String,
    val sdk: Int,
    val resolution: String,
    val dpi: Int,
    val storageBytes: Long,
    val memoryBytes: Long
)

data class CarInstalledApp(val packageName: String, val label: String = "")
data class FilePushResult(val remotePath: String, val bytes: Long)

class RemoteCarCapabilities(
    private val session: RemoteAdbSessionManager,
    private val context: Context? = null,
    private val cacheDirectory: File? = context?.cacheDir
) {
    fun overview(): CarOverview {
        val output = session.executeShell("printf 'model=%s\\nandroid=%s\\nsdk=%s\\n' \"$(getprop ro.product.model)\" \"$(getprop ro.build.version.release)\" \"$(getprop ro.build.version.sdk)\"; wm size; wm density; df -k /data; grep MemTotal /proc/meminfo")
        check(output.exitCode == 0) { "读取车机概况失败。" }
        val lines = output.stdout.replace('\r', '\n').lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        fun value(key: String): String = lines.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.trim().orEmpty()
        val size = lines.firstOrNull { it.contains('x') && it.any(Char::isDigit) }?.substringAfterLast(' ')?.takeIf { it.contains('x') } ?: "未知"
        val density = lines.firstOrNull { it.startsWith("Physical density:") || it.startsWith("Override density:") }
            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        val storage = lines.firstOrNull { it.startsWith("/data") || it.contains(" /data") }
            ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.times(1024L) ?: 0L
        val memory = lines.firstOrNull { it.startsWith("MemTotal") }?.filter(Char::isDigit)?.toLongOrNull()?.times(1024L) ?: 0L
        return CarOverview(value("model"), value("android"), value("sdk").toIntOrNull() ?: 0, size, density, storage, memory)
    }

    fun listApps(includeSystem: Boolean = false): List<CarInstalledApp> {
        val output = session.executeShell(CarAppManagementPolicy.listUserPackagesCommand(includeSystem))
        check(output.exitCode == 0) { "读取车机应用列表失败。" }
        return output.stdout.lineSequence().map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").substringBefore('/').trim() }
            .filter(CarAppManagementPolicy::validatePackageName)
            .distinct().sorted().map { CarInstalledApp(it, it) }.toList()
    }

    fun openApp(packageName: String) = runCommand(CarAppManagementPolicy.openCommand(packageName))
    fun forceStop(packageName: String) = runCommand(CarAppManagementPolicy.forceStopCommand(packageName))
    fun uninstall(packageName: String) = runCommand(CarAppManagementPolicy.uninstallCommand(packageName))

    fun pushFile(
        localFile: File,
        remoteDirectory: String = "/sdcard/Download/",
        conflict: FileConflictAction = FileConflictAction.OVERWRITE,
        progress: (Long, Long?) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): FilePushResult = session.transaction("push_file") {
        require(localFile.isFile && localFile.length() > 0L) { "待推送文件不可用。" }
        val directory = remoteDirectory.trim().trimEnd('/').ifBlank { "/sdcard/Download" }
        require(directory.startsWith("/") && !directory.contains('\'')) { "远端目录无效。" }
        val bytes = localFile.length()
        var target = "$directory/${localFile.name}"
        fun quote(path: String) = "'${path.replace("'", "'\\''")}'"
        val probe = session.executeShell("if [ -e ${quote(target)} ] || [ -L ${quote(target)} ]; then echo EXISTS; " +
            "elif [ -d ${quote(directory)} ] && [ -r ${quote(directory)} ] && [ -x ${quote(directory)} ]; then echo MISSING; else exit 1; fi")
        check(probe.exitCode == 0 && probe.stdout.trim() in listOf("EXISTS", "MISSING")) { "无法确认车机上的同名文件，未上传。" }
        val exists = probe.stdout.trim() == "EXISTS"
        if (exists && conflict == FileConflictAction.CANCEL) throw java.util.concurrent.CancellationException("用户取消文件覆盖。")
        if (exists && conflict == FileConflictAction.KEEP_BOTH) {
            val listed = session.executeShell("ls -1 ${quote(directory)}")
            check(listed.exitCode == 0) { "无法读取车机文件列表，未上传。" }
            val names = listed.stdout.lineSequence().toSet() + localFile.name
            target = "$directory/${FilePushConflictPolicy.keepBothName(localFile.name, names)}"
        }
        val temporary = "$target.deepal-${UUID.randomUUID().toString().replace("-", "")}.tmp"
        try {
            localFile.inputStream().use { input -> session.pushStream(input, temporary, bytes, progress, isCancelled) }
            check(!isCancelled()) { "文件传输已取消。" }
            val replaced = session.executeShell("mv -f -- ${quote(temporary)} ${quote(target)}")
            check(replaced.exitCode == 0) { "文件已传输，但车机未能保存到目标位置。" }
            FilePushResult(target, bytes)
        } finally {
            runCatching { session.executeShell("rm -f -- ${quote(temporary)}") }
        }
    }

    fun screenshot(progress: (Long, Long?) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }): File = session.transaction("screenshot") {
        val remote = "/data/local/tmp/deepal-shot-${UUID.randomUUID().toString().replace("-", "")}.png"
        val targetDir = File(requireNotNull(cacheDirectory), "screenshots").apply { mkdirs() }
        val local = File(targetDir, "shot-${System.currentTimeMillis()}.png")
        try {
            val result = session.executeShell("screencap -p '$remote'")
            check(result.exitCode == 0) { "车机截屏失败。" }
            val stat = session.remoteStat(remote)
            require(stat.sizeBytes in 8L..ScreenshotPolicy.MAX_BYTES) { "车机截屏文件大小无效。" }
            FileOutputStream(local).use { output -> session.receiveStream(remote, output, stat.sizeBytes, progress, isCancelled) }
            ScreenshotPolicy.validate(local).getOrThrow()
            local
        } catch (error: Throwable) {
            local.delete()
            throw error
        } finally {
            runCatching { session.executeShell("rm -f -- '$remote'") }
        }
    }

    /** API 26 起统一走系统文件选择器，不直接写入旧系统公共相册。 */
    fun createScreenshotSaveIntent(): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "image/png"
        putExtra(Intent.EXTRA_TITLE, "深蓝L06-${System.currentTimeMillis()}.png")
    }

    fun saveScreenshotToDocument(file: File, destination: Uri): Boolean {
        val result = ScreenshotPolicy.saveDocument(file) {
            requireNotNull(context).applicationContext.contentResolver.openOutputStream(destination)
        }
        ToolboxDiagnostics.event("companion_adb", "save_screenshot",
            if (result) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE, "destination=document")
        return result
    }

    fun activateShizuku(): Boolean = session.transaction("activate_shizuku") {
        val path = session.executeShell(ShizukuActivationPolicy.pathCommand())
            .stdout.lineSequence().map(String::trim).firstOrNull { it.startsWith("package:") }
            ?.removePrefix("package:")?.trim() ?: return@transaction false
        val lib = session.executeShell("find '${path.substringBeforeLast('/')}' -name libshizuku.so -type f 2>/dev/null | head -n 1")
            .stdout.lineSequence().map(String::trim).firstOrNull { it.startsWith("/data/") } ?: return@transaction false
        val started = session.executeShell(ShizukuActivationPolicy.starterCommand(lib, path))
        if (started.exitCode != 0) return@transaction false
        session.executeShell(ShizukuActivationPolicy.verifyCommand()).stdout.trim().isNotEmpty()
    }

    private fun runCommand(command: String): Boolean = session.executeShell(command).exitCode == 0
}
