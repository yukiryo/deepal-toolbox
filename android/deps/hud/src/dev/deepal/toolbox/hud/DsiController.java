package dev.deepal.toolbox.hud;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

final class DsiController {
    interface Listener {
        void onState(boolean connected, boolean focusGranted, String error);
    }

    private static final long[] RECONNECT_DELAYS = {1000L, 2000L, 5000L, 15000L, 30000L};
    private static final long[] FOCUS_DELAYS = {5000L, 15000L, 30000L};

    private final Context context;
    private final Listener listener;
    private final HandlerThread thread;
    private final Handler handler;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final String packageName;

    private InCallDsiClient client;
    private boolean connected;
    private boolean mediaCallbackRegistered;
    private boolean focusGranted;
    private boolean wantActive;
    private boolean fatal;
    private String lastError = "";
    private String lastLoggedConnectError = "";
    private long lastConnectAttempt;
    private long lastFocusRequest;
    private long lastSend;
    private int reconnectIndex;
    private int focusRetryIndex;
    private int nextSourceId = 100001;
    private int sourceId;
    private String sourceTrackKey = "";
    private String lastAlbumKey = "";
    private TrackState latest;
    private final AtomicLong requestGeneration = new AtomicLong();

    DsiController(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.packageName = this.context.getPackageName();
        thread = new HandlerThread("hud-lyrics-dsi");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    void update(HudTrack track, long positionMs, boolean playing,
                LrcLyrics.Window window, long durationMs) {
        if (closed.get()) return;
        requestGeneration.incrementAndGet();
        final TrackState state = new TrackState(track, positionMs, playing, window, durationMs);
        handler.post(() -> apply(state));
    }

    void idle() {
        if (closed.get()) return;
        final long request = requestGeneration.incrementAndGet();
        handler.post(() -> {
            if (request != requestGeneration.get()) return;
            clearAndRelease();
        });
    }

    void close(Runnable done) {
        if (!closed.compareAndSet(false, true)) {
            if (done != null) done.run();
            return;
        }
        handler.post(() -> {
            clearAndRelease();
            releaseClient();
            notifyState();
            if (done != null) done.run();
            thread.quitSafely();
        });
    }

    private void apply(TrackState state) {
        if (closed.get()) return;
        TrackState previous = latest;
        latest = state;
        wantActive = true;
        long now = SystemClock.elapsedRealtime();
        if (!connected) {
            connectIfDue(now);
        }
        if (connected && client != null && !mediaCallbackRegistered) {
            mediaCallbackRegistered = client.registerMediaCallback();
            if (!mediaCallbackRegistered && client != null) {
                lastError = "仪表媒体回调注册失败";
                resetConnection();
            } else {
                lastFocusRequest = 0;
                focusRetryIndex = 0;
                requestFocusIfDue(now);
            }
        }
        if (mediaCallbackRegistered && !focusGranted) {
            requestFocusIfDue(now);
        }
        if (connected && mediaCallbackRegistered && focusGranted) {
            sendIfDue(state, previous, now);
        }
        notifyState();
    }

    private void connectIfDue(long now) {
        if (fatal) return;
        long delay = RECONNECT_DELAYS[Math.min(reconnectIndex, RECONNECT_DELAYS.length - 1)];
        if (lastConnectAttempt > 0 && now - lastConnectAttempt < delay) return;
        lastConnectAttempt = now;
        releaseClient();
        InCallDsiClient next = new InCallDsiClient(new InCallDsiClient.Listener() {
            @Override
            public void onLog(String message) {
                if (message != null && message.length() > 0) {
                    lastError = message;
                    notifyState();
                }
            }

            @Override
            public void onMediaStatus(int status) {
            }

            @Override
            public void onMediaInfo(String info) {
            }

            @Override
            public void onFocusChange(int focus) {
                handler.post(() -> {
                    if (closed.get()) return;
                    boolean previousFocus = focusGranted;
                    focusGranted = focus == 1;
                    if (previousFocus != focusGranted) {
                        HudDiagnostics.emit("dsi_focus",
                                focusGranted ? "SUCCESS" : "FAILURE",
                                "焦点变化=" + focus + " 已获得=" + focusGranted);
                    }
                    if (focusGranted) {
                        lastError = "";
                        focusRetryIndex = 0;
                        lastSend = 0;
                        if (latest != null) {
                            sendIfDue(latest, null, SystemClock.elapsedRealtime());
                        }
                    } else if (wantActive) {
                        lastFocusRequest = SystemClock.elapsedRealtime();
                        focusRetryIndex = Math.min(
                                focusRetryIndex + 1, FOCUS_DELAYS.length - 1);
                    }
                    notifyState();
                });
            }

            @Override
            public void onBinderDied() {
                handler.post(() -> {
                    if (closed.get()) return;
                    lastError = "仪表通道已断开";
                    HudDiagnostics.emit("dsi_binder", "FAILURE", "仪表通道已断开");
                    resetConnection();
                    notifyState();
                });
            }
        });
        boolean ok = next.connect();
        if (!ok) {
            next.close();
            reconnectIndex = Math.min(reconnectIndex + 1, RECONNECT_DELAYS.length - 1);
            if (lastError == null || lastError.length() == 0) {
                lastError = "仪表通道未连接";
            }
            if (!lastError.equals(lastLoggedConnectError)) {
                lastLoggedConnectError = lastError;
                HudDiagnostics.emit("dsi_connect", "FAILURE", lastError);
            }
            notifyState();
            return;
        }
        client = next;
        connected = true;
        mediaCallbackRegistered = false;
        focusGranted = false;
        reconnectIndex = 0;
        lastError = "";
        lastLoggedConnectError = "";
        HudDiagnostics.emit("dsi_connect", "SUCCESS", "仪表通道已连接");
        notifyState();
    }

    private void requestFocusIfDue(long now) {
        if (client == null || !connected || fatal) return;
        long delay = focusRetryIndex == 0 ? 5000L
                : FOCUS_DELAYS[Math.min(focusRetryIndex - 1, FOCUS_DELAYS.length - 1)];
        if (lastFocusRequest > 0 && now - lastFocusRequest < delay) return;
        lastFocusRequest = now;
        boolean requested = client.requestFocus(packageName);
        if (!requested) {
            lastError = "HUD 焦点申请失败";
            resetConnection();
        } else {
            focusRetryIndex = Math.max(1, focusRetryIndex);
        }
        notifyState();
    }

    private void sendIfDue(TrackState state, TrackState previous, long now) {
        if (client == null || !connected || !mediaCallbackRegistered || !focusGranted) return;
        boolean trackChanged = !state.track.key().equals(sourceTrackKey);
        boolean lineChanged = !sameWindow(previous == null ? null : previous.window, state.window);
        boolean playChanged = previous == null || previous.playing != state.playing;
        long interval = state.playing ? 1000L : 2500L;
        if (!trackChanged && !lineChanged && !playChanged && now - lastSend < interval) return;

        if (trackChanged) {
            sourceTrackKey = state.track.key();
            sourceId = nextSourceId++;
            if (nextSourceId > 2000000000) nextSourceId = 100001;
            lastAlbumKey = "";
        }
        if (sourceId <= 0) {
            sourceId = nextSourceId++;
        }
        int playStatus = state.playing ? 2 : 1;
        String json = DsiMediaPayload.song(sourceId, state.track, state.window, playStatus);
        boolean sent = client.sendMediaSource(json);
        if (!sent) {
            lastError = "歌词发送失败，正在重试";
            resetConnection();
            notifyState();
            return;
        }
        client.sendMediaPlayTime(sourceId, clampInt(state.positionMs),
                clampInt(state.durationMs));
        String albumKey = state.track.key();
        if (!albumKey.equals(lastAlbumKey)) {
            client.sendMediaAlbum(sourceId, "", "");
            lastAlbumKey = albumKey;
        }
        lastSend = now;
        if (lastError != null && lastError.length() > 0) {
            lastError = "";
            notifyState();
        }
    }

    private void clearAndRelease() {
        if (client == null && !connected && !wantActive && !focusGranted
                && !mediaCallbackRegistered && latest == null) {
            return;
        }
        if (client != null && connected) {
            if (focusGranted && mediaCallbackRegistered) {
                client.sendMediaSource(DsiMediaPayload.clear());
                client.sendMediaPlayTime(0, 0, 0);
                client.sendMediaAlbum(0, "", "");
            }
            if (mediaCallbackRegistered) client.unregisterMediaCallback();
            client.abandonFocus(packageName);
        }
        wantActive = false;
        focusGranted = false;
        mediaCallbackRegistered = false;
        sourceTrackKey = "";
        sourceId = 0;
        lastAlbumKey = "";
        lastSend = 0;
        latest = null;
        lastConnectAttempt = 0;
        lastFocusRequest = 0;
        reconnectIndex = 0;
        focusRetryIndex = 0;
        releaseClient();
        HudDiagnostics.emit("dsi_clear", "SUCCESS", "已清除 HUD 显示并释放仪表焦点");
        notifyState();
    }

    private void resetConnection() {
        if (client != null) {
            try {
                if (mediaCallbackRegistered) client.unregisterMediaCallback();
                if (focusGranted) client.abandonFocus(packageName);
            } catch (Throwable ignored) {
            }
        }
        releaseClient();
        connected = false;
        mediaCallbackRegistered = false;
        focusGranted = false;
        sourceTrackKey = "";
        sourceId = 0;
        lastAlbumKey = "";
        lastSend = 0;
        lastConnectAttempt = 0;
        reconnectIndex = Math.min(reconnectIndex + 1, RECONNECT_DELAYS.length - 1);
        notifyState();
    }

    private void releaseClient() {
        if (client != null) {
            try {
                client.close();
            } catch (Throwable ignored) {
            }
        }
        client = null;
        connected = false;
    }

    private void notifyState() {
        try {
            listener.onState(connected && mediaCallbackRegistered, focusGranted,
                    lastError == null ? "" : lastError);
        } catch (Throwable ignored) {
        }
    }

    private static int clampInt(long value) {
        if (value <= 0) return 0;
        return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
    }

    private static boolean sameWindow(LrcLyrics.Window first, LrcLyrics.Window second) {
        if (first == second) return true;
        if (first == null || second == null) return false;
        return first.index == second.index
                && first.hasLyrics == second.hasLyrics
                && first.current.equals(second.current)
                && first.next.equals(second.next)
                && first.next2.equals(second.next2);
    }

    private static final class TrackState {
        final HudTrack track;
        final long positionMs;
        final boolean playing;
        final LrcLyrics.Window window;
        final long durationMs;

        TrackState(HudTrack track, long positionMs, boolean playing,
                   LrcLyrics.Window window, long durationMs) {
            this.track = track;
            this.positionMs = positionMs;
            this.playing = playing;
            this.window = window;
            this.durationMs = durationMs;
        }
    }
}
