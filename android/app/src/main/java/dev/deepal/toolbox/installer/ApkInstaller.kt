package dev.deepal.toolbox.installer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import androidx.core.content.FileProvider
import dev.deepal.toolbox.adb.LocalAdbInstaller
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.shizuku.ShizukuGateway
import dev.deepal.toolbox.update.UpdatePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

object ApkInstaller {
    private const val INSTALL_REPLACE_EXISTING = 0x00000002
    private const val SHELL_INSTALLER_PACKAGE = "com.android.shell"
    private const val BASE_SPLIT_NAME = "base.apk"

    private val directInFlight = AtomicBoolean(false)

    fun state(context: Context): InstallerState {
        val shizuku = ShizukuGateway.state(context)
        val directCapable = shizuku.running && shizuku.granted && !shizuku.preV11
        val message = when {
            directCapable -> "Shizuku 已就绪，可优先直接安装到本机"
            shizuku.running && shizuku.preV11 -> "Shizuku 服务版本过低（低于 v11），将改用系统安装界面"
            shizuku.running && !shizuku.granted -> "Shizuku 已启动但尚未授权，授权后可直接安装到本机"
            shizuku.installed -> "Shizuku 未启动，将改用系统安装界面"
            else -> "未检测到 Shizuku，将改用系统安装界面"
        }
        return InstallerState(
            shizukuInstalled = shizuku.installed,
            shizukuRunning = shizuku.running,
            shizukuReady = shizuku.granted,
            directInstallCapable = directCapable,
            message = message
        )
    }

    suspend fun installUri(
        context: Context,
        apk: Uri,
        preferShizuku: Boolean = true,
        onStage: (String) -> Unit = {}
    ): Result<InstallOutcome> {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val staged = try {
            onStage("正在准备安装包…")
            stageUriToCache(appContext, apk)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ToolboxDiagnostics.eventChain("installer", "stage", "读取安装包失败", error)
            return Result.failure(error)
        }
        return installFile(
            context = context,
            apkFile = staged,
            preferShizuku = preferShizuku,
            onStage = onStage
        )
    }

    suspend fun installFile(
        context: Context,
        apkFile: File,
        preferShizuku: Boolean = true,
        onStage: (String) -> Unit = {},
        allowSystemFallback: Boolean = true,
        relaunchSelfOnSuccess: Boolean = false
    ): Result<InstallOutcome> {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val apkSize = if (apkFile.isFile) apkFile.length() else 0L
        val relaunchSelf = relaunchSelfOnSuccess && LocalAdbInstaller.isSelfPackageApk(appContext, apkFile)
        ToolboxDiagnostics.event(
            "installer",
            "install",
            DiagnosticResult.START,
            "开始安装；优先Shizuku=$preferShizuku；允许系统回退=$allowSystemFallback；自更新重开=$relaunchSelf；字节=$apkSize"
        )
        val coordinator = DirectInstallCoordinator(
            port = AndroidShizukuInstallPort(appContext, relaunchSelf),
            eventSink = DiagnosticsEventSink {
                if (relaunchSelf) {
                    UpdatePreferences.markPendingSelfRelaunch(appContext)
                }
            },
            inFlight = directInFlight
        )
        val result = coordinator.install(
            apkSize = apkSize,
            openInput = { apkFile.inputStream() },
            preferShizuku = preferShizuku,
            launchSystemInstaller = { launchSystemInstaller(context, apkFile) },
            onStage = onStage,
            fallbackOnChannelFailure = allowSystemFallback
        )
        result.onSuccess { outcome ->
            ToolboxDiagnostics.event(
                "installer",
                "install",
                DiagnosticResult.SUCCESS,
                "安装流程结束；通道=${outcome.channel.name}；确认完成=${outcome.confirmedInstalled}；发生回退=${outcome.fallbackFromShizuku}"
            )
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("installer", "install", "安装流程失败", error)
        }
        return result
    }

    private fun stageUriToCache(context: Context, apk: Uri): File {
        val cache = File(context.cacheDir, "installer")
        if (!cache.exists() && !cache.mkdirs()) throw IllegalStateException("无法创建安装缓存")
        pruneOldCache(cache)
        val staged = File(cache, "install-${System.currentTimeMillis()}.apk")
        context.contentResolver.openInputStream(apk)?.use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException("无法读取所选 APK")
        if (staged.length() == 0L) throw IllegalStateException("所选 APK 是空文件")
        return staged
    }

    private fun launchSystemInstaller(context: Context, apkFile: File) {
        val authority = "${context.packageName}.fileprovider"
        val contentUri = runCatching {
            FileProvider.getUriForFile(context, authority, apkFile)
        }.getOrElse {
            val cache = File(context.cacheDir, "installer")
            if (!cache.exists() && !cache.mkdirs()) throw IllegalStateException("无法创建安装缓存")
            pruneOldCache(cache)
            val staged = File(cache, "install-${System.currentTimeMillis()}.apk")
            apkFile.inputStream().use { input -> staged.outputStream().use { output -> input.copyTo(output) } }
            FileProvider.getUriForFile(context, authority, staged)
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun pruneOldCache(cache: File) {
        val files = cache.listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }
            ?.sortedByDescending(File::lastModified) ?: return
        files.drop(1).forEach { runCatching { it.delete() } }
    }

    private class DiagnosticsEventSink(
        private val onBeforeCommit: () -> Unit = {}
    ) : DirectInstallEventSink {
        override fun onStageLog(stage: String, success: Boolean, detail: String, error: Throwable?) {
            if (error != null && !success) {
                ToolboxDiagnostics.eventChain("installer", stage, detail, error)
            } else {
                val result = if (success) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE
                ToolboxDiagnostics.event("installer", stage, result, detail)
            }
        }

        override fun flushBeforeCommit(sessionId: Int, expectedSize: Long) {
            onBeforeCommit()
            ToolboxDiagnostics.eventSync(
                "installer",
                "direct_commit",
                DiagnosticResult.START,
                "提交内置 Shizuku 安装会话；session=$sessionId；字节=$expectedSize"
            )
            ToolboxDiagnostics.flush(500L)
        }
    }

    private class AndroidShizukuInstallPort(
        private val appContext: Context,
        private val relaunchSelf: Boolean = false
    ) : DirectInstallPort {
        private var iPackageInstallerClass: Class<*>? = null
        private var remoteInstaller: Any? = null

        override fun preflight(): DirectInstallPreflight {
            val shizuku = ShizukuGateway.state(appContext)
            if (!shizuku.installed) {
                return DirectInstallPreflight.Unavailable(DirectInstallFailureKind.SHIZUKU_NOT_INSTALLED, "未检测到 Shizuku")
            }
            if (!shizuku.running) {
                return DirectInstallPreflight.Unavailable(DirectInstallFailureKind.SHIZUKU_NOT_RUNNING, "Shizuku 服务未启动")
            }
            if (shizuku.preV11) {
                return DirectInstallPreflight.Unavailable(DirectInstallFailureKind.CHANNEL_UNAVAILABLE, "Shizuku 服务版本低于 v11")
            }
            if (!shizuku.granted) {
                return DirectInstallPreflight.Unavailable(DirectInstallFailureKind.SHIZUKU_NOT_GRANTED, "Shizuku 尚未授权")
            }
            val shizukuUid = runCatching { Shizuku.getUid() }.getOrElse { -1 }
            if (shizukuUid != 0 && shizukuUid != 2000) {
                return DirectInstallPreflight.Unavailable(
                    DirectInstallFailureKind.CHANNEL_UNAVAILABLE,
                    "Shizuku 安装身份不受支持（uid=$shizukuUid）"
                )
            }
            return DirectInstallPreflight.Ready(uid = shizukuUid, userId = Process.myUid() / 100_000)
        }

        override fun createSession(expectedSize: Long): Int {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val exempted = HiddenApiBypass.addHiddenApiExemptions(
                    "Landroid/os/ServiceManager;",
                    "Landroid/content/pm/IPackageManager",
                    "Landroid/content/pm/IPackageInstaller",
                    "Landroid/content/pm/IPackageInstallerSession",
                    "Landroid/content/pm/PackageInstaller;",
                    "Landroid/content/pm/PackageInstaller\$Session;",
                    "Landroid/content/pm/PackageInstaller\$SessionParams;"
                )
                if (!exempted) {
                    throw IllegalStateException("系统未开放 Shizuku 直接安装所需接口")
                }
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
            iPackageInstallerClass = installerInterface
            remoteInstaller = wrappedInstaller

            val userId = Process.myUid() / 100_000
            val installer = createPackageInstaller(installerInterface, wrappedInstaller, userId)
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setSize(expectedSize)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }
            val flagsField = PackageInstaller.SessionParams::class.java.getDeclaredField("installFlags")
            flagsField.isAccessible = true
            flagsField.setInt(params, flagsField.getInt(params) or INSTALL_REPLACE_EXISTING)
            return installer.createSession(params)
        }

        override fun openSession(sessionId: Int): DirectInstallSession {
            val installerInterface = iPackageInstallerClass
                ?: throw IllegalStateException("系统安装器未初始化")
            val installer = remoteInstaller
                ?: throw IllegalStateException("系统安装器连接不可用")
            val rawSession = installerInterface
                .getMethod("openSession", Int::class.javaPrimitiveType)
                .invoke(installer, sessionId)
                ?: throw IllegalStateException("系统未返回安装会话")
            val rawSessionBinder = (rawSession as IInterface).asBinder()
            val sessionInterface = Class.forName("android.content.pm.IPackageInstallerSession")
            val sessionStub = Class.forName("android.content.pm.IPackageInstallerSession\$Stub")
            val wrappedSession = sessionStub
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, ShizukuBinderWrapper(rawSessionBinder))
                ?: throw IllegalStateException("无法包装安装会话")
            val session = PackageInstaller.Session::class.java
                .getConstructor(sessionInterface)
                .newInstance(wrappedSession)
            return AndroidDirectSession(appContext, session, relaunchSelf)
        }

        override fun abandonSession(sessionId: Int) {
            val installerInterface = iPackageInstallerClass ?: return
            val installer = remoteInstaller ?: return
            installerInterface
                .getMethod("abandonSession", Int::class.javaPrimitiveType)
                .invoke(installer, sessionId)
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
    }

    private class AndroidDirectSession(
        private val appContext: Context,
        private val session: PackageInstaller.Session,
        private val relaunchSelf: Boolean = false
    ) : DirectInstallSession {
        override fun openWrite(expectedSize: Long): OutputStream =
            session.openWrite(BASE_SPLIT_NAME, 0L, expectedSize)

        override fun fsync(output: OutputStream) {
            session.fsync(output)
        }

        override suspend fun commitAndAwait(
            sessionId: Int,
            timeoutMs: Long,
            onCommitStarted: () -> Unit
        ): DirectInstallCallback? {
            val requestToken = UUID.randomUUID().toString().replace("-", "").take(16)
            val deferred = DirectInstallResultReceiver.register(sessionId, requestToken)
            val intent = Intent(appContext, DirectInstallResultReceiver::class.java).apply {
                action = DirectInstallResultReceiver.ACTION_INSTALL_RESULT
                putExtra(DirectInstallResultReceiver.EXTRA_REQUEST_TOKEN, requestToken)
                if (relaunchSelf) {
                    putExtra(DirectInstallResultReceiver.EXTRA_RELAUNCH_SELF, true)
                }
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(appContext, sessionId, intent, pendingFlags)
            return try {
                onCommitStarted()
                session.commit(pendingIntent.intentSender)
                withTimeoutOrNull(timeoutMs) { deferred.await() }
            } finally {
                DirectInstallResultReceiver.unregister(sessionId, requestToken)
                runCatching { pendingIntent.cancel() }
            }
        }

        override fun close() {
            session.close()
        }
    }

    data class InstallerState(
        val shizukuInstalled: Boolean,
        val shizukuRunning: Boolean,
        val shizukuReady: Boolean,
        val directInstallCapable: Boolean,
        val message: String
    )
}
