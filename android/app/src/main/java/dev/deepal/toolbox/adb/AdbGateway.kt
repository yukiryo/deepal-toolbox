package dev.deepal.toolbox.adb

import android.content.Context
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.File

data class AdbState(
    val nativeBinaryAvailable: Boolean,
    val supportedAbis: List<String>,
    val activeAbi: String,
    val message: String
)

object AdbGateway {
    private const val LIBRARY = "libadb.so"
    @Volatile private var lastSignature = ""

    fun state(context: Context): AdbState {
        ToolboxDiagnostics.initialize(context.applicationContext)
        val abis = Build.SUPPORTED_ABIS.toList()
        val active = abis.firstOrNull { it == "arm64-v8a" || it == "x86_64" }.orEmpty()
        val binary = File(context.applicationInfo.nativeLibraryDir, LIBRARY)
        val available = binary.isFile && binary.length() > 0
        val state = AdbState(available, listOf("arm64-v8a", "x86_64"), active, when {
            !available -> "内置 ADB 原生程序未解压到当前 ABI 目录"
            active.isEmpty() -> "当前设备 ABI 不在支持的双 ABI 范围内"
            else -> "标准无线 ADB 可用；服务仅使用应用私有回环端口"
        })
        val signature = "$active|$available"
        if (signature != lastSignature) {
            lastSignature = signature
            ToolboxDiagnostics.event("adb", "state", if (available) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                "mode=availability count=${if (available) 1 else 0} elapsed_ms=0 error_type=")
        }
        return state
    }
}
