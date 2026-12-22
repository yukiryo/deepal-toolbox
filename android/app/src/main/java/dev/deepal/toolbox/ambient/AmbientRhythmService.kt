package dev.deepal.toolbox.ambient

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaMetadata
import android.media.MediaRecorder
import android.media.audiofx.Visualizer
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import dev.deepal.toolbox.background.ServiceNotifications
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudLyricsSettings
import kotlin.math.max
import kotlin.math.min

/**
 * 氛围灯音乐律动前台服务（specialUse 类型，经 L06 实车验证后台 Visualizer(0) 持续可用且兼容开机恢复）。
 *
 * 职责：
 * - 单线程 50ms 高刷调度：采集全局混音 FFT -> 运行 AmbientRhythmEngine -> 写入车机 C518 氛围灯；
 * - 无音源或暂停连续 1.8s 自动柔和呼吸兜底；
 * - 通话/语音焦点及（未开接管时）QQ 音乐自动避让与结束后自动恢复；
 * - 关闭开关或进入避让时，执行 500ms 平滑淡出归位再恢复原车氛围灯状态。
 */
class AmbientRhythmService : Service() {

    private val engine = AmbientRhythmEngine()

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var tickRunnable: Runnable? = null

    private var visualizer: Visualizer? = null
    private var visualizerDegradedLogged = false
    private var waveformCallbackSeen = false
    private var lastVisualizerRetryMs = 0L

    private var desiredAudioSource = AmbientAudioSourceMode.SYSTEM_MIX
    private var activeAudioSource = AmbientAudioSourceMode.SYSTEM_MIX
    private var micFgsFallbackLogged = false
    @Volatile
    private var micRunning = false
    private var micRecord: AudioRecord? = null
    private var micThread: Thread? = null

    private var lastAlbumTrackSignature = ""
    private var lastAlbumNoPermissionLogged = false
    private var pendingCoverMissingSinceMs = 0L

    private var diagWindowStartMs = 0L
    private var diagSessionStartMs = 0L
    private var diagBrightMin = 100
    private var diagBrightMax = 0
    private var diagTotalFrames = 0
    private var diagLiveFrames = 0
    private var diagLastPropRet = Int.MIN_VALUE
    private var diagLastSwingState = -1

    private var baseline: C518AmbientClient.BaselineSnapshot? = null
    private var carHardwareReady = false
    private var lightOpened = false
    private var activeYield = AmbientRhythmPolicy.YieldReason.NONE
    private var lastYieldCheckMs = 0L
    private var lastRuntimeWriteMs = 0L
    private var lastOutcomeLogged = ""
    private var takeOverQqMusic = false
    private var started = false
    private var lastBrightSent = -1
    private var lastColorSent = -1
    private var lastCarAmbient: AmbientRhythmPolicy.CarAmbientSnapshot? = null
    private var lastCarRhythmActive: Boolean? = null
    private var lastFrameWriteIssue = ""
    private var lastCarStatePollMs = 0L
    private var waitingForCarLightOn = false
    private var lastOpenOrReopenMs = 0L
    private var reopenAttempts = 0
    private var reopenExhaustedLogged = false

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var sessionGeneration = 0L
    @Volatile
    private var stopPending = false
    @Volatile
    private var sessionActive = false

    override fun onCreate() {
        super.onCreate()
        ToolboxDiagnostics.initialize(applicationContext)
        isRunning = true
        ServiceNotifications.ensureChannel(
            this,
            ServiceNotifications.AMBIENT_CHANNEL,
            "氛围灯音乐律动",
            "读取车机音频节拍并驱动氛围灯同步律动"
        )
        runCatching {
            ServiceNotifications.startForegroundSpecialUse(this, NOTIFICATION_ID, buildNotification())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val stopGen = ++sessionGeneration
            stopPending = true
            stopRequestedByAction = false
            AmbientRhythmSettings.writeEnabled(this, false)
            ToolboxDiagnostics.event(MODULE, "stop", DiagnosticResult.START, "收到停止氛围灯音乐律动请求")
            val handler = workerHandler
            if (handler != null && started) {
                tickRunnable?.let(handler::removeCallbacks)
                handler.post {
                    fadeOutAndRestore("用户关闭律动", abortIf = { sessionGeneration != stopGen })
                    mainHandler.post {
                        val action = AmbientRhythmPolicy.decideStopFinalize(
                            stopGeneration = stopGen,
                            currentGeneration = sessionGeneration,
                            enabledNow = AmbientRhythmSettings.enabled(applicationContext)
                        )
                        if (action == AmbientRhythmPolicy.StopFinalizeAction.ABORT_STALE_STOP) {
                            ToolboxDiagnostics.event(
                                MODULE,
                                "stop_cancelled",
                                DiagnosticResult.SUCCESS,
                                "reason=restarted_during_stop"
                            )
                            return@post
                        }
                        stopPending = false
                        sessionActive = false
                        AmbientRhythmSettings.markStopped(applicationContext)
                        shutdownWorker()
                        stopSelf(startId)
                    }
                }
            } else {
                stopPending = false
                sessionActive = false
                AmbientRhythmSettings.markStopped(applicationContext)
                shutdownWorker()
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }

        stopRequestedByAction = false
        if (!AmbientRhythmSettings.enabled(this)) {
            stopPending = false
            sessionActive = false
            shutdownWorker()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!AmbientRhythmSettings.hasRecordAudioPermission(this)) {
            val message = "缺少音频节拍权限（录音权限），请先在「媒体增强」页允许后再开启。"
            AmbientRhythmSettings.writeError(this, message)
            ToolboxDiagnostics.event(MODULE, "permission", DiagnosticResult.FAILURE, message)
            stopPending = false
            sessionActive = false
            shutdownWorker()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val refreshOnly = intent?.action == ACTION_REFRESH_CONFIG
        val dispatchAction = AmbientRhythmPolicy.decideStartDispatch(
            workerReady = workerHandler != null && workerThread?.isAlive == true,
            started = started,
            stopping = stopPending,
            sessionActive = sessionActive,
            refreshOnly = refreshOnly
        )
        if (dispatchAction == AmbientRhythmPolicy.StartDispatchAction.RELOAD_CONFIG_ONLY) {
            workerHandler?.post { reloadConfigOnWorker() }
            return START_STICKY
        }

        val startGen = ++sessionGeneration
        stopPending = false
        ensureStartedOnWorker(startGen, dispatchAction)
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        stopPending = false
        stopRequestedByAction = false
        sessionActive = false
        sessionGeneration++
        val handler = workerHandler
        if (handler != null && started) {
            val latch = java.util.concurrent.CountDownLatch(1)
            val posted = handler.post {
                runCatching { fadeOutAndRestore("服务停止") }
                runCatching { releaseAudioCapture() }
                latch.countDown()
            }
            if (posted) {
                runCatching { latch.await(650L, java.util.concurrent.TimeUnit.MILLISECONDS) }
            }
        } else {
            runCatching { releaseAudioCapture() }
        }
        AmbientRhythmSettings.markStopped(applicationContext)
        shutdownWorker()
        ToolboxDiagnostics.event(MODULE, "service", DiagnosticResult.SUCCESS, "氛围灯音乐律动服务结束")
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureStartedOnWorker(
        generation: Long,
        dispatchAction: AmbientRhythmPolicy.StartDispatchAction
    ) {
        if (dispatchAction == AmbientRhythmPolicy.StartDispatchAction.REINIT_ON_EXISTING_WORKER && workerHandler != null) {
            started = true
            workerHandler?.post { initSessionOnWorker(generation) }
            return
        }
        val thread = HandlerThread("deepal-ambient-rhythm").also { it.start() }
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler
        started = true
        handler.post { initSessionOnWorker(generation) }
    }

    private fun initSessionOnWorker(generation: Long) {
        if (generation != sessionGeneration || stopPending || !AmbientRhythmSettings.enabled(applicationContext)) {
            return
        }
        sessionActive = true
        val state = AmbientRhythmSettings.state(applicationContext)
        takeOverQqMusic = state.takeOverQqMusic
        desiredAudioSource = state.audioSourceMode
        activeAudioSource = AmbientAudioSourceMode.SYSTEM_MIX
        micFgsFallbackLogged = false
        waveformCallbackSeen = false
        lastAlbumTrackSignature = ""
        lastAlbumNoPermissionLogged = false
        pendingCoverMissingSinceMs = 0L
        resetDiagWindow(SystemClock.elapsedRealtime(), resetSession = true)
        val snap = C518AmbientClient.readBaseline(applicationContext)
        baseline = snap
        val nowMs = SystemClock.elapsedRealtime()
        engine.reset(
            baseColorValue = snap.baseColor,
            initialBright = snap.baseBright,
            style = state.style,
            brightness = state.brightnessMode,
            colorTransition = state.colorTransitionMode,
            fallback = true,
            nowMs = nowMs
        )
        if (state.style == AmbientRhythmEngine.Style.ALBUM_COVER) {
            pollAlbumCoverPaletteIfNeeded(nowMs, force = true)
        }
        activeYield = AmbientRhythmPolicy.YieldReason.NONE
        lastYieldCheckMs = 0L
        lastRuntimeWriteMs = 0L
        lastOutcomeLogged = ""
        lastBrightSent = -1
        lastColorSent = -1
        lastCarAmbient = null
        lastCarRhythmActive = null
        lastFrameWriteIssue = ""
        lastCarStatePollMs = 0L
        waitingForCarLightOn = false
        lastOpenOrReopenMs = nowMs
        reopenAttempts = 0
        reopenExhaustedLogged = false
        visualizerDegradedLogged = false
        lastVisualizerRetryMs = nowMs

        val initialYield = checkYieldNow()
        if (initialYield != AmbientRhythmPolicy.YieldReason.NONE) {
            activeYield = initialYield
            carHardwareReady = snap.atomAlive || snap.propAlive
            lightOpened = false
            captureCarAmbientSnapshot("car_state_open_before", phase = "yield", forceLog = true, updateBaseline = false)
            writeRuntimeThrottled(nowMs, null, initialYield, force = true)
            ToolboxDiagnostics.event(
                MODULE,
                "yield",
                DiagnosticResult.SUCCESS,
                "启动时命中避让：${initialYield.label}"
            )
        } else {
            startOrPauseForCarLight(snap, phase = "start", nowMs = nowMs)
        }

        scheduleNextTick(0L)
    }

    private fun reloadConfigOnWorker() {
        val state = AmbientRhythmSettings.state(applicationContext)
        val nowMs = SystemClock.elapsedRealtime()
        val prevSource = desiredAudioSource
        takeOverQqMusic = state.takeOverQqMusic
        desiredAudioSource = state.audioSourceMode
        engine.updateConfig(
            style = state.style,
            brightness = state.brightnessMode,
            colorTransition = state.colorTransitionMode,
            nowMs = nowMs
        )
        if (state.style == AmbientRhythmEngine.Style.ALBUM_COVER) {
            pollAlbumCoverPaletteIfNeeded(nowMs, force = true)
        }
        if (prevSource != desiredAudioSource &&
            activeYield == AmbientRhythmPolicy.YieldReason.NONE &&
            !waitingForCarLightOn
        ) {
            micFgsFallbackLogged = false
            releaseAudioCapture()
            attachAudioCapture()
        }
        ToolboxDiagnostics.event(
            MODULE,
            "config_applied",
            DiagnosticResult.SUCCESS,
            "运行中热更新：效果=${state.effectPreset.label}；颜色=${state.colorPreset.label}；风格=${state.style.shortTitle}；亮度=${state.brightnessMode.label}；换色=${state.colorTransitionMode.label}；音源=${desiredAudioSource.shortLabel}；接管QQ=$takeOverQqMusic"
        )
        // 配置变化立即刷一帧反馈
        writeRuntimeThrottled(nowMs, null, activeYield, force = true)
    }

    private fun scheduleNextTick(delayMs: Long) {
        val handler = workerHandler ?: return
        tickRunnable?.let(handler::removeCallbacks)
        val task = Runnable { tickOnWorker() }
        tickRunnable = task
        handler.postDelayed(task, delayMs.coerceAtLeast(16L))
    }

    private fun tickOnWorker() {
        if (stopPending || stopRequestedByAction || !started) {
            return
        }
        if (!AmbientRhythmSettings.enabled(applicationContext)) {
            sessionActive = false
            val tickGen = sessionGeneration
            fadeOutAndRestore("开关已关闭", abortIf = { sessionGeneration != tickGen })
            mainHandler.post {
                val action = AmbientRhythmPolicy.decideStopFinalize(
                    stopGeneration = tickGen,
                    currentGeneration = sessionGeneration,
                    enabledNow = AmbientRhythmSettings.enabled(applicationContext)
                )
                if (action == AmbientRhythmPolicy.StopFinalizeAction.ABORT_STALE_STOP) {
                    ToolboxDiagnostics.event(
                        MODULE,
                        "stop_cancelled",
                        DiagnosticResult.SUCCESS,
                        "reason=restarted_during_tick_stop"
                    )
                    return@post
                }
                stopPending = false
                sessionActive = false
                AmbientRhythmSettings.markStopped(applicationContext)
                shutdownWorker()
                stopSelf()
            }
            return
        }

        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastYieldCheckMs >= YIELD_POLL_MS) {
            lastYieldCheckMs = nowMs
            val nextYield = checkYieldNow()
            if (nextYield != activeYield) {
                handleYieldTransition(nextYield, nowMs)
            }
            if (engine.getStyle() == AmbientRhythmEngine.Style.ALBUM_COVER) {
                pollAlbumCoverPaletteIfNeeded(nowMs, force = false)
            }
        }
        if (nowMs - lastCarStatePollMs >= CAR_STATE_POLL_MS) {
            lastCarStatePollMs = nowMs
            pollCarAmbientState(nowMs)
        }

        if (activeYield != AmbientRhythmPolicy.YieldReason.NONE) {
            writeRuntimeThrottled(nowMs, null, activeYield, force = false)
            scheduleNextTick(YIELD_IDLE_TICK_MS)
            return
        }

        if (waitingForCarLightOn) {
            writeRuntimeThrottled(nowMs, null, AmbientRhythmPolicy.YieldReason.NONE, force = false)
            scheduleNextTick(YIELD_IDLE_TICK_MS)
            return
        }

        if (!isAudioCaptureActive() && nowMs - lastVisualizerRetryMs >= VISUALIZER_RETRY_MS) {
            lastVisualizerRetryMs = nowMs
            attachAudioCapture()
        }

        val out = engine.nextStep(nowMs)
        lastBrightSent = out.bright
        lastColorSent = out.currentColor

        if (lightOpened) {
            val frameRes = C518AmbientClient.sendRhythmFrame(
                bright = out.bright,
                colorOrNeg = out.colorToSend,
                keepAliveColor = out.currentColor
            )
            logFrameWriteIfChanged(frameRes)
            recordRhythmTelemetry(nowMs, out, frameRes.propBrightRet)
            if (frameRes.previewOnly) {
                carHardwareReady = false
                lightOpened = false
            }
        } else {
            recordRhythmTelemetry(nowMs, out, Int.MIN_VALUE)
        }

        writeRuntimeThrottled(nowMs, out, AmbientRhythmPolicy.YieldReason.NONE, force = false)
        scheduleNextTick(engine.getRecommendedTickMs().toLong())
    }

    private fun handleYieldTransition(nextYield: AmbientRhythmPolicy.YieldReason, nowMs: Long) {
        val previous = activeYield
        activeYield = nextYield
        if (nextYield != AmbientRhythmPolicy.YieldReason.NONE) {
            waitingForCarLightOn = false
            reopenAttempts = 0
            reopenExhaustedLogged = false
            ToolboxDiagnostics.event(
                MODULE,
                "yield",
                DiagnosticResult.SUCCESS,
                "进入避让：${nextYield.label}"
            )
            fadeOutAndRestore(nextYield.label, steps = 6, intervalMs = 35L)
            releaseAudioCapture()
            writeRuntimeThrottled(nowMs, null, nextYield, force = true)
        } else if (previous != AmbientRhythmPolicy.YieldReason.NONE) {
            ToolboxDiagnostics.event(MODULE, "resume", DiagnosticResult.SUCCESS, "避让结束，重新开启氛围灯律动")
            val snap = C518AmbientClient.readBaseline(applicationContext)
            baseline = snap
            val state = AmbientRhythmSettings.state(applicationContext)
            engine.reset(
                baseColorValue = snap.baseColor,
                initialBright = snap.baseBright,
                style = state.style,
                brightness = state.brightnessMode,
                colorTransition = state.colorTransitionMode,
                fallback = true,
                nowMs = nowMs
            )
            lastCarAmbient = null
            lastCarRhythmActive = null
            lastFrameWriteIssue = ""
            lastCarStatePollMs = 0L
            startOrPauseForCarLight(snap, phase = "resume", nowMs = nowMs)
            if (!waitingForCarLightOn) {
                writeRuntimeThrottled(nowMs, null, AmbientRhythmPolicy.YieldReason.NONE, force = true)
            }
        }
    }

    private fun startOrPauseForCarLight(
        snap: C518AmbientClient.BaselineSnapshot,
        phase: String,
        nowMs: Long
    ) {
        waitingForCarLightOn = false
        reopenAttempts = 0
        reopenExhaustedLogged = false
        val beforeSnap = captureCarAmbientSnapshot("car_state_open_before", phase = phase, forceLog = true, updateBaseline = false)
        if ((snap.atomAlive || snap.propAlive) &&
            beforeSnap.carLightPowerState == AmbientRhythmPolicy.CarLightPowerState.OFF
        ) {
            carHardwareReady = true
            lightOpened = false
            waitingForCarLightOn = true
            lastCarAmbient = beforeSnap
            lastCarRhythmActive = beforeSnap.rhythmSceneActive
            lastOpenOrReopenMs = nowMs
            ToolboxDiagnostics.event(
                MODULE,
                "car_light_off",
                DiagnosticResult.SUCCESS,
                "phase=$phase z_bright=${beforeSnap.zone0Bright}/${beforeSnap.zone1Bright}/${beforeSnap.zone2Bright} scene=${beforeSnap.sceneMode}"
            )
            writeRuntimeThrottled(nowMs, null, AmbientRhythmPolicy.YieldReason.NONE, force = true)
            return
        }
        carHardwareReady = C518AmbientClient.openRhythm(snap.baseBright, snap.baseColor, snap)
        lightOpened = carHardwareReady
        lastOpenOrReopenMs = SystemClock.elapsedRealtime()
        captureCarAmbientSnapshot("car_state_open_after", phase = phase, forceLog = true, updateBaseline = true)
        attachAudioCapture()
    }

    private fun pollCarAmbientState(nowMs: Long) {
        val current = captureCarAmbientSnapshot("car_state", phase = null, forceLog = false, updateBaseline = true)
        val decision = AmbientRhythmPolicy.decideCarLightRecovery(
            carHardwareReady = carHardwareReady,
            inYield = activeYield != AmbientRhythmPolicy.YieldReason.NONE,
            waitingForCarLightOn = waitingForCarLightOn,
            snapshot = current,
            nowMs = nowMs,
            lastOpenOrReopenMs = lastOpenOrReopenMs,
            reopenAttempts = reopenAttempts,
            exhaustedLogged = reopenExhaustedLogged
        )
        when (decision.action) {
            AmbientRhythmPolicy.CarLightRecoveryAction.PAUSE_CAR_LIGHT_OFF -> {
                waitingForCarLightOn = true
                lightOpened = false
                reopenAttempts = 0
                reopenExhaustedLogged = false
                releaseAudioCapture()
                ToolboxDiagnostics.event(
                    MODULE,
                    "car_light_off",
                    DiagnosticResult.SUCCESS,
                    "phase=poll z_bright=${current.zone0Bright}/${current.zone1Bright}/${current.zone2Bright} scene=${current.sceneMode}"
                )
                writeRuntimeThrottled(nowMs, null, AmbientRhythmPolicy.YieldReason.NONE, force = true)
            }
            AmbientRhythmPolicy.CarLightRecoveryAction.REOPEN_CAR_LIGHT_ON -> {
                reopenAttempts = decision.nextAttempts
                reopenExhaustedLogged = false
                reopenRhythmOnWorker("car_light_reopened", decision.nextAttempts)
            }
            AmbientRhythmPolicy.CarLightRecoveryAction.REOPEN_SCENE_DROPPED -> {
                reopenAttempts = decision.nextAttempts
                reopenRhythmOnWorker("scene_dropped", decision.nextAttempts)
            }
            AmbientRhythmPolicy.CarLightRecoveryAction.EXHAUSTED -> {
                reopenExhaustedLogged = true
                ToolboxDiagnostics.event(
                    MODULE,
                    "reopen_exhausted",
                    DiagnosticResult.FAILURE,
                    "attempts=$reopenAttempts scene=${current.sceneMode} z_bright=${current.zone0Bright}/${current.zone1Bright}/${current.zone2Bright}"
                )
            }
            AmbientRhythmPolicy.CarLightRecoveryAction.NONE -> {
                if (decision.resetAttempts) {
                    reopenAttempts = decision.nextAttempts
                    reopenExhaustedLogged = false
                }
            }
        }
    }

    private fun reopenRhythmOnWorker(reason: String, attempt: Int) {
        if (stopPending || stopRequestedByAction || !started || !AmbientRhythmSettings.enabled(applicationContext)) {
            return
        }
        if (reason == "car_light_reopened") {
            ToolboxDiagnostics.event(
                MODULE,
                "car_light_on",
                DiagnosticResult.SUCCESS,
                "reason=$reason attempt=$attempt"
            )
        }
        val snap = C518AmbientClient.readBaseline(applicationContext)
        baseline = snap
        val resetNowMs = SystemClock.elapsedRealtime()
        val state = AmbientRhythmSettings.state(applicationContext)
        engine.reset(
            baseColorValue = snap.baseColor,
            initialBright = snap.baseBright,
            style = state.style,
            brightness = state.brightnessMode,
            colorTransition = state.colorTransitionMode,
            fallback = true,
            nowMs = resetNowMs
        )
        captureCarAmbientSnapshot("car_state_open_before", phase = "reopen", forceLog = true, updateBaseline = false)
        val resetRes = C518AmbientClient.resetRhythmHold(forceRefresh = false)
        val settleMs = if (attempt <= 1) 150L else 250L
        runCatching { Thread.sleep(settleMs) }
        if (stopPending || stopRequestedByAction || !started || !AmbientRhythmSettings.enabled(applicationContext)) {
            return
        }
        val checkSnap = C518AmbientClient.readCarAmbientState(applicationContext)
        if (checkSnap.carLightPowerState == AmbientRhythmPolicy.CarLightPowerState.OFF) {
            waitingForCarLightOn = true
            lightOpened = false
            reopenAttempts = 0
            reopenExhaustedLogged = false
            ToolboxDiagnostics.event(
                MODULE,
                "reopen",
                DiagnosticResult.SUCCESS,
                "reason=$reason attempt=$attempt result=aborted_light_off"
            )
            writeRuntimeThrottled(SystemClock.elapsedRealtime(), null, AmbientRhythmPolicy.YieldReason.NONE, force = true)
            return
        }
        carHardwareReady = C518AmbientClient.openRhythm(snap.baseBright, snap.baseColor, snap)
        lightOpened = carHardwareReady
        waitingForCarLightOn = false
        lastFrameWriteIssue = ""
        lastOpenOrReopenMs = SystemClock.elapsedRealtime()
        captureCarAmbientSnapshot("car_state_open_after", phase = "reopen", forceLog = true, updateBaseline = true)
        attachAudioCapture()
        val errPart = resetRes.error?.let { " error=$it" }.orEmpty()
        ToolboxDiagnostics.event(
            MODULE,
            "reopen",
            if (carHardwareReady && resetRes.error == null) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "reason=$reason attempt=$attempt settle_ms=$settleMs reset_scene=${resetRes.sceneResetOk} " +
                "reset_node=${resetRes.nodeCloseOk} opened=$carHardwareReady base_c=${snap.baseColor} base_b=${snap.baseBright}$errPart"
        )
        writeRuntimeThrottled(lastOpenOrReopenMs, null, AmbientRhythmPolicy.YieldReason.NONE, force = true)
    }

    private fun captureCarAmbientSnapshot(
        stage: String,
        phase: String?,
        forceLog: Boolean,
        updateBaseline: Boolean
    ): AmbientRhythmPolicy.CarAmbientSnapshot {
        val current = C518AmbientClient.readCarAmbientState(applicationContext)
        val change = if (forceLog) current.summary() else AmbientRhythmPolicy.carAmbientChange(lastCarAmbient, current)
        if (change != null) {
            if (updateBaseline) {
                lastCarAmbient = current
            }
            val prefix = if (phase.isNullOrBlank()) "" else "phase=$phase "
            ToolboxDiagnostics.event(
                MODULE,
                stage,
                DiagnosticResult.SUCCESS,
                "${prefix}$change light_opened=$lightOpened yield=${activeYield.name}"
            )
        }
        if (updateBaseline) {
            val rhythmActive = current.rhythmSceneActive
            val previous = lastCarRhythmActive
            if (previous != null && previous != rhythmActive) {
                ToolboxDiagnostics.event(
                    MODULE,
                    if (rhythmActive) "car_rhythm_resumed" else "car_rhythm_left",
                    DiagnosticResult.SUCCESS,
                    "was=$previous now=$rhythmActive scene=${current.sceneMode} scene_act=${current.sceneModeAct} " +
                        "light_on=${current.atmoLightOn} z_bright=${current.zone0Bright}/${current.zone1Bright}/${current.zone2Bright} " +
                        "light_opened=$lightOpened yield=${activeYield.name}"
                )
            }
            lastCarRhythmActive = rhythmActive
        }
        return current
    }

    private fun logFrameWriteIfChanged(result: C518AmbientClient.FrameWriteResult) {
        val diag = AmbientRhythmPolicy.classifyFrameWrite(
            previewOnly = result.previewOnly,
            atomOk = result.atomOk,
            atomFallbackBright = result.atomFallbackBright,
            propBrightRet = result.propBrightRet,
            error = result.error
        )
        if (diag.signature == lastFrameWriteIssue) return
        lastFrameWriteIssue = diag.signature
        ToolboxDiagnostics.event(
            MODULE,
            "frame_write",
            if (diag.isFailure) DiagnosticResult.FAILURE else DiagnosticResult.SUCCESS,
            diag.detail
        )
    }

    private fun fadeOutAndRestore(
        reason: String,
        steps: Int = 10,
        intervalMs: Long = 45L,
        abortIf: () -> Boolean = { false }
    ) {
        val base = baseline
        if (lightOpened && base != null) {
            captureCarAmbientSnapshot("car_state_pre_restore", phase = "restore", forceLog = true, updateBaseline = false)
            for (i in 0 until steps) {
                if (abortIf()) return
                val out = engine.computeFadeOutStep(i, steps, base.baseBright, base.baseColor)
                C518AmbientClient.sendRhythmFrame(out.bright, out.colorToSend)
                if (i < steps - 1) {
                    runCatching { Thread.sleep(intervalMs) }
                    if (abortIf()) return
                }
            }
            if (abortIf()) return
            C518AmbientClient.restoreBaseline(base, reason)
            lightOpened = false
            captureCarAmbientSnapshot("car_state_post_restore", phase = "restore", forceLog = true, updateBaseline = false)
        }
    }

    private fun isAudioCaptureActive(): Boolean =
        visualizer != null || (micRunning && micRecord != null)

    private fun attachAudioCapture() {
        if (isAudioCaptureActive()) return
        if (!AmbientRhythmSettings.hasRecordAudioPermission(applicationContext)) return
        if (desiredAudioSource == AmbientAudioSourceMode.CABIN_MIC) {
            if (attachCabinMicrophone()) {
                activeAudioSource = AmbientAudioSourceMode.CABIN_MIC
                return
            }
            // 车内麦克风受 Android 14 后台启动限制或设备占用时，自动无缝回退至系统混音
        }
        activeAudioSource = AmbientAudioSourceMode.SYSTEM_MIX
        attachVisualizer()
    }

    private fun releaseAudioCapture() {
        releaseCabinMicrophone()
        releaseVisualizer()
    }

    private fun attachCabinMicrophone(): Boolean {
        val fgsGranted = runCatching {
            ServiceNotifications.startForegroundSpecialUseOrMic(
                service = this,
                notificationId = NOTIFICATION_ID,
                notification = buildNotification(),
                withMicrophone = true
            )
        }.getOrDefault(false)
        if (!fgsGranted) {
            if (!micFgsFallbackLogged) {
                micFgsFallbackLogged = true
                ToolboxDiagnostics.event(
                    MODULE,
                    "mic_fgs_fallback",
                    DiagnosticResult.SUCCESS,
                    "当前处于后台受限状态，暂回退系统混音采集，前台切回即生效"
                )
            }
            return false
        }

        val sampleRate = MIC_SAMPLE_RATE_HZ
        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) return false
        val bufferBytes = max(minBufBytes * 2, MIC_CHUNK_SAMPLES * 4)

        val preferredDevice = selectPreferredCabinMicDevice()
        val candidateSources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )

        var created: AudioRecord? = null
        var chosenSource = -1
        for (source in candidateSources) {
            val rec = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            }.getOrNull() ?: continue

            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { rec.release() }
                continue
            }
            if (preferredDevice != null) {
                runCatching { rec.preferredDevice = preferredDevice }
            }
            val startedOk = runCatching {
                rec.startRecording()
                rec.recordingState == AudioRecord.RECORDSTATE_RECORDING
            }.getOrDefault(false)
            if (startedOk) {
                created = rec
                chosenSource = source
                break
            } else {
                runCatching { rec.release() }
            }
        }

        val record = created ?: run {
            ToolboxDiagnostics.event(
                MODULE,
                "cabin_mic",
                DiagnosticResult.FAILURE,
                "车内麦克风打开失败，已自动回退系统混音"
            )
            return false
        }

        micRecord = record
        micRunning = true
        val reader = Thread({
            val buf = ShortArray(MIC_CHUNK_SAMPLES)
            while (micRunning && !Thread.currentThread().isInterrupted) {
                val read = runCatching { record.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (read > 0) {
                    if (activeYield == AmbientRhythmPolicy.YieldReason.NONE && !waitingForCarLightOn) {
                        engine.feedPcm(buf, read, sampleRate, applyMicDenoise = true, nowMs = SystemClock.elapsedRealtime())
                    }
                } else if (read < 0) {
                    break
                }
            }
        }, "deepal-ambient-mic")
        reader.isDaemon = true
        micThread = reader
        reader.start()

        ToolboxDiagnostics.event(
            MODULE,
            "cabin_mic",
            DiagnosticResult.SUCCESS,
            "车内麦克风采集已启动 source=$chosenSource sr=$sampleRate preferred_type=${preferredDevice?.type ?: -1}"
        )
        return true
    }

    private fun selectPreferredCabinMicDevice(): AudioDeviceInfo? = runCatching {
        val am = applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ?: inputs.firstOrNull {
                it.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO &&
                    it.type != AudioDeviceInfo.TYPE_BLE_HEADSET &&
                    it.type != AudioDeviceInfo.TYPE_TELEPHONY
            }
    }.getOrNull()

    private fun releaseCabinMicrophone() {
        micRunning = false
        val rec = micRecord
        micRecord = null
        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
        val thread = micThread
        micThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            thread.interrupt()
            runCatching { thread.join(180L) }
        }
    }

    private fun attachVisualizer() {
        if (visualizer != null) return
        if (!AmbientRhythmSettings.hasRecordAudioPermission(applicationContext)) return
        val created = runCatching {
            val vis = Visualizer(0)
            vis.enabled = false
            val sizeRange = Visualizer.getCaptureSizeRange()
            val maxSize = if (sizeRange.size >= 2) sizeRange[1] else 1024
            vis.captureSize = min(1024, maxSize)
            val rate = Visualizer.getMaxCaptureRate().coerceIn(10_000, 20_000)
            vis.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                        if (waveform != null && activeYield == AmbientRhythmPolicy.YieldReason.NONE) {
                            if (!waveformCallbackSeen) {
                                waveformCallbackSeen = true
                                ToolboxDiagnostics.event(
                                    MODULE,
                                    "visualizer_wave",
                                    DiagnosticResult.SUCCESS,
                                    "时域波形回调已激活 sr_mhz=$samplingRate len=${waveform.size}"
                                )
                            }
                            val srHz = if (samplingRate > 1_000_000) samplingRate / 1000 else samplingRate
                            engine.feedWaveform(waveform, srHz.coerceIn(8_000, 48_000), SystemClock.elapsedRealtime())
                        }
                    }

                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                        if (fft != null && activeYield == AmbientRhythmPolicy.YieldReason.NONE) {
                            engine.feedFft(fft, SystemClock.elapsedRealtime())
                        }
                    }
                },
                rate,
                true,
                true
            )
            vis.enabled = true
            vis
        }
        created.onSuccess { vis ->
            visualizer = vis
            if (visualizerDegradedLogged) {
                visualizerDegradedLogged = false
                ToolboxDiagnostics.event(MODULE, "visualizer", DiagnosticResult.SUCCESS, "全局混音 Visualizer(0) 重连成功（FFT+Waveform）")
            } else {
                ToolboxDiagnostics.event(MODULE, "visualizer", DiagnosticResult.SUCCESS, "全局混音 Visualizer(0) 已挂载（FFT+Waveform）")
            }
        }.onFailure { error ->
            if (!visualizerDegradedLogged) {
                visualizerDegradedLogged = true
                ToolboxDiagnostics.event(
                    MODULE,
                    "visualizer",
                    DiagnosticResult.FAILURE,
                    "Visualizer(0) 暂不可用，先以柔和兜底运行：${error.javaClass.simpleName}"
                )
            }
        }
    }

    private fun releaseVisualizer() {
        val current = visualizer ?: return
        visualizer = null
        runCatching { current.enabled = false }
        runCatching { current.release() }
    }

    private fun pollAlbumCoverPaletteIfNeeded(nowMs: Long, force: Boolean) {
        if (!HudLyricsSettings.notificationAccess(applicationContext)) {
            if (!lastAlbumNoPermissionLogged) {
                lastAlbumNoPermissionLogged = true
                ToolboxDiagnostics.event(
                    MODULE,
                    "album_color",
                    DiagnosticResult.SUCCESS,
                    "未授权通知使用权，专辑封面取色暂回退原车基线色"
                )
            }
            if (lastAlbumTrackSignature.isNotEmpty()) {
                lastAlbumTrackSignature = ""
                engine.updateAlbumPalette(null, nowMs)
            }
            return
        }
        lastAlbumNoPermissionLogged = false

        val controller = findActiveMediaController()
        if (controller == null) {
            pendingCoverMissingSinceMs = 0L
            if (lastAlbumTrackSignature.isNotEmpty()) {
                lastAlbumTrackSignature = ""
                engine.updateAlbumPalette(null, nowMs)
            }
            return
        }

        val metadata = runCatching { controller.metadata }.getOrNull()
        val pkg = runCatching { controller.packageName }.getOrNull().orEmpty()
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        // 切歌瞬间部分播放器会先推空标题过渡帧，忽略空元数据防止误回退闪烁
        if (title.isBlank() && artist.isBlank() && album.isBlank()) return

        val directBmp = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val artUri = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: ""
        val bmpSize = if (directBmp != null) "${directBmp.width}x${directBmp.height}" else "none"
        val signature = "$pkg|$title|$artist|$album|$artUri|$bmpSize"

        // 若新歌封面暂未到位，保持原色等待缓冲窗口，切歌期间不回退再切色（消除切歌连闪多次颜色）
        val resolvedBitmap = if (!force && signature == lastAlbumTrackSignature && pendingCoverMissingSinceMs == 0L) {
            return
        } else {
            directBmp ?: loadLocalContentBitmap(artUri)
        }
        if (resolvedBitmap == null) {
            if (engine.isAlbumColorApplied()) {
                if (pendingCoverMissingSinceMs == 0L) {
                    pendingCoverMissingSinceMs = nowMs
                    return
                }
                if (nowMs - pendingCoverMissingSinceMs < ALBUM_COVER_MISSING_GRACE_MS) {
                    return
                }
            }
            pendingCoverMissingSinceMs = 0L
            if (signature == lastAlbumTrackSignature && !force) return
            lastAlbumTrackSignature = signature
            engine.updateAlbumPalette(null, nowMs)
            ToolboxDiagnostics.event(
                MODULE,
                "album_color",
                DiagnosticResult.SUCCESS,
                "pkg=${pkg.ifBlank { "unknown" }} cover=none fallback=base_color"
            )
            return
        }

        pendingCoverMissingSinceMs = 0L
        if (!force && signature == lastAlbumTrackSignature) {
            if (resolvedBitmap !== directBmp && !resolvedBitmap.isRecycled) {
                resolvedBitmap.recycle()
            }
            return
        }
        lastAlbumTrackSignature = signature

        val palette = AmbientAlbumColorExtractor.extractFromBitmap(resolvedBitmap)
        if (resolvedBitmap !== directBmp && !resolvedBitmap.isRecycled) {
            resolvedBitmap.recycle()
        }
        engine.updateAlbumPalette(palette, nowMs)
        ToolboxDiagnostics.event(
            MODULE,
            "album_color",
            DiagnosticResult.SUCCESS,
            if (palette != null) {
                "pkg=${pkg.ifBlank { "unknown" }} ${palette.diagnosticSummary()}"
            } else {
                "pkg=${pkg.ifBlank { "unknown" }} cover=none fallback=base_color"
            }
        )
    }

    private fun findActiveMediaController(): MediaController? = runCatching {
        val manager = applicationContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            ?: return null
        val controllers = manager.getActiveSessions(HudLyricsSettings.listenerComponent(applicationContext))
            .filterNot { it.packageName == applicationContext.packageName }
        controllers.firstOrNull { c ->
            val st = runCatching { c.playbackState?.state }.getOrNull()
            st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING || st == PlaybackState.STATE_CONNECTING
        } ?: controllers.firstOrNull { c ->
            runCatching { c.metadata != null }.getOrDefault(false)
        }
    }.getOrNull()

    private fun loadLocalContentBitmap(uriString: String): Bitmap? {
        if (uriString.isBlank()) return null
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "content" && scheme != "file") return null
        return runCatching {
            val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            applicationContext.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, optsBounds)
            }
            val longest = max(optsBounds.outWidth, optsBounds.outHeight)
            var sampleSize = 1
            while (longest / sampleSize > 192) {
                sampleSize *= 2
            }
            val optsDecode = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            applicationContext.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, optsDecode)
            }
        }.getOrNull()
    }

    private fun checkYieldNow(): AmbientRhythmPolicy.YieldReason {
        val audioManager = applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val inCall = audioManager?.let {
            runCatching { AmbientRhythmPolicy.isCallOrCommAudioMode(it.mode) }.getOrDefault(false)
        } ?: false
        if (inCall) return AmbientRhythmPolicy.YieldReason.CALL

        val qqPlaying = if (!takeOverQqMusic && HudLyricsSettings.notificationAccess(applicationContext)) {
            isNativeQqMusicPlaying()
        } else {
            false
        }
        return AmbientRhythmPolicy.decideYield(
            inCall = false,
            qqMusicPlaying = qqPlaying,
            takeOverQqMusic = takeOverQqMusic
        )
    }

    private fun isNativeQqMusicPlaying(): Boolean = runCatching {
        val manager = applicationContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            ?: return false
        val controllers = manager.getActiveSessions(HudLyricsSettings.listenerComponent(applicationContext))
        controllers.any { controller ->
            val pkg = runCatching { controller.packageName }.getOrNull()
            val state = runCatching { controller.playbackState?.state }.getOrNull()
            AmbientRhythmPolicy.isQqMusicPackage(pkg) &&
                (state == PlaybackState.STATE_PLAYING ||
                    state == PlaybackState.STATE_BUFFERING ||
                    state == PlaybackState.STATE_CONNECTING)
        }
    }.getOrDefault(false)

    private fun writeRuntimeThrottled(
        nowMs: Long,
        stepOutput: AmbientRhythmEngine.StepOutput?,
        yieldReason: AmbientRhythmPolicy.YieldReason,
        force: Boolean
    ) {
        val outcome = when {
            yieldReason == AmbientRhythmPolicy.YieldReason.CALL -> AmbientRhythmSettings.OUTCOME_YIELD_CALL
            yieldReason == AmbientRhythmPolicy.YieldReason.QQ_MUSIC -> AmbientRhythmSettings.OUTCOME_YIELD_QQ
            !carHardwareReady -> AmbientRhythmSettings.OUTCOME_PREVIEW
            waitingForCarLightOn -> AmbientRhythmSettings.OUTCOME_CAR_LIGHT_OFF
            stepOutput?.modeTag == "真声跟拍" -> AmbientRhythmSettings.OUTCOME_ACTIVE
            else -> AmbientRhythmSettings.OUTCOME_FALLBACK
        }
        val outcomeChanged = outcome != lastOutcomeLogged
        if (!force && !outcomeChanged && nowMs - lastRuntimeWriteMs < RUNTIME_WRITE_INTERVAL_MS) return

        lastRuntimeWriteMs = nowMs
        if (outcomeChanged) {
            lastOutcomeLogged = outcome
            ToolboxDiagnostics.event(
                MODULE,
                "state",
                DiagnosticResult.SUCCESS,
                "律动状态=$outcome；标签=${stepOutput?.modeTag ?: yieldReason.name}；亮=${stepOutput?.bright ?: lastBrightSent}；色=${stepOutput?.currentColor ?: lastColorSent}"
            )
        }

        AmbientRhythmSettings.writeRuntime(
            context = applicationContext,
            outcome = outcome,
            signalTag = stepOutput?.modeTag.orEmpty(),
            yieldReason = yieldReason.label,
            error = "",
            carModel = baseline?.carModelName.orEmpty(),
            bright = stepOutput?.bright ?: lastBrightSent.coerceAtLeast(0),
            color = stepOutput?.currentColor ?: lastColorSent.coerceAtLeast(0),
            albumColorActive = stepOutput?.albumColorApplied ?: engine.isAlbumColorApplied()
        )
    }

    private fun resetDiagWindow(nowMs: Long, resetSession: Boolean) {
        diagWindowStartMs = nowMs
        if (resetSession) {
            diagSessionStartMs = nowMs
            diagLastSwingState = -1
        }
        diagBrightMin = 100
        diagBrightMax = 0
        diagTotalFrames = 0
        diagLiveFrames = 0
        diagLastPropRet = Int.MIN_VALUE
    }

    private fun recordRhythmTelemetry(nowMs: Long, out: AmbientRhythmEngine.StepOutput, propRet: Int) {
        if (diagWindowStartMs == 0L) {
            resetDiagWindow(nowMs, resetSession = true)
        }
        if (out.bright < diagBrightMin) diagBrightMin = out.bright
        if (out.bright > diagBrightMax) diagBrightMax = out.bright
        diagTotalFrames++
        if (out.modeTag == "真声跟拍") diagLiveFrames++
        if (propRet != Int.MIN_VALUE) diagLastPropRet = propRet

        if (nowMs - diagWindowStartMs < RHYTHM_METRICS_WINDOW_MS) return
        val span = (diagBrightMax - diagBrightMin).coerceAtLeast(0)
        val swingState = if (span >= 15) 1 else 0
        val inWarmup = nowMs - diagSessionStartMs <= RHYTHM_METRICS_WARMUP_MS
        if (inWarmup || swingState != diagLastSwingState) {
            diagLastSwingState = swingState
            val propText = if (diagLastPropRet == Int.MIN_VALUE) "none" else diagLastPropRet.toString()
            val srcText = if (activeAudioSource == AmbientAudioSourceMode.CABIN_MIC) "mic" else "mix"
            ToolboxDiagnostics.event(
                MODULE,
                "rhythm_metrics",
                DiagnosticResult.SUCCESS,
                "bright=$diagBrightMin..$diagBrightMax span=$span live=$diagLiveFrames/$diagTotalFrames color=${out.currentColor} prop_ret=$propText src=$srcText"
            )
        }
        resetDiagWindow(nowMs, resetSession = false)
    }

    private fun shutdownWorker() {
        started = false
        waitingForCarLightOn = false
        reopenAttempts = 0
        reopenExhaustedLogged = false
        val handler = workerHandler
        workerHandler = null
        if (handler != null) {
            tickRunnable?.let(handler::removeCallbacks)
        }
        tickRunnable = null
        runCatching { releaseAudioCapture() }
        workerThread?.quitSafely()
        workerThread = null
    }

    private fun buildNotification() = ServiceNotifications.build(
        context = this,
        channel = ServiceNotifications.AMBIENT_CHANNEL,
        title = "氛围灯音乐律动",
        text = "正在同步音频节拍驱动氛围灯",
        stopAction = ACTION_STOP,
        target = AmbientRhythmService::class.java,
        notificationId = NOTIFICATION_ID,
        stopLabel = "停止"
    )

    companion object {
        const val ACTION_START = "dev.deepal.toolbox.ambient.START"
        const val ACTION_REFRESH_CONFIG = "dev.deepal.toolbox.ambient.REFRESH_CONFIG"
        const val ACTION_STOP = "dev.deepal.toolbox.ambient.STOP"

        private const val MODULE = "ambient"
        private const val NOTIFICATION_ID = 78
        private const val YIELD_POLL_MS = 500L
        private const val YIELD_IDLE_TICK_MS = 500L
        private const val CAR_STATE_POLL_MS = 1_000L
        private const val VISUALIZER_RETRY_MS = 8_000L
        private const val RUNTIME_WRITE_INTERVAL_MS = 450L
        private const val ALBUM_COVER_MISSING_GRACE_MS = 1_800L
        private const val RHYTHM_METRICS_WINDOW_MS = 10_000L
        private const val RHYTHM_METRICS_WARMUP_MS = 32_000L
        private const val MIC_SAMPLE_RATE_HZ = 16_000
        private const val MIC_CHUNK_SAMPLES = 512

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var stopRequestedByAction: Boolean = false

        fun start(context: Context): Boolean {
            stopRequestedByAction = false
            return sendAction(context, ACTION_START)
        }

        fun refreshConfig(context: Context): Boolean = sendAction(context, ACTION_REFRESH_CONFIG)

        fun stop(context: Context) {
            val app = context.applicationContext
            if (isRunning) {
                stopRequestedByAction = true
                runCatching {
                    app.startForegroundService(Intent(app, AmbientRhythmService::class.java).setAction(ACTION_STOP))
                }.onFailure {
                    stopRequestedByAction = false
                    runCatching { app.stopService(Intent(app, AmbientRhythmService::class.java)) }
                }
            } else {
                stopRequestedByAction = false
                AmbientRhythmSettings.markStopped(app)
            }
        }

        private fun sendAction(context: Context, action: String): Boolean = runCatching {
            val app = context.applicationContext
            val intent = Intent(app, AmbientRhythmService::class.java).setAction(action)
            app.startForegroundService(intent)
            true
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "service_request", "请求氛围灯服务失败 action=$action", error)
        }.getOrDefault(false)
    }
}
