package dev.deepal.toolbox.mediacard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCardYieldTest {
    private val bridge = "com.edog.car"

    @Test
    fun carRecognizedSourcesYieldEvenWhenOnlyPaused() {
        listOf(
            "com.tinnove.qqmusic",
            "com.tinnove.other",
            "com.kugou.android.auto",
            "com.netease.cloudmusic.iot",
            "com.ximalaya.ting.android.car",
            "com.ximalaya.ting.android.carkids",
            "com.hiby.music"
        ).forEach { packageName ->
            assertEquals(
                "$packageName 应让位",
                MediaCardYieldDecision.YIELD,
                MediaCardYield.decide(packageName, playing = true, installedBridgePackage = bridge)
            )
            assertEquals(
                "$packageName 暂停时也让位",
                MediaCardYieldDecision.YIELD,
                MediaCardYield.decide(packageName, playing = false, installedBridgePackage = bridge)
            )
        }
    }

    @Test
    fun bridgeOwnSessionIsSkippedToAvoidSelfFeeding() {
        assertEquals(
            MediaCardYieldDecision.YIELD,
            MediaCardYield.decide(bridge, playing = true, installedBridgePackage = bridge)
        )
        assertEquals(
            MediaCardYieldDecision.YIELD,
            MediaCardYield.decide(bridge, playing = false, installedBridgePackage = bridge)
        )
        assertEquals(
            "卡片桥自身会话",
            MediaCardYield.reason(bridge, bridge)
        )
    }

    @Test
    fun unknownPlayerTakesOverOnlyWhilePlaying() {
        assertEquals(
            MediaCardYieldDecision.TAKE,
            MediaCardYield.decide("com.example.player", playing = true, installedBridgePackage = bridge)
        )
        assertEquals(
            MediaCardYieldDecision.IDLE,
            MediaCardYield.decide("com.example.player", playing = false, installedBridgePackage = bridge)
        )
        assertEquals("", MediaCardYield.reason("com.example.player", bridge))
    }

    @Test
    fun emptyCandidateIsIdle() {
        assertEquals(MediaCardYieldDecision.IDLE, MediaCardYield.decide(null, true, bridge))
        assertEquals(MediaCardYieldDecision.IDLE, MediaCardYield.decide("", true, bridge))
        assertEquals(MediaCardYieldDecision.IDLE, MediaCardYield.decide("   ", true, bridge))
        assertEquals("", MediaCardYield.reason(null, bridge))
    }

    @Test
    fun recognizedPrefixesAreCaseInsensitiveAndBounded() {
        assertTrue(MediaCardYield.isCarSource("COM.TINNOVE.QQMUSIC"))
        assertTrue(MediaCardYield.isCarSource("com.ximalaya.foo"))
        assertFalse(MediaCardYield.isCarSource("com.tinnove"))
        assertTrue(MediaCardYield.isCarSource("com.tinnove.fake.app.extra"))
        assertFalse(MediaCardYield.isCarSource("com.kugou.android"))
        assertFalse(MediaCardYield.isCarSource("com.hiby.music.extra"))
        assertFalse(MediaCardYield.isCarSource(null))
    }

    @Test
    fun reasonNamesTheRecognizedPackage() {
        assertEquals(
            "车机原生来源：com.kugou.android.auto",
            MediaCardYield.reason("com.kugou.android.auto", bridge)
        )
    }
}
