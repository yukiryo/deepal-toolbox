package dev.deepal.toolbox.hud;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class HudLyricEngine {
    private static final String NATIVE_QQ_MUSIC = "com.tinnove.qqmusic";
    private static final long MEDIA_GONE_GRACE_MS = 2500L;
    private static final long IMMEDIATE_POLL_COALESCE_MS = 25L;
    private static final long SEARCH_RETRY_DELAY_MS = 12000L;

    private final Context context;
    private final Runnable onAccessLost;
    private final HandlerThread thread;
    private final Handler handler;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Map<String, String> labelCache = new HashMap<>();

    private MediaSessionManager sessionManager;
    private boolean sessionsListenerRegistered;
    private boolean sessionsListenerFailed;
    private MediaController observedController;
    private boolean immediatePollScheduled;
    private LyricProvider provider;
    private DsiController dsi;
    private HudTrack currentTrack;
    private LrcLyrics currentLyrics;
    private LrcLyrics.Window currentWindow;
    private String lyricState = "waiting";
    private String lyricMessage = "";
    private String dsiError = "";
    private boolean cached;
    private boolean playing;
    private boolean dsiConnected;
    private boolean focusGranted;
    private boolean nativeHudActive;
    private boolean hudVisible;
    private boolean lastLoggedHudVisible;
    private String lastLoggedHudReason = "";
    private long matchElapsedMs;
    private String matchSource = "";
    private String matchSummary = "";
    private long positionMs;
    private long durationMs;
    private long positionBaseMs;
    private long positionBaseAt;
    private float playbackSpeed = 1f;
    private long lastSeen;
    private long lastWrite;
    private long lastAccessCheck;
    private long lastLyricAttempt;
    private int lyricRetryCount;
    private String requestedLyricsKey = "";
    private boolean accessLostReported;

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            controllers -> scheduleImmediatePoll();

    private final MediaController.Callback controllerCallback = new MediaController.Callback() {
        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            scheduleImmediatePoll();
        }

        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            scheduleImmediatePoll();
        }

        @Override
        public void onSessionDestroyed() {
            scheduleImmediatePoll();
        }
    };

    private final Runnable immediatePoll = new Runnable() {
        @Override
        public void run() {
            immediatePollScheduled = false;
            if (closed.get()) return;
            try {
                poll();
            } catch (Throwable error) {
                dsiError = readable(error);
                writeState(true);
            }
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (closed.get()) return;
            try {
                poll();
            } catch (Throwable error) {
                dsiError = readable(error);
                writeState(true);
            } finally {
                if (!closed.get()) handler.postDelayed(this, 500L);
            }
        }
    };

    HudLyricEngine(Context context, Runnable onAccessLost) {
        this.context = context.getApplicationContext();
        this.onAccessLost = onAccessLost;
        thread = new HandlerThread("hud-lyrics-engine");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    void start() {
        handler.post(() -> {
            if (closed.get()) return;
            sessionManager =
                    (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            provider = new LyricProvider(context);
            dsi = new DsiController(context, (connected, hasFocus, error) ->
                    handler.post(() -> {
                        dsiConnected = connected;
                        focusGranted = hasFocus;
                        if (error != null && error.length() > 0) dsiError = error;
                        else if (connected) dsiError = "";
                        writeState(true);
                    }));
            handler.removeCallbacks(tick);
            handler.post(tick);
        });
    }

    void close() {
        if (!closed.compareAndSet(false, true)) return;
        handler.removeCallbacksAndMessages(null);
        final CountDownLatch latch = new CountDownLatch(1);
        handler.post(() -> {
            unregisterSessionListeners();
            if (dsi != null) {
                dsi.close(latch::countDown);
            } else {
                latch.countDown();
            }
        });
        try {
            latch.await(1200L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (provider != null) provider.close();
        HudLyricsSettings.writeStopped(context, dsiError);
        thread.quitSafely();
    }

    private void poll() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastAccessCheck > 1000L) {
            lastAccessCheck = now;
            if (!HudLyricsSettings.notificationAccess(context)) {
                unregisterSessionListeners();
                if (provider != null) provider.cancelActive();
                if (dsi != null) dsi.idle();
                lyricState = "blocked";
                lyricMessage = "需要允许工具箱读取正在播放的音乐";
                dsiError = lyricMessage;
                recordHudVisibility(false, "blocked");
                writeState(true);
                if (!accessLostReported) {
                    accessLostReported = true;
                    onAccessLost.run();
                }
                return;
            }
        }
        if (sessionManager == null) {
            sessionManager =
                    (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (sessionManager == null) return;
        }
        ensureSessionsListener();

        List<MediaController> controllers;
        try {
            controllers = sessionManager.getActiveSessions(
                    HudLyricsSettings.listenerComponent(context));
        } catch (SecurityException denied) {
            unregisterSessionListeners();
            if (provider != null) provider.cancelActive();
            if (dsi != null) dsi.idle();
            lyricState = "blocked";
            lyricMessage = "媒体读取权限已关闭";
            dsiError = lyricMessage;
            recordHudVisibility(false, "blocked");
            writeState(true);
            if (!accessLostReported) {
                accessLostReported = true;
                onAccessLost.run();
            }
            return;
        } catch (Throwable error) {
            dsiError = "读取媒体会话失败：" + readable(error);
            writeState(false);
            return;
        }

        MediaController playingController = null;
        MediaController pausedController = null;
        HudTrack playingTrack = null;
        HudTrack pausedTrack = null;
        nativeHudActive = false;
        boolean bluetoothPlaying = false;
        boolean bluetoothPaused = false;
        HudTrack bluetoothTrack = null;
        for (MediaController controller : controllers) {
            try {
                String packageName = controller.getPackageName();
                if (packageName == null || packageName.equals(context.getPackageName())) continue;
                PlaybackState playback = controller.getPlaybackState();
                MediaMetadata metadata = controller.getMetadata();
                if (metadata == null) continue;
                HudTrack track = track(controller, metadata);
                if (!track.isUsable()) continue;
                boolean isPlaying = playback != null && (
                        playback.getState() == PlaybackState.STATE_PLAYING
                                || playback.getState() == PlaybackState.STATE_BUFFERING
                                || playback.getState() == PlaybackState.STATE_CONNECTING);
                boolean isPaused = playback != null
                        && playback.getState() == PlaybackState.STATE_PAUSED;
                if (NATIVE_QQ_MUSIC.equals(packageName)) {
                    if (isPlaying || isPaused) nativeHudActive = true;
                    continue;
                }
                if (isBluetooth(controller, packageName, track.appLabel)) {
                    if (isPlaying) {
                        bluetoothPlaying = true;
                        bluetoothTrack = track;
                    } else if (isPaused && bluetoothTrack == null) {
                        bluetoothPaused = true;
                        bluetoothTrack = track;
                    }
                    continue;
                }
                if (isPlaying && playingController == null) {
                    playingController = controller;
                    playingTrack = track;
                } else if (isPaused && (pausedController == null
                        || playback.getLastPositionUpdateTime()
                        > pausedController.getPlaybackState().getLastPositionUpdateTime())) {
                    pausedController = controller;
                    pausedTrack = track;
                }
            } catch (Throwable ignored) {
            }
        }

        if (bluetoothPlaying) {
            if (currentTrack != null && (bluetoothTrack == null || !currentTrack.key().equals(bluetoothTrack.key()))) {
                currentLyrics = null;
                currentWindow = null;
                cached = false;
                positionMs = 0;
                durationMs = 0;
                matchElapsedMs = 0;
                matchSource = "";
                matchSummary = "";
            }
            observeController(null);
            if (provider != null) provider.cancelActive();
            boolean stateChanged = !"bluetooth".equals(lyricState)
                    || !"正在使用蓝牙播放，HUD 已主动避让".equals(lyricMessage);
            currentTrack = bluetoothTrack;
            playing = false;
            dsi.idle();
            boolean hudChanged = recordHudVisibility(false, "bluetooth");
            lyricState = "bluetooth";
            lyricMessage = "正在使用蓝牙播放，HUD 已主动避让";
            writeState(stateChanged || hudChanged);
            return;
        }

        if (playingController != null && playingTrack != null) {
            observeController(playingController);
            PlaybackState state = playingController.getPlaybackState();
            durationMs = playingTrack.durationMs;
            updatePlaybackAnchor(state, true, durationMs);
            playing = true;
            lastSeen = now;
            boolean trackChanged = updateTrack(playingTrack);
            boolean hudChanged = syncHudOutput();
            writeState(trackChanged || hudChanged);
            return;
        }
        if (pausedController != null && pausedTrack != null) {
            observeController(pausedController);
            PlaybackState state = pausedController.getPlaybackState();
            durationMs = pausedTrack.durationMs;
            updatePlaybackAnchor(state, false, durationMs);
            playing = false;
            lastSeen = now;
            boolean trackChanged = updateTrack(pausedTrack);
            boolean hudChanged = syncHudOutput();
            writeState(trackChanged || hudChanged);
            return;
        }

        if (playingController == null && pausedController == null && bluetoothPaused) {
            if (currentTrack != null && (bluetoothTrack == null || !currentTrack.key().equals(bluetoothTrack.key()))) {
                currentLyrics = null;
                currentWindow = null;
                cached = false;
                positionMs = 0;
                durationMs = 0;
                matchElapsedMs = 0;
                matchSource = "";
                matchSummary = "";
            }
            observeController(null);
            if (provider != null) provider.cancelActive();
            boolean stateChanged = !"bluetooth".equals(lyricState)
                    || !"蓝牙音乐已暂停".equals(lyricMessage);
            currentTrack = bluetoothTrack;
            playing = false;
            dsi.idle();
            boolean hudChanged = recordHudVisibility(false, "bluetooth");
            lyricState = "bluetooth";
            lyricMessage = "蓝牙音乐已暂停";
            writeState(stateChanged || hudChanged);
            return;
        }

        if (currentTrack != null && now - lastSeen <= MEDIA_GONE_GRACE_MS) {
            writeState(false);
            return;
        }
        boolean hudChanged = false;
        boolean clearedTrack = false;
        if (currentTrack != null) {
            clearedTrack = true;
            observeController(null);
            if (provider != null) provider.cancelActive();
            currentTrack = null;
            currentLyrics = null;
            currentWindow = null;
            cached = false;
            positionMs = 0;
            durationMs = 0;
            matchElapsedMs = 0;
            matchSource = "";
            matchSummary = "";
            playing = false;
            dsi.idle();
            hudChanged = recordHudVisibility(false, nativeHudActive ? "native" : "idle");
        }
        String nextState = nativeHudActive ? "native" : "waiting";
        boolean stateChanged = clearedTrack || !nextState.equals(lyricState);
        lyricState = nextState;
        lyricMessage = nativeHudActive ? "车机 QQ 音乐正在使用原生 HUD 歌词" : "";
        writeState(stateChanged || hudChanged);
    }

    private boolean updateTrack(HudTrack track) {
        if (currentTrack != null && currentTrack.key().equals(track.key())) {
            if (track.durationMs <= 0L && currentTrack.durationMs > 0L) {
                track = new HudTrack(track.packageName, track.appLabel,
                        track.title, track.artist, track.album, currentTrack.durationMs);
                durationMs = currentTrack.durationMs;
            }
            currentTrack = track;
            boolean changed = false;
            if (currentLyrics != null) {
                currentWindow = currentLyrics.window(positionMs);
            } else if (!"ready".equals(lyricState)
                    && !track.lyricsKey().equals(requestedLyricsKey)) {
                if (applyMemoryCache(track)) return true;
                lastLyricAttempt = SystemClock.elapsedRealtime();
                lyricRetryCount = 0;
                lyricState = "searching";
                lyricMessage = "";
                matchElapsedMs = 0;
                matchSource = "";
                matchSummary = "";
                requestLyrics(track);
                changed = true;
            }
            maybeRetryLyrics();
            return changed;
        }
        currentTrack = track;
        currentLyrics = null;
        currentWindow = null;
        cached = false;
        matchElapsedMs = 0;
        matchSource = "";
        matchSummary = "";
        if (applyMemoryCache(track)) {
            return true;
        }
        lyricState = "searching";
        lyricMessage = "";
        lastLyricAttempt = SystemClock.elapsedRealtime();
        lyricRetryCount = 0;
        requestedLyricsKey = "";
        requestLyrics(track);
        return true;
    }

    private boolean applyMemoryCache(HudTrack track) {
        if (provider == null) return false;
        LyricProvider.CacheHit hit = provider.peekMemory(track);
        if (hit == null) return false;
        requestedLyricsKey = track.lyricsKey();
        currentLyrics = hit.lyrics;
        lyricState = hit.state;
        lyricMessage = hit.message;
        cached = true;
        matchSource = hit.source;
        matchElapsedMs = 0L;
        matchSummary = hit.summary;
        currentWindow = currentLyrics == null ? null : currentLyrics.window(positionMs);
        HudDiagnostics.emit("match", "SUCCESS",
                "歌词命中内存缓存 状态=" + lyricState + " 耗时=0ms");
        return true;
    }

    private void requestLyrics(HudTrack track) {
        final String lyricsKey = track.lyricsKey();
        final String trackKey = track.key();
        requestedLyricsKey = lyricsKey;
        HudDiagnostics.emit("match", "START",
                "开始匹配歌词 有时长=" + (track.durationMs > 0L)
                        + " 有歌手=" + !track.artist.isEmpty());
        if (provider != null) {
            provider.request(track, (key, lyrics, state, message, fromCache,
                                     source, elapsedMs, summary) ->
                    handler.post(() -> {
                        if (closed.get() || currentTrack == null
                                || !trackKey.equals(currentTrack.key())) return;
                        currentLyrics = lyrics;
                        lyricState = state;
                        lyricMessage = message == null ? "" : message;
                        cached = fromCache;
                        matchSource = source == null ? "" : source;
                        matchElapsedMs = Math.max(0L, elapsedMs);
                        matchSummary = summary == null ? "" : summary;
                        positionMs = currentEstimatedPositionMs();
                        currentWindow = lyrics == null ? null : lyrics.window(positionMs);
                        boolean success = "ready".equals(lyricState)
                                || "instrumental".equals(lyricState);
                        HudDiagnostics.emit("match", success ? "SUCCESS" : "FAILURE",
                                "匹配结束 状态=" + lyricState
                                        + " 来源=" + (matchSource.isEmpty() ? "none" : matchSource)
                                        + " 缓存=" + fromCache
                                        + " 耗时=" + matchElapsedMs + "ms"
                                        + (matchSummary.isEmpty() ? "" : " 过程=" + matchSummary));
                        syncHudOutput();
                        writeState(true);
                    }));
        }
    }

    static boolean shouldDisplayOnHud(String lyricState, LrcLyrics.Window window) {
        return HudDisplaySettings.shouldDisplayOnHud(lyricState, window);
    }

    private boolean syncHudOutput() {
        if (dsi == null) return false;
        LrcLyrics.Window window = hudWindow();
        boolean shouldShow = currentTrack != null && shouldDisplayOnHud(lyricState, window);
        if (shouldShow) {
            dsi.update(currentTrack, positionMs, playing, window, durationMs);
            return recordHudVisibility(true, lyricState);
        } else {
            dsi.idle();
            return recordHudVisibility(false, HudDisplaySettings.hideReason(lyricState));
        }
    }

    private boolean recordHudVisibility(boolean visible, String reason) {
        boolean visibilityChanged = hudVisible != visible;
        hudVisible = visible;
        String normalizedReason = reason == null ? "" : reason;
        if (visible == lastLoggedHudVisible && normalizedReason.equals(lastLoggedHudReason)) {
            return visibilityChanged;
        }
        lastLoggedHudVisible = visible;
        lastLoggedHudReason = normalizedReason;
        if (visible) {
            HudDiagnostics.emit("hud_output", "SUCCESS",
                    "HUD已显示歌词 内容状态=" + normalizedReason);
        } else {
            HudDiagnostics.emit("hud_output", "SUCCESS",
                    "HUD已隐藏不显示 原因=" + normalizedReason);
        }
        return true;
    }

    private LrcLyrics.Window hudWindow() {
        if (currentWindow != null) return currentWindow;
        if (currentTrack == null) return null;
        if ("instrumental".equals(lyricState)) {
            String text = HudLyricsSettings.pureMusicText(context, currentTrack.title);
            if (text == null || text.length() == 0) return null;
            return new LrcLyrics.Window(-1, text, "", "", true);
        }
        if ("missing".equals(lyricState) || "error".equals(lyricState)) {
            String text = HudLyricsSettings.unmatchedText(context, currentTrack.title);
            if (text == null || text.length() == 0) return null;
            return new LrcLyrics.Window(-1, text, "", "", true);
        }
        return null;
    }

    private void maybeRetryLyrics() {
        if (currentTrack == null || currentLyrics != null) return;
        boolean searching = "searching".equals(lyricState);
        boolean failed = "error".equals(lyricState);
        if (!searching && !failed) return;
        long now = SystemClock.elapsedRealtime();
        long delay = searching ? SEARCH_RETRY_DELAY_MS
                : lyricRetryCount == 0 ? 60000L
                : lyricRetryCount == 1 ? 120000L : 300000L;
        if (now - lastLyricAttempt < delay) return;
        lastLyricAttempt = now;
        lyricRetryCount++;
        lyricState = "searching";
        lyricMessage = "";
        HudDiagnostics.emit("retry", "START",
                "触发歌词重试 次数=" + lyricRetryCount + " 等待阈值=" + delay + "ms");
        requestLyrics(currentTrack);
        syncHudOutput();
        writeState(true);
    }

    private void scheduleImmediatePoll() {
        if (closed.get()) return;
        handler.post(() -> {
            if (closed.get() || immediatePollScheduled) return;
            immediatePollScheduled = true;
            handler.postDelayed(immediatePoll, IMMEDIATE_POLL_COALESCE_MS);
        });
    }

    private void ensureSessionsListener() {
        if (sessionsListenerRegistered || sessionsListenerFailed || sessionManager == null) return;
        try {
            sessionManager.addOnActiveSessionsChangedListener(
                    sessionsListener,
                    HudLyricsSettings.listenerComponent(context),
                    handler);
            sessionsListenerRegistered = true;
            HudDiagnostics.emit("session_listener", "SUCCESS", "已注册媒体会话事件监听");
        } catch (Throwable error) {
            sessionsListenerFailed = true;
            HudDiagnostics.emit("session_listener", "FAILURE",
                    "媒体会话监听降级为轮询：" + readable(error));
        }
    }

    private void observeController(MediaController nextController) {
        if (sameController(observedController, nextController)) return;
        if (observedController != null) {
            try {
                observedController.unregisterCallback(controllerCallback);
            } catch (Throwable ignored) {
            }
        }
        observedController = nextController;
        if (observedController != null) {
            try {
                observedController.registerCallback(controllerCallback, handler);
            } catch (Throwable ignored) {
                observedController = null;
            }
        }
    }

    private void unregisterSessionListeners() {
        observeController(null);
        if (sessionsListenerRegistered && sessionManager != null) {
            try {
                sessionManager.removeOnActiveSessionsChangedListener(sessionsListener);
            } catch (Throwable ignored) {
            }
            sessionsListenerRegistered = false;
        }
        sessionsListenerFailed = false;
    }

    private static boolean sameController(MediaController first, MediaController second) {
        if (first == second) return true;
        if (first == null || second == null) return false;
        try {
            return first.getSessionToken() != null
                    && first.getSessionToken().equals(second.getSessionToken());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void updatePlaybackAnchor(PlaybackState state, boolean isPlaying, long trackDurationMs) {
        long computed = clampPosition(playbackPosition(state, isPlaying), trackDurationMs);
        positionMs = computed;
        positionBaseMs = computed;
        positionBaseAt = SystemClock.elapsedRealtime();
        float speed = state == null ? 1f : state.getPlaybackSpeed();
        playbackSpeed = speed > 0f ? speed : 1f;
    }

    private long currentEstimatedPositionMs() {
        if (!playing || positionBaseAt <= 0L) return positionMs;
        long elapsed = SystemClock.elapsedRealtime() - positionBaseAt;
        if (elapsed <= 0L) return positionBaseMs;
        double estimated = positionBaseMs + elapsed * (double) playbackSpeed;
        long raw = estimated > Long.MAX_VALUE ? Long.MAX_VALUE : (long) estimated;
        return clampPosition(raw, durationMs);
    }

    static boolean isBluetooth(MediaController controller, String packageName, String appLabel) {
        if (packageName != null) {
            String pkg = packageName.toLowerCase(Locale.ROOT);
            if ("com.android.bluetooth".equals(pkg)
                    || pkg.contains("bluetooth")
                    || pkg.contains("btmusic")
                    || pkg.endsWith(".bt")
                    || pkg.contains(".bt.")) {
                return true;
            }
        }
        if (appLabel != null) {
            String label = appLabel.toLowerCase(Locale.ROOT);
            if (label.contains("蓝牙") || label.contains("bluetooth")) {
                return true;
            }
        }
        if (controller != null) {
            try {
                String tag = controller.getTag();
                if (tag != null) {
                    String lowerTag = tag.toLowerCase(Locale.ROOT);
                    if (lowerTag.contains("bluetooth") || lowerTag.contains("avrcp") || lowerTag.contains("a2dp")) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private HudTrack track(MediaController controller, MediaMetadata metadata) {
        String packageName = controller.getPackageName();
        String title = string(metadata, MediaMetadata.METADATA_KEY_TITLE);
        if (title.length() == 0) title = string(metadata, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        String artist = string(metadata, MediaMetadata.METADATA_KEY_ARTIST);
        if (artist.length() == 0) artist = string(metadata, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        if (artist.length() == 0) artist = string(metadata, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        if (artist.length() == 0) artist = string(metadata, MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION);
        String album = string(metadata, MediaMetadata.METADATA_KEY_ALBUM);
        long duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
        return new HudTrack(packageName, appLabel(packageName), title, artist, album, duration);
    }

    private static String string(MediaMetadata metadata, String key) {
        try {
            CharSequence value = metadata.getText(key);
            return value == null ? "" : value.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private String appLabel(String packageName) {
        String cachedLabel = labelCache.get(packageName);
        if (cachedLabel != null) return cachedLabel;
        String label = packageName == null ? "" : packageName;
        try {
            ApplicationInfo info = context.getPackageManager()
                    .getApplicationInfo(packageName, 0);
            CharSequence value = context.getPackageManager().getApplicationLabel(info);
            if (value != null) label = value.toString();
        } catch (Throwable ignored) {
        }
        labelCache.put(packageName, label);
        return label;
    }

    private static long playbackPosition(PlaybackState state, boolean isPlaying) {
        if (state == null) return 0L;
        long base = state.getPosition();
        if (base < 0) return 0L;
        if (!isPlaying) return base;
        float speed = state.getPlaybackSpeed();
        long updated = state.getLastPositionUpdateTime();
        if (speed <= 0f || updated <= 0L) return base;
        long elapsed = SystemClock.elapsedRealtime() - updated;
        if (elapsed <= 0L) return base;
        double estimated = base + elapsed * (double) speed;
        return estimated > Long.MAX_VALUE ? Long.MAX_VALUE : (long) estimated;
    }

    private static long clampPosition(long position, long duration) {
        if (duration <= 0) return Math.max(0L, position);
        return Math.max(0L, Math.min(position, duration));
    }

    private void writeState(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastWrite < 900L) return;
        lastWrite = now;
        try {
            String combinedError = lyricMessage;
            if ("ready".equals(lyricState) || "searching".equals(lyricState)
                    || "waiting".equals(lyricState) || "native".equals(lyricState)
                    || "instrumental".equals(lyricState) || "bluetooth".equals(lyricState)) {
                combinedError = dsiError;
            } else if (combinedError.length() == 0) {
                combinedError = dsiError;
            }
            JSONObject runtime = new JSONObject()
                    .put("running", !closed.get())
                    .put("phase", currentTrack == null ? "idle" : "active")
                    .put("dsiConnected", dsiConnected)
                    .put("focusGranted", focusGranted)
                    .put("targetPackage", currentTrack == null ? "" : currentTrack.packageName)
                    .put("appLabel", currentTrack == null ? "" : currentTrack.appLabel)
                    .put("songTitle", currentTrack == null ? "" : currentTrack.title)
                    .put("artist", currentTrack == null ? "" : currentTrack.artist)
                    .put("album", currentTrack == null ? "" : currentTrack.album)
                    .put("lyricState", lyricState)
                    .put("currentLyric", currentWindow == null ? "" : currentWindow.current)
                    .put("nextLyric", currentWindow == null ? "" : currentWindow.next)
                    .put("next2Lyric", currentWindow == null ? "" : currentWindow.next2)
                    .put("cached", cached)
                    .put("hudVisible", hudVisible)
                    .put("matchElapsedMs", matchElapsedMs)
                    .put("matchSource", matchSource)
                    .put("matchSummary", matchSummary)
                    .put("lyricsMessage", lyricMessage)
                    .put("dsiError", dsiError)
                    .put("lastError", combinedError);
            HudLyricsSettings.writeRuntime(context, runtime);
        } catch (Throwable ignored) {
        }
    }

    private static String readable(Throwable error) {
        if (error instanceof SecurityException) return "媒体读取权限已关闭";
        String message = error.getMessage();
        if (message == null || message.length() == 0) return error.getClass().getSimpleName();
        return error.getClass().getSimpleName() + " " + message;
    }
}
