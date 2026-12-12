package dev.deepal.toolbox.autoscale

import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.system.Os
import dev.deepal.toolbox.privilege.AutoScaleDirectoryPolicy
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.charset.StandardCharsets

/**
 * 通过本机 ADB app_process 运行，支持 shell (2000) 或 root (0)，目录与调用归属跟随实际身份。
 */
object AutoScaleDaemonMain {
    private var lockFile: RandomAccessFile? = null
    private var lockChannel: FileChannel? = null
    private var fileLock: FileLock? = null

    @JvmStatic
    fun main(args: Array<String>) {
        var pkg = ""
        var uid = -1
        var authority = ""
        var token = ""
        var version = -1
        var index = 0
        while (index < args.size) {
            when (args[index]) {
                "--pkg" -> if (index + 1 < args.size) pkg = args[++index]
                "--uid" -> if (index + 1 < args.size) uid = args[++index].toIntOrNull() ?: -1
                "--authority" -> if (index + 1 < args.size) authority = args[++index]
                "--token" -> if (index + 1 < args.size) token = args[++index]
                "--version" -> if (index + 1 < args.size) version = args[++index].toIntOrNull() ?: -1
            }
            index++
        }

        if (!AutoScaleDaemonProtocol.isValidPackage(pkg) ||
            uid <= 0 ||
            !AutoScaleDaemonProtocol.isValidAuthority(authority, pkg) ||
            !AutoScaleDaemonProtocol.isValidToken(token) ||
            version != AutoScaleUserService.SERVICE_VERSION
        ) {
            System.err.println("Invalid daemon arguments")
            System.exit(2)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
        }

        val dir = try {
            AutoScaleDirectoryPolicy.prepare(uid)
        } catch (_: Exception) {
            System.err.println("Failed to prepare safe daemon directory")
            System.exit(3)
            return
        }

        if (!acquireSingletonLock(dir)) {
            writeFailure(dir, "Failed to acquire singleton daemon lock")
            System.exit(4)
            return
        }

        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()

        val service = AutoScaleUserService(pkg, uid)
        val userId = uid / 100_000
        val clientBinder = runCatching {
            registerWithProvider(authority, userId, token, version, service)
        }.onFailure { err ->
            writeFailure(dir, "Registration failed: ${err.javaClass.simpleName}: ${err.message}")
        }.getOrNull()

        if (clientBinder == null) {
            // 晚到/旧后端注册被拒：先要求恢复，再退出；恢复失败由恢复屏障兜底。
            service.shutdownForRejectedRegistration()
            // 不在主入口强退；服务线程会在恢复确认后结束，失败时保留进程与账本供重试。
            Looper.loop()
            return
        }

        service.attachClient(clientBinder)
        Looper.loop()
    }

    internal fun acquireSingletonLock(dir: File, currentPid: Int = Process.myPid()): Boolean {
        val lockTarget = File(dir, "daemon.lock")
        val pidTarget = File(dir, "daemon.pid")
        val raf = RandomAccessFile(lockTarget, "rw")
        val channel = raf.channel
        // 锁冲突只拒绝新实例，旧实例必须由控制端按 RESTORE/确认退出流程交接。
        val lock = runCatching { channel.tryLock() }.getOrNull()
        if (lock == null) {
            runCatching { channel.close() }
            runCatching { raf.close() }
            return false
        }
        runCatching { Os.chmod(lockTarget.path, 384) }
        runCatching {
            pidTarget.writeText(currentPid.toString(), StandardCharsets.UTF_8)
            Os.chmod(pidTarget.path, 384)
        }
        lockFile = raf
        lockChannel = channel
        fileLock = lock
        return true
    }

    private fun registerWithProvider(
        authority: String,
        userId: Int,
        token: String,
        version: Int,
        daemonBinder: IBinder
    ): IBinder? {
        val am = Class.forName("android.app.ActivityManager")
            .getMethod("getService")
            .invoke(null)
            ?: throw IllegalStateException("ActivityManager service unavailable")
        val providerToken = Binder()
        var holder: Any? = null
        for (attempt in 1..3) {
            holder = invokeGetContentProviderExternal(am, authority, userId, providerToken)
            if (holder != null) break
            Thread.sleep(150L)
        }
        if (holder == null) {
            throw IllegalStateException("ContentProviderHolder unavailable")
        }
        try {
            val provider = holder.javaClass.getField("provider").get(holder)
                ?: throw IllegalStateException("IContentProvider is null")
            val extras = Bundle().apply {
                putBinder(AutoScaleDaemonProtocol.EXTRA_DAEMON, daemonBinder)
                putString(AutoScaleDaemonProtocol.EXTRA_TOKEN, token)
                putInt(AutoScaleDaemonProtocol.EXTRA_VERSION, version)
                putInt(AutoScaleDaemonProtocol.EXTRA_PID, Process.myPid())
            }
            val reply = invokeProviderCall(
                provider = provider,
                authority = authority,
                method = AutoScaleDaemonProtocol.METHOD_REGISTER,
                arg = null,
                extras = extras
            )
            return reply?.getBinder(AutoScaleDaemonProtocol.EXTRA_CLIENT)
        } finally {
            runCatching { invokeRemoveContentProviderExternal(am, authority, providerToken, userId) }
        }
    }

    private fun invokeGetContentProviderExternal(
        am: Any,
        authority: String,
        userId: Int,
        token: IBinder
    ): Any? {
        val fourArg = am.javaClass.methods.firstOrNull { method ->
            method.name == "getContentProviderExternal" && method.parameterTypes.size == 4
        }
        if (fourArg != null) {
            return fourArg.invoke(am, authority, userId, token, "deepal-autoscale")
        }
        val threeArg = am.javaClass.methods.firstOrNull { method ->
            method.name == "getContentProviderExternal" && method.parameterTypes.size == 3
        }
        if (threeArg != null) {
            return threeArg.invoke(am, authority, userId, token)
        }
        throw NoSuchMethodException("getContentProviderExternal not found")
    }

    private fun invokeRemoveContentProviderExternal(
        am: Any,
        authority: String,
        token: IBinder,
        userId: Int
    ) {
        val asUser = am.javaClass.methods.firstOrNull { method ->
            method.name == "removeContentProviderExternalAsUser" && method.parameterTypes.size == 3
        }
        if (asUser != null) {
            asUser.invoke(am, authority, token, userId)
            return
        }
        val legacy = am.javaClass.methods.firstOrNull { method ->
            method.name == "removeContentProviderExternal" && method.parameterTypes.size == 2
        }
        legacy?.invoke(am, authority, token)
    }

    private fun invokeProviderCall(
        provider: Any,
        authority: String,
        method: String,
        arg: String?,
        extras: Bundle
    ): Bundle? {
        val callMethods = provider.javaClass.methods.filter { it.name == "call" }
        val callingPackage = AutoScaleDaemonProtocol.callingPackageForUid(Process.myUid())
        // Android 12+ (API 31+): call(AttributionSource, String authority, String method, String arg, Bundle extras)
        for (candidate in callMethods) {
            val params = candidate.parameterTypes
            if (params.size == 5 &&
                params[0].name == "android.content.AttributionSource" &&
                params[1] == String::class.java &&
                params[2] == String::class.java &&
                params[3] == String::class.java &&
                params[4] == Bundle::class.java
            ) {
                val attrSource = buildAttributionSource()
                return candidate.invoke(provider, attrSource, authority, method, arg, extras) as? Bundle
            }
        }
        // Android 11 (API 30): call(String callingPkg, String attributionTag, String authority, String method, String arg, Bundle extras)
        for (candidate in callMethods) {
            val params = candidate.parameterTypes
            if (params.size == 6 &&
                params[0] == String::class.java &&
                params[5] == Bundle::class.java
            ) {
                return candidate.invoke(provider, callingPackage, null, authority, method, arg, extras) as? Bundle
            }
        }
        // Android 9-10: call(String callingPkg, String authority, String method, String arg, Bundle extras)
        for (candidate in callMethods) {
            val params = candidate.parameterTypes
            if (params.size == 5 &&
                params[0] == String::class.java &&
                params[4] == Bundle::class.java
            ) {
                return candidate.invoke(provider, callingPackage, authority, method, arg, extras) as? Bundle
            }
        }
        throw NoSuchMethodException("Compatible IContentProvider.call overload not found")
    }

    private fun buildAttributionSource(): Any {
        val builderClass = Class.forName("android.content.AttributionSource\$Builder")
        val builder = builderClass.getConstructor(Int::class.javaPrimitiveType).newInstance(Process.myUid())
        // UID 0 没有 com.android.shell 的包身份；保留空归属，不伪装成 shell 或 system 包。
        AutoScaleDaemonProtocol.callingPackageForUid(Process.myUid())?.let {
            builderClass.getMethod("setPackageName", String::class.java).invoke(builder, it)
        }
        return builderClass.getMethod("build").invoke(builder)!!
    }

    private fun writeFailure(dir: File, detail: String) {
        runCatching {
            val target = File(dir, "boot-error.txt")
            target.writeText(detail.take(240), StandardCharsets.UTF_8)
            Os.chmod(target.path, 384)
        }
    }
}
