package dev.deepal.toolbox.adb

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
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
    private val context: Context? = null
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
    ): FilePushResult {
        require(localFile.isFile && localFile.length() > 0L) { "待推送文件不可用。" }
        val directory = remoteDirectory.trim().trimEnd('/').ifBlank { "/sdcard/Download" }
        require(directory.startsWith("/") && !directory.contains('\'')) { "远端目录无效。" }
        var target = "$directory/${localFile.name}"
        val exists = runCatching { session.remoteStat(target); true }.getOrDefault(false)
        if (exists && conflict == FileConflictAction.CANCEL) throw java.util.concurrent.CancellationException("用户取消文件覆盖。")
        if (exists && conflict == FileConflictAction.KEEP_BOTH) {
            val names = runCatching { session.executeShell("ls -1 '$directory'").stdout.lineSequence().toSet() }.getOrDefault(emptySet())
            target = "$directory/${FilePushConflictPolicy.keepBothName(localFile.name, names)}"
        }
        try {
            localFile.inputStream().use { input -> session.pushStream(input, target, localFile.length(), progress, isCancelled) }
            return FilePushResult(target, localFile.length())
        } catch (error: Throwable) {
            runCatching { session.executeShell("rm -f -- '${target.replace("'", "'\\''")}'") }
            throw error
        }
    }

    fun screenshot(progress: (Long, Long?) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }): File {
        val remote = "/data/local/tmp/deepal-shot-${UUID.randomUUID().toString().replace("-", "")}.png"
        val targetDir = File(requireNotNull(context).cacheDir, "screenshots").apply { mkdirs() }
        val local = File(targetDir, "shot-${System.currentTimeMillis()}.png")
        try {
            val result = session.executeShell("screencap -p '$remote'")
            check(result.exitCode == 0) { "车机截屏失败。" }
            val stat = session.remoteStat(remote)
            require(stat.sizeBytes in 8L..ScreenshotPolicy.MAX_BYTES) { "车机截屏文件大小无效。" }
            FileOutputStream(local).use { output -> session.receiveStream(remote, output, stat.sizeBytes, progress, isCancelled) }
            ScreenshotPolicy.validate(local).getOrThrow()
            return local
        } catch (error: Throwable) {
            local.delete()
            throw error
        } finally {
            runCatching { session.executeShell("rm -f -- '$remote'") }
        }
    }

    fun saveScreenshotToGallery(file: File): Boolean {
        val appContext = requireNotNull(context).applicationContext
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "深蓝L06-${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (android.os.Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DeepalToolbox")
        }
        val uri = appContext.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        return runCatching {
            appContext.contentResolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } }
                ?: error("无法打开相册写入流")
            true
        }.getOrElse { appContext.contentResolver.delete(uri, null, null); false }
    }

    fun activateShizuku(): Boolean {
        val path = session.executeShell(ShizukuActivationPolicy.pathCommand())
            .stdout.lineSequence().map(String::trim).firstOrNull { it.startsWith("package:") }
            ?.removePrefix("package:")?.trim() ?: return false
        val lib = session.executeShell("find '${path.substringBeforeLast('/')}' -name libshizuku.so -type f 2>/dev/null | head -n 1")
            .stdout.lineSequence().map(String::trim).firstOrNull { it.startsWith("/data/") } ?: return false
        val started = session.executeShell(ShizukuActivationPolicy.starterCommand(lib, path))
        if (started.exitCode != 0) return false
        return session.executeShell(ShizukuActivationPolicy.verifyCommand()).stdout.trim().isNotEmpty()
    }

    private fun runCommand(command: String): Boolean = session.executeShell(command).exitCode == 0
}
