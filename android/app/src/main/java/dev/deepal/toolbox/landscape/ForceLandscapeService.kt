package dev.deepal.toolbox.landscape

import android.app.KeyguardManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import dev.deepal.toolbox.background.ServiceNotifications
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object LandscapePolicy {
    fun shouldApplyOverlay(
        scope: Int,
        overlayGranted: Boolean,
        usageGranted: Boolean,
        screenUsable: Boolean,
        targetPackage: String?,
        foregroundPackage: String?
    ): Boolean {
        if (!overlayGranted || !screenUsable) return false
        if (scope == 0) return true
        if (!usageGranted || targetPackage.isNullOrBlank()) return false
        return foregroundPackage == targetPackage
    }
}

class ForceLandscapeService : Service() {
    companion object {
        const val ACTION_START = "dev.deepal.toolbox.landscape.START"
        const val ACTION_STOP = "dev.deepal.toolbox.landscape.STOP"
        const val EXTRA_SCOPE = "scope"
        const val EXTRA_PACKAGE = "package"
        const val EXTRA_LABEL = "label"
        private const val NOTIFICATION_ID = 4101
        private const val TICK_MS = 750L

        @Volatile
        var running: Boolean = false
            private set

        fun start(
            context: Context,
            scope: Int = 0,
            packageName: String? = null,
            label: String? = null,
            persist: Boolean = true
        ): Boolean {
            if (!Settings.canDrawOverlays(context)) {
                ToolboxDiagnostics.event(
                    "landscape",
                    "start_requested",
                    DiagnosticResult.FAILURE,
                    "缺少悬浮窗权限"
                )
                return false
            }
            if (scope == 1 && !usageGranted(context)) {
                ToolboxDiagnostics.event(
                    "landscape",
                    "start_requested",
                    DiagnosticResult.FAILURE,
                    "分应用横屏缺少使用情况访问权限"
                )
                return false
            }
            if (scope == 1 && packageName.isNullOrBlank()) {
                ToolboxDiagnostics.event(
                    "landscape",
                    "start_requested",
                    DiagnosticResult.FAILURE,
                    "未选择目标应用"
                )
                return false
            }
            return runCatching {
                if (persist) ToolboxPreferences.setLandscapeEnabled(context, true)
                val intent = Intent(context, ForceLandscapeService::class.java).setAction(ACTION_START)
                    .putExtra(EXTRA_SCOPE, scope)
                    .putExtra(EXTRA_PACKAGE, packageName)
                    .putExtra(EXTRA_LABEL, label)
                context.startForegroundService(intent)
                ToolboxDiagnostics.event(
                    "landscape",
                    "start_requested",
                    DiagnosticResult.START,
                    "范围=${if (scope == 1) "指定应用" else "全局"}；目标应用计数=${if (packageName.isNullOrBlank()) 0 else 1}"
                )
                true
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain("landscape", "start_requested", "无法启动横屏服务", error)
            }.getOrDefault(false)
        }

        fun stop(context: Context): Boolean = runCatching {
            ToolboxPreferences.setLandscapeEnabled(context, false)
            context.stopService(Intent(context, ForceLandscapeService::class.java))
            ToolboxDiagnostics.event("landscape", "stop_requested", DiagnosticResult.START, "用户停止横屏监测")
            true
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("landscape", "stop_requested", "停止横屏服务失败", error)
        }.getOrDefault(false)

        fun usageGranted(context: Context): Boolean = runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                appOps.unsafeCheckOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    context.packageName
                )
            }
            mode == android.app.AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)

        fun launchableApps(context: Context): List<Pair<String, String>> = runCatching {
            val manager = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            manager.queryIntentActivities(intent, 0)
                .mapNotNull { resolve ->
                    val activity = resolve.activityInfo ?: return@mapNotNull null
                    val packageName = activity.packageName
                    if (packageName == context.packageName) return@mapNotNull null
                    val label = runCatching { resolve.loadLabel(manager).toString() }.getOrDefault(packageName)
                    packageName to label
                }
                .distinctBy { it.first }
                .sortedBy { it.second }
        }.getOrDefault(emptyList())
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var overlay: View? = null
    private var scope = 0
    private var targetPackage: String? = null
    private var targetLabel: String? = null
    private var lastApplied = false
    private var lastFailure = ""
    private var lastKnownForeground: String? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ToolboxPreferences.setLandscapeEnabled(this, false)
            ToolboxDiagnostics.event("landscape", "foreground_stopped", DiagnosticResult.SUCCESS, "收到停止动作")
            finish(startId)
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) {
            finish(startId)
            return START_NOT_STICKY
        }
        return try {
            scope = intent.getIntExtra(EXTRA_SCOPE, 0)
            targetPackage = intent.getStringExtra(EXTRA_PACKAGE)
            targetLabel = intent.getStringExtra(EXTRA_LABEL)
            ServiceNotifications.ensureChannel(
                this,
                ServiceNotifications.LANDSCAPE_CHANNEL,
                "横屏锁定",
                "横屏监测状态和停止入口"
            )
            val notification = ServiceNotifications.build(
                context = this,
                channel = ServiceNotifications.LANDSCAPE_CHANNEL,
                title = if (scope == 1) "分应用横屏监测中" else "全局横屏已开启",
                text = if (scope == 1) "进入选定应用时自动横屏，离开后恢复" else "点击停止并恢复交还方向控制",
                stopAction = ACTION_STOP,
                target = ForceLandscapeService::class.java,
                notificationId = NOTIFICATION_ID
            )
            ServiceNotifications.startForegroundSpecialUse(this, NOTIFICATION_ID, notification)
            running = true
            lastKnownForeground = null
            ToolboxDiagnostics.event(
                "landscape",
                "foreground_started",
                DiagnosticResult.SUCCESS,
                "范围=${if (scope == 1) "指定应用" else "全局"}；权限=已确认"
            )
            monitorJob?.cancel()
            monitorJob = serviceScope.launch { monitorLoop(startId) }
            START_NOT_STICKY
        } catch (error: Throwable) {
            running = false
            ToolboxDiagnostics.eventChain("landscape", "foreground_started", "横屏前台服务启动失败", error)
            finish(startId)
            START_NOT_STICKY
        }
    }

    private suspend fun monitorLoop(startId: Int) {
        while (serviceScope.isActive && running) {
            try {
                val overlayGranted = Settings.canDrawOverlays(this)
                val usage = usageGranted(this)
                val usable = overlayGranted && (scope == 0 || usage)
                val screenUsable = isScreenUsable()
                val foreground = if (scope == 1 && usable && screenUsable) {
                    withContext(Dispatchers.IO) { foregroundPackage() }
                } else null
                val shouldApply = LandscapePolicy.shouldApplyOverlay(
                    scope = scope,
                    overlayGranted = overlayGranted,
                    usageGranted = usage,
                    screenUsable = screenUsable,
                    targetPackage = targetPackage,
                    foregroundPackage = foreground
                )
                if (shouldApply && !lastApplied) attachOverlay()
                if (!shouldApply && lastApplied) detachOverlay()
                val failure = when {
                    !overlayGranted -> "悬浮窗权限已关闭"
                    scope == 1 && !usage -> "使用情况访问已关闭"
                    scope == 1 && targetPackage.isNullOrBlank() -> "未选择目标应用"
                    scope == 1 && screenUsable && foreground == null -> "暂时无法识别前台应用"
                    else -> ""
                }
                if (failure != lastFailure && failure.isNotBlank()) {
                    ToolboxDiagnostics.event("landscape", "permission_state", DiagnosticResult.FAILURE, failure)
                }
                lastFailure = failure
                if (!usable) {
                    finish(startId)
                    return
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                ToolboxDiagnostics.eventChain("landscape", "monitor_tick", "横屏轮询异常", error)
                runCatching { detachOverlay() }
            }
            delay(TICK_MS)
        }
    }

    private fun isScreenUsable(): Boolean = runCatching {
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val interactive = power?.isInteractive ?: true
        val locked = keyguard?.isKeyguardLocked ?: false
        interactive && !locked
    }.getOrDefault(true)

    private fun attachOverlay() {
        if (overlay != null) return
        val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val view = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            contentDescription = null
        }
        val params = WindowManager.LayoutParams(
            0,
            0,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            screenOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            title = "Deepal landscape direction"
        }
        manager.addView(view, params)
        overlay = view
        lastApplied = true
        ToolboxDiagnostics.event("landscape", "overlay_attached", DiagnosticResult.SUCCESS, "方向覆盖窗口已加入")
    }

    private fun detachOverlay() {
        val current = overlay ?: return
        runCatching {
            val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            manager.removeViewImmediate(current)
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("landscape", "overlay_detached", "移除方向覆盖窗口失败", error)
        }
        overlay = null
        lastApplied = false
        ToolboxDiagnostics.event("landscape", "overlay_detached", DiagnosticResult.SUCCESS, "方向覆盖窗口已移除")
    }

    private fun foregroundPackage(): String? = runCatching {
        val manager = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val end = System.currentTimeMillis()
        val eventBegin = end - 60_000L
        val events = manager.queryEvents(eventBegin, end)
        val event = UsageEvents.Event()
        var latestResumed: String? = null
        var latestTimestamp = -1L
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            @Suppress("DEPRECATION")
            val isForeground = event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            if (isForeground && event.timeStamp >= latestTimestamp && !event.packageName.isNullOrBlank()) {
                latestTimestamp = event.timeStamp
                latestResumed = event.packageName
            }
        }
        val detected = latestResumed ?: manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, end - 30_000L, end)
            ?.filter { it.lastTimeUsed > 0L }
            ?.maxByOrNull { it.lastTimeUsed }
            ?.packageName
        if (!detected.isNullOrBlank()) {
            lastKnownForeground = detected
        }
        lastKnownForeground
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain("landscape", "foreground_query", "读取前台应用失败", error)
    }.getOrElse { lastKnownForeground }

    override fun onDestroy() {
        monitorJob?.cancel()
        serviceScope.cancel()
        detachOverlay()
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        ToolboxDiagnostics.event("landscape", "foreground_stopped", DiagnosticResult.SUCCESS, "横屏服务结束")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun finish(startId: Int) {
        monitorJob?.cancel()
        detachOverlay()
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }
}
