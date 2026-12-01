package dev.deepal.toolbox.mediacard

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudLyricsSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * 读取系统媒体会话，选出“音频焦点近似”的当前来源，把元数据发布到主页卡片桥。
 *
 * 音频焦点没有公开 API，这里用「正在播放 + lastPositionUpdateTime 最晚」近似；
 * 并列时优先非系统应用（`com.android.*` / `com.tinnove.*` 视为系统）。
 */
internal class MediaCardPublisher(private val context: Context) {
    private data class Snapshot(
        val controller: MediaController,
        val packageName: String,
        val metadata: MediaMetadata,
        val title: String,
        val artist: String,
        val album: String,
        val mediaId: String,
        val durationMs: Long,
        val playbackState: Int,
        val actions: Long,
        val positionMs: Long,
        val speed: Float,
        val lastPositionUpdateTime: Long
    ) {
        fun isPlaying(): Boolean = playbackState == PlaybackState.STATE_PLAYING ||
            playbackState == PlaybackState.STATE_BUFFERING ||
            playbackState == PlaybackState.STATE_CONNECTING

        fun isPaused(): Boolean = playbackState == PlaybackState.STATE_PAUSED

        fun trackKey(): String = listOf(
            packageName, title, artist, album, mediaId, durationMs, playbackState
        ).joinToString("|")
    }

    private enum class Mode { NONE, PLAYING, PAUSED, YIELDED, IDLE, STOPPED, ERROR }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    @Volatile
    private var current: MediaController? = null
    private var mode = Mode.NONE
    private var lastTrackKey = ""
    private var lastYieldKey = ""
    private var lastArtKey = ""
    private var lastArt: ByteArray? = null
    private var lastLogAt = 0L
    private var lastLoggedKey = ""
    private var lastTargetPackage = ""
    private var failureNoticed = false
    private var lastPublishAt = 0L

    private val controlSender: IntentSender? by lazy { buildControlSender() }

    fun start() {
        if (job?.isActive == true) return
        MediaCardBridge.reset()
        ToolboxDiagnostics.event(MODULE, "publish", DiagnosticResult.START, "开始读取媒体会话并发布主页卡片")
        job = scope.launch {
            while (isActive) {
                val delayMs = try {
                    tick()
                } catch (_: Throwable) {
                    2_000L
                }
                delay(delayMs)
            }
        }
    }

    fun close() {
        job?.cancel()
        job = null
        current = null
        scope.cancel()
    }

    fun handleControl(control: String) {
        val controller = current ?: resolveActiveController()
        if (controller == null) {
            ToolboxDiagnostics.event(
                MODULE,
                "control",
                DiagnosticResult.FAILURE,
                "收到卡片控制=$control，但当前没有可控制的播放来源"
            )
            return
        }
        val result = runCatching {
            when (control) {
                MediaCardBridge.CONTROL_PLAY -> controller.transportControls.play()
                MediaCardBridge.CONTROL_PAUSE -> controller.transportControls.pause()
                MediaCardBridge.CONTROL_NEXT -> controller.transportControls.skipToNext()
                MediaCardBridge.CONTROL_PREV -> controller.transportControls.skipToPrevious()
                else -> throw IllegalArgumentException("未知控制动作")
            }
        }
        ToolboxDiagnostics.event(
            MODULE,
            "control",
            if (result.isSuccess) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "卡片控制=$control 来源=${controller.packageName}" +
                (result.exceptionOrNull()?.let { " 错误=${it.javaClass.simpleName}" } ?: "")
        )
    }

    /**
     * 控件回传可能先于发布循环到达（服务刚起来或桥进程重建后），
     * 此时同步拉一次活跃会话，按与 tick 相同的排除规则和选择逻辑找可控制的来源。
     */
    private fun resolveActiveController(): MediaController? {
        if (!HudLyricsSettings.notificationAccess(appContext)) return null
        val manager = appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            ?: return null
        val installed = MediaCardSettings.state(appContext).installedPackage
        val controllers = runCatching {
            manager.getActiveSessions(HudLyricsSettings.listenerComponent(appContext))
        }.getOrNull() ?: return null
        val snapshots = controllers
            .filter { controller ->
                val packageName = runCatching { controller.packageName }.getOrNull()
                packageName != null &&
                    packageName != appContext.packageName &&
                    packageName != installed
            }
            .mapNotNull { snapshot(it) }
            .filter { it.packageName.isNotBlank() }
        return (pick(snapshots.filter { it.isPlaying() }) ?: pick(snapshots.filter { it.isPaused() }))
            ?.controller
    }

    private suspend fun tick(): Long {
        val settings = MediaCardSettings.state(appContext)
        if (!settings.enabled || settings.installedPackage.isBlank()) {
            if (mode != Mode.STOPPED) {
                mode = Mode.STOPPED
                current = null
                MediaCardBridge.stop(appContext)
            }
            return 3_000L
        }
        if (!MediaCardBridge.available) {
            if (!failureNoticed) {
                failureNoticed = true
                mode = Mode.ERROR
                current = null
                MediaCardSettings.writeRuntime(
                    appContext,
                    MediaCardSettings.OUTCOME_ERROR,
                    "",
                    "",
                    "卡片桥不可用，请重新安装卡片来源。",
                    published = false
                )
                ToolboxDiagnostics.event(
                    MODULE,
                    "error",
                    DiagnosticResult.FAILURE,
                    "卡片桥连续失败，暂停发布，等待重新安装或重启服务"
                )
            }
            return 5_000L
        }
        failureNoticed = false
        if (!HudLyricsSettings.notificationAccess(appContext)) {
            current = null
            mode = Mode.ERROR
            MediaCardSettings.writeRuntime(
                appContext,
                MediaCardSettings.OUTCOME_ERROR,
                "",
                "",
                "需要允许媒体读取权限，才能读取正在播放的音乐。",
                published = false
            )
            return 5_000L
        }
        val manager = appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        if (manager == null) {
            writeError("系统媒体会话服务不可用。")
            return 10_000L
        }
        val controllers = try {
            manager.getActiveSessions(HudLyricsSettings.listenerComponent(appContext))
        } catch (_: SecurityException) {
            current = null
            mode = Mode.ERROR
            MediaCardSettings.writeRuntime(
                appContext,
                MediaCardSettings.OUTCOME_ERROR,
                "",
                "",
                "媒体读取权限已关闭，请重新允许通知使用权。",
                published = false
            )
            return 10_000L
        } catch (error: Throwable) {
            writeError("读取媒体会话失败：" + readable(error))
            return 5_000L
        }

        val active = controllers.filter { controller ->
            val packageName = runCatching { controller.packageName }.getOrNull()
            packageName != null &&
                packageName != appContext.packageName &&
                packageName != settings.installedPackage
        }
        if (active.isEmpty()) {
            if (mode != Mode.STOPPED) {
                val stopped = MediaCardBridge.stop(appContext)
                current = null
                mode = Mode.STOPPED
                lastTrackKey = ""
                MediaCardSettings.writeRuntime(
                    appContext,
                    MediaCardSettings.OUTCOME_IDLE,
                    "",
                    "",
                    if (stopped) "" else "卡片桥暂时没有响应。",
                    published = false
                )
                ToolboxDiagnostics.event(
                    MODULE,
                    "stop",
                    if (stopped) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                    "没有可用的媒体会话，已停止主页卡片发布"
                )
            }
            return 2_500L
        }

        val snapshots = active.mapNotNull { snapshot(it) }.filter { it.packageName.isNotBlank() }
        if (snapshots.isEmpty()) {
            if (mode != Mode.IDLE) {
                mode = Mode.IDLE
                current = null
                MediaCardSettings.writeRuntime(
                    appContext,
                    MediaCardSettings.OUTCOME_IDLE,
                    "",
                    "",
                    "",
                    published = false
                )
            }
            return 2_000L
        }
        val playing = snapshots.filter { it.isPlaying() }
        val paused = snapshots.filter { it.isPaused() }
        val chosen = pick(playing) ?: pick(paused)
        if (chosen == null) {
            if (mode != Mode.IDLE) {
                mode = Mode.IDLE
                current = null
                MediaCardSettings.writeRuntime(
                    appContext,
                    MediaCardSettings.OUTCOME_IDLE,
                    "",
                    "",
                    "",
                    published = false
                )
            }
            return 2_000L
        }

        val decision = MediaCardYield.decide(
            chosen.packageName,
            chosen.isPlaying(),
            settings.installedPackage
        )
        if (decision == MediaCardYieldDecision.YIELD) {
            val reason = MediaCardYield.reason(chosen.packageName, settings.installedPackage)
            current = null
            if (mode != Mode.YIELDED || lastYieldKey != chosen.packageName) {
                mode = Mode.YIELDED
                lastYieldKey = chosen.packageName
                lastTrackKey = ""
                val published = publish(chosen, MediaCardPayloads.STATE_PAUSED, settings, reason)
                ToolboxDiagnostics.event(
                    MODULE,
                    "yield",
                    if (published) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                    "让位：$reason"
                )
            }
            return 3_000L
        }

        current = chosen.controller
        if (chosen.isPlaying()) {
            val key = chosen.trackKey()
            if (publish(chosen, MediaCardPayloads.STATE_PLAYING, settings, "")) {
                mode = Mode.PLAYING
                lastTrackKey = key
                lastYieldKey = ""
                logPublishIfNeeded(key, chosen, playing = true)
            }
            return 1_000L
        }
        val key = chosen.trackKey()
        val sincePublish = SystemClock.elapsedRealtime() - lastPublishAt
        if (mode != Mode.PAUSED || lastTrackKey != key || sincePublish >= PAUSED_HEARTBEAT_MS) {
            if (publish(chosen, MediaCardPayloads.STATE_PAUSED, settings, "")) {
                mode = Mode.PAUSED
                lastTrackKey = key
                lastYieldKey = ""
                logPublishIfNeeded(key, chosen, playing = false)
            }
        }
        return 2_000L
    }

    private fun publish(
        snapshot: Snapshot,
        state: Int,
        settings: MediaCardState,
        yieldReason: String
    ): Boolean {
        val position = if (state == MediaCardPayloads.STATE_PLAYING) {
            estimatePosition(snapshot)
        } else {
            snapshot.positionMs.coerceAtLeast(0L)
        }
        val target = MediaCardPayloads.jumpTarget(settings.jumpTargetPackage, snapshot.packageName)
        logTargetIfChanged(target, snapshot.packageName, settings.jumpTargetPackage)
        val payload = MediaCardPayloads.build(
            metadata = MediaCardMetadata(
                title = snapshot.title,
                artist = snapshot.artist,
                album = snapshot.album,
                mediaId = snapshot.mediaId,
                durationMs = snapshot.durationMs
            ),
            playback = MediaCardPlayback(
                state = state,
                positionMs = position,
                speed = if (state == MediaCardPayloads.STATE_PLAYING) snapshot.speed else 0f
            ),
            hasNext = snapshot.actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
            hasPrevious = snapshot.actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L
        )
        val published = MediaCardBridge.publish(
            context = appContext,
            payload = payload,
            art = art(snapshot),
            targetPackage = target,
            controlSender = controlSender,
            extrasKeyValues = MediaCardBridge.extrasForKey(settings.installedPackage)
        )
        if (published) {
            lastPublishAt = SystemClock.elapsedRealtime()
            MediaCardSettings.writeRuntime(
                appContext,
                outcome = when (state) {
                    MediaCardPayloads.STATE_PLAYING -> MediaCardSettings.OUTCOME_PLAYING
                    MediaCardPayloads.STATE_PAUSED -> if (yieldReason.isNotEmpty()) {
                        MediaCardSettings.OUTCOME_YIELDED
                    } else {
                        MediaCardSettings.OUTCOME_PAUSED
                    }
                    else -> MediaCardSettings.OUTCOME_IDLE
                },
                title = if (yieldReason.isNotEmpty()) "" else payload.title,
                yieldReason = yieldReason,
                error = "",
                published = true
            )
        } else {
            MediaCardSettings.writeRuntime(
                appContext,
                MediaCardSettings.OUTCOME_ERROR,
                payload.title.takeIf { yieldReason.isEmpty() }.orEmpty(),
                yieldReason,
                "卡片桥暂时没有响应，稍后重试。",
                published = false
            )
        }
        return published
    }

    private fun snapshot(controller: MediaController): Snapshot? = runCatching {
        val metadata = controller.metadata ?: return@runCatching null
        val title = metadata.text(MediaMetadata.METADATA_KEY_TITLE)
        val artist = metadata.text(MediaMetadata.METADATA_KEY_ARTIST)
        if (title.isBlank() && artist.isBlank()) return@runCatching null
        val playback = controller.playbackState
        Snapshot(
            controller = controller,
            packageName = controller.packageName.orEmpty(),
            metadata = metadata,
            title = title,
            artist = artist,
            album = metadata.text(MediaMetadata.METADATA_KEY_ALBUM),
            mediaId = metadata.text(MediaMetadata.METADATA_KEY_MEDIA_ID),
            durationMs = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION),
            playbackState = playback?.state ?: PlaybackState.STATE_NONE,
            actions = playback?.actions ?: 0L,
            positionMs = playback?.position ?: 0L,
            speed = playback?.playbackSpeed ?: 0f,
            lastPositionUpdateTime = playback?.lastPositionUpdateTime ?: 0L
        )
    }.getOrNull()

    private fun pick(snapshots: List<Snapshot>): Snapshot? =
        snapshots.maxWithOrNull(
            compareBy<Snapshot> { it.lastPositionUpdateTime }
                .thenBy { if (isSystemPackage(it.packageName)) 0 else 1 }
        )

    private fun estimatePosition(snapshot: Snapshot): Long {
        val base = snapshot.positionMs
        if (base < 0L) return 0L
        val speed = snapshot.speed
        if (speed <= 0f || snapshot.lastPositionUpdateTime <= 0L) return base
        val elapsed = SystemClock.elapsedRealtime() - snapshot.lastPositionUpdateTime
        if (elapsed <= 0L) return base
        val estimated = base + elapsed * speed.toDouble()
        return if (estimated > Long.MAX_VALUE) Long.MAX_VALUE else estimated.toLong()
    }

    private fun art(snapshot: Snapshot): ByteArray? {
        val key = snapshot.trackKey()
        if (key == lastArtKey) return lastArt
        val bitmap = runCatching {
            snapshot.metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: snapshot.metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
        }.getOrNull()
        val encoded = encodeArt(bitmap)
        lastArtKey = key
        lastArt = encoded
        return encoded
    }

    /** 缩到最长边 ≤512、JPEG 质量 80；仍超过 200 KB 时逐级缩小降质，最后放弃封面。 */
    private fun encodeArt(bitmap: Bitmap?): ByteArray? {
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0 || bitmap.isRecycled) return null
        var edge = MAX_ART_EDGE
        var quality = MAX_ART_QUALITY
        repeat(3) {
            val scaled = runCatching {
                val longest = maxOf(bitmap.width, bitmap.height)
                if (longest <= edge) {
                    bitmap
                } else {
                    val ratio = edge.toFloat() / longest
                    Bitmap.createScaledBitmap(
                        bitmap,
                        maxOf(1, (bitmap.width * ratio).toInt()),
                        maxOf(1, (bitmap.height * ratio).toInt()),
                        true
                    )
                }
            }.getOrNull() ?: return null
            val bytes = runCatching {
                ByteArrayOutputStream().use { output ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)
                    output.toByteArray()
                }
            }.getOrNull()
            if (scaled !== bitmap) scaled.recycle()
            if (bytes != null && bytes.isNotEmpty() && bytes.size <= MAX_ART_BYTES) return bytes
            edge = maxOf(96, edge * 3 / 4)
            quality = maxOf(50, quality - 10)
        }
        return null
    }

    private fun logPublishIfNeeded(key: String, snapshot: Snapshot, playing: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (key == lastLoggedKey && now - lastLogAt < 30_000L) return
        lastLoggedKey = key
        lastLogAt = now
        ToolboxDiagnostics.event(
            MODULE,
            "publish",
            DiagnosticResult.SUCCESS,
            "来源=${snapshot.packageName} 状态=${if (playing) "播放" else "暂停"} " +
                "标题=${snapshot.title.ifBlank { "未知" }} 歌手=${snapshot.artist.ifBlank { "未知" }} " +
                "跳转目标=${lastTargetPackage.ifBlank { "无" }} 跟随来源=${lastTargetPackage == snapshot.packageName}"
        )
    }

    /** 跳转目标改变时记一次（跟随来源会随播放切换而变，不能只在 30 秒节流日志里看）。 */
    private fun logTargetIfChanged(target: String, sourcePackage: String, override: String) {
        if (target == lastTargetPackage) return
        lastTargetPackage = target
        ToolboxDiagnostics.event(
            MODULE,
            "publish",
            DiagnosticResult.SUCCESS,
            "点卡片跳转目标=" + target.ifBlank { "无" } +
                " 来源=$sourcePackage 跟随来源=${target == sourcePackage} " +
                "手动指定=${override.trim().isNotBlank()}"
        )
    }

    private fun writeError(message: String) {
        mode = Mode.ERROR
        MediaCardSettings.writeRuntime(
            appContext,
            MediaCardSettings.OUTCOME_ERROR,
            "",
            "",
            message,
            published = false
        )
        ToolboxDiagnostics.event(MODULE, "error", DiagnosticResult.FAILURE, message)
    }

    /**
     * 回传通道的 base intent 不能带 action：系统合并 fill-in Intent 时，
     * 若双方都有 action 且没申请 FILL_IN_ACTION，fill-in 的 action 会连同 extras 一起被丢弃。
     * 控制动作由桥写入 action 与 control extra，这里只固定目标组件。
     */
    private fun buildControlSender(): IntentSender? = runCatching {
        val intent = Intent(appContext, MediaCardService::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        PendingIntent.getService(appContext, CONTROL_REQUEST_CODE, intent, flags).intentSender
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "control", "创建卡片控制回传通道失败", error)
    }.getOrNull()

    private fun isSystemPackage(packageName: String): Boolean {
        val target = packageName.lowercase(Locale.ROOT)
        return target == "android" ||
            target.startsWith("com.android.") ||
            target.startsWith("com.tinnove.")
    }

    private fun MediaMetadata.text(key: String): String = runCatching {
        getText(key)?.toString().orEmpty()
    }.getOrDefault("")

    private fun readable(error: Throwable): String {
        val message = error.message
        return if (message.isNullOrBlank()) error.javaClass.simpleName else {
            error.javaClass.simpleName + " " + message.take(120)
        }
    }

    companion object {
        private const val MODULE = "mediacard"
        private const val CONTROL_REQUEST_CODE = 7411
        /** 暂停态补发心跳：桥 10 秒收不到 publish 会 withdraw，5 秒重发一次留出余量。 */
        private const val PAUSED_HEARTBEAT_MS = 5_000L
        private const val MAX_ART_EDGE = 512
        private const val MAX_ART_QUALITY = 80
        private const val MAX_ART_BYTES = 200 * 1024
    }
}
