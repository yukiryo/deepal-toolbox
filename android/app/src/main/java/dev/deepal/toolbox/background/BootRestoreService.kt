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
import dev.deepal.toolbox.autoscale.AutoScaleFreeze
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.hud.HudLyricsBridge
import dev.deepal.toolbox.island.SceneIslandService
import dev.deepal.toolbox.island.SceneIslandSettings
import dev.deepal.toolbox.landscape.BootReconcileOutcome
import dev.deepal.toolbox.landscape.LandscapeCompatController
import dev.deepal.toolbox.mediacard.MediaCardService
import dev.deepal.toolbox.mediacard.MediaCardSettings
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBootPolicy
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeBusyException
import dev.deepal.toolbox.shizuku.ShizukuGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class BootRestoreService : Service() {
    companion object {
        const val ACTION_START = "dev.deepal.toolbox.boot.START"
        const val ACTION_STOP = "dev.deepal.toolbox.boot.STOP"
        private const val NOTIFICATION_ID = 4301
        private const val RESTORE_DELAY_MS = 1_500L
        private const val UNLOCK_POLL_MS = 1_500L
        private const val BACKEND_RETRY_MS = PrivilegeBootPolicy.RETRY_MS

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
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var restoreRunnable: Runnable? = null
    private var backendWaitRunnable: Runnable? = null
    private var landscapeReconcileJob: Job? = null
    private var backendWaitStarted = 0L
    private var autoScaleWaitSignature = ""
    private var autoScaleReapplyAttempts = 0
    private var autoScaleDone = false
    private var autoScaleFrozenLogged = false
    private var landscapeDone = false
    private var landscapeInFlight = false
    private var landscapeLastMessage = ""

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
                text = if (unlocked) "按上次开启状态恢复后台、横屏、自动缩放与媒体增强" else "等待设备解锁后恢复已开启的功能",
                stopAction = ACTION_STOP,
                target = BootRestoreService::class.java,
                notificationId = NOTIFICATION_ID,
                stopLabel = "停止本次等待",
                extraAction = if (PrivilegeRuntime.selected(this) == PrivilegeBackend.SHIZUKU) {
                ShizukuGateway.launchIntent(this)?.let { intent ->
                    "打开 Shizuku" to PendingIntent.getActivity(this, NOTIFICATION_ID + 2, intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                }
            } else null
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
        if (!PrivilegeRuntime.initialize(this)) { finish(startId); return }
        cancelBackendWait()
        val results = mutableListOf<String>()
        var needAutoScaleWait = false
        var needLandscapeWait = false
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
            val landscapeNeedsWork = (snapshot.landscapeEnabled && snapshot.landscapeApps.isNotEmpty()) ||
                snapshot.landscapePendingResetCount > 0
            if (snapshot.landscapeEnabled && snapshot.landscapeApps.isEmpty() && snapshot.landscapePendingResetCount == 0) {
                results += "强制横屏=无已选应用，跳过"
                ToolboxDiagnostics.event(
                    "boot-start",
                    "landscape_restore_skipped",
                    DiagnosticResult.FAILURE,
                    "按应用横屏无已选应用且无待还原台账，跳过开机校对"
                )
            } else if (landscapeNeedsWork) {
                needLandscapeWait = true
                results += if (snapshot.landscapePendingResetCount > 0 && !snapshot.landscapeEnabled) {
                    "强制横屏=待精准还原，等待所选执行方式"
                } else {
                    "强制横屏=等待所选执行方式 校对"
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
                        results += "自动缩放=已写入启用意图，等待所选执行方式"
                        needAutoScaleWait = true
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
            val island = SceneIslandSettings.state(this)
            if (island.enabled) {
                val hasAccess = SceneIslandSettings.hasNotificationAccess(this)
                val hasNotify = SceneIslandSettings.hasPostNotificationsPermission(this)
                if (!hasAccess || !hasNotify) {
                    results += "桌面灵动岛=等待媒体读取或通知权限"
                    ToolboxDiagnostics.event(
                        "island",
                        "boot_restore",
                        DiagnosticResult.FAILURE,
                        "开机恢复跳过：媒体读取权限=$hasAccess；通知权限=$hasNotify"
                    )
                } else {
                    val started = SceneIslandService.start(this)
                    results += if (started) "桌面灵动岛=已请求" else "桌面灵动岛=请求失败"
                    ToolboxDiagnostics.event(
                        "island",
                        "boot_restore",
                        if (started) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                        "开机恢复桌面灵动岛；模式=${island.displayMode.id}；已请求=$started"
                    )
                }
            }
            val waitingBackend = needAutoScaleWait || needLandscapeWait
            val summary = results.joinToString("；").ifEmpty { "无已开启功能" }
            ToolboxPreferences.recordLiveStatus(
                this,
                if (waitingBackend) "开机恢复进行中：$summary" else "开机恢复完成：$summary"
            )
            ToolboxPreferences.boot(this).edit().putString("lastReport", summary).apply()
            ToolboxPreferences.recordBootStage(this, if (waitingBackend) "backend_waiting" else "restore_completed")
            ToolboxDiagnostics.event(
                "boot-start",
                if (waitingBackend) "restore_waiting_backend" else "restore_completed",
                DiagnosticResult.SUCCESS,
                "信号=$signal；未启动界面；$summary"
            )
        } catch (error: Throwable) {
            ToolboxPreferences.recordBootStage(this, "restore_failed")
            ToolboxDiagnostics.eventChain("boot-start", "restore_completed", "开机恢复过程失败", error)
            finish(startId)
            return
        }
        if (needAutoScaleWait || needLandscapeWait) {
            startBackendWait(signal, startId, needAutoScaleWait, needLandscapeWait)
        } else {
            finish(startId)
        }
    }

    private fun startBackendWait(
        signal: String,
        startId: Int,
        needAutoScale: Boolean,
        needLandscape: Boolean
    ) {
        cancelBackendWait()
        backendWaitStarted = SystemClock.elapsedRealtime()
        autoScaleWaitSignature = ""
        autoScaleReapplyAttempts = 0
        autoScaleDone = !needAutoScale
        landscapeDone = !needLandscape
        landscapeInFlight = false
        landscapeLastMessage = ""
        val runnable = object : Runnable {
            override fun run() {
                if (!ToolboxPreferences.shouldStartThisBoot(this@BootRestoreService)) {
                    ToolboxPreferences.recordLiveStatus(this@BootRestoreService, "开机所选执行方式 等待已停止。")
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "backend_wait_cancelled",
                        DiagnosticResult.SUCCESS,
                        "用户关闭开机自启或停止本次等待"
                    )
                    finish(startId)
                    return
                }
                val elapsed = SystemClock.elapsedRealtime() - backendWaitStarted
                var autoStatusText = ""

                if (!autoScaleDone) {
                    if (AutoScaleFreeze.frozen(this@BootRestoreService)) {
                        dev.deepal.toolbox.autoscale.AutoScaleBridge.retryRecovery(this@BootRestoreService)
                        // 切换/恢复屏障期间不重拉旧后端，也不计为完成；门禁释放后按新后端继续。
                        autoStatusText = "执行方式切换或恢复中，自动缩放暂停"
                        if (!autoScaleFrozenLogged) {
                            autoScaleFrozenLogged = true
                            ToolboxDiagnostics.event(
                                "boot-start",
                                "autoscale_frozen",
                                DiagnosticResult.START,
                                "切换或恢复屏障期间暂停自动缩放重试"
                            )
                        }
                    } else if (!ToolboxPreferences.autoScaleBootDesired(this@BootRestoreService)) {
                        autoScaleDone = true
                    } else {
                        autoScaleFrozenLogged = false
                        val state = AutoScaleController.state(this@BootRestoreService)
                        autoStatusText = state.status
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
                            autoScaleDone = true
                            ToolboxDiagnostics.event(
                                "boot-start",
                                "autoscale_ready",
                                DiagnosticResult.SUCCESS,
                                "耗时=${elapsed}ms；信号=$signal；状态=${state.status}"
                            )
                        } else if (state.capabilityAvailable && !state.enabled && autoScaleReapplyAttempts < 3) {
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
                            }
                        } else {
                            AutoScaleController.bootRetry(this@BootRestoreService)
                        }
                    }
                }

                if (!landscapeDone && !landscapeInFlight && PrivilegeOperationGate.process.state == PrivilegeOperationState.IDLE) {
                    landscapeInFlight = true
                    landscapeReconcileJob = serviceScope.launch {
                        val session = PrivilegeOperationGate.process.session
                        val res = runCatching { LandscapeCompatController.bootReconcile(this@BootRestoreService) }
                            .getOrElse { err ->
                                if (err is kotlinx.coroutines.CancellationException) throw err
                                ToolboxDiagnostics.eventChain("boot-start", "landscape_reconcile", "开机横屏校对异常", err)
                                dev.deepal.toolbox.landscape.BootReconcileResult(
                                    if (err is PrivilegeBusyException) BootReconcileOutcome.WAITING_BACKEND else BootReconcileOutcome.FAILED,
                                    if (err is PrivilegeBusyException) "系统操作进行中，稍后重试" else "校对异常")
                            }
                        landscapeInFlight = false
                        if (!PrivilegeOperationGate.process.isCurrent(session)) return@launch
                        landscapeLastMessage = res.message
                        when (res.outcome) {
                            BootReconcileOutcome.COMPLETED,
                            BootReconcileOutcome.NOT_NEEDED,
                            BootReconcileOutcome.UNSUPPORTED,
                            BootReconcileOutcome.FAILED -> {
                                landscapeDone = true
                                ToolboxDiagnostics.event(
                                    "boot-start",
                                    "landscape_boot_done",
                                    if (res.outcome == BootReconcileOutcome.FAILED) DiagnosticResult.FAILURE else DiagnosticResult.SUCCESS,
                                    "outcome=${res.outcome.name}；${res.message}"
                                )
                            }
                            BootReconcileOutcome.WAITING_BACKEND -> Unit
                        }
                    }
                }

                if (autoScaleDone && landscapeDone) {
                    val doneMsg = buildList {
                        if (needAutoScale) add("自动缩放已连接并启用")
                        if (needLandscape && landscapeLastMessage.isNotBlank()) add(landscapeLastMessage)
                    }.joinToString("；").ifBlank { "开机特权功能已恢复" }
                    ToolboxPreferences.recordLiveStatus(this@BootRestoreService, "开机恢复完成：$doneMsg。")
                    ToolboxPreferences.recordBootStage(this@BootRestoreService, "restore_completed")
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "backend_restore_ready",
                        DiagnosticResult.SUCCESS,
                        "耗时=${elapsed}ms；信号=$signal；$doneMsg"
                    )
                    finish(startId)
                    return
                }

                if (elapsed >= PrivilegeBootPolicy.waitLimitMs(PrivilegeRuntime.selected(this@BootRestoreService))) {
                    val timeoutText = "开机等待所选执行方式 超时；请确认车机调试开关或本机无线调试可用后打开工具箱完成同步/还原。"
                    ToolboxPreferences.recordLiveStatus(this@BootRestoreService, timeoutText)
                    ToolboxPreferences.recordBootStage(this@BootRestoreService, "restore_wait_timeout")
                    ToolboxDiagnostics.event(
                        "boot-start",
                        "backend_wait_timeout",
                        DiagnosticResult.FAILURE,
                        "已等待=${elapsed}ms；autoDone=$autoScaleDone；landscapeDone=$landscapeDone；status=$autoStatusText"
                    )
                    finish(startId)
                    return
                }

                val hint = autoStatusText.ifBlank { landscapeLastMessage }
                updateWaitNotification(elapsed, hint, needAutoScale && !autoScaleDone, needLandscape && !landscapeDone)
                handler.postDelayed(this, BACKEND_RETRY_MS)
            }
        }
        backendWaitRunnable = runnable
        handler.post(runnable)
    }

    private fun updateWaitNotification(
        elapsedMs: Long,
        status: String,
        waitingAutoScale: Boolean,
        waitingLandscape: Boolean
    ) {
        val targetText = when {
            waitingAutoScale && waitingLandscape -> "自动缩放与强制横屏"
            waitingLandscape -> "强制横屏"
            else -> "自动缩放"
        }
        val text = "正在等待所选执行方式 并恢复$targetText（已等待 ${elapsedMs / 1000} 秒）" +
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
            extraAction = if (PrivilegeRuntime.selected(this) == PrivilegeBackend.SHIZUKU) {
                ShizukuGateway.launchIntent(this)?.let { intent ->
                    "打开 Shizuku" to PendingIntent.getActivity(this, NOTIFICATION_ID + 2, intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                }
            } else null
        )
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun cancelBackendWait() {
        backendWaitRunnable?.let(handler::removeCallbacks)
        backendWaitRunnable = null
        landscapeReconcileJob?.cancel()
        landscapeReconcileJob = null
        landscapeInFlight = false
    }

    override fun onDestroy() {
        isRunning = false
        restoreRunnable?.let(handler::removeCallbacks)
        cancelBackendWait()
        serviceScope.cancel()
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
        cancelBackendWait()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }
}
