package dev.deepal.toolbox.island

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

/**
 * 灵动岛点击拉起目标音乐 App（L06 实车唯一验证可用路径：方案 D）。
 *
 * 主路径：显式调用车机桌面免权限公开服务 com.tinnove.launcher/.LauncherStartAppService
 * 传入 start_app_pkg 与 task_display_area=area_full。
 * 降级兜底：仅在非深蓝环境或桌面服务不可用时尝试 getLaunchIntentForPackage + startActivity。
 */
object SceneIslandLauncher {
    const val LAUNCHER_PKG = "com.tinnove.launcher"
    const val LAUNCHER_SERVICE = "com.tinnove.launcher.LauncherStartAppService"
    const val EXTRA_START_APP_PKG = "start_app_pkg"
    const val EXTRA_TASK_DISPLAY_AREA = "task_display_area"
    const val AREA_FULL = "area_full"

    data class LaunchResult(
        val launched: Boolean,
        val via: String,
        val detail: String
    )

    fun launchTargetApp(context: Context, packageName: String?): LaunchResult {
        val target = packageName?.trim().orEmpty()
        if (target.isEmpty()) {
            ToolboxDiagnostics.event(
                SceneIslandSettings.MODULE,
                "click_launch",
                DiagnosticResult.FAILURE,
                "点击灵动岛拉起失败：目标包名为空"
            )
            return LaunchResult(false, "none", "目标应用包名为空")
        }

        val app = context.applicationContext
        val primaryError: Throwable = try {
            val svcIntent = Intent().apply {
                component = ComponentName(LAUNCHER_PKG, LAUNCHER_SERVICE)
                putExtra(EXTRA_START_APP_PKG, target)
                putExtra(EXTRA_TASK_DISPLAY_AREA, AREA_FULL)
            }
            val started = app.startService(svcIntent)
            if (started != null) {
                ToolboxDiagnostics.event(
                    SceneIslandSettings.MODULE,
                    "click_launch",
                    DiagnosticResult.SUCCESS,
                    "via=LauncherStartAppService pkg=$target"
                )
                return LaunchResult(true, "LauncherStartAppService", "已通过车机桌面服务打开 $target")
            }
            IllegalStateException("LauncherStartAppService 返回 null")
        } catch (error: Throwable) {
            error
        }

        ToolboxDiagnostics.eventChain(
            SceneIslandSettings.MODULE,
            "click_launch_primary",
            "车机桌面服务拉起不可用，尝试标准启动兜底 pkg=$target",
            primaryError
        )

        return try {
            val launchIntent = app.packageManager?.getLaunchIntentForPackage(target)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchIntent == null) {
                ToolboxDiagnostics.event(
                    SceneIslandSettings.MODULE,
                    "click_launch",
                    DiagnosticResult.FAILURE,
                    "兜底启动失败：未找到应用入口 pkg=$target"
                )
                return LaunchResult(false, "none", "未找到应用启动入口：$target")
            }
            app.startActivity(launchIntent)
            ToolboxDiagnostics.event(
                SceneIslandSettings.MODULE,
                "click_launch",
                DiagnosticResult.SUCCESS,
                "via=FallbackLaunchIntent pkg=$target"
            )
            LaunchResult(true, "FallbackLaunchIntent", "已通过标准启动兜底打开 $target")
        } catch (fallbackError: Throwable) {
            ToolboxDiagnostics.eventChain(
                SceneIslandSettings.MODULE,
                "click_launch",
                "点击灵动岛拉起目标应用失败 pkg=$target",
                fallbackError
            )
            LaunchResult(false, "error", "打开应用失败：${fallbackError.javaClass.simpleName}")
        }
    }
}
