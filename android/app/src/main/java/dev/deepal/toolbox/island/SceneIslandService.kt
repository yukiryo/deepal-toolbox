package dev.deepal.toolbox.island

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import dev.deepal.toolbox.ambient.AmbientRhythmPolicy
import dev.deepal.toolbox.background.ServiceNotifications
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudLyricEngine
import dev.deepal.toolbox.hud.HudLyricsSettings
import dev.deepal.toolbox.hud.HudTrack
import dev.deepal.toolbox.hud.LrcLyrics
import dev.deepal.toolbox.hud.LyricProvider
import dev.deepal.toolbox.mediacard.MediaCardSettings

class SceneIslandService : Service() {
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var tickRunnable: Runnable? = null

    @Volatile
    private var started = false

    private var notificationManager: NotificationManager? = null
    private var sessionManager: MediaSessionManager? = null
    private var sessionsListenerRegistered = false
    private var sessionsListenerFailed = false
    private var observedController: MediaController? = null

    private var lyricProvider: LyricProvider? = null
    private var currentTrack: HudTrack? = null
    private var currentTrackKey: String = ""
    private var requestedLyricsKey: String = ""
    private var currentLyrics: LrcLyrics? = null
    private var currentLyricState: String = "waiting"
    private var lastLyricAttemptAt: Long = 0L

    private var lastPostedContent: IslandNotificationContent? = null
    private var currentTargetPackage: String = ""
    private var sessionWhenMs: Long = 0L

    private var lastLoggedSignature: String = ""
    private var lastRuntimeWriteMs: Long = 0L
    private var lastReportedAccessLost = false

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { _ ->
        postImmediateEvaluate()
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            postImmediateEvaluate()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            postImmediateEvaluate()
        }

        override fun onSessionDestroyed() {
            postImmediateEvaluate()
        }
    }

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ToolboxDiagnostics.initialize(applicationContext)
        val action = intent?.action

        if (action == ACTION_OPEN_TARGET) {
            val targetPkg = intent.getStringExtra(EXTRA_TARGET_PACKAGE).orEmpty()
                .ifBlank { currentTargetPackage }
                .ifBlank { SceneIslandSettings.state(applicationContext).lastPackage }
            SceneIslandLauncher.launchTargetApp(applicationContext, targetPkg)
            if (started) {
                return START_STICKY
            }
            if (!SceneIslandSettings.enabled(applicationContext)) {
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }

        if (action == ACTION_STOP || !SceneIslandSettings.enabled(applicationContext)) {
            ToolboxDiagnostics.event(
                MODULE,
                "service",
                DiagnosticResult.SUCCESS,
                "收到停止指令，收起灵动岛并结束服务"
            )
            cancelSceneWindow()
            SceneIslandSettings.markStopped(applicationContext)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        val notificationReady = ensureForegroundNotification()
        if (!notificationReady) {
            cancelSceneWindow()
            SceneIslandSettings.writeError(applicationContext, "无法启动桌面灵动岛前台服务，请检查通知权限。")
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        if (!isRunning) {
            ToolboxDiagnostics.event(MODULE, "service", DiagnosticResult.SUCCESS, "桌面灵动岛服务启动")
        }
        isRunning = true

        when (action) {
            ACTION_REFRESH_CONFIG -> {
                if (started && workerHandler != null) {
                    workerHandler?.post { onConfigReloadedOnWorker() }
                } else {
                    ensureWorkerStarted()
                }
            }

            else -> {
                ensureWorkerStarted()
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        shutdownWorker()
        cancelSceneWindow()
        runCatching { lyricProvider?.close() }
        lyricProvider = null
        val enabled = SceneIslandSettings.enabled(applicationContext)
        val currentState = SceneIslandSettings.state(applicationContext)
        if (!enabled) {
            SceneIslandSettings.markStopped(applicationContext)
        } else if (currentState.lastOutcome != SceneIslandSettings.OUTCOME_NO_ACCESS &&
            currentState.lastOutcome != SceneIslandSettings.OUTCOME_NO_NOTIFY &&
            currentState.lastOutcome != SceneIslandSettings.OUTCOME_ERROR
        ) {
            SceneIslandSettings.markStopped(applicationContext, SceneIslandSettings.OUTCOME_STOPPED)
        }
        ToolboxDiagnostics.event(MODULE, "service", DiagnosticResult.SUCCESS, "桌面灵动岛服务结束")
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureForegroundNotification(): Boolean = runCatching {
        ServiceNotifications.ensureChannel(
            this,
            ServiceNotifications.ISLAND_CHANNEL,
            "桌面灵动岛",
            "保持车机桌面灵动岛状态实时更新"
        )
        val notification = ServiceNotifications.build(
            context = this,
            channel = ServiceNotifications.ISLAND_CHANNEL,
            title = "桌面灵动岛",
            text = "正在监听第三方音乐播放状态",
            stopAction = ACTION_STOP,
            target = SceneIslandService::class.java,
            notificationId = NOTIFICATION_ID,
            stopLabel = "停止"
        )
        ServiceNotifications.startForegroundSpecialUse(this, NOTIFICATION_ID, notification)
        true
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "foreground", "桌面灵动岛前台通知启动失败", error)
    }.getOrDefault(false)

    private fun ensureWorkerStarted() {
        if (started && workerHandler != null) {
            postImmediateEvaluate()
            return
        }
        val thread = HandlerThread("deepal-scene-island").also { it.start() }
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler
        started = true
        handler.post {
            ensureSceneWindowChannel()
            ensureSessionsListener()
            evaluateOnWorker(forceRuntimeWrite = true)
            scheduleNextTick()
        }
    }

    private fun onConfigReloadedOnWorker() {
        val mode = SceneIslandSettings.displayMode(applicationContext)
        ToolboxDiagnostics.event(
            MODULE,
            "config_applied",
            DiagnosticResult.SUCCESS,
            "运行中切换显示模式=${mode.id}(${mode.label})"
        )
        if (mode != SceneIslandDisplayMode.LYRICS) {
            lyricProvider?.cancelActive()
            requestedLyricsKey = ""
            currentLyrics = null
            currentLyricState = "waiting"
        }
        evaluateOnWorker(forceRuntimeWrite = true)
    }

    private fun postImmediateEvaluate() {
        val handler = workerHandler ?: return
        handler.post {
            if (started) evaluateOnWorker(forceRuntimeWrite = false)
        }
    }

    private fun scheduleNextTick() {
        val handler = workerHandler ?: return
        tickRunnable?.let(handler::removeCallbacks)
        val task = Runnable {
            if (!started) return@Runnable
            evaluateOnWorker(forceRuntimeWrite = false)
            scheduleNextTick()
        }
        tickRunnable = task
        handler.postDelayed(task, TICK_INTERVAL_MS)
    }

    private fun evaluateOnWorker(forceRuntimeWrite: Boolean) {
        if (!started || !SceneIslandSettings.enabled(applicationContext)) {
            cancelSceneWindow()
            stopSelf()
            return
        }

        val nowMs = SystemClock.elapsedRealtime()
        if (!SceneIslandSettings.hasNotificationAccess(applicationContext)) {
            cancelSceneWindow()
            clearTrackLyricsState()
            unregisterSessionListeners()
            if (!lastReportedAccessLost) {
                lastReportedAccessLost = true
                ToolboxDiagnostics.event(
                    MODULE,
                    "permission",
                    DiagnosticResult.FAILURE,
                    "缺少媒体读取权限（通知使用权），灵动岛已收起等待授权"
                )
            }
            writeRuntimeState(
                nowMs = nowMs,
                outcome = SceneIslandSettings.OUTCOME_NO_ACCESS,
                packageName = "",
                appLabel = "",
                title = "",
                displayText = "",
                iconKey = "",
                yieldReason = "",
                error = "需要允许工具箱读取正在播放的音乐（通知使用权）。",
                force = forceRuntimeWrite
            )
            return
        }
        lastReportedAccessLost = false

        if (!SceneIslandSettings.hasPostNotificationsPermission(applicationContext)) {
            cancelSceneWindow()
            clearTrackLyricsState()
            writeRuntimeState(
                nowMs = nowMs,
                outcome = SceneIslandSettings.OUTCOME_NO_NOTIFY,
                packageName = "",
                appLabel = "",
                title = "",
                displayText = "",
                iconKey = "",
                yieldReason = "",
                error = "缺少通知发送权限，请授予通知权限后重试。",
                force = forceRuntimeWrite
            )
            return
        }

        val manager = sessionManager ?: (
            applicationContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            )?.also { sessionManager = it }
        if (manager == null) {
            cancelSceneWindow()
            writeRuntimeState(
                nowMs = nowMs,
                outcome = SceneIslandSettings.OUTCOME_ERROR,
                packageName = "",
                appLabel = "",
                title = "",
                displayText = "",
                iconKey = "",
                yieldReason = "",
                error = "系统媒体会话服务不可用。",
                force = forceRuntimeWrite
            )
            return
        }

        ensureSessionsListener()
        val controllers = try {
            manager.getActiveSessions(HudLyricsSettings.listenerComponent(applicationContext))
        } catch (sec: SecurityException) {
            cancelSceneWindow()
            clearTrackLyricsState()
            unregisterSessionListeners()
            ToolboxDiagnostics.eventChain(MODULE, "sessions", "读取媒体会话被拒绝", sec)
            writeRuntimeState(
                nowMs = nowMs,
                outcome = SceneIslandSettings.OUTCOME_NO_ACCESS,
                packageName = "",
                appLabel = "",
                title = "",
                displayText = "",
                iconKey = "",
                yieldReason = "",
                error = "媒体读取权限已关闭，请重新开启。",
                force = true
            )
            return
        } catch (err: Throwable) {
            cancelSceneWindow()
            ToolboxDiagnostics.eventChain(MODULE, "sessions", "读取媒体会话异常", err)
            writeRuntimeState(
                nowMs = nowMs,
                outcome = SceneIslandSettings.OUTCOME_ERROR,
                packageName = "",
                appLabel = "",
                title = "",
                displayText = "",
                iconKey = "",
                yieldReason = "",
                error = "读取播放信息失败：${err.javaClass.simpleName}",
                force = forceRuntimeWrite
            )
            return
        }

        val snapshots = extractSnapshots(controllers)
        val audioManager = applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val inCall = audioManager?.let {
            runCatching { AmbientRhythmPolicy.isCallOrCommAudioMode(it.mode) }.getOrDefault(false)
        } ?: false
        val bridgePkg = runCatching { MediaCardSettings.state(applicationContext).installedPackage }.getOrNull()

        val decision = SceneIslandPolicy.decideSource(
            inCall = inCall,
            candidates = snapshots.map { it.candidate },
            ownPackage = applicationContext.packageName,
            installedBridgePackage = bridgePkg
        )

        when (decision) {
            is SourceDecision.Yield -> {
                observeController(null)
                clearTrackLyricsState()
                cancelSceneWindow()
                writeRuntimeState(
                    nowMs = nowMs,
                    outcome = decision.reason.outcome,
                    packageName = "",
                    appLabel = "",
                    title = "",
                    displayText = "",
                    iconKey = "",
                    yieldReason = decision.detail,
                    error = "",
                    force = forceRuntimeWrite
                )
            }

            is SourceDecision.Hide -> {
                observeController(null)
                clearTrackLyricsState()
                cancelSceneWindow()
                writeRuntimeState(
                    nowMs = nowMs,
                    outcome = if (decision.paused) {
                        SceneIslandSettings.OUTCOME_PAUSED
                    } else {
                        SceneIslandSettings.OUTCOME_IDLE
                    },
                    packageName = "",
                    appLabel = "",
                    title = "",
                    displayText = "",
                    iconKey = "",
                    yieldReason = "",
                    error = "",
                    force = forceRuntimeWrite
                )
            }

            is SourceDecision.Show -> {
                val matched = snapshots.firstOrNull {
                    it.candidate.packageName.equals(decision.candidate.packageName, ignoreCase = true)
                }
                if (matched == null) {
                    cancelSceneWindow()
                    return
                }
                handleShowCandidate(matched, nowMs, forceRuntimeWrite)
            }
        }
    }

    private fun handleShowCandidate(
        snapshot: ControllerSnapshot,
        nowMs: Long,
        forceRuntimeWrite: Boolean
    ) {
        observeController(snapshot.controller)
        val candidate = snapshot.candidate
        val mode = SceneIslandSettings.displayMode(applicationContext)
        val iconSpec = SceneIslandIcons.resolve(applicationContext, candidate.packageName)

        var lyricLine: String? = null
        if (mode == SceneIslandDisplayMode.LYRICS) {
            val track = snapshot.track
            val key = track.key()
            if (key != currentTrackKey) {
                currentTrack = track
                currentTrackKey = key
                requestedLyricsKey = ""
                currentLyrics = null
                currentLyricState = "searching"
                lastLyricAttemptAt = 0L
                ensureLyricsForTrack(track, nowMs)
            } else if (currentLyrics == null &&
                (currentLyricState == "error" || currentLyricState == "waiting") &&
                nowMs - lastLyricAttemptAt >= LYRIC_RETRY_INTERVAL_MS
            ) {
                ensureLyricsForTrack(track, nowMs)
            }

            val lyrics = currentLyrics
            if (lyrics != null) {
                val pos = clampPosition(
                    estimatePlaybackPosition(snapshot.playbackState),
                    track.durationMs
                )
                lyricLine = lyrics.window(pos).current
            }
        } else {
            val key = snapshot.track.key()
            if (key != currentTrackKey) {
                clearTrackLyricsState()
                currentTrack = snapshot.track
                currentTrackKey = key
            }
        }

        val content = SceneIslandPolicy.buildContent(
            mode = mode,
            candidate = candidate,
            currentLyric = lyricLine,
            iconKey = iconSpec.key
        )
        currentTargetPackage = content.targetPackage

        if (SceneIslandPolicy.shouldRepublish(lastPostedContent, content)) {
            if (lastPostedContent == null || lastPostedContent?.targetPackage != content.targetPackage) {
                sessionWhenMs = System.currentTimeMillis()
            }
            val posted = notifySceneWindow(content, iconSpec)
            if (posted) {
                lastPostedContent = content
            } else {
                writeRuntimeState(
                    nowMs = nowMs,
                    outcome = SceneIslandSettings.OUTCOME_ERROR,
                    packageName = candidate.packageName,
                    appLabel = candidate.appLabel,
                    title = candidate.title,
                    displayText = "",
                    iconKey = iconSpec.key,
                    yieldReason = "",
                    error = "发送灵动岛通知失败，请确认应用通知权限未被系统拦截。",
                    force = true
                )
                return
            }
        }

        val outcome = when {
            content.showingLyric -> SceneIslandSettings.OUTCOME_SHOWING_LYRIC
            mode == SceneIslandDisplayMode.LYRICS && currentLyricState == "searching" ->
                SceneIslandSettings.OUTCOME_SEARCHING
            else -> SceneIslandSettings.OUTCOME_SHOWING_TITLE
        }

        writeRuntimeState(
            nowMs = nowMs,
            outcome = outcome,
            packageName = candidate.packageName,
            appLabel = candidate.appLabel,
            title = candidate.title,
            displayText = content.title,
            iconKey = iconSpec.key,
            yieldReason = "",
            error = "",
            force = forceRuntimeWrite
        )
    }

    private fun ensureLyricsForTrack(track: HudTrack, nowMs: Long) {
        val provider = lyricProvider ?: LyricProvider(applicationContext).also { lyricProvider = it }
        val preferredSource = HudLyricsSettings.preferredSource(applicationContext)
        val cacheKey = LyricProvider.cacheKey(track, preferredSource)
        if (cacheKey == requestedLyricsKey) return

        val memoryHit = provider.peekMemory(track, preferredSource)
        if (memoryHit != null) {
            requestedLyricsKey = cacheKey
            currentLyrics = memoryHit.lyrics
            currentLyricState = memoryHit.state
            return
        }

        requestedLyricsKey = cacheKey
        lastLyricAttemptAt = nowMs
        currentLyricState = "searching"
        val expectedTrackKey = track.key()

        provider.request(track, preferredSource, false) { _, lyrics, state, _, _, _, _, _ ->
            workerHandler?.post {
                if (!started || currentTrackKey != expectedTrackKey) return@post
                currentLyrics = lyrics
                currentLyricState = state
                evaluateOnWorker(forceRuntimeWrite = false)
            }
        }
    }

    private fun clearTrackLyricsState() {
        lyricProvider?.cancelActive()
        currentTrack = null
        currentTrackKey = ""
        requestedLyricsKey = ""
        currentLyrics = null
        currentLyricState = "waiting"
        lastLyricAttemptAt = 0L
    }

    private fun ensureSceneWindowChannel() {
        val manager = notificationManager ?: return
        val existing = manager.getNotificationChannel(SCENE_WINDOW_CHANNEL)
        if (existing != null && existing.importance >= NotificationManager.IMPORTANCE_HIGH) return
        val channel = NotificationChannel(
            SCENE_WINDOW_CHANNEL,
            "桌面灵动岛悬浮显示",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "在车机顶部灵动岛区域展示当前播放的音乐歌名或实时歌词"
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    @Suppress("DEPRECATION")
    private fun notifySceneWindow(
        content: IslandNotificationContent,
        iconSpec: IslandIconSpec
    ): Boolean {
        val manager = notificationManager ?: return false
        ensureSceneWindowChannel()

        val clickIntent = Intent(this, SceneIslandService::class.java).apply {
            action = ACTION_OPEN_TARGET
            putExtra(EXTRA_TARGET_PACKAGE, content.targetPackage)
        }
        val pendingClick = PendingIntent.getService(
            this,
            CLICK_REQUEST_CODE,
            clickIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = Notification.Builder(this, SCENE_WINDOW_CHANNEL)
            // 严禁使用动态位图，车机 SystemUI 仅安全支持资源型 Icon
            .setSmallIcon(SceneIslandIcons.toNotificationIcon(this, iconSpec))
            .setPriority(Notification.PRIORITY_HIGH)
            .setContentTitle(content.title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setWhen(if (sessionWhenMs > 0L) sessionWhenMs else System.currentTimeMillis())
            .setShowWhen(false)
            .setSound(null)
            .setVibrate(null)
            .setDefaults(0)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(pendingClick)

        if (content.subText.isNotBlank()) {
            builder.setSubText(content.subText)
        }

        return try {
            manager.notify(SCENE_WINDOW_TAG, sceneNoticeId(), builder.build())
            ToolboxDiagnostics.event(
                MODULE,
                "notify",
                DiagnosticResult.SUCCESS,
                "上岛发送 pkg=${content.targetPackage} icon=${iconSpec.key} source=${if (iconSpec.isFallback) "fallback" else "app"} lyric=${content.showingLyric} len=${content.title.length}"
            )
            true
        } catch (error: Throwable) {
            if (!iconSpec.isFallback) {
                try {
                    builder.setSmallIcon(SceneIslandIcons.FALLBACK_SPEC.resId)
                    manager.notify(SCENE_WINDOW_TAG, sceneNoticeId(), builder.build())
                    ToolboxDiagnostics.event(
                        MODULE,
                        "notify",
                        DiagnosticResult.SUCCESS,
                        "跨包图标回退通用兜底 pkg=${content.targetPackage} reason=${error.javaClass.simpleName}"
                    )
                    return true
                } catch (fallbackError: Throwable) {
                    ToolboxDiagnostics.eventChain(
                        MODULE,
                        "notify",
                        "发送灵动岛通知失败 pkg=${content.targetPackage}",
                        fallbackError
                    )
                    return false
                }
            }
            ToolboxDiagnostics.eventChain(
                MODULE,
                "notify",
                "发送灵动岛通知失败 pkg=${content.targetPackage}",
                error
            )
            false
        }
    }

    private fun cancelSceneWindow() {
        val hadPosted = lastPostedContent != null
        lastPostedContent = null
        currentTargetPackage = ""
        sessionWhenMs = 0L
        runCatching {
            notificationManager?.cancel(SCENE_WINDOW_TAG, sceneNoticeId())
        }
        if (hadPosted) {
            ToolboxDiagnostics.event(MODULE, "cancel", DiagnosticResult.SUCCESS, "已收起桌面灵动岛")
        }
    }

    private fun sceneNoticeId(): Int = applicationContext.packageName.hashCode()

    private fun ensureSessionsListener() {
        if (sessionsListenerRegistered || sessionsListenerFailed) return
        val manager = sessionManager ?: (
            applicationContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            )?.also { sessionManager = it } ?: return
        try {
            manager.addOnActiveSessionsChangedListener(
                sessionsListener,
                HudLyricsSettings.listenerComponent(applicationContext),
                workerHandler
            )
            sessionsListenerRegistered = true
        } catch (_: Throwable) {
            sessionsListenerFailed = true
        }
    }

    private fun unregisterSessionListeners() {
        observeController(null)
        if (sessionsListenerRegistered) {
            runCatching { sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener) }
            sessionsListenerRegistered = false
        }
    }

    private fun observeController(next: MediaController?) {
        val prev = observedController
        if (sameController(prev, next)) return
        if (prev != null) {
            runCatching { prev.unregisterCallback(controllerCallback) }
        }
        observedController = next
        if (next != null) {
            runCatching { next.registerCallback(controllerCallback, workerHandler) }
        }
    }

    private fun extractSnapshots(controllers: List<MediaController>): List<ControllerSnapshot> {
        val pm = applicationContext.packageManager
        val list = ArrayList<ControllerSnapshot>(controllers.size)
        for (controller in controllers) {
            runCatching {
                val pkg = controller.packageName ?: return@runCatching
                val metadata = controller.metadata ?: return@runCatching
                val title = metaString(metadata, MediaMetadata.METADATA_KEY_TITLE)
                val artist = metaString(metadata, MediaMetadata.METADATA_KEY_ARTIST)
                    .ifBlank { metaString(metadata, MediaMetadata.METADATA_KEY_ALBUM_ARTIST) }
                val album = metaString(metadata, MediaMetadata.METADATA_KEY_ALBUM)
                val durationMs = runCatching {
                    metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)
                }.getOrDefault(0L)
                val label = resolveAppLabel(pm, pkg)
                val playback = controller.playbackState
                val stateCode = playback?.state ?: PlaybackState.STATE_NONE
                val isPlaying = stateCode == PlaybackState.STATE_PLAYING ||
                    stateCode == PlaybackState.STATE_BUFFERING ||
                    stateCode == PlaybackState.STATE_CONNECTING
                val isPaused = stateCode == PlaybackState.STATE_PAUSED
                val isBt = HudLyricEngine.isBluetooth(controller, pkg, label)
                val track = HudTrack(pkg, label, title, artist, album, durationMs)
                val candidate = MediaCandidate(
                    packageName = pkg,
                    appLabel = label,
                    title = track.title,
                    artist = track.artist,
                    isPlaying = isPlaying,
                    isPaused = isPaused,
                    isBluetooth = isBt
                )
                list.add(ControllerSnapshot(controller, candidate, track, playback))
            }
        }
        return list
    }

    private fun resolveAppLabel(pm: android.content.pm.PackageManager?, pkg: String): String {
        if (pm == null) return pkg
        return runCatching {
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }

    private fun writeRuntimeState(
        nowMs: Long,
        outcome: String,
        packageName: String,
        appLabel: String,
        title: String,
        displayText: String,
        iconKey: String,
        yieldReason: String,
        error: String,
        force: Boolean
    ) {
        val sig = "$outcome|$packageName|$iconKey|$yieldReason|${error.take(40)}|${displayText.length}"
        val changed = sig != lastLoggedSignature
        if (!force && !changed && nowMs - lastRuntimeWriteMs < RUNTIME_WRITE_INTERVAL_MS) {
            return
        }
        lastRuntimeWriteMs = nowMs
        if (changed) {
            lastLoggedSignature = sig
            val mode = SceneIslandSettings.displayMode(applicationContext)
            ToolboxDiagnostics.event(
                MODULE,
                "state",
                if (outcome == SceneIslandSettings.OUTCOME_ERROR) DiagnosticResult.FAILURE else DiagnosticResult.SUCCESS,
                "状态=$outcome；模式=${mode.id}；包名=${packageName.ifBlank { "-" }}；图标=${iconKey.ifBlank { "-" }}；避让=${yieldReason.ifBlank { "-" }}"
            )
        }
        SceneIslandSettings.writeRuntime(
            context = applicationContext,
            outcome = outcome,
            packageName = packageName,
            appLabel = appLabel,
            title = title,
            displayText = displayText,
            iconKey = iconKey,
            yieldReason = yieldReason,
            error = error
        )
    }

    private fun shutdownWorker() {
        started = false
        unregisterSessionListeners()
        val handler = workerHandler
        workerHandler = null
        if (handler != null) {
            tickRunnable?.let(handler::removeCallbacks)
            handler.removeCallbacksAndMessages(null)
        }
        tickRunnable = null
        workerThread?.quitSafely()
        workerThread = null
    }

    private class ControllerSnapshot(
        val controller: MediaController,
        val candidate: MediaCandidate,
        val track: HudTrack,
        val playbackState: PlaybackState?
    )

    companion object {
        const val ACTION_START = "dev.deepal.toolbox.island.START"
        const val ACTION_REFRESH_CONFIG = "dev.deepal.toolbox.island.REFRESH_CONFIG"
        const val ACTION_STOP = "dev.deepal.toolbox.island.STOP"
        const val ACTION_OPEN_TARGET = "dev.deepal.toolbox.island.OPEN_TARGET"
        const val EXTRA_TARGET_PACKAGE = "target_package"

        const val SCENE_WINDOW_TAG = "sceneWindow"
        const val SCENE_WINDOW_CHANNEL = "scene-island-window"

        private const val MODULE = SceneIslandSettings.MODULE
        private const val NOTIFICATION_ID = 79
        private const val CLICK_REQUEST_CODE = 89
        private const val TICK_INTERVAL_MS = 500L
        private const val LYRIC_RETRY_INTERVAL_MS = 12_000L
        private const val RUNTIME_WRITE_INTERVAL_MS = 1_500L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context): Boolean = sendAction(context, ACTION_START)

        fun refreshConfig(context: Context): Boolean = sendAction(context, ACTION_REFRESH_CONFIG)

        fun stop(context: Context) {
            val app = context.applicationContext
            if (isRunning) {
                runCatching {
                    app.startForegroundService(Intent(app, SceneIslandService::class.java).setAction(ACTION_STOP))
                }.onFailure {
                    runCatching { app.stopService(Intent(app, SceneIslandService::class.java)) }
                    runCatching {
                        app.getSystemService(NotificationManager::class.java)
                            ?.cancel(SCENE_WINDOW_TAG, app.packageName.hashCode())
                    }
                }
            } else {
                runCatching {
                    app.getSystemService(NotificationManager::class.java)
                        ?.cancel(SCENE_WINDOW_TAG, app.packageName.hashCode())
                }
                SceneIslandSettings.markStopped(app)
            }
        }

        private fun sendAction(context: Context, action: String): Boolean = runCatching {
            val app = context.applicationContext
            val intent = Intent(app, SceneIslandService::class.java).setAction(action)
            app.startForegroundService(intent)
            true
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "service_request", "请求桌面灵动岛服务失败 action=$action", error)
        }.getOrDefault(false)

        private fun metaString(metadata: MediaMetadata, key: String): String =
            runCatching { metadata.getText(key)?.toString().orEmpty() }.getOrDefault("")

        private fun estimatePlaybackPosition(state: PlaybackState?): Long {
            if (state == null) return 0L
            val base = state.position
            if (base < 0L) return 0L
            val speed = state.playbackSpeed
            val updated = state.lastPositionUpdateTime
            if (speed <= 0f || updated <= 0L) return base
            val elapsed = SystemClock.elapsedRealtime() - updated
            if (elapsed <= 0L) return base
            val estimated = base + elapsed * speed.toDouble()
            return if (estimated > Long.MAX_VALUE) Long.MAX_VALUE else estimated.toLong()
        }

        private fun clampPosition(position: Long, duration: Long): Long =
            if (duration <= 0L) maxOf(0L, position) else position.coerceIn(0L, duration)

        private fun sameController(first: MediaController?, second: MediaController?): Boolean {
            if (first === second) return true
            if (first == null || second == null) return false
            return runCatching { first.sessionToken == second.sessionToken }.getOrDefault(false)
        }
    }
}
