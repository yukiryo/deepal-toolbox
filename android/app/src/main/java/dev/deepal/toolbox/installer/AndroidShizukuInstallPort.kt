package dev.deepal.toolbox.installer

import android.content.Context
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.shizuku.ShizukuGateway
import kotlinx.coroutines.withTimeoutOrNull
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.OutputStream
import java.util.UUID

private const val INSTALL_REPLACE_EXISTING = 0x00000002
private const val SHELL_INSTALLER_PACKAGE = "com.android.shell"

    internal class AndroidShizukuInstallPort(
        private val appContext: Context,
        private val relaunchSelf: Boolean = false,
        private val operation: PrivilegeOperationGate.Lease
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
            return AndroidDirectSession(appContext, session, relaunchSelf, operation)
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
    private val relaunchSelf: Boolean,
    private val operation: PrivilegeOperationGate.Lease
) : DirectInstallSession {
    override fun openWrite(expectedSize: Long): OutputStream = session.openWrite("base.apk", 0L, expectedSize)
    override fun fsync(output: OutputStream) = session.fsync(output)

    override suspend fun commitAndAwait(sessionId: Int, timeoutMs: Long, onCommitStarted: () -> Unit): DirectInstallCallback? {
        val token = UUID.randomUUID().toString()
        // 持有到确定终态；等待者取消或超时后仍由真实系统回调释放，避免切换后重复提交。
        val pendingLease = PrivilegeRuntime.acquire(appContext, PrivilegeOperation.INSTALL, operation)
        val deferred = DirectInstallResultReceiver.register(sessionId, token) { pendingLease.close() }
        val pending = DirectInstallResultReceiver.resultPendingIntent(appContext, sessionId, token, relaunchSelf)
        var commitAttempted = false
        var terminalResult = false
        try {
            onCommitStarted()
            commitAttempted = true
            session.commit(pending.intentSender)
            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
            terminalResult = result != null && result.status != DirectInstallStatusPolicy.STATUS_PENDING_USER_ACTION
            return result
        } finally {
            if (!commitAttempted || terminalResult) {
                DirectInstallResultReceiver.unregister(sessionId, token)
                runCatching { pending.cancel() }
            }
        }
    }

    override fun close() = session.close()
}
