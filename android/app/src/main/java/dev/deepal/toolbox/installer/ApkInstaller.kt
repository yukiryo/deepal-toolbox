package dev.deepal.toolbox.installer

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import dev.deepal.toolbox.adb.AdbVerificationRejectedException
import dev.deepal.toolbox.adb.AdbVerificationRequiredException
import dev.deepal.toolbox.adb.LocalAdbInstaller
import dev.deepal.toolbox.adb.LocalAdbPackageRejectedException
import dev.deepal.toolbox.adb.LocalAdbRuntime
import dev.deepal.toolbox.adb.LocalAdbSettings
import dev.deepal.toolbox.adb.LocalAdbTransportKind
import dev.deepal.toolbox.adb.LocalAdbUnavailableException
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.update.UpdatePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object ApkInstaller {
    fun state(context: Context): InstallerState {
        val status = LocalAdbRuntime.probe(context)
        return InstallerState(
            localAdbReady = status.ready,
            transport = status.transport,
            directPort = status.directPort,
            message = status.message
        )
    }

    suspend fun installUri(
        context: Context,
        apk: Uri,
        preferLocalAdb: Boolean = true,
        verification: CharArray? = null,
        allowSystemFallback: Boolean = true,
        relaunchSelfOnSuccess: Boolean = false,
        onStage: (String) -> Unit = {}
    ): Result<InstallOutcome> {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val staged = try {
            onStage("正在准备安装包…")
            withContext(Dispatchers.IO) {
                stageUriToCache(appContext, apk)
            }
        } catch (cancelled: CancellationException) {
            verification?.fill('\u0000')
            throw cancelled
        } catch (error: Throwable) {
            verification?.fill('\u0000')
            ToolboxDiagnostics.eventChain("installer", "stage", "读取安装包失败", error)
            return Result.failure(error)
        }
        return installFile(
            context = context,
            apkFile = staged,
            preferLocalAdb = preferLocalAdb,
            verification = verification,
            allowSystemFallback = allowSystemFallback,
            relaunchSelfOnSuccess = relaunchSelfOnSuccess,
            onStage = onStage
        )
    }

    suspend fun installFile(
        context: Context,
        apkFile: File,
        preferLocalAdb: Boolean = true,
        verification: CharArray? = null,
        allowSystemFallback: Boolean = true,
        relaunchSelfOnSuccess: Boolean = false,
        onStage: (String) -> Unit = {}
    ): Result<InstallOutcome> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val apkSize = if (apkFile.isFile) apkFile.length() else 0L
        val relaunchSelf = relaunchSelfOnSuccess && LocalAdbInstaller.isSelfPackageApk(appContext, apkFile)
        ToolboxDiagnostics.event(
            "installer",
            "install",
            DiagnosticResult.START,
            "开始安装；优先本机ADB=$preferLocalAdb；允许系统回退=$allowSystemFallback；自更新重开=$relaunchSelf；字节=$apkSize"
        )

        var fallbackReason: String? = null
        var fallbackFromLocalAdb = false
        if (preferLocalAdb) {
            if (relaunchSelf) {
                UpdatePreferences.markPendingSelfRelaunch(appContext)
            }
            val adbAttempt = runCatching {
                LocalAdbInstaller.install(
                    context = appContext,
                    apkFile = apkFile,
                    port = LocalAdbSettings.getPort(appContext),
                    verification = verification,
                    relaunchSelfOnSuccess = relaunchSelf,
                    onStage = onStage
                )
            }
            if (adbAttempt.isSuccess) {
                val res = adbAttempt.getOrThrow()
                val outcome = InstallOutcome(
                    channel = InstallChannel.LOCAL_ADB,
                    confirmedInstalled = true,
                    message = res.message
                )
                ToolboxDiagnostics.event(
                    "installer",
                    "install",
                    DiagnosticResult.SUCCESS,
                    "安装流程结束；通道=${outcome.channel.name}；确认完成=true"
                )
                return@withContext Result.success(outcome)
            }
            val error = adbAttempt.exceptionOrNull()!!
            if (error is CancellationException) throw error
            if (error is AdbVerificationRequiredException ||
                error is AdbVerificationRejectedException ||
                error is LocalAdbPackageRejectedException ||
                error !is LocalAdbUnavailableException
            ) {
                ToolboxDiagnostics.eventChain("installer", "install", "本机 ADB 安装未完成", error)
                return@withContext Result.failure(error)
            }
            if (relaunchSelf) {
                UpdatePreferences.consumePendingSelfRelaunch(appContext)
            }
            fallbackReason = error.message?.takeIf { it.isNotBlank() } ?: "本机 ADB 未就绪"
            fallbackFromLocalAdb = true
            if (!allowSystemFallback) {
                ToolboxDiagnostics.eventChain("installer", "install", "本机 ADB 未就绪且禁止系统回退", error)
                return@withContext Result.failure(error)
            }
        } else {
            verification?.fill('\u0000')
        }

        if (!allowSystemFallback) {
            return@withContext Result.failure(IllegalStateException("未启用可用安装通道"))
        }

        onStage("正在打开系统安装界面…")
        ToolboxDiagnostics.event(
            "installer",
            "system_installer",
            DiagnosticResult.START,
            "准备打开系统安装界面；来自本机ADB回退=$fallbackFromLocalAdb"
        )
        runCatching { launchSystemInstaller(context, apkFile) }
            .getOrElse { error ->
                ToolboxDiagnostics.eventChain("installer", "system_installer", "无法打开系统安装界面", error)
                return@withContext Result.failure(SystemInstallerUnavailableException("无法打开系统安装界面", error))
            }

        val message = if (fallbackFromLocalAdb && !fallbackReason.isNullOrBlank()) {
            "本机 ADB 暂不可用（$fallbackReason），已打开系统安装界面；安装结果由系统回调决定"
        } else {
            "已打开系统安装界面；安装结果由系统回调决定，工具箱不提前宣称成功"
        }
        val outcome = InstallOutcome(
            channel = InstallChannel.SYSTEM_INSTALLER,
            confirmedInstalled = false,
            message = message,
            fallbackFromLocalAdb = fallbackFromLocalAdb,
            fallbackReason = fallbackReason
        )
        ToolboxDiagnostics.event(
            "installer",
            "install",
            DiagnosticResult.SUCCESS,
            "安装流程结束；通道=${outcome.channel.name}；确认完成=false；发生回退=$fallbackFromLocalAdb"
        )
        return@withContext Result.success(outcome)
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

    data class InstallerState(
        val localAdbReady: Boolean,
        val transport: LocalAdbTransportKind,
        val directPort: Int,
        val message: String
    )
}
