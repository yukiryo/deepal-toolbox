package dev.deepal.toolbox.mediacard

data class MediaCardMetadata(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val mediaId: String = "",
    val durationMs: Long = 0L
)

data class MediaCardPlayback(
    val state: Int = MediaCardPayloads.STATE_STOPPED,
    val positionMs: Long = 0L,
    val speed: Float = 0f
)

data class MediaCardPayload(
    val title: String,
    val artist: String,
    val album: String,
    val mediaId: String,
    val durationMs: Long,
    val state: Int,
    val positionMs: Long,
    val speed: Float,
    val actions: Int
)

/**
 * 把系统媒体会话的元数据和播放状态映射成桥要的纯数据；不依赖 Android 类，宿主 JVM 可直接单测。
 * `state` 直接沿用桥的 3 播放 / 2 暂停 / 1 停止；`actions` 只带 16 上一首 / 32 下一首。
 */
object MediaCardPayloads {
    const val STATE_PLAYING = 3
    const val STATE_PAUSED = 2
    const val STATE_STOPPED = 1

    const val ACTION_PREVIOUS = 16
    const val ACTION_NEXT = 32

    private const val DEFAULT_TITLE = "未知曲目"

    fun build(
        metadata: MediaCardMetadata,
        playback: MediaCardPlayback,
        hasNext: Boolean = false,
        hasPrevious: Boolean = false
    ): MediaCardPayload {
        val title = metadata.title.trim().ifEmpty { DEFAULT_TITLE }
        val artist = metadata.artist.trim()
        val album = metadata.album.trim()
        val mediaId = metadata.mediaId.trim().ifEmpty { "$title|$artist" }
        val durationMs = metadata.durationMs.coerceAtLeast(0L)
        val state = mapState(playback.state)
        var positionMs = playback.positionMs.coerceAtLeast(0L)
        if (durationMs > 0L && positionMs > durationMs) positionMs = durationMs
        var speed = playback.speed
        if (speed.isNaN() || speed.isInfinite() || speed < 0f) speed = 0f
        if (state == STATE_PLAYING && speed <= 0f) speed = 1f
        return MediaCardPayload(
            title = title,
            artist = artist,
            album = album,
            mediaId = mediaId,
            durationMs = durationMs,
            state = state,
            positionMs = positionMs,
            speed = speed,
            actions = actions(hasNext = hasNext, hasPrevious = hasPrevious)
        )
    }

    /** 系统的 PlaybackState 常量 → 桥的 3/2/1。缓冲、连接、快进快退、切歌都按播放处理。 */
    fun mapState(playbackState: Int): Int = when (playbackState) {
        3, 4, 5, 6, 8, 9, 10, 11 -> STATE_PLAYING
        2 -> STATE_PAUSED
        else -> STATE_STOPPED
    }

    fun actions(hasNext: Boolean, hasPrevious: Boolean): Int {
        var result = 0
        if (hasPrevious) result = result or ACTION_PREVIOUS
        if (hasNext) result = result or ACTION_NEXT
        return result
    }

    /**
     * 点卡片的跳转目标：设置里手动指定了就用它，空字符串表示跟随当前正在播放的来源。
     * 没有会话（来源包名为空）时不传目标，桥保留自己的默认行为。
     */
    fun jumpTarget(override: String?, sourcePackage: String?): String =
        override?.trim().orEmpty().ifBlank { sourcePackage?.trim().orEmpty() }
}
