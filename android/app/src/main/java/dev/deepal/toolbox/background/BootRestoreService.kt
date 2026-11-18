package dev.deepal.toolbox.background

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.landscape.ForceLandscapeService
import dev.deepal.toolbox.prefs.ToolboxPreferences

class BootRestoreService : Service() {
    companion object {
        const val ACTION_START = "dev.deepal.toolbox.boot.START"
        const val ACTION_STOP = "dev.deepal.toolbox.boot.STOP"
        private const val NOTIFICATION_ID = 4301
        private const val RESTORE_DELAY_MS = 1_500L

        fun request(context: Context, action: String) {
            val intent = Intent(context, BootRestoreService::class.java).setAction(ACTION_START)
            intent.putExtra("signal", action)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            ToolboxPreferences.markCurrentBootSkipped(context)
            ToolboxPreferences.recordLiveStatus(context, "本次开机自动恢复已手动停止。")
            context.startService(Intent(context, BootRestoreService::class.java).setAction(ACTION_STOP))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var restoreRunnable: Runnable? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ToolboxDiagnostics.event("boot-start", "manual_stop", DiagnosticResult.SUCCESS, "用户停止本次开机恢复")
            finish(startId)
            return START_NOT_STICKY
        }
        return try {
            ToolboxDiagnostics.initialize(applicationContext)
            ServiceNotifications.ensureChannel(
                this,
                ServiceNotifications.BOOT_CHANNEL,
                "开机恢复",
                "开机后恢复用户已开启的工具箱功能"
            )
            val notification = ServiceNotifications.build(
                context = this,
                channel = ServiceNotifications.BOOT_CHANNEL,
                title = "正在恢复工具箱设置",
                text = "按上次开启状态恢复后台、横屏和自动缩放",
                stopAction = ACTION_STOP,
                target = BootRestoreService::class.java,
                notificationId = NOTIFICATION_ID
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            ToolboxPreferences.recordBootStage(this, "service_foreground")
            val signal = intent?.getStringExtra("signal").orEmpty()
            ToolboxDiagnostics.event("boot-start", "restore_requested", DiagnosticResult.START, "启动信号=$signal")
            restoreRunnable?.let(handler::removeCallbacks)
            restoreRunnable = Runnable { restore(signal, startId) }.also {
                handler.postDelayed(it, RESTORE_DELAY_MS)
            }
            START_STICKY
        } catch (error: Throwable) {
            ToolboxDiagnostics.eventChain("boot-start", "foreground_started", "开机恢复前台服务失败", error)
            ToolboxPreferences.recordBootStage(this, "service_foreground_failed")
            finish(startId)
            START_NOT_STICKY
        }
    }

    private fun restore(signal: String, startId: Int) {
        val results = mutableListOf<String>()
        runCatching {
            val legacy = ToolboxPreferences.readLegacySnapshot(this)
            if (!ToolboxPreferences.shouldStartThisBoot(this)) {
                ToolboxPreferences.recordLiveStatus(this, "开机自动恢复已关闭或本次已手动停止。")
                results += "恢复被用户设置阻止"
                ToolboxDiagnostics.event("boot-start", "restore_blocked", DiagnosticResult.FAILURE, results.joinToString())
                return
            }
            if (legacy.backgroundEnabled) {
                BackgroundProtectionService.start(this)
                results += "保持后台=已请求"
            }
            if (legacy.landscapeEnabled) {
                ForceLandscapeService.start(
                    this,
                    legacy.landscapeScope,
                    legacy.landscapePackage,
                    legacy.landscapeLabel,
                    persist = false
                )
                results += "横屏=已请求"
            }
            if (legacy.bootAutoScaleDesired) {
                ToolboxPreferences.setAutoScaleDesired(this, true)
                results += "自动缩放=已保留启用意图，等待 Shizuku"
            }
            if (legacy.hudLyricsEnabled) {
                dev.deepal.toolbox.hud.HudLyricsService.start(this)
                results += "HUD 歌词桥=已请求"
            }
            ToolboxPreferences.recordLiveStatus(this, "开机恢复完成：${results.joinToString("；").ifEmpty { "无已开启功能" }}")
            ToolboxPreferences.recordBootStage(this, "restore_completed")
            ToolboxDiagnostics.event(
                "boot-start",
                "restore_completed",
                DiagnosticResult.SUCCESS,
                "信号=$signal；${results.joinToString("；")}"
            )
        }.onFailure { error ->
            ToolboxPreferences.recordBootStage(this, "restore_failed")
            ToolboxDiagnostics.eventChain("boot-start", "restore_completed", "开机恢复过程失败", error)
        }
        finish(startId)
    }

    override fun onDestroy() {
        restoreRunnable?.let(handler::removeCallbacks)
        stopForeground(STOP_FOREGROUND_REMOVE)
        ToolboxDiagnostics.event("boot-start", "service_stopped", DiagnosticResult.SUCCESS, "开机恢复服务结束")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun finish(startId: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }
}
