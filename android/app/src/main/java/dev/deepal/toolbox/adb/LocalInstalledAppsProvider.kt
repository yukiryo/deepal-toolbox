package dev.deepal.toolbox.adb

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import java.io.File

data class LocalInstalledApp(
    val name: String,
    val packageName: String,
    val sourceDir: String,
    val splitSourceDirs: List<String>,
    val totalSizeBytes: Long,
    val isSplit: Boolean,
    val isSystem: Boolean
)

class LocalInstalledAppsProvider(private val context: Context) {
    fun list(includeSystem: Boolean = false): List<LocalInstalledApp> {
        val pm = context.packageManager
        val flags = PackageManager.GET_META_DATA or PackageManager.GET_CONFIGURATIONS
        val packages: List<PackageInfo> = if (android.os.Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION") pm.getInstalledPackages(flags)
        }
        return packages.asSequence()
            .mapNotNull { info -> toModel(pm, info) }
            .filter { includeSystem || !it.isSystem }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            .toList()
    }

    private fun toModel(pm: PackageManager, info: PackageInfo): LocalInstalledApp? {
        val appInfo = info.applicationInfo ?: return null
        val packageName = info.packageName?.trim().orEmpty()
        val sourceDir = appInfo.sourceDir?.trim().orEmpty()
        if (packageName.isEmpty() || sourceDir.isEmpty()) return null
        val splits = appInfo.splitSourceDirs?.toList().orEmpty().filter(String::isNotBlank)
        val files = listOf(sourceDir) + splits
        val size = files.sumOf { path -> runCatching { File(path).length() }.getOrDefault(0L) }
        return LocalInstalledApp(
            name = appInfo.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { packageName },
            packageName = packageName,
            sourceDir = sourceDir,
            splitSourceDirs = splits,
            totalSizeBytes = size,
            isSplit = splits.isNotEmpty(),
            isSystem = appInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0
        )
    }
}
