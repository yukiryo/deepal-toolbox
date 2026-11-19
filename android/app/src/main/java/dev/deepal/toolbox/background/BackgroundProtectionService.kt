package dev.deepal.toolbox.background

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import dev.deepal.toolbox.autoscale.AutoScaleController
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences

class BackgroundProtectionService : Service() {
    companion object {
        const val ACTION_START = "dev.deepal.toolbox.background.START"
        const val ACTION_STOP = "dev.deepal.toolbox.background.STOP"
        private const val NOTIFICATION_ID = 4201

        fun start(context: Context) {
            runCatching {
                ToolboxPreferences.setBackgroundEnabled(context, true)
                val intent = Intent(context, BackgroundProtectionService::class.java).setAction(ACTION_START)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
                ToolboxDiagnostics.event("background", "start_requested", DiagnosticResult.START, "用户开启保持后台")
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain("background", "start_requested", "无法请求保持后台", error)
            }
        }

        fun stop(context: Context) {
            ToolboxPreferences.setBackgroundEnabled(context, false)
            context.startService(
                Intent(context, BackgroundProtectionService::class.java).setAction(ACTION_STOP)
            )
            ToolboxDiagnostics.event("background", "stop_requested", DiagnosticResult.START, "用户停止保持后台")
        }
    }

    @Volatile
    private var running = false
    private var lastAutoScaleReapplyAt = 0L
    private val diagnosticsHandler = Handler(Looper.getMainLooper())
    private val maintenancePump = object : Runnable {
        override fun run() {
            if (!running) return
            if (ToolboxPreferences.autoScaleBootDesired(this@BackgroundProtectionService)) {
                val rules = ToolboxPreferences.readAutoScaleRules(
                    ToolboxPreferences.autoScale(this@BackgroundProtectionService)
                )
                if (rules.isNotEmpty()) {
                    val state = AutoScaleController.state(this@BackgroundProtectionService)
                    val now = SystemClock.elapsedRealtime()
                    if (state.capabilityAvailable && !state.enabled &&
                        now - lastAutoScaleReapplyAt >= 60_000L
                    ) {
                        lastAutoScaleReapplyAt = now
                        AutoScaleController.setEnabled(this@BackgroundProtectionService, true)
                    } else if (!state.capabilityAvailable) {
                        AutoScaleController.bootRetry(this@BackgroundProtectionService)
                    }
                }
            }
            if (ToolboxPreferences.hudLyrics(this@BackgroundProtectionService).getBoolean("enabled", false)) {
                val state = HudGateway.state(this@BackgroundProtectionService)
                if (state.enabled && state.notificationAccess && !state.running) {
                    HudGateway.ensure(this@BackgroundProtectionService)
                }
            }
            diagnosticsHandler.postDelayed(this, 5_000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !ToolboxPreferences.background(this).getBoolean("enabled", false)) {
            finish(startId)
            return START_NOT_STICKY
        }
        return try {
            ServiceNotifications.ensureChannel(
                this,
                ServiceNotifications.BACKGROUND_CHANNEL,
                "保持后台",
                "保持工具箱后台会话及关闭入口"
            )
            val notification = ServiceNotifications.build(
                context = this,
                channel = ServiceNotifications.BACKGROUND_CHANNEL,
                title = "深蓝工具箱正在保持后台",
                text = "保护工具箱正在运行的功能；点击打开",
                stopAction = ACTION_STOP,
                target = BackgroundProtectionService::class.java,
                notificationId = NOTIFICATION_ID
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            running = true
            diagnosticsHandler.removeCallbacks(maintenancePump)
            diagnosticsHandler.postDelayed(maintenancePump, 5_000L)
            ToolboxDiagnostics.event(
                "background",
                "foreground_started",
                DiagnosticResult.SUCCESS,
                if (intent == null) "系统重启服务" else "用户会话"
            )
            START_STICKY
        } catch (error: Throwable) {
            running = false
            ToolboxDiagnostics.eventChain("background", "foreground_started", "前台服务启动失败", error)
            finish(startId)
            START_NOT_STICKY
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        ToolboxDiagnostics.event("background", "task_removed", DiagnosticResult.SUCCESS, "任务卡片被移除；服务保持运行")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        val wasRunning = running
        running = false
        diagnosticsHandler.removeCallbacks(maintenancePump)
        stopForeground(STOP_FOREGROUND_REMOVE)
        ToolboxDiagnostics.event(
            "background",
            "foreground_stopped",
            if (wasRunning) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "前台会话结束"
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun finish(startId: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }
}
