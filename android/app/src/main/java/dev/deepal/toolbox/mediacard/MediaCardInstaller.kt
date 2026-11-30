package dev.deepal.toolbox.mediacard

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.installer.DirectInstallResultReceiver
import dev.deepal.toolbox.apk.ApkModifier
import dev.deepal.toolbox.shizuku.ShizukuGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.File
import java.io.IOException
import java.security.MessageDigest

data class MediaCardInstallResult(
    val packageName: String,
    val versionName: String,
    val channel: String
)

/**
 * 把模板桥改包名后装到所选槽位。
 *
 * 换槽位时旧桥必须先卸载：模板把 Provider authority 固定成 `dev.deepal.medicard.bridge`，
 * 两个同时安装会抢同一个 authority。卸载失败就中止，设置保持原样。
 */
object MediaCardInstaller {
    private const val MODULE = "mediacard"
    private const val MAX_TEMPLATE_BYTES = 4 * 1024 * 1024
    private const val SYSTEM_INSTALL_WAIT_MS = 90_000L
    private const val UNINSTALL_WAIT_MS = 15_000L
    private const val SHELL_INSTALLER_PACKAGE = "com.android.shell"

    suspend fun install(
        context: Context,
        slotPackage: String,
        onStage: (String) -> Unit = {}
    ): Result<MediaCardInstallResult> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        ToolboxDiagnostics.event(MODULE, "install", DiagnosticResult.START, "开始安装卡片来源=$slotPackage")
        runCatching {
            val slot = MediaCardSlots.find(slotPackage)
                ?: throw IllegalArgumentException("未知的卡片来源：$slotPackage")
            val target = slot.packageName
            val state = MediaCardSettings.state(appContext)
            if (target != state.installedPackage && MediaCardSlots.isInstalled(appContext, target)) {
                throw IllegalStateException("这个来源已被真实应用占用，请换一个卡片来源。")
            }
            onStage("正在校验内置模板…")
            val template = readTemplate(appContext)
            ToolboxDiagnostics.event(
                MODULE,
                "verify",
                DiagnosticResult.SUCCESS,
                "内置模板校验通过；SHA256=${template.sha.take(16)}…；字节=${template.bytes.size}"
            )
            val cache = File(appContext.cacheDir, "installer")
            if (!cache.exists() && !cache.mkdirs()) throw IOException("无法创建安装缓存")
            pruneCache(cache)
            val stamp = System.currentTimeMillis()
            val templateFile = File(cache, "mediacard-template-$stamp.apk")
            val outputFile = File(cache, "mediacard-$target-$stamp.apk")
            try {
                templateFile.writeBytes(template.bytes)
                onStage("正在生成卡片来源…")
                val repack = ApkModifier.repackage(appContext, templateFile, target, outputFile)
                val repackMessage = repack.getOrThrow()
                ToolboxDiagnostics.event(
                    MODULE,
                    "repack",
                    DiagnosticResult.SUCCESS,
                    "$repackMessage；输出字节=${outputFile.length()}"
                )
                if (state.installedPackage.isNotBlank() && state.installedPackage != target) {
                    onStage("正在卸载旧的卡片来源…")
                    val removed = uninstall(appContext, state.installedPackage)
                    if (removed.isFailure) {
                        val error = removed.exceptionOrNull()
                            ?: IllegalStateException("卸载旧卡片来源失败")
                        throw IllegalStateException(
                            "旧的卡片来源未能卸载，已保持原设置：${error.message.orEmpty()}",
                            error
                        )
                    }
                    MediaCardSettings.clearInstalled(appContext)
                }
                onStage("正在安装到本机…")
                val outcome = ApkInstaller.installFile(
                    context = appContext,
                    apkFile = outputFile,
                    preferShizuku = true,
                    onStage = onStage
                ).getOrThrow()
                if (!outcome.confirmedInstalled) {
                    onStage("等待系统安装完成…")
                    if (!awaitInstalled(appContext, target, SYSTEM_INSTALL_WAIT_MS)) {
                        throw IllegalStateException("未检测到安装完成；请确认系统安装界面后重新点击安装。")
                    }
                }
                val info = runCatching {
                    appContext.packageManager.getPackageInfo(target, 0)
                }.getOrNull() ?: throw IllegalStateException("安装完成但系统未找到卡片来源，请重试。")
                val version = info.versionName.orEmpty()
                if (!MediaCardSettings.writeInstalled(appContext, target, version)) {
                    throw IllegalStateException("卡片来源已安装，但设置未能保存，请重新点击安装。")
                }
                MediaCardBridge.reset()
                val reachable = runCatching { MediaCardBridge.status(appContext) != null }.getOrDefault(false)
                ToolboxDiagnostics.event(
                    MODULE,
                    "install",
                    DiagnosticResult.SUCCESS,
                    "卡片来源=$target 版本=${version.ifBlank { "未知" }} 通道=${outcome.channel.name} " +
                        "确认完成=${outcome.confirmedInstalled} 桥可连接=$reachable"
                )
                if (MediaCardSettings.enabled(appContext)) {
                    MediaCardService.restart(appContext)
                }
                MediaCardInstallResult(target, version, outcome.channel.name)
            } finally {
                runCatching { templateFile.delete() }
                runCatching { outputFile.delete() }
            }
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "install", "安装卡片来源失败", error)
            MediaCardSettings.writeError(
                appContext,
                "安装卡片来源失败：" + (error.message ?: error.javaClass.simpleName)
            )
        }
    }

    private data class Template(val bytes: ByteArray, val sha: String)

    private fun readTemplate(context: Context): Template {
        val bytes = context.assets.open(MediaCardSlots.ASSET_TEMPLATE).use { it.readBytes() }
        if (bytes.isEmpty() || bytes.size > MAX_TEMPLATE_BYTES) {
            throw IOException("内置卡片模板大小异常")
        }
        val expected = context.assets.open(MediaCardSlots.ASSET_SHA256)
            .use { it.readBytes().toString(Charsets.UTF_8) }
            .trim()
            .lowercase()
        val actual = sha256(bytes)
        if (expected.isEmpty() || expected != actual) {
            throw IOException("内置卡片模板校验失败，已停止安装。")
        }
        return Template(bytes, actual)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private suspend fun uninstall(context: Context, packageName: String): Result<Unit> = runCatching {
        if (!MediaCardSlots.isInstalled(context, packageName)) return@runCatching
        val shizuku = ShizukuGateway.state(context)
        if (!shizuku.running || !shizuku.granted || shizuku.preV11) {
            throw IllegalStateException("更换卡片来源需要先自动卸载旧桥，请启动并授权 Shizuku 后重试。")
        }
        val shizukuUid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
        if (shizukuUid != 0 && shizukuUid != 2000) {
            throw IllegalStateException("Shizuku 卸载身份不受支持，请改用 shell 或 root 启动 Shizuku。")
        }
        ToolboxDiagnostics.event(
            MODULE,
            "uninstall",
            DiagnosticResult.START,
            "开始卸载旧卡片来源=$packageName"
        )
        uninstallWithShizuku(context, packageName)
        if (!awaitGone(context, packageName, UNINSTALL_WAIT_MS)) {
            throw IllegalStateException("系统未能在限定时间内卸载旧的卡片来源，请手动卸载后重试。")
        }
        ToolboxDiagnostics.event(
            MODULE,
            "uninstall",
            DiagnosticResult.SUCCESS,
            "旧卡片来源已卸载=$packageName"
        )
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "uninstall", "卸载旧卡片来源失败", error)
    }

    /**
     * 通过 Shizuku 拿 shell 身份的 IPackageInstaller，调用公开的 PackageInstaller.uninstall；
     * 构造时把 installerPackageName 固定为 com.android.shell，和现有直接安装走同一套隐藏 API。
     */
    private fun uninstallWithShizuku(context: Context, packageName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val exempted = HiddenApiBypass.addHiddenApiExemptions(
                "Landroid/os/ServiceManager;",
                "Landroid/content/pm/IPackageManager",
                "Landroid/content/pm/IPackageInstaller",
                "Landroid/content/pm/PackageInstaller;"
            )
            if (!exempted) throw IllegalStateException("系统未开放卡片来源卸载所需接口")
        }
        val packageBinder = SystemServiceHelper.getSystemService("package")
            ?: throw IllegalStateException("系统包管理服务不可用")
        val packageManagerStub = Class.forName("android.content.pm.IPackageManager\$Stub")
        val packageManagerInterface = Class.forName("android.content.pm.IPackageManager")
        val packageManager = packageManagerStub
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(packageBinder))
            ?: throw IllegalStateException("无法连接系统包管理服务")
        val rawInstaller = packageManagerInterface
            .getMethod("getPackageInstaller")
            .invoke(packageManager)
            ?: throw IllegalStateException("系统未返回安装器服务")
        val rawInstallerBinder = (rawInstaller as IInterface).asBinder()
        val installerInterface = Class.forName("android.content.pm.IPackageInstaller")
        val installerStub = Class.forName("android.content.pm.IPackageInstaller\$Stub")
        val wrappedInstaller = installerStub
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(rawInstallerBinder))
            ?: throw IllegalStateException("无法包装系统安装器服务")
        val installer = createPackageInstaller(
            installerInterface,
            wrappedInstaller,
            Process.myUid() / 100_000
        )
        val statusIntent = Intent(context, DirectInstallResultReceiver::class.java)
            .setAction("dev.deepal.toolbox.mediacard.UNINSTALL_RESULT")
        val pending = PendingIntent.getBroadcast(
            context,
            7412,
            statusIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        installer.uninstall(packageName, pending.intentSender)
    }

    private fun createPackageInstaller(
        installerInterface: Class<*>,
        wrappedInstaller: Any,
        userId: Int
    ): PackageInstaller {
        val fourArgCtor = runCatching {
            PackageInstaller::class.java.getConstructor(
                installerInterface,
                String::class.java,
                String::class.java,
                Int::class.javaPrimitiveType
            )
        }.getOrNull()
        if (fourArgCtor != null) {
            return fourArgCtor.newInstance(wrappedInstaller, SHELL_INSTALLER_PACKAGE, null, userId)
        }
        val threeArgCtor = PackageInstaller::class.java.getConstructor(
            installerInterface,
            String::class.java,
            Int::class.javaPrimitiveType
        )
        return threeArgCtor.newInstance(wrappedInstaller, SHELL_INSTALLER_PACKAGE, userId)
    }

    private suspend fun awaitInstalled(context: Context, packageName: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (MediaCardSlots.isInstalled(context, packageName)) return true
            delay(400L)
        }
        return MediaCardSlots.isInstalled(context, packageName)
    }

    private suspend fun awaitGone(context: Context, packageName: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!MediaCardSlots.isInstalled(context, packageName)) return true
            delay(250L)
        }
        return !MediaCardSlots.isInstalled(context, packageName)
    }

    private fun pruneCache(cache: File) {
        val files = cache.listFiles()?.filter { it.isFile && it.name.startsWith("mediacard-") }
            ?.sortedByDescending(File::lastModified) ?: return
        files.drop(2).forEach { runCatching { it.delete() } }
    }
}
