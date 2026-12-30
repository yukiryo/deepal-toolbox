package dev.deepal.toolbox.background

import android.app.ActivityManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import dev.deepal.toolbox.autoscale.AutoScaleController
import dev.deepal.toolbox.autoscale.AutoScaleFreeze
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class BackgroundProtectionService : Service() {
    companion object {
        const val ACTION_START = "dev.deepal.toolbox.background.START"
        const val ACTION_STOP = "dev.deepal.toolbox.background.STOP"
        private const val NOTIFICATION_ID = 4201
        private const val MAINTENANCE_INTERVAL_MS = 5_000L
        private const val AUTOSCALE_REAPPLY_COOLDOWN_MS = 60_000L
        private const val AUTOSCALE_BOOT_RETRY_COOLDOWN_MS = 30_000L

        private val _runningState = MutableStateFlow(false)
        val runningState: StateFlow<Boolean> = _runningState.asStateFlow()

        val isRunning: Boolean
            get() = _runningState.value

        internal fun updateRunningState(running: Boolean) {
            _runningState.value = running
        }

        @Volatile
        var isTaskHidden: Boolean? = null
            private set

        fun ensureStarted(context: Context) {
            val enabled = ToolboxPreferences.background(context).getBoolean("enabled", false)
            if (!enabled) {
                reconcileTaskVisibility(context)
                return
            }
            if (!isRunning) {
                start(context)
            } else {
                reconcileTaskVisibility(context)
            }
        }

        fun start(context: Context) {
            runCatching {
                ToolboxPreferences.setBackgroundEnabled(context, true)
                val intent = Intent(context, BackgroundProtectionService::class.java).setAction(ACTION_START)
                context.startForegroundService(intent)
                ToolboxDiagnostics.event("background", "start_requested", DiagnosticResult.START, "用户开启保持后台")
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain("background", "start_requested", "无法请求保持后台", error)
            }
        }

        fun stop(context: Context) {
            runCatching {
                ToolboxPreferences.setBackgroundEnabled(context, false)
                setTaskHidden(context, false)
                context.stopService(Intent(context, BackgroundProtectionService::class.java))
                ToolboxDiagnostics.event("background", "stop_requested", DiagnosticResult.START, "用户停止保持后台")
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain("background", "stop_requested", "停止保持后台失败", error)
            }
        }

        fun reconcileTaskVisibility(context: Context) {
            val shouldHide = ToolboxPreferences.background(context).getBoolean("enabled", false) && isRunning
            setTaskHidden(context, shouldHide)
        }

        internal fun setTaskHidden(context: Context, hidden: Boolean) {
            runCatching {
                val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    ?: return@runCatching
                val tasks = manager.appTasks
                var updated = 0
                tasks?.forEach { task ->
                    runCatching {
                        task.setExcludeFromRecents(hidden)
                        updated++
                    }
                }
                if (updated > 0 && isTaskHidden != hidden) {
                    isTaskHidden = hidden
                    ToolboxDiagnostics.event(
                        "background",
                        "task_visibility",
                        DiagnosticResult.SUCCESS,
                        if (hidden) "后台卡片已隐藏（任务数=$updated）" else "后台卡片已恢复显示（任务数=$updated）"
                    )
                }
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain("background", "task_visibility", "更新后台卡片状态失败", error)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var maintenanceJob: Job? = null
    @Volatile
    private var running = false
    private var lastAutoScaleReapplyAt = 0L
    private var lastBootRetryAt = 0L

    private fun startMaintenanceLoop() {
        maintenanceJob?.cancel()
        maintenanceJob = serviceScope.launch {
            while (isActive && running) {
                delay(MAINTENANCE_INTERVAL_MS)
                if (!running) break
                runCatching { runMaintenanceTick() }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        ToolboxDiagnostics.eventChain("background", "maintenance", "后台维护巡检异常", error)
                    }
            }
        }
    }

    private fun runMaintenanceTick() {
        dev.deepal.toolbox.autoscale.AutoScaleBridge.retryRecovery(this)
        // 切换/恢复屏障期间冻结旧后端重试；门禁释放后下一轮自动重新读取所选后端与代次。
        if (ToolboxPreferences.autoScaleBootDesired(this) && !AutoScaleFreeze.frozen(this)) {
            val rules = ToolboxPreferences.readAutoScaleRules(ToolboxPreferences.autoScale(this))
            if (rules.isNotEmpty()) {
                val state = AutoScaleController.state(this)
                val now = SystemClock.elapsedRealtime()
                if (state.capabilityAvailable && !state.enabled &&
                    now - lastAutoScaleReapplyAt >= AUTOSCALE_REAPPLY_COOLDOWN_MS
                ) {
                    lastAutoScaleReapplyAt = now
                    AutoScaleController.setEnabled(this, true)
                } else if (!state.capabilityAvailable &&
                    now - lastBootRetryAt >= AUTOSCALE_BOOT_RETRY_COOLDOWN_MS
                ) {
                    lastBootRetryAt = now
                    AutoScaleController.bootRetry(this)
                }
            }
        }
        if (ToolboxPreferences.hudLyrics(this).getBoolean("enabled", false)) {
            val state = HudGateway.state(this)
            if (state.enabled && state.notificationAccess && !state.running) {
                HudGateway.ensure(this)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ToolboxPreferences.setBackgroundEnabled(this, false)
            setTaskHidden(this, false)
            ToolboxDiagnostics.event("background", "stop_action", DiagnosticResult.SUCCESS, "从通知栏停止保持后台")
            finish(startId)
            return START_NOT_STICKY
        }
        if (!ToolboxPreferences.background(this).getBoolean("enabled", false)) {
            setTaskHidden(this, false)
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
                title = "深蓝L06工具箱正在保持后台",
                text = "保护工具箱正在运行的功能；点击打开",
                stopAction = ACTION_STOP,
                target = BackgroundProtectionService::class.java,
                notificationId = NOTIFICATION_ID
            )
            ServiceNotifications.startForegroundSpecialUse(this, NOTIFICATION_ID, notification)
            running = true
            updateRunningState(true)
            setTaskHidden(this, true)
            startMaintenanceLoop()
            ToolboxDiagnostics.event(
                "background",
                "foreground_started",
                DiagnosticResult.SUCCESS,
                if (intent == null) "系统重启服务" else "用户会话"
            )
            START_STICKY
        } catch (error: Throwable) {
            running = false
            updateRunningState(false)
            setTaskHidden(this, false)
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
        updateRunningState(false)
        setTaskHidden(this, false)
        maintenanceJob?.cancel()
        serviceScope.cancel()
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
        running = false
        updateRunningState(false)
        maintenanceJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }
}
