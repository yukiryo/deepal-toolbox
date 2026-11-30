package dev.deepal.toolbox

import dev.deepal.toolbox.ui.PageRefreshPolicy
import dev.deepal.toolbox.ui.PageRefreshSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRefreshPolicyTest {

    private fun snapshot(
        track: String = "com.kugou.android.auto|七里香",
        play: String = "enabled|running|ready",
        match: String = "在线匹配|620ms|",
        text: String = "第一句歌词",
        progress: String = "12000"
    ) = PageRefreshSnapshot(
        trackKey = track,
        playState = play,
        matchState = match,
        textKey = text,
        progress = progress
    )

    @Test
    fun firstRenderPaintsWithoutAnimation() {
        val decision = PageRefreshPolicy.compare(null, snapshot())
        assertTrue(decision.updateText)
        assertFalse(decision.animate)
        assertTrue(decision.updateProgress)
    }

    @Test
    fun sameSongSameStateOnlyProgressDoesNotTouchText() {
        val decision = PageRefreshPolicy.compare(snapshot(progress = "12000"), snapshot(progress = "13000"))
        assertFalse(decision.updateText)
        assertFalse(decision.animate)
        assertTrue(decision.updateProgress)
    }

    @Test
    fun nothingChangedDoesNothing() {
        val decision = PageRefreshPolicy.compare(snapshot(), snapshot())
        assertFalse(decision.updateText)
        assertFalse(decision.animate)
        assertFalse(decision.updateProgress)
    }

    @Test
    fun trackChangeUpdatesAndAnimates() {
        val decision = PageRefreshPolicy.compare(
            snapshot(),
            snapshot(track = "com.kugou.android.auto|晴天", text = "晴天 - 第一句")
        )
        assertTrue(decision.updateText)
        assertTrue(decision.animate)
    }

    @Test
    fun pauseAndResumeUpdateAndAnimate() {
        val paused = PageRefreshPolicy.compare(
            snapshot(play = "enabled|running|ready"),
            snapshot(play = "enabled|running|paused")
        )
        assertTrue(paused.updateText)
        assertTrue(paused.animate)

        val resumed = PageRefreshPolicy.compare(
            snapshot(play = "enabled|running|paused"),
            snapshot(play = "enabled|running|ready")
        )
        assertTrue(resumed.updateText)
        assertTrue(resumed.animate)
    }

    @Test
    fun matchStateChangeUpdatesAndAnimates() {
        val decision = PageRefreshPolicy.compare(
            snapshot(match = "在线匹配|620ms|"),
            snapshot(match = "本机缓存|0ms|")
        )
        assertTrue(decision.updateText)
        assertTrue(decision.animate)
    }

    @Test
    fun lyricLineChangeUpdatesWithoutAnimation() {
        val decision = PageRefreshPolicy.compare(
            snapshot(text = "第一句歌词"),
            snapshot(text = "第二句歌词")
        )
        assertTrue(decision.updateText)
        assertFalse(decision.animate)
    }
}
