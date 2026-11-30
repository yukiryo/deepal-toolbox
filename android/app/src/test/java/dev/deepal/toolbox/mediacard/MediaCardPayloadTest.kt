package dev.deepal.toolbox.mediacard

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaCardPayloadTest {
    @Test
    fun mapsPlayingMetadataAndTransportActions() {
        val payload = MediaCardPayloads.build(
            metadata = MediaCardMetadata(
                title = " 夜航 ",
                artist = " 雪凌 ",
                album = " L06 ",
                mediaId = "m-1",
                durationMs = 215_000L
            ),
            playback = MediaCardPlayback(
                state = 3,
                positionMs = 12_000L,
                speed = 1f
            ),
            hasNext = true,
            hasPrevious = true
        )
        assertEquals("夜航", payload.title)
        assertEquals("雪凌", payload.artist)
        assertEquals("L06", payload.album)
        assertEquals("m-1", payload.mediaId)
        assertEquals(215_000L, payload.durationMs)
        assertEquals(MediaCardPayloads.STATE_PLAYING, payload.state)
        assertEquals(12_000L, payload.positionMs)
        assertEquals(1f, payload.speed, 0f)
        assertEquals(MediaCardPayloads.ACTION_NEXT or MediaCardPayloads.ACTION_PREVIOUS, payload.actions)
    }

    @Test
    fun defaultsAndClampsBrokenValues() {
        val payload = MediaCardPayloads.build(
            metadata = MediaCardMetadata(title = "", artist = "", durationMs = -5L),
            playback = MediaCardPlayback(state = 3, positionMs = -20L, speed = Float.NaN),
            hasNext = false,
            hasPrevious = false
        )
        assertEquals("未知曲目", payload.title)
        assertEquals("未知曲目|", payload.mediaId)
        assertEquals(0L, payload.durationMs)
        assertEquals(0L, payload.positionMs)
        assertEquals(1f, payload.speed, 0f)
        assertEquals(0, payload.actions)
    }

    @Test
    fun positionNeverExceedsDuration() {
        val payload = MediaCardPayloads.build(
            metadata = MediaCardMetadata(title = "A", durationMs = 1_000L),
            playback = MediaCardPlayback(state = 2, positionMs = 9_000L, speed = 0f)
        )
        assertEquals(1_000L, payload.positionMs)
        assertEquals(0f, payload.speed, 0f)
        assertEquals(MediaCardPayloads.STATE_PAUSED, payload.state)
    }

    @Test
    fun mapsSystemPlaybackStatesToBridgeStates() {
        assertEquals(MediaCardPayloads.STATE_PLAYING, MediaCardPayloads.mapState(3))
        assertEquals(MediaCardPayloads.STATE_PAUSED, MediaCardPayloads.mapState(2))
        assertEquals(MediaCardPayloads.STATE_STOPPED, MediaCardPayloads.mapState(1))
        assertEquals(MediaCardPayloads.STATE_PLAYING, MediaCardPayloads.mapState(6))
        assertEquals(MediaCardPayloads.STATE_PLAYING, MediaCardPayloads.mapState(8))
        assertEquals(MediaCardPayloads.STATE_PLAYING, MediaCardPayloads.mapState(4))
        assertEquals(MediaCardPayloads.STATE_PLAYING, MediaCardPayloads.mapState(10))
        assertEquals(MediaCardPayloads.STATE_STOPPED, MediaCardPayloads.mapState(7))
        assertEquals(MediaCardPayloads.STATE_STOPPED, MediaCardPayloads.mapState(0))
    }

    @Test
    fun actionsOnlyExposeNextAndPreviousFlags() {
        assertEquals(0, MediaCardPayloads.actions(false, false))
        assertEquals(MediaCardPayloads.ACTION_NEXT, MediaCardPayloads.actions(true, false))
        assertEquals(MediaCardPayloads.ACTION_PREVIOUS, MediaCardPayloads.actions(false, true))
        assertEquals(48, MediaCardPayloads.actions(true, true))
    }

    @Test
    fun jumpTargetFollowsPlayingSourceUnlessManuallyPicked() {
        assertEquals("com.kugou.android.auto", MediaCardPayloads.jumpTarget("", "com.kugou.android.auto"))
        assertEquals("cn.kuwo.kwmusiccar", MediaCardPayloads.jumpTarget("  ", "cn.kuwo.kwmusiccar"))
        assertEquals("com.hiby.music", MediaCardPayloads.jumpTarget("com.hiby.music", "cn.kuwo.kwmusiccar"))
        assertEquals("com.hiby.music", MediaCardPayloads.jumpTarget(" com.hiby.music ", null))
        assertEquals("", MediaCardPayloads.jumpTarget(null, null))
        assertEquals("", MediaCardPayloads.jumpTarget("", ""))
    }
}
