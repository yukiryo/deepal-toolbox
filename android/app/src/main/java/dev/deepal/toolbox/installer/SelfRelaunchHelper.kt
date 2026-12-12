package dev.deepal.toolbox.installer

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.util.concurrent.atomic.AtomicLong

object SelfRelaunchPolicy {
    const val MAX_PENDING_AGE_MS = 180_000L

    fun isPendingMarkerValid(markedAtMs: Long, nowMs: Long): Boolean =
        markedAtMs > 0L && nowMs >= markedAtMs && (nowMs - markedAtMs) <= MAX_PENDING_AGE_MS
}

object SelfRelaunchHelper {
    private const val MODULE = "update"
    private const val DEDUP_WINDOW_MS = 15_000L

    private val lastTriggeredElapsedMs = AtomicLong(0L)

    fun wasRecentlyTriggered(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean {
        val last = lastTriggeredElapsedMs.get()
        return last > 0L && nowElapsedMs >= last && (nowElapsedMs - last) < DEDUP_WINDOW_MS
    }

    fun relaunchMainActivity(context: Context, source: String): Boolean {
        val app = context.applicationContext
        ToolboxDiagnostics.initialize(app)
        val nowElapsed = SystemClock.elapsedRealtime()
        val prev = lastTriggeredElapsedMs.get()
        if (prev > 0L && nowElapsed >= prev && (nowElapsed - prev) < DEDUP_WINDOW_MS) {
            ToolboxDiagnostics.event(
                MODULE,
                "self_relaunch",
                DiagnosticResult.SUCCESS,
                "跳过重复自动重开；来源=$source"
            )
            return true
        }
        lastTriggeredElapsedMs.set(nowElapsed)
        ToolboxDiagnostics.event(MODULE, "self_relaunch", DiagnosticResult.START, "开始自动重新打开工具箱；来源=$source")

        val component = "${app.packageName}/${MainActivity::class.java.name}"
        val adbStatus = runCatching { PrivilegeRuntime.state(app) }.getOrNull()
        if (adbStatus?.ready == true) {
            val startedViaAdb = runCatching {
                val quotedComponent = component.replace("'", "'\\''")
                val res = PrivilegeRuntime.execShell(app, "am start -n '$quotedComponent'", timeoutMs = 5_000)
                res.exitCode == 0
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain(MODULE, "self_relaunch_backend", "所选执行方式 拉起主界面失败，尝试常规兜底", error)
            }.getOrDefault(false)
            if (startedViaAdb) {
                ToolboxDiagnostics.event(
                    MODULE,
                    "self_relaunch",
                    DiagnosticResult.SUCCESS,
                    "已通过所选执行方式 自动重新打开主界面；来源=$source"
                )
                return true
            }
        }

        val fallbackStarted = runCatching {
            val launchIntent = Intent(app, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            app.startActivity(launchIntent)
            true
        }.onSuccess {
            ToolboxDiagnostics.event(
                MODULE,
                "self_relaunch",
                DiagnosticResult.SUCCESS,
                "已通过常规通道自动重新打开主界面；来源=$source"
            )
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(
                MODULE,
                "self_relaunch",
                "自更新后自动重开主界面失败；来源=$source",
                error
            )
        }.getOrDefault(false)
        return fallbackStarted
    }
}
