package dev.deepal.toolbox.hud

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import org.json.JSONObject
import java.util.HashMap
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class HudLyricEngine(context: Context, private val onAccessLost: Runnable) {
    private class FallbackSnapshot(
        val lyrics: LrcLyrics,
        val message: String,
        val cached: Boolean,
        val source: String,
        val elapsedMs: Long,
        val summary: String
    )

    private val context: Context = context.applicationContext
    private val thread: HandlerThread = HandlerThread("hud-lyrics-engine").apply { start() }
    private val handler: Handler = Handler(thread.looper)
    private val closed = AtomicBoolean()
    private val labelCache = HashMap<String, String>()

    private var sessionManager: MediaSessionManager? = null
    private var sessionsListenerRegistered = false
    private var sessionsListenerFailed = false
    private var observedController: MediaController? = null
    private var immediatePollScheduled = false
    private var provider: LyricProvider? = null
    private var dsi: DsiController? = null
    private var currentTrack: HudTrack? = null
    private var currentLyrics: LrcLyrics? = null
    private var currentWindow: LrcLyrics.Window? = null
    private var lyricState = "waiting"
    private var lyricMessage = ""
    private var dsiError = ""
    private var cached = false
    private var playing = false
    private var dsiConnected = false
    private var focusGranted = false
    private var nativeHudActive = false
    private var hudVisible = false
    private var lastLoggedHudVisible = false
    private var lastLoggedHudReason = ""
    private var matchElapsedMs = 0L
    private var matchSource = ""
    private var matchSummary = ""
    private var positionMs = 0L
    private var durationMs = 0L
    private var positionBaseMs = 0L
    private var positionBaseAt = 0L
    private var playbackSpeed = 1f
    private var lastSeen = 0L
    private var lastWrite = 0L
    private var lastAccessCheck = 0L
    private var lastLyricAttempt = 0L
    private var lyricRetryCount = 0
    private var requestedLyricsKey = ""
    private var accessLostReported = false

    @Volatile
    private var preferredSource: String = HudLyricSources.SOURCE_AUTO

    @Volatile
    private var showIcon: Boolean = true

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { _ -> scheduleImmediatePoll() }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            scheduleImmediatePoll()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            scheduleImmediatePoll()
        }

        override fun onSessionDestroyed() {
            scheduleImmediatePoll()
        }
    }

    private val immediatePoll = object : Runnable {
        override fun run() {
            immediatePollScheduled = false
            if (closed.get()) return
            try {
                poll()
            } catch (error: Throwable) {
                dsiError = readable(error)
                writeState(true)
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (closed.get()) return
            try {
                poll()
            } catch (error: Throwable) {
                dsiError = readable(error)
                writeState(true)
            } finally {
                if (!closed.get()) handler.postDelayed(this, 500L)
            }
        }
    }

    fun start() {
        handler.post {
            if (closed.get()) return@post
            preferredSource = HudLyricsSettings.preferredSource(context)
            showIcon = HudLyricsSettings.showIcon(context)
            sessionManager =
                context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            provider = LyricProvider(context)
            dsi = DsiController(
                context,
                DsiController.Listener { connected, hasFocus, error ->
                    handler.post {
                        dsiConnected = connected
                        focusGranted = hasFocus
                        if (!error.isNullOrEmpty()) {
                            dsiError = error
                        } else if (connected) {
                            dsiError = ""
                        }
                        writeState(true)
                    }
                }
            )
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    fun onPreferredSourceChanged(source: String) {
        if (closed.get()) return
        val normalized = HudLyricSources.normalize(source)
        handler.post {
            if (closed.get()) return@post
            val previousSource = preferredSource
            preferredSource = normalized
            val track = currentTrack
            if (!isMatchableTrack(track) || track == null) {
                HudDiagnostics.emit(
                    "preferred_source",
                    "SUCCESS",
                    "已切换歌词偏好来源 旧=$previousSource 新=$normalized 当前无可匹配曲目 状态=$lyricState"
                )
                writeState(true)
                return@post
            }
            HudDiagnostics.emit(
                "preferred_source",
                "START",
                "切换歌词偏好来源并重新匹配 旧=$previousSource 新=$normalized"
            )
            provider?.cancelActive()
            requestedLyricsKey = ""
            lastLyricAttempt = SystemClock.elapsedRealtime()
            lyricRetryCount = 0
            val fallback = captureFallbackSnapshot()
            if (applyMemoryCache(track)) {
                syncHudOutput(forceSend = currentLyrics != null)
                writeState(true)
                return@post
            }
            if (fallback == null) {
                clearTrackLyrics()
                lyricState = "searching"
                lyricMessage = ""
                syncHudOutput()
            }
            requestLyrics(
                track = track,
                bypassCache = false,
                fallback = fallback,
                forceHudResend = true
            )
            writeState(true)
        }
    }

    fun onShowIconChanged(enabled: Boolean) {
        if (closed.get()) return
        handler.post {
            if (closed.get()) return@post
            val previous = showIcon
            showIcon = enabled
            HudDiagnostics.emit(
                "hud_icon",
                "SUCCESS",
                "切换 HUD 歌词前图标 旧=$previous 新=$enabled 通道=${DsiMediaPayload.sourceType(enabled)} 当前显示=$hudVisible"
            )
            syncHudOutput(forceSend = true)
            writeState(true)
        }
    }

    fun refreshNow() {
        if (closed.get()) return
        handler.post {
            if (closed.get()) return@post
            preferredSource = HudLyricsSettings.preferredSource(context)
            showIcon = HudLyricsSettings.showIcon(context)
            HudDiagnostics.emit(
                "refresh",
                "START",
                "开始全链路刷新 偏好来源=$preferredSource"
            )
            sessionsListenerFailed = false
            ensureSessionsListener()
            val previousTrackKey = currentTrack?.key().orEmpty()
            val previousFallback = captureFallbackSnapshot()
            dsi?.forceReconnect()
            try {
                poll()
            } catch (error: Throwable) {
                dsiError = readable(error)
                HudDiagnostics.emit("refresh", "FAILURE", "全链路刷新读取媒体会话失败：$dsiError")
                writeState(true)
                return@post
            }
            val track = currentTrack
            if (!isMatchableTrack(track) || track == null) {
                HudDiagnostics.emit(
                    "refresh",
                    "SUCCESS",
                    "全链路刷新完成 当前无可匹配曲目 状态=$lyricState"
                )
                writeState(true)
                return@post
            }
            val fallback = if (previousFallback != null && track.key() == previousTrackKey) {
                previousFallback
            } else {
                captureFallbackSnapshot()
            }
            provider?.cancelActive()
            requestedLyricsKey = ""
            lastLyricAttempt = SystemClock.elapsedRealtime()
            lyricRetryCount = 0
            if (fallback != null) {
                restoreFallback(fallback)
                positionMs = currentEstimatedPositionMs()
                currentWindow = fallback.lyrics.window(positionMs)
                syncHudOutput(forceSend = true)
            } else {
                clearTrackLyrics()
                lyricState = "searching"
                lyricMessage = ""
                syncHudOutput()
            }
            requestLyrics(
                track = track,
                bypassCache = true,
                fallback = fallback,
                forceHudResend = true
            )
            writeState(true)
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        handler.removeCallbacksAndMessages(null)
        val latch = CountDownLatch(1)
        handler.post {
            unregisterSessionListeners()
            val currentDsi = dsi
            if (currentDsi != null) {
                currentDsi.close(Runnable { latch.countDown() })
            } else {
                latch.countDown()
            }
        }
        try {
            latch.await(1200L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        provider?.close()
        HudLyricsSettings.writeStopped(context, dsiError)
        thread.quitSafely()
    }

    private fun poll() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAccessCheck > 1000L) {
            lastAccessCheck = now
            if (!HudLyricsSettings.notificationAccess(context)) {
                unregisterSessionListeners()
                provider?.cancelActive()
                dsi?.idle()
                lyricState = "blocked"
                lyricMessage = "需要允许工具箱读取正在播放的音乐"
                dsiError = lyricMessage
                recordHudVisibility(false, "blocked")
                writeState(true)
                if (!accessLostReported) {
                    accessLostReported = true
                    onAccessLost.run()
                }
                return
            }
        }
        val manager = sessionManager ?: (
            context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            )?.also { sessionManager = it } ?: return
        ensureSessionsListener()

        val controllers: List<MediaController>
        try {
            controllers = manager.getActiveSessions(
                HudLyricsSettings.listenerComponent(context)
            )
        } catch (_: SecurityException) {
            unregisterSessionListeners()
            provider?.cancelActive()
            dsi?.idle()
            lyricState = "blocked"
            lyricMessage = "媒体读取权限已关闭"
            dsiError = lyricMessage
            recordHudVisibility(false, "blocked")
            writeState(true)
            if (!accessLostReported) {
                accessLostReported = true
                onAccessLost.run()
            }
            return
        } catch (error: Throwable) {
            dsiError = "读取媒体会话失败：" + readable(error)
            writeState(false)
            return
        }

        var playingController: MediaController? = null
        var pausedController: MediaController? = null
        var playingTrack: HudTrack? = null
        var pausedTrack: HudTrack? = null
        nativeHudActive = false
        var bluetoothPlaying = false
        var bluetoothPaused = false
        var bluetoothTrack: HudTrack? = null
        for (controller in controllers) {
            try {
                val packageName = controller.packageName
                if (packageName == null || packageName == context.packageName) continue
                val playback = controller.playbackState
                val metadata = controller.metadata ?: continue
                val track = track(controller, metadata)
                if (!track.isUsable()) continue
                val isPlaying = playback != null && (
                    playback.state == PlaybackState.STATE_PLAYING ||
                        playback.state == PlaybackState.STATE_BUFFERING ||
                        playback.state == PlaybackState.STATE_CONNECTING
                    )
                val isPaused = playback != null && playback.state == PlaybackState.STATE_PAUSED
                if (NATIVE_QQ_MUSIC == packageName) {
                    if (isPlaying || isPaused) nativeHudActive = true
                    continue
                }
                if (isBluetooth(controller, packageName, track.appLabel)) {
                    if (isPlaying) {
                        bluetoothPlaying = true
                        bluetoothTrack = track
                    } else if (isPaused && bluetoothTrack == null) {
                        bluetoothPaused = true
                        bluetoothTrack = track
                    }
                    continue
                }
                if (isPlaying && playingController == null) {
                    playingController = controller
                    playingTrack = track
                } else if (isPaused) {
                    val currentPaused = pausedController
                    if (currentPaused == null) {
                        pausedController = controller
                        pausedTrack = track
                    } else {
                        val existingState = currentPaused.playbackState ?: continue
                        val updatedAt = playback?.lastPositionUpdateTime ?: 0L
                        if (updatedAt > existingState.lastPositionUpdateTime) {
                            pausedController = controller
                            pausedTrack = track
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        if (bluetoothPlaying) {
            if (currentTrack != null &&
                (bluetoothTrack == null || currentTrack!!.key() != bluetoothTrack.key())
            ) {
                clearTrackLyrics()
                positionMs = 0L
                durationMs = 0L
            }
            observeController(null)
            provider?.cancelActive()
            val stateChanged = "bluetooth" != lyricState ||
                "正在使用蓝牙播放，HUD 已主动避让" != lyricMessage
            currentTrack = bluetoothTrack
            playing = false
            dsi?.idle()
            val hudChanged = recordHudVisibility(false, "bluetooth")
            lyricState = "bluetooth"
            lyricMessage = "正在使用蓝牙播放，HUD 已主动避让"
            writeState(stateChanged || hudChanged)
            return
        }

        if (playingController != null && playingTrack != null) {
            observeController(playingController)
            val state = playingController.playbackState
            durationMs = playingTrack.durationMs
            updatePlaybackAnchor(state, true, durationMs)
            playing = true
            lastSeen = now
            val trackChanged = updateTrack(playingTrack)
            val hudChanged = syncHudOutput()
            writeState(trackChanged || hudChanged)
            return
        }
        if (pausedController != null && pausedTrack != null) {
            observeController(pausedController)
            val state = pausedController.playbackState
            durationMs = pausedTrack.durationMs
            updatePlaybackAnchor(state, false, durationMs)
            playing = false
            lastSeen = now
            val trackChanged = updateTrack(pausedTrack)
            val hudChanged = syncHudOutput()
            writeState(trackChanged || hudChanged)
            return
        }

        if (playingController == null && pausedController == null && bluetoothPaused) {
            if (currentTrack != null &&
                (bluetoothTrack == null || currentTrack!!.key() != bluetoothTrack.key())
            ) {
                clearTrackLyrics()
                positionMs = 0L
                durationMs = 0L
            }
            observeController(null)
            provider?.cancelActive()
            val stateChanged = "bluetooth" != lyricState || "蓝牙音乐已暂停" != lyricMessage
            currentTrack = bluetoothTrack
            playing = false
            dsi?.idle()
            val hudChanged = recordHudVisibility(false, "bluetooth")
            lyricState = "bluetooth"
            lyricMessage = "蓝牙音乐已暂停"
            writeState(stateChanged || hudChanged)
            return
        }

        if (currentTrack != null && now - lastSeen <= MEDIA_GONE_GRACE_MS) {
            writeState(false)
            return
        }
        var hudChanged = false
        var clearedTrack = false
        if (currentTrack != null) {
            clearedTrack = true
            observeController(null)
            provider?.cancelActive()
            currentTrack = null
            clearTrackLyrics()
            positionMs = 0L
            durationMs = 0L
            playing = false
            dsi?.idle()
            hudChanged = recordHudVisibility(false, if (nativeHudActive) "native" else "idle")
        }
        val nextState = if (nativeHudActive) "native" else "waiting"
        val stateChanged = clearedTrack || nextState != lyricState
        lyricState = nextState
        lyricMessage = if (nativeHudActive) "车机 QQ 音乐正在使用原生 HUD 歌词" else ""
        writeState(stateChanged || hudChanged)
    }

    private fun isMatchableTrack(track: HudTrack?): Boolean {
        if (track == null || !track.isUsable()) return false
        if (track.packageName == NATIVE_QQ_MUSIC) return false
        if (lyricState == "bluetooth" || lyricState == "native" ||
            lyricState == "blocked" || lyricState == "waiting"
        ) {
            return false
        }
        return true
    }

    private fun captureFallbackSnapshot(): FallbackSnapshot? {
        val lyrics = currentLyrics ?: return null
        return FallbackSnapshot(
            lyrics = lyrics,
            message = lyricMessage,
            cached = cached,
            source = matchSource,
            elapsedMs = matchElapsedMs,
            summary = matchSummary
        )
    }

    private fun restoreFallback(fallback: FallbackSnapshot) {
        currentLyrics = fallback.lyrics
        lyricState = "ready"
        lyricMessage = fallback.message
        cached = fallback.cached
        matchSource = fallback.source
        matchElapsedMs = fallback.elapsedMs
        matchSummary = fallback.summary
    }

    private fun clearTrackLyrics() {
        currentLyrics = null
        currentWindow = null
        cached = false
        matchElapsedMs = 0L
        matchSource = ""
        matchSummary = ""
    }

    private fun updateTrack(originalTrack: HudTrack): Boolean {
        var track = originalTrack
        if (currentTrack != null && currentTrack!!.key() == track.key()) {
            if (track.durationMs <= 0L && currentTrack!!.durationMs > 0L) {
                track = HudTrack(
                    track.packageName, track.appLabel,
                    track.title, track.artist, track.album, currentTrack!!.durationMs
                )
                durationMs = currentTrack!!.durationMs
            }
            currentTrack = track
            var changed = false
            val lyrics = currentLyrics
            val targetKey = LyricProvider.cacheKey(track, preferredSource)
            if (lyrics != null) {
                currentWindow = lyrics.window(positionMs)
            } else if ("ready" != lyricState && targetKey != requestedLyricsKey) {
                if (applyMemoryCache(track)) return true
                lastLyricAttempt = SystemClock.elapsedRealtime()
                lyricRetryCount = 0
                lyricState = "searching"
                lyricMessage = ""
                matchElapsedMs = 0L
                matchSource = ""
                matchSummary = ""
                requestLyrics(track)
                changed = true
            }
            maybeRetryLyrics()
            return changed
        }
        currentTrack = track
        clearTrackLyrics()
        if (applyMemoryCache(track)) return true
        lyricState = "searching"
        lyricMessage = ""
        lastLyricAttempt = SystemClock.elapsedRealtime()
        lyricRetryCount = 0
        requestedLyricsKey = ""
        requestLyrics(track)
        return true
    }

    private fun applyMemoryCache(track: HudTrack): Boolean {
        val currentProvider = provider ?: return false
        val hit = currentProvider.peekMemory(track, preferredSource) ?: return false
        requestedLyricsKey = LyricProvider.cacheKey(track, preferredSource)
        currentLyrics = hit.lyrics
        lyricState = hit.state
        lyricMessage = hit.message
        cached = true
        matchSource = hit.source
        matchElapsedMs = 0L
        matchSummary = hit.summary
        currentWindow = currentLyrics?.window(positionMs)
        HudDiagnostics.emit(
            "match",
            "SUCCESS",
            "歌词命中内存缓存 偏好来源=$preferredSource 状态=$lyricState 耗时=0ms"
        )
        return true
    }

    private fun requestLyrics(
        track: HudTrack,
        bypassCache: Boolean = false,
        fallback: FallbackSnapshot? = null,
        forceHudResend: Boolean = false
    ) {
        val activeSource = preferredSource
        val targetCacheKey = LyricProvider.cacheKey(track, activeSource)
        val trackKey = track.key()
        requestedLyricsKey = targetCacheKey
        HudDiagnostics.emit(
            "match", "START",
            "开始匹配歌词 偏好来源=$activeSource 忽略缓存=$bypassCache " +
                "有时长=${track.durationMs > 0L} 有歌手=${track.artist.isNotEmpty()}"
        )
        provider?.request(
            track = track,
            preferredSource = activeSource,
            bypassCache = bypassCache,
            callback = LyricProvider.Callback { _, lyrics, state, message, fromCache, source, elapsedMs, summary ->
                handler.post {
                    val nowTrack = currentTrack
                    if (closed.get() || nowTrack == null || trackKey != nowTrack.key()) return@post
                    if (shouldPreserveFallbackLyrics(state, fallback != null) && fallback != null) {
                        restoreFallback(fallback)
                        positionMs = currentEstimatedPositionMs()
                        currentWindow = fallback.lyrics.window(positionMs)
                        HudDiagnostics.emit(
                            "match",
                            "SUCCESS",
                            "在线重搜失败，已触发断网保底保留原歌词 偏好来源=$activeSource " +
                                "原来源=${fallback.source.ifEmpty { "none" }} 失败原因=$message " +
                                "耗时=${elapsedMs.coerceAtLeast(0L)}ms" +
                                (if (summary.isEmpty()) "" else " 过程=$summary")
                        )
                        syncHudOutput(forceSend = forceHudResend)
                        writeState(true)
                        return@post
                    }
                    currentLyrics = lyrics
                    lyricState = state
                    lyricMessage = message
                    cached = fromCache
                    matchSource = source
                    matchElapsedMs = elapsedMs.coerceAtLeast(0L)
                    matchSummary = summary
                    positionMs = currentEstimatedPositionMs()
                    currentWindow = lyrics?.window(positionMs)
                    val success = "ready" == lyricState || "instrumental" == lyricState
                    HudDiagnostics.emit(
                        "match",
                        if (success) "SUCCESS" else "FAILURE",
                        "匹配结束 状态=" + lyricState +
                            " 偏好来源=" + activeSource +
                            " 来源=" + (if (matchSource.isEmpty()) "none" else matchSource) +
                            " 缓存=" + fromCache +
                            " 忽略缓存=" + bypassCache +
                            " 耗时=" + matchElapsedMs + "ms" +
                            (if (matchSummary.isEmpty()) "" else " 过程=" + matchSummary)
                    )
                    syncHudOutput(forceSend = forceHudResend && "ready" == lyricState)
                    writeState(true)
                }
            }
        )
    }

    private fun syncHudOutput(forceSend: Boolean = false): Boolean {
        val currentDsi = dsi ?: return false
        val window = hudWindow()
        val track = currentTrack
        val shouldShow = track != null && shouldDisplayOnHud(lyricState, window)
        if (shouldShow) {
            currentDsi.update(
                track!!,
                positionMs,
                playing,
                window,
                durationMs,
                showIcon = showIcon,
                forceSend = forceSend
            )
            return recordHudVisibility(true, lyricState)
        }
        currentDsi.idle()
        return recordHudVisibility(false, HudDisplaySettings.hideReason(lyricState))
    }

    private fun recordHudVisibility(visible: Boolean, reason: String?): Boolean {
        val visibilityChanged = hudVisible != visible
        hudVisible = visible
        val normalizedReason = reason ?: ""
        if (visible == lastLoggedHudVisible && normalizedReason == lastLoggedHudReason) {
            return visibilityChanged
        }
        lastLoggedHudVisible = visible
        lastLoggedHudReason = normalizedReason
        if (visible) {
            HudDiagnostics.emit("hud_output", "SUCCESS", "HUD已显示歌词 内容状态=$normalizedReason")
        } else {
            HudDiagnostics.emit("hud_output", "SUCCESS", "HUD已隐藏不显示 原因=$normalizedReason")
        }
        return true
    }

    private fun hudWindow(): LrcLyrics.Window? {
        currentWindow?.let { return it }
        val track = currentTrack ?: return null
        if (lyricState == "instrumental") {
            val text = HudLyricsSettings.pureMusicText(context, track.title)
            if (text.isEmpty()) return null
            return LrcLyrics.Window(-1, text, "", "", true)
        }
        if (lyricState == "missing" || lyricState == "error") {
            val text = HudLyricsSettings.unmatchedText(context, track.title)
            if (text.isEmpty()) return null
            return LrcLyrics.Window(-1, text, "", "", true)
        }
        return null
    }

    private fun maybeRetryLyrics() {
        val track = currentTrack ?: return
        if (currentLyrics != null) return
        val searching = "searching" == lyricState
        val failed = "error" == lyricState
        if (!searching && !failed) return
        val now = SystemClock.elapsedRealtime()
        val delay = when {
            searching -> SEARCH_RETRY_DELAY_MS
            lyricRetryCount == 0 -> 60000L
            lyricRetryCount == 1 -> 120000L
            else -> 300000L
        }
        if (now - lastLyricAttempt < delay) return
        lastLyricAttempt = now
        lyricRetryCount++
        lyricState = "searching"
        lyricMessage = ""
        HudDiagnostics.emit(
            "retry", "START",
            "触发歌词重试 次数=$lyricRetryCount 等待阈值=${delay}ms"
        )
        requestLyrics(track)
        syncHudOutput()
        writeState(true)
    }

    private fun scheduleImmediatePoll() {
        if (closed.get()) return
        handler.post {
            if (closed.get() || immediatePollScheduled) return@post
            immediatePollScheduled = true
            handler.postDelayed(immediatePoll, IMMEDIATE_POLL_COALESCE_MS)
        }
    }

    private fun ensureSessionsListener() {
        if (sessionsListenerRegistered || sessionsListenerFailed) return
        val manager = sessionManager ?: return
        try {
            manager.addOnActiveSessionsChangedListener(
                sessionsListener,
                HudLyricsSettings.listenerComponent(context),
                handler
            )
            sessionsListenerRegistered = true
            HudDiagnostics.emit("session_listener", "SUCCESS", "已注册媒体会话事件监听")
        } catch (error: Throwable) {
            sessionsListenerFailed = true
            HudDiagnostics.emit(
                "session_listener", "FAILURE",
                "媒体会话监听降级为轮询：" + readable(error)
            )
        }
    }

    private fun observeController(nextController: MediaController?) {
        if (sameController(observedController, nextController)) return
        val previous = observedController
        if (previous != null) {
            try {
                previous.unregisterCallback(controllerCallback)
            } catch (_: Throwable) {
            }
        }
        observedController = nextController
        val current = observedController
        if (current != null) {
            try {
                current.registerCallback(controllerCallback, handler)
            } catch (_: Throwable) {
                observedController = null
            }
        }
    }

    private fun unregisterSessionListeners() {
        observeController(null)
        val manager = sessionManager
        if (sessionsListenerRegistered && manager != null) {
            try {
                manager.removeOnActiveSessionsChangedListener(sessionsListener)
            } catch (_: Throwable) {
            }
            sessionsListenerRegistered = false
        }
        sessionsListenerFailed = false
    }

    private fun updatePlaybackAnchor(
        state: PlaybackState?,
        isPlaying: Boolean,
        trackDurationMs: Long
    ) {
        val computed = clampPosition(playbackPosition(state, isPlaying), trackDurationMs)
        positionMs = computed
        positionBaseMs = computed
        positionBaseAt = SystemClock.elapsedRealtime()
        val speed = state?.playbackSpeed ?: 1f
        playbackSpeed = if (speed > 0f) speed else 1f
    }

    private fun currentEstimatedPositionMs(): Long {
        if (!playing || positionBaseAt <= 0L) return positionMs
        val elapsed = SystemClock.elapsedRealtime() - positionBaseAt
        if (elapsed <= 0L) return positionBaseMs
        val estimated = positionBaseMs + elapsed * playbackSpeed.toDouble()
        val raw = if (estimated > Long.MAX_VALUE) Long.MAX_VALUE else estimated.toLong()
        return clampPosition(raw, durationMs)
    }

    private fun track(controller: MediaController, metadata: MediaMetadata): HudTrack {
        val packageName = controller.packageName
        var title = string(metadata, MediaMetadata.METADATA_KEY_TITLE)
        if (title.isEmpty()) title = string(metadata, MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        var artist = string(metadata, MediaMetadata.METADATA_KEY_ARTIST)
        if (artist.isEmpty()) artist = string(metadata, MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        if (artist.isEmpty()) artist = string(metadata, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        if (artist.isEmpty()) {
            artist = string(metadata, MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION)
        }
        val album = string(metadata, MediaMetadata.METADATA_KEY_ALBUM)
        val duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)
        return HudTrack(packageName, appLabel(packageName), title, artist, album, duration)
    }

    private fun appLabel(packageName: String?): String {
        val key = packageName ?: ""
        val cachedLabel = labelCache[key]
        if (cachedLabel != null) return cachedLabel
        var label = key
        try {
            val info = context.packageManager.getApplicationInfo(key, 0)
            label = context.packageManager.getApplicationLabel(info).toString()
        } catch (_: Throwable) {
        }
        labelCache[key] = label
        return label
    }

    private fun writeState(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastWrite < 900L) return
        lastWrite = now
        try {
            var combinedError = lyricMessage
            if ("ready" == lyricState || "searching" == lyricState ||
                "waiting" == lyricState || "native" == lyricState ||
                "instrumental" == lyricState || "bluetooth" == lyricState
            ) {
                combinedError = dsiError
            } else if (combinedError.isEmpty()) {
                combinedError = dsiError
            }
            val window = currentWindow
            val track = currentTrack
            val runtime = JSONObject()
                .put("running", !closed.get())
                .put("phase", if (track == null) "idle" else "active")
                .put("dsiConnected", dsiConnected)
                .put("focusGranted", focusGranted)
                .put("targetPackage", track?.packageName ?: "")
                .put("appLabel", track?.appLabel ?: "")
                .put("songTitle", track?.title ?: "")
                .put("artist", track?.artist ?: "")
                .put("album", track?.album ?: "")
                .put("lyricState", lyricState)
                .put("currentLyric", window?.current ?: "")
                .put("nextLyric", window?.next ?: "")
                .put("next2Lyric", window?.next2 ?: "")
                .put("cached", cached)
                .put("hudVisible", hudVisible)
                .put("matchElapsedMs", matchElapsedMs)
                .put("matchSource", matchSource)
                .put("matchSummary", matchSummary)
                .put("lyricsMessage", lyricMessage)
                .put("dsiError", dsiError)
                .put("lastError", combinedError)
            HudLyricsSettings.writeRuntime(context, runtime)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val NATIVE_QQ_MUSIC = "com.tinnove.qqmusic"
        private const val MEDIA_GONE_GRACE_MS = 2500L
        private const val IMMEDIATE_POLL_COALESCE_MS = 25L
        private const val SEARCH_RETRY_DELAY_MS = 12000L

        fun shouldDisplayOnHud(lyricState: String?, window: LrcLyrics.Window?): Boolean =
            HudDisplaySettings.shouldDisplayOnHud(lyricState, window)

        internal fun shouldPreserveFallbackLyrics(
            resultState: String?,
            hasFallbackLyrics: Boolean
        ): Boolean = hasFallbackLyrics && resultState == "error"

        fun isBluetooth(
            controller: MediaController?,
            packageName: String?,
            appLabel: String?
        ): Boolean {
            if (packageName != null) {
                val pkg = packageName.lowercase(Locale.ROOT)
                if ("com.android.bluetooth" == pkg ||
                    pkg.contains("bluetooth") ||
                    pkg.contains("btmusic") ||
                    pkg.endsWith(".bt") ||
                    pkg.contains(".bt.")
                ) {
                    return true
                }
            }
            if (appLabel != null) {
                val label = appLabel.lowercase(Locale.ROOT)
                if (label.contains("蓝牙") || label.contains("bluetooth")) return true
            }
            if (controller != null) {
                try {
                    val lowerTag = controller.tag.lowercase(Locale.ROOT)
                    if (lowerTag.contains("bluetooth") ||
                        lowerTag.contains("avrcp") ||
                        lowerTag.contains("a2dp")
                    ) {
                        return true
                    }
                } catch (_: Throwable) {
                }
            }
            return false
        }

        private fun string(metadata: MediaMetadata, key: String): String {
            return try {
                val value = metadata.getText(key)
                if (value == null) "" else value.toString()
            } catch (_: Throwable) {
                ""
            }
        }

        private fun playbackPosition(state: PlaybackState?, isPlaying: Boolean): Long {
            if (state == null) return 0L
            val base = state.position
            if (base < 0) return 0L
            if (!isPlaying) return base
            val speed = state.playbackSpeed
            val updated = state.lastPositionUpdateTime
            if (speed <= 0f || updated <= 0L) return base
            val elapsed = SystemClock.elapsedRealtime() - updated
            if (elapsed <= 0L) return base
            val estimated = base + elapsed * speed.toDouble()
            return if (estimated > Long.MAX_VALUE) Long.MAX_VALUE else estimated.toLong()
        }

        private fun clampPosition(position: Long, duration: Long): Long {
            if (duration <= 0) return Math.max(0L, position)
            return Math.max(0L, Math.min(position, duration))
        }

        private fun sameController(first: MediaController?, second: MediaController?): Boolean {
            if (first === second) return true
            if (first == null || second == null) return false
            return try {
                first.sessionToken == second.sessionToken
            } catch (_: Throwable) {
                false
            }
        }

        private fun readable(error: Throwable): String {
            if (error is SecurityException) return "媒体读取权限已关闭"
            val message = error.message
            if (message.isNullOrEmpty()) return error.javaClass.simpleName
            return error.javaClass.simpleName + " " + message
        }
    }
}
