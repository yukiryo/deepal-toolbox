package dev.deepal.toolbox.background

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import dev.deepal.toolbox.ambient.AmbientRhythmService
import dev.deepal.toolbox.ambient.AmbientRhythmSettings
import dev.deepal.toolbox.autoscale.AutoScaleController
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.hud.HudLyricsBridge
import dev.deepal.toolbox.landscape.ForceLandscapeService
import dev.deepal.toolbox.mediacard.MediaCardService
import dev.deepal.toolbox.mediacard.MediaCardSettings
import dev.deepal.toolbox.prefs.ToolboxPreferences

class BootRestoreService : Service() {
    companion object {
        const val ACTION_START = "dev.deepal.toolbox.boot.START"
        const val ACTION_STOP = "dev.deepal.toolbox.boot.STOP"
        private const val NOTIFICATION_ID = 4301
        private const val RESTORE_DELAY_MS = 1_500L
        private const val UNLOCK_POLL_MS = 1_500L
        private const val AUTOSCALE_RETRY_MS = 3_000L
        private const val AUTOSCALE_WAIT_LIMIT_MS = 5 * 60_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun request(context: Context, action: String) {
            val intent = Intent(context, BootRestoreService::class.java).setAction(ACTION_START)
            intent.putExtra("signal", action)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            runCatching {
                ToolboxPreferences.markCurrentBootSkipped(context)
                if (ToolboxPreferences.isUserUnlocked(context)) {
                    ToolboxPreferences.recordLiveStatus(context, "本次开机自动恢复已手动停止。")
                    ToolboxDiagnostics.event("boot-start", "stop_requested", DiagnosticResult.START, "用户停止本次开机恢复")
                }
                context.stopService(Intent(context, BootRestoreService::class.java))
            }.onFailure { error ->
                if (ToolboxPreferences.isUserUnlocked(context)) {
                    ToolboxDiagnostics.eventChain("boot-start", "stop_requested", "停止开机恢复服务失败", error)
                }
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var restoreRunnable: Runnable? = null
    private var autoScaleWaitRunnable: Runnable? = null
    private var autoScaleWaitStarted = 0L
    private var autoScaleWaitSignature = ""
    private var autoScaleReapplyAttempts = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ToolboxPreferences.markCurrentBootSkipped(this)
            if (ToolboxPreferences.isUserUnlocked(this)) {
                ToolboxPreferences.recordLiveStatus(this, "本次开机自动恢复已手动停止。")
                ToolboxDiagnostics.event("boot-start", "manual_stop", DiagnosticResult.SUCCESS, "用户停止本次开机恢复")
            }
            finish(startId)
            return START_NOT_STICKY
        }
        if (!ToolboxPreferences.shouldStartThisBoot(this)) {
            finish(startId)
            return START_NOT_STICKY
        }
        return try {
            val unlocked = ToolboxPreferences.isUserUnlocked(this)
            if (unlocked) {
                ToolboxDiagnostics.initialize(applicationContext)
                HudGateway.attachDiagnostics()
            }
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
                text = if (unlocked) "按上次开启状态恢复后台、横屏和自动缩放" else "等待设备解锁后恢复已开启的功能",
                stopAction = ACTION_STOP,
                target = BootRestoreService::class.java,
                notificationId = NOTIFICATION_ID,
                stopLabel = "停止本次等待",
                extraAction = if (unlocked) buildShizukuAction() else null
            )
            ServiceNotifications.startForegroundSpecialUse(this, NOTIFICATION_ID, notification)
            isRunning = true
            ToolboxPreferences.recordBootStage(this, if (unlocked) "service_foreground" else "foreground_waiting_unlock")
            val signal = intent?.getStringExtra("signal").orEmpty()
            if (unlocked) {
                ToolboxDiagnostics.event("boot-start", "restore_requested", DiagnosticResult.START, "启动信号=$signal")
            }
            restoreRunnable?.let(handler::removeCallbacks)
            restoreRunnable = Runnable { awaitUnlockAndRestore(signal, startId) }.also {
                handler.postDelayed(it, RESTORE_DELAY_MS)
            }
            START_STICKY
        } catch (error: Throwable) {
            if (ToolboxPreferences.isUserUnlocked(this)) {
                ToolboxDiagnostics.eventChain("boot-start", "foreground_started", "开机恢复前台服务失败", error)
            }
            ToolboxPreferences.recordBootStage(this, "service_foreground_failed")
            finish(startId)
            START_NOT_STICKY
        }
    }

    private fun awaitUnlockAndRestore(signal: String, startId: Int) {
        if (!ToolboxPreferences.shouldStartThisBoot(this)) {
            finish(startId)
            return
        }
        if (!ToolboxPreferences.isUserUnlocked(this)) {
            ToolboxPreferences.recordBootStage(this, "foreground_waiting_unlock")
            restoreRunnable?.let(handler::removeCallbacks)
            restoreRunnable = Runnable { awaitUnlockAndRestore(signal, startId) }.also {
                handler.postDelayed(it, UNLOCK_POLL_MS)
            }
            return
        }
        ToolboxDiagnostics.initialize(applicationContext)
        HudGateway.attachDiagnostics()
        restore(signal, startId)
    }

    private fun restore(signal: String, startId: Int) {
        cancelAutoScaleWait()
        val results = mutableListOf<String>()
        var waitForAutoScale = false
        try {
            val snapshot = ToolboxPreferences.readSnapshot(this)
            if (!ToolboxPreferences.shouldStartThisBoot(this)) {
                ToolboxPreferences.recordLiveStatus(this, "开机自动恢复已关闭或本次已手动停止。")
                results += "恢复被用户设置阻止"
                ToolboxDiagnostics.event("boot-start", "restore_blocked", DiagnosticResult.FAILURE, results.joinToString())
                finish(startId)
                return
            }
            if (snapshot.backgroundEnabled) {
                BackgroundProtectionService.start(this)
                results += "保持后台=已请求"
            }
            if (snapshot.landscapeEnabled) {
                val targetPackages = snapshot.landscapeApps.map { it.packageName }.filter { it.isNotBlank() }
                if (snapshot.landscapeScope == 1 && targetPackages.isEmpty()) {
                    results += "横屏=无已选应用，跳过"
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "landscape_restore_skipped",
                        DiagnosticResult.FAILURE,
                        "分应用横屏无已选应用，跳过恢复"
                    )
                } else {
                    val started = ForceLandscapeService.start(
                        context = this,
                        scope = snapshot.landscapeScope,
                        targetPackages = targetPackages,
                        persist = false
                    )
                    results += if (started) "横屏=已请求" else "横屏=请求失败"
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "landscape_restore",
                        if (started) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                        "范围=${if (snapshot.landscapeScope == 1) "指定应用" else "全局"}；目标应用计数=${targetPackages.size}；已请求=$started"
                    )
                }
            }
            if (snapshot.bootAutoScaleDesired) {
                val rules = snapshot.autoScaleRules
                if (rules.isEmpty()) {
                    results += "自动缩放=无已保存应用，跳过"
                } else {
                    ToolboxPreferences.setAutoScaleDesired(this, true)
                    val saved = ToolboxPreferences.writeAutoScaleRules(this, rules, true)
                    if (saved) {
                        AutoScaleController.bootRetry(this)
                        results += "自动缩放=已写入启用意图，等待 Shizuku"
                        waitForAutoScale = true
                    } else {
                        results += "自动缩放=启用意图写入失败"
                    }
                }
            }
            if (snapshot.hudLyricsEnabled) {
                val restored = HudGateway.restore(this)
                results += if (restored) "HUD 歌词桥=已请求" else "HUD 歌词桥=等待权限或未启用"
            }
            val mediaCard = MediaCardSettings.state(this)
            if (mediaCard.enabled) {
                if (mediaCard.installedPackage.isBlank() || !HudLyricsBridge.hasAccess(this)) {
                    results += "主页媒体卡片=等待已安装来源或媒体读取权限"
                    ToolboxDiagnostics.event(
                        "mediacard",
                        "boot_restore",
                        DiagnosticResult.FAILURE,
                        "开机恢复跳过：已安装来源=${mediaCard.installedPackage.isNotBlank()}；媒体读取权限=${HudLyricsBridge.hasAccess(this)}"
                    )
                } else {
                    val started = MediaCardService.start(this)
                    results += if (started) "主页媒体卡片=已请求" else "主页媒体卡片=请求失败"
                    ToolboxDiagnostics.event(
                        "mediacard",
                        "boot_restore",
                        if (started) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                        "开机恢复主页媒体卡片；来源=${mediaCard.installedPackage}；已请求=$started"
                    )
                }
            }
            val ambient = AmbientRhythmSettings.state(this)
            if (ambient.enabled) {
                if (!AmbientRhythmSettings.hasRecordAudioPermission(this)) {
                    results += "氛围灯律动=缺少录音权限，跳过"
                    ToolboxDiagnostics.event(
                        "ambient",
                        "boot_restore",
                        DiagnosticResult.FAILURE,
                        "开机恢复跳过：缺少 RECORD_AUDIO 权限"
                    )
                } else {
                    val started = AmbientRhythmService.start(this)
                    results += if (started) "氛围灯律动=已请求" else "氛围灯律动=请求失败"
                    ToolboxDiagnostics.event(
                        "ambient",
                        "boot_restore",
                        if (started) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                        "开机恢复氛围灯律动；已请求=$started"
                    )
                }
            }
            val summary = results.joinToString("；").ifEmpty { "无已开启功能" }
            ToolboxPreferences.recordLiveStatus(
                this,
                if (waitForAutoScale) "开机恢复进行中：$summary" else "开机恢复完成：$summary"
            )
            ToolboxPreferences.boot(this).edit().putString("lastReport", summary).apply()
            ToolboxPreferences.recordBootStage(this, if (waitForAutoScale) "autoscale_waiting" else "restore_completed")
            ToolboxDiagnostics.event(
                "boot-start",
                if (waitForAutoScale) "restore_waiting_autoscale" else "restore_completed",
                DiagnosticResult.SUCCESS,
                "信号=$signal；未启动界面；$summary"
            )
        } catch (error: Throwable) {
            ToolboxPreferences.recordBootStage(this, "restore_failed")
            ToolboxDiagnostics.eventChain("boot-start", "restore_completed", "开机恢复过程失败", error)
            finish(startId)
            return
        }
        if (waitForAutoScale) {
            startAutoScaleWait(signal, startId)
        } else {
            finish(startId)
        }
    }

    private fun startAutoScaleWait(signal: String, startId: Int) {
        cancelAutoScaleWait()
        autoScaleWaitStarted = SystemClock.elapsedRealtime()
        autoScaleWaitSignature = ""
        autoScaleReapplyAttempts = 0
        val runnable = object : Runnable {
            override fun run() {
                if (!ToolboxPreferences.shouldStartThisBoot(this@BootRestoreService)) {
                    ToolboxPreferences.recordLiveStatus(this@BootRestoreService, "开机自动缩放等待已停止。")
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "autoscale_wait_cancelled",
                        DiagnosticResult.SUCCESS,
                        "用户关闭开机自启或停止本次等待"
                    )
                    finish(startId)
                    return
                }
                if (!ToolboxPreferences.autoScaleBootDesired(this@BootRestoreService)) {
                    ToolboxPreferences.recordLiveStatus(this@BootRestoreService, "自动缩放开机恢复已关闭。")
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "autoscale_wait_cancelled",
                        DiagnosticResult.SUCCESS,
                        "用户已关闭自动缩放或开机恢复"
                    )
                    finish(startId)
                    return
                }
                val state = AutoScaleController.state(this@BootRestoreService)
                val elapsed = SystemClock.elapsedRealtime() - autoScaleWaitStarted
                val signature = "连接=${state.capabilityAvailable} 启用=${state.enabled} " +
                    "确认=${state.acknowledged} 状态=${state.status} 错误=${state.error}"
                if (signature != autoScaleWaitSignature) {
                    autoScaleWaitSignature = signature
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "autoscale_wait_state",
                        DiagnosticResult.START,
                        "已等待=${elapsed}ms；$signature"
                    )
                }
                if (state.capabilityAvailable && state.enabled && state.acknowledged) {
                    ToolboxPreferences.recordLiveStatus(this@BootRestoreService, "开机恢复完成：自动缩放已连接并启用。")
                    ToolboxPreferences.recordBootStage(this@BootRestoreService, "restore_completed")
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "autoscale_ready",
                        DiagnosticResult.SUCCESS,
                        "耗时=${elapsed}ms；信号=$signal；状态=${state.status}"
                    )
                    finish(startId)
                    return
                }
                if (state.capabilityAvailable && !state.enabled && autoScaleReapplyAttempts < 3) {
                    val rules = ToolboxPreferences.readAutoScaleRules(
                        ToolboxPreferences.autoScale(this@BootRestoreService)
                    )
                    if (rules.isNotEmpty() && ToolboxPreferences.writeAutoScaleRules(this@BootRestoreService, rules, true)) {
                        autoScaleReapplyAttempts++
                        ToolboxDiagnostics.event(
                            "boot-start",
                            "autoscale_reapply",
                            DiagnosticResult.START,
                            "服务已连接但启用状态被清除，重新写入启用意图 attempt=$autoScaleReapplyAttempts"
                        )
                        AutoScaleController.bootRetry(this@BootRestoreService)
                        handler.postDelayed(this, AUTOSCALE_RETRY_MS)
                        return
                    }
                }
                if (elapsed >= AUTOSCALE_WAIT_LIMIT_MS) {
                    ToolboxPreferences.recordLiveStatus(
                        this@BootRestoreService,
                        "开机自动缩放等待 Shizuku 超时；启动 Shizuku 后打开工具箱会自动重新应用。"
                    )
                    ToolboxPreferences.recordBootStage(this@BootRestoreService, "restore_wait_timeout")
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "autoscale_wait_timeout",
                        DiagnosticResult.FAILURE,
                        "已等待=${elapsed}ms；状态=${state.status}；错误=${state.error.ifBlank { "无" }}"
                    )
                    finish(startId)
                    return
                }
                AutoScaleController.bootRetry(this@BootRestoreService)
                updateWaitNotification(elapsed, state.status)
                handler.postDelayed(this, AUTOSCALE_RETRY_MS)
            }
        }
        autoScaleWaitRunnable = runnable
        handler.post(runnable)
    }

    private fun updateWaitNotification(elapsedMs: Long, status: String) {
        val text = "正在等待 Shizuku 并自动启用自动缩放（已等待 ${elapsedMs / 1000} 秒）" +
            if (status.isBlank()) "" else "：${status.take(80)}"
        val notification = ServiceNotifications.build(
            context = this,
            channel = ServiceNotifications.BOOT_CHANNEL,
            title = "正在恢复工具箱设置",
            text = text,
            stopAction = ACTION_STOP,
            target = BootRestoreService::class.java,
            notificationId = NOTIFICATION_ID,
            stopLabel = "停止本次等待",
            extraAction = buildShizukuAction()
        )
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildShizukuAction(): Pair<String, PendingIntent>? = runCatching {
        val shizukuIntent = packageManager?.getLaunchIntentForPackage(ToolboxPreferences.SHIZUKU_PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?: return@runCatching null
        val pending = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID + 2,
            shizukuIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        "打开 Shizuku" to pending
    }.getOrNull()

    private fun cancelAutoScaleWait() {
        autoScaleWaitRunnable?.let(handler::removeCallbacks)
        autoScaleWaitRunnable = null
    }

    override fun onDestroy() {
        isRunning = false
        restoreRunnable?.let(handler::removeCallbacks)
        cancelAutoScaleWait()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (ToolboxPreferences.isUserUnlocked(this)) {
            ToolboxDiagnostics.event("boot-start", "service_stopped", DiagnosticResult.SUCCESS, "开机恢复服务结束")
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun finish(startId: Int) {
        isRunning = false
        restoreRunnable?.let(handler::removeCallbacks)
        restoreRunnable = null
        cancelAutoScaleWait()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }
}
