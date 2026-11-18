package dev.deepal.toolbox

import android.app.Application
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences

class ToolboxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ToolboxDiagnostics.initialize(applicationContext)
        val legacy = ToolboxPreferences.readLegacySnapshot(applicationContext)
        ToolboxDiagnostics.event(
            module = "app",
            stage = "environment",
            result = DiagnosticResult.SUCCESS,
            detail = "版本=${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE}；Android=${Build.VERSION.SDK_INT}；旧设置已读取：界面=${legacy.displayScalePercent}、后台=${legacy.backgroundEnabled}、开机=${legacy.bootStartEnabled}、横屏=${legacy.landscapeEnabled}、自动缩放=${legacy.autoScaleEnabled}、HUD=${legacy.hudLyricsEnabled}"
        )
        ToolboxPreferences.recordBootStage(applicationContext, "app_unlocked")
    }
}
