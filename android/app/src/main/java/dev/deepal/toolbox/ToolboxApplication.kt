package dev.deepal.toolbox

import android.app.Application
import android.os.Build
import dev.deepal.toolbox.autoscale.AutoScaleController
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences

class ToolboxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ToolboxDiagnostics.initialize(applicationContext)
        installCrashDiagnostics()
        val legacy = ToolboxPreferences.readLegacySnapshot(applicationContext)
        ToolboxDiagnostics.event(
            module = "app",
            stage = "environment",
            result = DiagnosticResult.SUCCESS,
            detail = "版本=${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE}；Android=${Build.VERSION.SDK_INT}；旧设置已读取：界面=${legacy.displayScalePercent}、后台=${legacy.backgroundEnabled}、开机=${legacy.bootStartEnabled}、横屏=${legacy.landscapeEnabled}、自动缩放=${legacy.autoScaleEnabled}、HUD=${legacy.hudLyricsEnabled}"
        )
        ToolboxPreferences.recordBootStage(applicationContext, "app_unlocked")
        val autoScaleRules = ToolboxPreferences.readAutoScaleRules(
            ToolboxPreferences.autoScale(applicationContext)
        )
        if (ToolboxPreferences.autoScaleBootDesired(applicationContext) && autoScaleRules.isNotEmpty()) {
            if (!ToolboxPreferences.autoScale(applicationContext).getBoolean("enabled", false)) {
                ToolboxPreferences.writeAutoScaleRules(applicationContext, autoScaleRules, true)
            }
            ToolboxDiagnostics.event(
                "autoscale",
                "app_start_restore",
                DiagnosticResult.START,
                "检测到开机恢复意图，已确保启用状态并请求 Shizuku 重连"
            )
            AutoScaleController.bootRetry(applicationContext)
        }
    }

    private fun installCrashDiagnostics() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                ToolboxDiagnostics.eventChain(
                    "app",
                    "fatal",
                    "未捕获异常；线程=${thread.name.take(48)}",
                    error
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
