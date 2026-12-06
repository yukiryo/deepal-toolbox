package dev.deepal.toolbox.hud

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class DsiController(sourceContext: Context, private val listener: Listener) {
    fun interface Listener {
        fun onState(connected: Boolean, focusGranted: Boolean, error: String?)
    }

    private val context: Context = sourceContext.applicationContext
    private val thread: HandlerThread = HandlerThread("hud-lyrics-dsi").apply { start() }
    private val handler: Handler = Handler(thread.looper)
    private val closed = AtomicBoolean()
    private val packageName: String = this.context.packageName

    private var client: InCallDsiClient? = null
    private var connected = false
    private var mediaCallbackRegistered = false
    private var focusGranted = false
    private var wantActive = false
    private var fatal = false
    private var lastError = ""
    private var lastLoggedConnectError = ""
    private var lastConnectAttempt = 0L
    private var lastFocusRequest = 0L
    private var lastSend = 0L
    private var reconnectIndex = 0
    private var focusRetryIndex = 0
    private var nextSourceId = 100001
    private var sourceId = 0
    private var sourceTrackKey = ""
    private var lastAlbumKey = ""
    private var sentSourceType = -1
    private var latest: TrackState? = null
    private val requestGeneration = AtomicLong()

    fun update(
        track: HudTrack,
        positionMs: Long,
        playing: Boolean,
        window: LrcLyrics.Window?,
        durationMs: Long,
        showIcon: Boolean = true,
        forceSend: Boolean = false
    ) {
        if (closed.get()) return
        requestGeneration.incrementAndGet()
        val state = TrackState(track, positionMs, playing, window, durationMs, showIcon)
        handler.post { applyState(state, forceSend) }
    }

    fun forceReconnect() {
        if (closed.get()) return
        handler.post {
            if (closed.get()) return@post
            val current = client
            if (current != null) {
                try {
                    if (mediaCallbackRegistered) current.unregisterMediaCallback()
                    if (focusGranted) current.abandonFocus(packageName)
                } catch (_: Throwable) {
                }
            }
            releaseClient()
            connected = false
            mediaCallbackRegistered = false
            focusGranted = false
            fatal = false
            lastError = ""
            lastLoggedConnectError = ""
            reconnectIndex = 0
            focusRetryIndex = 0
            lastConnectAttempt = 0L
            lastFocusRequest = 0L
            lastSend = 0L
            sourceTrackKey = ""
            sourceId = 0
            lastAlbumKey = ""
            sentSourceType = -1
            HudDiagnostics.emit("dsi_reconnect", "START", "手动刷新重置并重连仪表通道与 HUD 焦点")
            val state = latest
            if (wantActive && state != null) {
                applyState(state, forceSend = true)
            } else {
                notifyState()
            }
        }
    }

    fun idle() {
        if (closed.get()) return
        val request = requestGeneration.incrementAndGet()
        handler.post {
            if (request != requestGeneration.get()) return@post
            clearAndRelease()
        }
    }

    fun close(done: Runnable?) {
        if (!closed.compareAndSet(false, true)) {
            done?.run()
            return
        }
        handler.post {
            clearAndRelease()
            releaseClient()
            notifyState()
            done?.run()
            thread.quitSafely()
        }
    }

    private fun applyState(state: TrackState, forceSend: Boolean = false) {
        if (closed.get()) return
        val previous = if (forceSend) null else latest
        latest = state
        wantActive = true
        if (forceSend) {
            lastSend = 0L
        }
        val now = SystemClock.elapsedRealtime()
        if (!connected) {
            connectIfDue(now)
        }
        if (connected && client != null && !mediaCallbackRegistered) {
            mediaCallbackRegistered = client?.registerMediaCallback() ?: false
            if (!mediaCallbackRegistered) {
                lastError = "仪表媒体回调注册失败"
                resetConnection()
            } else {
                lastFocusRequest = 0L
                focusRetryIndex = 0
                requestFocusIfDue(now)
            }
        }
        if (mediaCallbackRegistered && !focusGranted) {
            requestFocusIfDue(now)
        }
        if (connected && mediaCallbackRegistered && focusGranted) {
            sendIfDue(state, previous, now)
        }
        notifyState()
    }

    private fun connectIfDue(now: Long) {
        if (fatal) return
        val delay = RECONNECT_DELAYS[minOf(reconnectIndex, RECONNECT_DELAYS.size - 1)]
        if (lastConnectAttempt > 0L && now - lastConnectAttempt < delay) return
        lastConnectAttempt = now
        releaseClient()
        val next = InCallDsiClient(object : InCallDsiClient.Listener {
            override fun onLog(message: String) {
                if (message.isNotEmpty()) {
                    lastError = message
                    notifyState()
                }
            }

            override fun onMediaStatus(status: Int) {
            }

            override fun onMediaInfo(info: String?) {
            }

            override fun onFocusChange(focus: Int) {
                handler.post {
                    if (closed.get()) return@post
                    val previousFocus = focusGranted
                    focusGranted = focus == 1
                    if (previousFocus != focusGranted) {
                        HudDiagnostics.emit(
                            "dsi_focus",
                            if (focusGranted) "SUCCESS" else "FAILURE",
                            "焦点变化=" + focus + " 已获得=" + focusGranted
                        )
                    }
                    if (focusGranted) {
                        lastError = ""
                        focusRetryIndex = 0
                        lastSend = 0L
                        latest?.let { sendIfDue(it, null, SystemClock.elapsedRealtime()) }
                    } else if (wantActive) {
                        lastFocusRequest = SystemClock.elapsedRealtime()
                        focusRetryIndex = minOf(focusRetryIndex + 1, FOCUS_DELAYS.size - 1)
                    }
                    notifyState()
                }
            }

            override fun onBinderDied() {
                handler.post {
                    if (closed.get()) return@post
                    lastError = "仪表通道已断开"
                    HudDiagnostics.emit("dsi_binder", "FAILURE", "仪表通道已断开")
                    resetConnection()
                    notifyState()
                }
            }
        })
        val ok = next.connect()
        if (!ok) {
            next.close()
            reconnectIndex = minOf(reconnectIndex + 1, RECONNECT_DELAYS.size - 1)
            if (lastError.isEmpty()) lastError = "仪表通道未连接"
            if (lastError != lastLoggedConnectError) {
                lastLoggedConnectError = lastError
                HudDiagnostics.emit("dsi_connect", "FAILURE", lastError)
            }
            notifyState()
            return
        }
        client = next
        connected = true
        mediaCallbackRegistered = false
        focusGranted = false
        reconnectIndex = 0
        lastError = ""
        lastLoggedConnectError = ""
        HudDiagnostics.emit("dsi_connect", "SUCCESS", "仪表通道已连接")
        notifyState()
    }

    private fun requestFocusIfDue(now: Long) {
        val current = client
        if (current == null || !connected || fatal) return
        val delay = if (focusRetryIndex == 0) {
            5000L
        } else {
            FOCUS_DELAYS[minOf(focusRetryIndex - 1, FOCUS_DELAYS.size - 1)]
        }
        if (lastFocusRequest > 0L && now - lastFocusRequest < delay) return
        lastFocusRequest = now
        val requested = current.requestFocus(packageName)
        if (!requested) {
            lastError = "HUD 焦点申请失败"
            resetConnection()
        } else {
            focusRetryIndex = maxOf(1, focusRetryIndex)
        }
        notifyState()
    }

    private fun sendIfDue(state: TrackState, previous: TrackState?, now: Long) {
        val current = client
        if (current == null || !connected || !mediaCallbackRegistered || !focusGranted) return
        val trackChanged = state.track.key() != sourceTrackKey
        val lineChanged = !sameWindow(previous?.window, state.window)
        val playChanged = previous == null || previous.playing != state.playing
        val targetSourceType = DsiMediaPayload.sourceType(state.showIcon)
        val iconChanged = (sentSourceType != -1 && sentSourceType != targetSourceType) ||
            (previous != null && previous.showIcon != state.showIcon)
        val interval = if (state.playing) 1000L else 2500L
        if (!trackChanged && !lineChanged && !playChanged && !iconChanged && now - lastSend < interval) return

        if (trackChanged || iconChanged) {
            sourceTrackKey = state.track.key()
            sourceId = nextSourceId++
            if (nextSourceId > 2000000000) nextSourceId = 100001
            lastAlbumKey = ""
        }
        if (sourceId <= 0) {
            sourceId = nextSourceId++
        }
        val playStatus = if (state.playing) 2 else 1
        val json = DsiMediaPayload.song(sourceId, state.track, state.window, playStatus, state.showIcon)
        val sent = current.sendMediaSource(json)
        if (!sent) {
            lastError = "歌词发送失败，正在重试"
            resetConnection()
            notifyState()
            return
        }
        sentSourceType = targetSourceType
        current.sendMediaPlayTime(
            sourceId, clampInt(state.positionMs), clampInt(state.durationMs)
        )
        val albumKey = state.track.key()
        if (albumKey != lastAlbumKey) {
            current.sendMediaAlbum(sourceId, "", "")
            lastAlbumKey = albumKey
        }
        lastSend = now
        if (lastError.isNotEmpty()) {
            lastError = ""
            notifyState()
        }
    }

    private fun clearAndRelease() {
        if (client == null && !connected && !wantActive && !focusGranted &&
            !mediaCallbackRegistered && latest == null
        ) {
            return
        }
        val current = client
        if (current != null && connected) {
            if (focusGranted && mediaCallbackRegistered) {
                current.sendMediaSource(DsiMediaPayload.clear())
                current.sendMediaPlayTime(0, 0, 0)
                current.sendMediaAlbum(0, "", "")
            }
            if (mediaCallbackRegistered) current.unregisterMediaCallback()
            current.abandonFocus(packageName)
        }
        wantActive = false
        focusGranted = false
        mediaCallbackRegistered = false
        sourceTrackKey = ""
        sourceId = 0
        lastAlbumKey = ""
        sentSourceType = -1
        lastSend = 0L
        latest = null
        lastConnectAttempt = 0L
        lastFocusRequest = 0L
        reconnectIndex = 0
        focusRetryIndex = 0
        releaseClient()
        HudDiagnostics.emit("dsi_clear", "SUCCESS", "已清除 HUD 显示并释放仪表焦点")
        notifyState()
    }

    private fun resetConnection() {
        val current = client
        if (current != null) {
            try {
                if (mediaCallbackRegistered) current.unregisterMediaCallback()
                if (focusGranted) current.abandonFocus(packageName)
            } catch (_: Throwable) {
            }
        }
        releaseClient()
        connected = false
        mediaCallbackRegistered = false
        focusGranted = false
        sourceTrackKey = ""
        sourceId = 0
        lastAlbumKey = ""
        sentSourceType = -1
        lastSend = 0L
        lastConnectAttempt = 0L
        reconnectIndex = minOf(reconnectIndex + 1, RECONNECT_DELAYS.size - 1)
        notifyState()
    }

    private fun releaseClient() {
        val current = client
        if (current != null) {
            try {
                current.close()
            } catch (_: Throwable) {
            }
        }
        client = null
        connected = false
    }

    private fun notifyState() {
        try {
            listener.onState(connected && mediaCallbackRegistered, focusGranted, lastError)
        } catch (_: Throwable) {
        }
    }

    private class TrackState(
        val track: HudTrack,
        val positionMs: Long,
        val playing: Boolean,
        val window: LrcLyrics.Window?,
        val durationMs: Long,
        val showIcon: Boolean
    )

    private companion object {
        private val RECONNECT_DELAYS = longArrayOf(1000L, 2000L, 5000L, 15000L, 30000L)
        private val FOCUS_DELAYS = longArrayOf(5000L, 15000L, 30000L)

        private fun clampInt(value: Long): Int {
            if (value <= 0L) return 0
            return if (value > Int.MAX_VALUE) Int.MAX_VALUE else value.toInt()
        }

        private fun sameWindow(first: LrcLyrics.Window?, second: LrcLyrics.Window?): Boolean {
            if (first === second) return true
            if (first == null || second == null) return false
            return first.index == second.index &&
                first.hasLyrics == second.hasLyrics &&
                first.current == second.current &&
                first.next == second.next &&
                first.next2 == second.next2
        }
    }
}
