package dev.deepal.toolbox

import android.app.Application
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import dev.deepal.toolbox.autoscale.AutoScaleController
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.prefs.NightModePolicy
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.privilege.PrivilegeRuntime

class ToolboxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        installCrashDiagnostics()
        if (!ToolboxPreferences.isUserUnlocked(applicationContext)) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            ToolboxPreferences.recordBootStage(applicationContext, "app_locked_boot")
            return
        }
        // 原始偏好必须先于诊断、功能默认值和任何自动恢复冻结迁移。
        if (!PrivilegeRuntime.initialize(applicationContext)) return
        ToolboxDiagnostics.initialize(applicationContext)
        HudGateway.attachDiagnostics()
        val snapshot = ToolboxPreferences.readSnapshot(applicationContext)
        AppCompatDelegate.setDefaultNightMode(NightModePolicy.appCompatNightMode(snapshot.nightMode))
        ToolboxDiagnostics.event(
            module = "app",
            stage = "environment",
            result = DiagnosticResult.SUCCESS,
            detail = "版本=${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE}；Android=${Build.VERSION.SDK_INT}；配置已读取：界面=${snapshot.displayScalePercent}、后台=${snapshot.backgroundEnabled}、开机=${snapshot.bootStartEnabled}、横屏=${snapshot.landscapeEnabled}(应用=${snapshot.landscapeApps.size}/台账=${snapshot.landscapeLedger.size})、自动缩放=${snapshot.autoScaleEnabled}、HUD=${snapshot.hudLyricsEnabled}、夜间模式=${snapshot.nightMode}"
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
                "检测到开机恢复意图，已确保启用状态并请求同步本机 ADB 监测服务"
            )
            AutoScaleController.bootRetry(applicationContext)
        }
    }

    private fun installCrashDiagnostics() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                if (ToolboxPreferences.isUserUnlocked(applicationContext)) {
                    ToolboxDiagnostics.flush(500L)
                    ToolboxDiagnostics.eventChainSync(
                        "app",
                        "fatal",
                        "未捕获异常；线程=${thread.name.take(48)}",
                        error
                    )
                }
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
