package dev.deepal.toolbox.installer

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import dev.deepal.toolbox.adb.LocalAdbInstaller
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.update.UpdatePreferences
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import dev.deepal.toolbox.ui.queryDisplayName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import java.io.File

object ApkInstaller {
    fun state(context: Context): InstallerState {
        val status = PrivilegeRuntime.state(context)
        return InstallerState(status.backend, status.ready, status.message)
    }

    suspend fun installUri(
        context: Context,
        apk: Uri,
        verification: CharArray? = null,
        allowSystemFallback: Boolean = true,
        relaunchSelfOnSuccess: Boolean = false,
        parent: PrivilegeOperationGate.Lease? = null,
        operation: PrivilegeOperation = PrivilegeOperation.INSTALL,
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
            verification = verification,
            allowSystemFallback = allowSystemFallback,
            relaunchSelfOnSuccess = relaunchSelfOnSuccess,
            onStage = onStage,
            parent = parent,
            operation = operation
        )
    }

    suspend fun installFile(
        context: Context,
        apkFile: File,
        verification: CharArray? = null,
        allowSystemFallback: Boolean = true,
        relaunchSelfOnSuccess: Boolean = false,
        parent: PrivilegeOperationGate.Lease? = null,
        operation: PrivilegeOperation = PrivilegeOperation.INSTALL,
        onStage: (String) -> Unit = {}
    ): Result<InstallOutcome> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        try {
            check(PrivilegeRuntime.initialize(appContext)) { "执行方式初始化未完成" }
            var relaunchSelf = false
            val systemInstaller: ((PrivilegeBackend, Throwable) -> InstallOutcome)? = if (allowSystemFallback) {
                { backend, error ->
                    if (relaunchSelf) UpdatePreferences.consumePendingSelfRelaunch(appContext)
                    onStage("${backend.label}未能提交，正在打开系统安装界面…")
                    ToolboxDiagnostics.event("installer", "system_fallback", DiagnosticResult.START,
                        "backend=$backend reason=${error.javaClass.simpleName}")
                    launchSystemInstaller(context, apkFile)
                    InstallOutcome(InstallChannel.SYSTEM_INSTALLER, false,
                        "${backend.label}暂不可用，已打开系统安装界面；结果由系统确认", backend,
                        UpdateInstallPolicy.sanitizeMessage(error.message.orEmpty()))
                }
            } else null
            SelectedBackendInstall(PrivilegeOperationGate.process).install(
                    operation = operation,
                    parent = parent,
                    prepare = { lease ->
                        require(apkFile.isFile && apkFile.length() > 0) { "安装包文件不存在或为空" }
                        relaunchSelf = relaunchSelfOnSuccess && LocalAdbInstaller.isSelfPackageApk(appContext, apkFile)
                        ToolboxDiagnostics.event("installer", "install", DiagnosticResult.START,
                            "backend=${lease.session.backend} generation=${lease.session.generation} bytes=${apkFile.length()} relaunch=$relaunchSelf fallback=$allowSystemFallback")
                        if (relaunchSelf) UpdatePreferences.markPendingSelfRelaunch(appContext)
                    },
                    localAdb = {
                        val installed = runInterruptible {
                            LocalAdbInstaller.install(appContext, apkFile, verification = verification,
                                relaunchSelfOnSuccess = relaunchSelf, onStage = onStage)
                        }
                        InstallOutcome(InstallChannel.LOCAL_ADB, true, installed.message)
                    },
                    shizuku = { lease ->
                        verification?.fill('\u0000')
                        DirectInstallCoordinator(AndroidShizukuInstallPort(appContext, relaunchSelf, lease)) {
                            ToolboxDiagnostics.event("installer", "commit", DiagnosticResult.START, "backend=SHIZUKU generation=${lease.session.generation}")
                            ToolboxDiagnostics.flush(500L)
                        }.install(apkFile.length(), { apkFile.inputStream() }, onStage)
                    },
                    systemInstaller = systemInstaller
            ).onSuccess { outcome ->
                ToolboxDiagnostics.event("installer", "install", DiagnosticResult.SUCCESS,
                    "channel=${outcome.channel} confirmed=${outcome.confirmedInstalled}")
            }.onFailure { error ->
                if (relaunchSelf) UpdatePreferences.consumePendingSelfRelaunch(appContext)
                ToolboxDiagnostics.eventChain("installer", "install", "所选执行方式安装未完成", error)
            }
        } catch (cancelled: CancellationException) {
            if (relaunchSelfOnSuccess) UpdatePreferences.consumePendingSelfRelaunch(appContext)
            ToolboxDiagnostics.event("installer", "install", DiagnosticResult.FAILURE, "安装等待已取消；已提交时结果未确认，不自动重试")
            throw CancellationException("安装等待已取消；如已提交，请先检查应用列表或系统通知，再决定是否重试").apply { initCause(cancelled) }
        } catch (error: Throwable) {
            ToolboxDiagnostics.eventChain("installer", "install", "所选执行方式安装未完成", error)
            Result.failure(error)
        } finally {
            verification?.fill('\u0000')
        }
    }

    private fun stageUriToCache(context: Context, apk: Uri): File {
        val cache = File(context.cacheDir, "installer")
        if (!cache.exists() && !cache.mkdirs()) throw IllegalStateException("无法创建安装缓存")
        pruneOldCache(cache)
        val staged = File(cache, "install-${System.currentTimeMillis()}.apk")
        val rawName = apk.queryDisplayName(context, fallback = "")
        val kind = ApkFileNamingPolicy.kindLabel(rawName)
        return when (val validation = ApkFileNamingPolicy.copyStreamAndValidateApk(
            openInput = { context.contentResolver.openInputStream(apk) },
            destination = staged
        )) {
            is ApkValidationResult.Valid -> {
                ToolboxDiagnostics.event(
                    "installer",
                    "validate",
                    DiagnosticResult.SUCCESS,
                    ApkFileNamingPolicy.formatDiagnosticDetail("local_install", kind, sizeBytes = validation.sizeBytes)
                )
                staged
            }
            is ApkValidationResult.Invalid -> {
                ToolboxDiagnostics.event(
                    "installer",
                    "validate",
                    DiagnosticResult.FAILURE,
                    ApkFileNamingPolicy.formatDiagnosticDetail("local_install", kind, reason = validation.reasonCode)
                )
                throw ApkInvalidInputException(validation.reasonCode, validation.userMessage)
            }
        }
    }

    private fun launchSystemInstaller(context: Context, apkFile: File) {
        try {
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
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            // 统一成可识别类型，让更新弹窗能把「系统安装界面打不开」承接回内置安装页；
            // 否则 ActivityNotFoundException 之类的原文会直接显示给用户，承接分支永远走不到。
            throw SystemInstallerUnavailableException("无法打开系统安装界面", error)
        }
    }

    private fun pruneOldCache(cache: File) {
        val files = cache.listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }
            ?.sortedByDescending(File::lastModified) ?: return
        files.drop(1).forEach { runCatching { it.delete() } }
    }

    data class InstallerState(val backend: PrivilegeBackend, val ready: Boolean, val message: String)
}
