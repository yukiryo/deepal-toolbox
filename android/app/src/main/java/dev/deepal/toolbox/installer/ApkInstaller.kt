package dev.deepal.toolbox.installer

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.shizuku.ShizukuGateway
import java.io.File

object ApkInstaller {
    fun state(context: Context): InstallerState {
        val shizuku = ShizukuGateway.state(context)
        return InstallerState(
            shizukuReady = shizuku.granted,
            directInstallCapable = false,
            message = if (shizuku.granted) "可尝试系统安装器，隐藏接口结果需等待真实回调" else shizuku.message
        )
    }

    fun install(context: Context, apk: Uri, preferShizuku: Boolean): Result<String> = runCatching {
        ToolboxDiagnostics.initialize(context.applicationContext)
        ToolboxDiagnostics.event("installer", "install", DiagnosticResult.START, "开始安装；优先Shizuku=$preferShizuku")
        val cache = File(context.cacheDir, "installer")
        if (!cache.exists() && !cache.mkdirs()) throw IllegalStateException("无法创建安装缓存")
        pruneOldCache(cache)
        val staged = File(cache, "install-${System.currentTimeMillis()}.apk")
        val resolver = context.contentResolver
        resolver.openInputStream(apk)?.use { input -> staged.outputStream().use { output -> input.copyTo(output) } }
            ?: throw IllegalStateException("无法读取所选 APK")
        if (staged.length() == 0L) throw IllegalStateException("所选 APK 是空文件")
        if (preferShizuku) {
            val direct = tryDirectInstall(context, staged)
            if (direct.isSuccess) return@runCatching direct.getOrThrow()
            ToolboxDiagnostics.event(
                "installer", "direct_fallback", DiagnosticResult.FAILURE,
                "Shizuku 直连路径不可用，改用系统安装界面；原因=${direct.exceptionOrNull()?.javaClass?.simpleName}"
            )
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", staged)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .getOrElse { error -> throw IllegalStateException("无法打开系统安装界面", error) }
        ToolboxDiagnostics.event("installer", "install", DiagnosticResult.SUCCESS, "已交给系统安装界面，等待用户确认")
        "已打开系统安装界面；安装结果由系统回调决定，工具箱不提前宣称成功"
    }.onFailure { error -> ToolboxDiagnostics.eventChain("installer", "install", "安装流程失败", error) }

    private fun pruneOldCache(cache: File) {
        val files = cache.listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }
            ?.sortedByDescending(File::lastModified) ?: return
        files.drop(1).forEach { runCatching { it.delete() } }
    }

    private fun tryDirectInstall(context: Context, staged: File): Result<String> = runCatching {
        val shizuku = ShizukuGateway.state(context)
        require(shizuku.granted) { shizuku.message }
        val packageInstallerClass = Class.forName("android.content.pm.PackageInstaller")
        val sessionParamsClass = Class.forName("android.content.pm.PackageInstaller\$SessionParams")
        val constructor = sessionParamsClass.getConstructor(Int::class.javaPrimitiveType)
        constructor.newInstance(0)
        val methodNames = packageInstallerClass.methods.map { it.name }.toSet()
        if ("createSession" !in methodNames || "openSession" !in methodNames) {
            throw NoSuchMethodException("PackageInstaller 隐藏接口不可用")
        }
        throw IllegalStateException("Kotlin 原生版未接入可验证的 Shizuku 系统安装事务，拒绝伪造安装结果")
    }

    data class InstallerState(
        val shizukuReady: Boolean,
        val directInstallCapable: Boolean,
        val message: String
    )
}
