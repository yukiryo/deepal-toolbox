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

    private final Context context;
    private final Runnable onAccessLost;
    private final HandlerThread thread;
    private final Handler handler;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Map<String, String> labelCache = new HashMap<>();

    private MediaSessionManager sessionManager;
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
    private long positionMs;
    private long durationMs;
    private long lastSeen;
    private long lastWrite;
    private long lastAccessCheck;
    private long lastLyricAttempt;
    private int lyricRetryCount;
    private String requestedLyricsKey = "";
    private boolean accessLostReported;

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
        if (dsi != null) {
            handler.post(() -> dsi.close(latch::countDown));
        } else {
            latch.countDown();
        }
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
                lyricState = "blocked";
                lyricMessage = "需要允许工具箱读取正在播放的音乐";
                dsiError = lyricMessage;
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

        List<MediaController> controllers;
        try {
            controllers = sessionManager.getActiveSessions(
                    HudLyricsSettings.listenerComponent(context));
        } catch (SecurityException denied) {
            lyricState = "blocked";
            lyricMessage = "媒体读取权限已关闭";
            dsiError = lyricMessage;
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
            }
            currentTrack = bluetoothTrack;
            playing = false;
            dsi.idle();
            lyricState = "bluetooth";
            lyricMessage = "正在使用蓝牙播放，HUD 已主动避让";
            writeState(false);
            return;
        }

        if (playingController != null && playingTrack != null) {
            PlaybackState state = playingController.getPlaybackState();
            positionMs = playbackPosition(state, true);
            durationMs = playingTrack.durationMs;
            positionMs = clampPosition(positionMs, durationMs);
            playing = true;
            lastSeen = now;
            updateTrack(playingTrack);
            dsi.update(currentTrack, positionMs, true, hudWindow(), durationMs);
            writeState(false);
            return;
        }
        if (pausedController != null && pausedTrack != null) {
            PlaybackState state = pausedController.getPlaybackState();
            positionMs = playbackPosition(state, false);
            durationMs = pausedTrack.durationMs;
            positionMs = clampPosition(positionMs, durationMs);
            playing = false;
            lastSeen = now;
            updateTrack(pausedTrack);
            dsi.update(currentTrack, positionMs, false, hudWindow(), durationMs);
            writeState(false);
            return;
        }

        if (playingController == null && pausedController == null && bluetoothPaused) {
            if (currentTrack != null && (bluetoothTrack == null || !currentTrack.key().equals(bluetoothTrack.key()))) {
                currentLyrics = null;
                currentWindow = null;
                cached = false;
                positionMs = 0;
                durationMs = 0;
            }
            currentTrack = bluetoothTrack;
            playing = false;
            dsi.idle();
            lyricState = "bluetooth";
            lyricMessage = "蓝牙音乐已暂停";
            writeState(false);
            return;
        }

        if (currentTrack != null && now - lastSeen <= MEDIA_GONE_GRACE_MS) {
            writeState(false);
            return;
        }
        if (currentTrack != null) {
            currentTrack = null;
            currentLyrics = null;
            currentWindow = null;
            cached = false;
            positionMs = 0;
            durationMs = 0;
            playing = false;
            dsi.idle();
        }
        lyricState = nativeHudActive ? "native" : "waiting";
        lyricMessage = nativeHudActive ? "车机 QQ 音乐正在使用原生 HUD 歌词" : "";
        writeState(false);
    }

    private void updateTrack(HudTrack track) {
        if (currentTrack != null && currentTrack.key().equals(track.key())) {
            currentTrack = track;
            if (currentLyrics != null) {
                currentWindow = currentLyrics.window(positionMs);
            } else if ("searching".equals(lyricState)
                    && !track.lyricsKey().equals(requestedLyricsKey)) {
                lastLyricAttempt = SystemClock.elapsedRealtime();
                lyricRetryCount = 0;
                requestLyrics(track);
                writeState(true);
            }
            maybeRetryLyrics();
            return;
        }
        currentTrack = track;
        currentLyrics = null;
        currentWindow = null;
        cached = false;
        lyricState = "searching";
        lyricMessage = "";
        lastLyricAttempt = SystemClock.elapsedRealtime();
        lyricRetryCount = 0;
        requestedLyricsKey = "";
        requestLyrics(track);
    }

    private void requestLyrics(HudTrack track) {
        final String lyricsKey = track.lyricsKey();
        final String trackKey = track.key();
        requestedLyricsKey = lyricsKey;
        if (provider != null) {
            provider.request(track, (key, lyrics, state, message, fromCache) ->
                    handler.post(() -> {
                        if (closed.get() || currentTrack == null
                                || !trackKey.equals(currentTrack.key())) return;
                        currentLyrics = lyrics;
                        lyricState = state;
                        lyricMessage = message == null ? "" : message;
                        cached = fromCache;
                        currentWindow = lyrics == null ? null : lyrics.window(positionMs);
                        if (dsi != null) {
                            dsi.update(currentTrack, positionMs, playing,
                                    hudWindow(), durationMs);
                        }
                        writeState(true);
                    }));
        }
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
        long delay = searching ? 20000L
                : lyricRetryCount == 0 ? 60000L
                : lyricRetryCount == 1 ? 120000L : 300000L;
        if (now - lastLyricAttempt < delay) return;
        lastLyricAttempt = now;
        lyricRetryCount++;
        lyricState = "searching";
        lyricMessage = "";
        requestLyrics(currentTrack);
        writeState(true);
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
