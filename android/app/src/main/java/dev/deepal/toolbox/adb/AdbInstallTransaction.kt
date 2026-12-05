package dev.deepal.toolbox.adb

import java.io.File

interface AdbInstallOperations {
    fun submitShellVerification(verification: CharArray): Boolean
    fun proveShellAuthorization(): Boolean
    fun upload(apk: File)
    fun install(): String
    fun removeTemporaryFile()
    fun disconnect()
}

internal object AdbInstallDiagnosticsPolicy {
    fun safeFailure(error: Throwable): IllegalStateException =
        IllegalStateException("远程安装失败（${error.javaClass.simpleName}），未返回 Success 标记。")
}

class AdbInstallTransaction(private val operations: AdbInstallOperations) {
    fun run(apk: File, verification: CharArray?, diagnostic: AdbDiagnosticSink? = null): String {
        require(apk.isFile && apk.length() > 0) { "所选 APK 不可用。" }
        var uploaded = false
        var success = false
        var authorized = false
        try {
            if (verification != null) {
                val accepted = operations.submitShellVerification(verification)
                verification.fill('\u0000')
                if (!accepted) throw IllegalStateException("设备未接受当次验证，未上传 APK。")
            }
            authorized = operations.proveShellAuthorization()
            if (!authorized) throw IllegalStateException("设备尚未确认调试权限，未上传 APK。")
            operations.upload(apk)
            uploaded = true
            val output = operations.install()
            if (!AdbNetworkPolicy.isExplicitSuccess(output, 0)) throw IllegalStateException("设备未返回安装成功标记。")
            success = true
            diagnostic?.record(AdbDiagnosticRecord("install", "success", "selected_device", 1))
            return "Success"
        } catch (error: Throwable) {
            diagnostic?.record(AdbDiagnosticRecord("install", "failure", "selected_device", 0, errorType = error.javaClass.simpleName))
            throw AdbInstallDiagnosticsPolicy.safeFailure(error)
        } finally {
            if (uploaded) runCatching { operations.removeTemporaryFile() }
            if (!success && !authorized) runCatching { operations.disconnect() }
            verification?.fill('\u0000')
        }
    }
}

internal object AdbUploadCleanupPolicy {
    fun shouldRemoveTemporaryFile(uploadStarted: Boolean, connected: Boolean, socketClosed: Boolean): Boolean =
        uploadStarted && connected && !socketClosed
}
