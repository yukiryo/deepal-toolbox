package dev.deepal.toolbox

import dev.deepal.toolbox.tools.HudLyricsPagePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HudLyricsPagePolicyTest {

    @Test
    fun refreshButtonEnabledOnlyWhenActiveGrantedAndIdle() {
        assertTrue(HudLyricsPagePolicy.isRefreshEnabled(enabled = true, notificationAccess = true, refreshing = false))
        assertFalse(HudLyricsPagePolicy.isRefreshEnabled(enabled = false, notificationAccess = true, refreshing = false))
        assertFalse(HudLyricsPagePolicy.isRefreshEnabled(enabled = true, notificationAccess = false, refreshing = false))
        assertFalse(HudLyricsPagePolicy.isRefreshEnabled(enabled = true, notificationAccess = true, refreshing = true))
        assertFalse(HudLyricsPagePolicy.isRefreshEnabled(enabled = false, notificationAccess = false, refreshing = false))

        assertEquals("刷新", HudLyricsPagePolicy.refreshButtonLabel(refreshing = false))
        assertEquals("刷新中…", HudLyricsPagePolicy.refreshButtonLabel(refreshing = true))
    }

    @Test
    fun refreshResultMessageDistinguishesTrackPresence() {
        assertEquals(
            "已刷新播放进度、HUD 通道并重新匹配歌词",
            HudLyricsPagePolicy.refreshResultMessage(hasTrack = true)
        )
        assertEquals(
            "已重连 HUD 通道并重新扫描播放器",
            HudLyricsPagePolicy.refreshResultMessage(hasTrack = false)
        )
    }

    @Test
    fun speedTestButtonLabelAndResultMessageCoverFastestAndTimeout() {
        assertEquals("测速", HudLyricsPagePolicy.speedTestButtonLabel(testing = false))
        assertEquals("测速中…", HudLyricsPagePolicy.speedTestButtonLabel(testing = true))

        assertEquals(
            "测速完成，当前各歌词源响应超时",
            HudLyricsPagePolicy.speedTestResultMessage(emptyMap())
        )
        assertEquals(
            "测速完成，当前各歌词源响应超时",
            HudLyricsPagePolicy.speedTestResultMessage(mapOf("netease" to -1L, "qq" to 0L, "unknown" to 12L))
        )
        assertEquals(
            "测速完成，最快来源：LRCLIB（185ms）",
            HudLyricsPagePolicy.speedTestResultMessage(mapOf("lrclib" to 185L))
        )
        assertEquals(
            "测速完成，最快来源：QQ 音乐（48ms）",
            HudLyricsPagePolicy.speedTestResultMessage(
                mapOf(
                    "netease" to 92L,
                    "qq" to 48L,
                    "kugou" to -1L,
                    "lrclib" to 210L,
                    "ignored" to 5L
                )
            )
        )
    }

    @Test
    fun shouldRebuildSourceOptionsPreventsRedundantRebuilds() {
        val initial = listOf(
            "自动选择（推荐） · 最快 48ms",
            "网易云音乐 · 92ms",
            "QQ 音乐 · 48ms",
            "酷狗音乐 · 超时",
            "LRCLIB · 210ms"
        )
        assertTrue(HudLyricsPagePolicy.shouldRebuildSourceOptions(emptyList(), initial))
        assertFalse(HudLyricsPagePolicy.shouldRebuildSourceOptions(initial, initial.toList()))

        val latencyChanged = listOf(
            "自动选择（推荐） · 最快 45ms",
            "网易云音乐 · 92ms",
            "QQ 音乐 · 45ms",
            "酷狗音乐 · 超时",
            "LRCLIB · 210ms"
        )
        assertTrue(HudLyricsPagePolicy.shouldRebuildSourceOptions(initial, latencyChanged))

        val timedOutChanged = listOf(
            "自动选择（推荐） · 超时",
            "网易云音乐 · 超时",
            "QQ 音乐 · 超时",
            "酷狗音乐 · 超时",
            "LRCLIB · 超时"
        )
        assertTrue(HudLyricsPagePolicy.shouldRebuildSourceOptions(initial, timedOutChanged))
    }
}
