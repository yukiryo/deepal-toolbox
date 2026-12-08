package dev.deepal.toolbox.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.SelfRelaunchHelper
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.update.UpdatePreferences

class BootReceiver : BroadcastReceiver() {
    companion object {
        private val BOOT_ACTIONS = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in BOOT_ACTIONS) return
        val appContext = context.applicationContext
        ToolboxPreferences.recordBootSignal(appContext, action)
        ToolboxPreferences.recordBootStage(appContext, "receiver_signal")
        val unlocked = ToolboxPreferences.isUserUnlocked(appContext)
        if (unlocked) {
            ToolboxDiagnostics.initialize(appContext)
            ToolboxDiagnostics.event("boot-start", "receiver_signal", DiagnosticResult.START, "收到启动信号=$action")
        }
        if (action == Intent.ACTION_MY_PACKAGE_REPLACED && unlocked && UpdatePreferences.consumePendingSelfRelaunch(appContext)) {
            val pending = goAsync()
            Thread({
                try {
                    SelfRelaunchHelper.relaunchMainActivity(appContext, "my_package_replaced")
                } finally {
                    runCatching { pending.finish() }
                }
            }, "deepal-boot-relaunch").apply { isDaemon = true }.start()
        }
        if (!ToolboxPreferences.shouldStartThisBoot(appContext)) {
            ToolboxPreferences.recordBootStage(appContext, "receiver_blocked")
            if (ToolboxPreferences.isUserUnlocked(appContext)) {
                ToolboxDiagnostics.event("boot-start", "receiver_blocked", DiagnosticResult.FAILURE, "用户未启用或本次已停止")
            }
            return
        }
        runCatching { BootRestoreService.request(appContext, action) }
            .onFailure { error ->
                ToolboxPreferences.recordBootStage(appContext, "service_start_failed")
                if (ToolboxPreferences.isUserUnlocked(appContext)) {
                    ToolboxDiagnostics.eventChain("boot-start", "service_start_requested", "启动恢复服务失败", error)
                }
            }
        runCatching {
            Handler(Looper.getMainLooper()).postDelayed({
                if (ToolboxPreferences.shouldStartThisBoot(appContext)) {
                    BootRestoreService.request(appContext, "$action/retry")
                }
            }, 3_000L)
        }.onFailure { error ->
            ToolboxPreferences.recordBootStage(appContext, "retry_schedule_failed")
            if (ToolboxPreferences.isUserUnlocked(appContext)) {
                ToolboxDiagnostics.eventChain("boot-start", "retry_scheduled", "补跑任务安排失败", error)
            }
        }
    }
}
