package dev.deepal.toolbox.shizuku

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import org.json.JSONObject
import rikka.shizuku.Shizuku

data class ShizukuState(
    val installed: Boolean,
    val running: Boolean,
    val granted: Boolean,
    val apiVersion: Int,
    val androidSupported: Boolean,
    val message: String
)

object ShizukuGateway {
    private const val PERMISSION_REQUEST = 6104
    @Volatile
    private var lastSignature = ""

    fun state(context: Context): ShizukuState {
        ToolboxDiagnostics.initialize(context.applicationContext)
        val installed = runCatching {
            context.packageManager.getApplicationInfo(ToolboxPreferences.SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)
        val running = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        val granted = if (running) {
            try {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
        } else false
        val apiVersion = if (running) {
            try {
                Shizuku.getVersion()
            } catch (_: Throwable) {
                -1
            }
        } else -1
        val message = when {
            Build.VERSION.SDK_INT < 34 -> "需要 Android 14 或更高版本"
            !running -> "请先启动 Shizuku"
            !granted -> "请授权 Shizuku"
            else -> "Shizuku 已就绪"
        }
        val state = ShizukuState(installed || running, running, granted, apiVersion, Build.VERSION.SDK_INT >= 34, message)
        logState(state)
        return state
    }

    fun requestPermission(context: Context): Result<Boolean> = runCatching {
        ToolboxDiagnostics.event("shizuku", "permission", DiagnosticResult.START, "申请 Shizuku 授权")
        val running = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        if (!running) {
            throw IllegalStateException("请先启动 Shizuku")
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            ToolboxDiagnostics.event("shizuku", "permission", DiagnosticResult.SUCCESS, "已有授权")
            return@runCatching true
        }
        Shizuku.requestPermission(PERMISSION_REQUEST)
        ToolboxDiagnostics.event("shizuku", "permission", DiagnosticResult.SUCCESS, "已发起授权请求")
        true
    }.onFailure { error -> ToolboxDiagnostics.eventChain("shizuku", "permission", "申请授权失败", error) }

    private fun logState(state: ShizukuState) {
        val signature = "${state.installed}|${state.running}|${state.granted}|${state.apiVersion}|${state.androidSupported}"
        if (signature == lastSignature) return
        lastSignature = signature
        val detail = JSONObject()
            .put("installed", state.installed)
            .put("running", state.running)
            .put("granted", state.granted)
            .put("apiVersion", state.apiVersion)
            .put("supported", state.androidSupported)
            .put("message", state.message)
            .toString()
        ToolboxDiagnostics.event("shizuku", "state", DiagnosticResult.SUCCESS, detail)
    }
}
