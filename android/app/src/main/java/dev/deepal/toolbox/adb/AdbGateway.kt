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

    fun state(context: Context): AdbState {
        ToolboxDiagnostics.initialize(context.applicationContext)
        val abis = Build.SUPPORTED_ABIS.toList()
        val active = abis.firstOrNull { it == "arm64-v8a" || it == "x86_64" }.orEmpty()
        val directory = File(context.applicationInfo.nativeLibraryDir)
        val binary = File(directory, LIBRARY)
        val available = binary.isFile && binary.length() > 0
        val message = when {
            !available -> "内置 ADB 原生程序未解压到当前 ABI 目录"
            active.isEmpty() -> "当前设备 ABI 不在支持的双 ABI 范围内"
            else -> "内置 ADB 原生程序已就绪；未连接默认 5037 或真实设备"
        }
        val state = AdbState(available, listOf("arm64-v8a", "x86_64"), active, message)
        ToolboxDiagnostics.event(
            "adb", "state", DiagnosticResult.SUCCESS,
            "ABI=$active 原生程序可用=$available；仅做静态检查，不启动设备命令"
        )
        return state
    }

    fun discoveryHint(context: Context): String {
        ToolboxDiagnostics.event(
            "adb", "discovery", DiagnosticResult.FAILURE,
            "Kotlin 原生版尚未实现 NSD/mDNS 发现与无线配对；不会操作真实局域网"
        )
        return "远程发现与配对能力尚未接入；本机安装请使用 Shizuku 或系统安装界面。"
    }
}
