package dev.deepal.toolbox.shizuku

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicInteger

data class ShizukuState(
    val installed: Boolean,
    val running: Boolean,
    val granted: Boolean,
    val apiVersion: Int,
    val androidSupported: Boolean,
    val message: String,
    val preV11: Boolean = false
)

/**
 * Shizuku 后端基础能力：安装/运行/授权状态检查与授权申请。
 * 自动缩放、横屏与安装业务路由由后续任务基于统一后端适配器实现，不在本类展开。
 */
object ShizukuGateway {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    private const val PERMISSION_REQUEST = 6104
    private const val DEFAULT_PERMISSION_TIMEOUT_MS = 20_000L
    private val permissionRequestCounter = AtomicInteger(6105)
    @Volatile
    private var lastSignature = ""

    fun launchIntent(context: Context): Intent? = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun open(context: Context): Result<Unit> = runCatching {
        context.startActivity(launchIntent(context) ?: throw IllegalStateException("尚未安装 Shizuku"))
    }.onFailure { ToolboxDiagnostics.eventChain("shizuku", "open", "无法打开 Shizuku", it) }

    fun state(context: Context): ShizukuState {
        ToolboxDiagnostics.initialize(context.applicationContext)
        val installed = runCatching {
            context.packageManager.getApplicationInfo(SHIZUKU_PACKAGE, 0)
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
        val preV11 = if (running) {
            try {
                Shizuku.isPreV11()
            } catch (_: Throwable) {
                false
            }
        } else false
        val message = when {
            Build.VERSION.SDK_INT < 34 -> "需要 Android 14 或更高版本"
            !running -> "请先启动 Shizuku"
            preV11 -> "Shizuku 服务版本过低"
            !granted -> "请授权 Shizuku"
            else -> "Shizuku 已就绪"
        }
        val state = ShizukuState(
            installed = installed || running,
            running = running,
            granted = granted,
            apiVersion = apiVersion,
            androidSupported = Build.VERSION.SDK_INT >= 34,
            message = message,
            preV11 = preV11
        )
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

    suspend fun requestPermissionAndAwait(
        context: Context,
        timeoutMs: Long = DEFAULT_PERMISSION_TIMEOUT_MS
    ): Result<Boolean> {
        ToolboxDiagnostics.initialize(context.applicationContext)
        ToolboxDiagnostics.event("shizuku", "permission_await", DiagnosticResult.START, "申请并等待 Shizuku 授权")
        val running = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        if (!running) {
            val error = IllegalStateException("请先启动 Shizuku")
            ToolboxDiagnostics.eventChain("shizuku", "permission_await", "Shizuku 服务未启动", error)
            return Result.failure(error)
        }
        val alreadyGranted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (alreadyGranted) {
            ToolboxDiagnostics.event("shizuku", "permission_await", DiagnosticResult.SUCCESS, "已有 Shizuku 授权")
            return Result.success(true)
        }
        val requestCode = permissionRequestCounter.incrementAndGet()
        val deferred = CompletableDeferred<Boolean>()
        val resultListener = Shizuku.OnRequestPermissionResultListener { code, grantResult ->
            if (code == requestCode) {
                deferred.complete(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        val deadListener = Shizuku.OnBinderDeadListener {
            deferred.complete(false)
        }
        Shizuku.addRequestPermissionResultListener(resultListener)
        Shizuku.addBinderDeadListener(deadListener)
        return try {
            Shizuku.requestPermission(requestCode)
            val granted = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
            val status = if (granted) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE
            ToolboxDiagnostics.event("shizuku", "permission_await", status, "Shizuku 授权结果=$granted")
            Result.success(granted)
        } catch (cancelled: CancellationException) {
            ToolboxDiagnostics.event("shizuku", "permission_await", DiagnosticResult.FAILURE, "用户取消等待 Shizuku 授权")
            throw cancelled
        } catch (error: Throwable) {
            ToolboxDiagnostics.eventChain("shizuku", "permission_await", "等待 Shizuku 授权失败", error)
            Result.failure(error)
        } finally {
            runCatching { Shizuku.removeRequestPermissionResultListener(resultListener) }
            runCatching { Shizuku.removeBinderDeadListener(deadListener) }
        }
    }

    private fun logState(state: ShizukuState) {
        val signature = "${state.installed}|${state.running}|${state.granted}|${state.apiVersion}|${state.androidSupported}|${state.preV11}"
        if (signature == lastSignature) return
        lastSignature = signature
        val detail = JSONObject()
            .put("installed", state.installed)
            .put("running", state.running)
            .put("granted", state.granted)
            .put("apiVersion", state.apiVersion)
            .put("preV11", state.preV11)
            .put("supported", state.androidSupported)
            .put("message", state.message)
            .toString()
        ToolboxDiagnostics.event("shizuku", "state", DiagnosticResult.SUCCESS, detail)
    }
}
