package dev.deepal.toolbox.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneIslandPolicyTest {

    @Test
    fun yieldPrecedenceRespectsCallBluetoothNativeQqAndCarMedia() {
        val kugou = candidate("com.kugou.android.auto", "酷狗音乐", "晴天", "周杰伦", isPlaying = true)
        val qqNative = candidate("com.tinnove.qqmusic", "QQ音乐", "夜曲", "周杰伦", isPlaying = true)
        val bt = candidate("com.android.bluetooth", "蓝牙音乐", "青花瓷", "周杰伦", isPlaying = true, isBluetooth = true)
        val carMedia = candidate("com.tinnove.mediacenter", "媒体中心", "本地歌曲", "", isPlaying = true)

        assertEquals(
            YieldReason.CALL,
            (SceneIslandPolicy.decideSource(
                inCall = true,
                candidates = listOf(kugou, qqNative, bt),
                ownPackage = "dev.deepal.toolbox",
                installedBridgePackage = null
            ) as SourceDecision.Yield).reason
        )

        assertEquals(
            YieldReason.BLUETOOTH,
            (SceneIslandPolicy.decideSource(
                inCall = false,
                candidates = listOf(bt, kugou),
                ownPackage = "dev.deepal.toolbox",
                installedBridgePackage = null
            ) as SourceDecision.Yield).reason
        )

        assertEquals(
            YieldReason.NATIVE_QQ,
            (SceneIslandPolicy.decideSource(
                inCall = false,
                candidates = listOf(qqNative, kugou),
                ownPackage = "dev.deepal.toolbox",
                installedBridgePackage = null
            ) as SourceDecision.Yield).reason
        )

        assertEquals(
            YieldReason.CAR_NATIVE_MEDIA,
            (SceneIslandPolicy.decideSource(
                inCall = false,
                candidates = listOf(carMedia, kugou),
                ownPackage = "dev.deepal.toolbox",
                installedBridgePackage = null
            ) as SourceDecision.Yield).reason
        )
    }

    @Test
    fun ignoresOwnPackageAndInstalledBridgeSlotAndPausedNative() {
        val bridgeSlot = "com.ximalaya.ting.android.car"
        val own = candidate("dev.deepal.toolbox", "深蓝L06工具箱", "本地测试", "", isPlaying = true)
        val bridge = candidate(bridgeSlot, "喜马拉雅", "桥转发歌曲", "歌手", isPlaying = true)
        val pausedNativeQq = candidate("com.tinnove.qqmusic", "QQ音乐", "旧歌", "歌手", isPlaying = false, isPaused = true)
        val netease = candidate("com.netease.cloudmusic", "网易云音乐", "稻香", "周杰伦", isPlaying = true)

        val decision = SceneIslandPolicy.decideSource(
            inCall = false,
            candidates = listOf(own, bridge, pausedNativeQq, netease),
            ownPackage = "dev.deepal.toolbox",
            installedBridgePackage = bridgeSlot
        )
        assertTrue(decision is SourceDecision.Show)
        assertEquals("com.netease.cloudmusic", (decision as SourceDecision.Show).candidate.packageName)
    }

    @Test
    fun pausedOrEmptyHidesImmediately() {
        val pausedNetease = candidate("com.netease.cloudmusic", "网易云音乐", "七里香", "周杰伦", isPlaying = false, isPaused = true)
        val pausedHide = SceneIslandPolicy.decideSource(
            inCall = false,
            candidates = listOf(pausedNetease),
            ownPackage = "dev.deepal.toolbox",
            installedBridgePackage = null
        )
        assertEquals(SourceDecision.Hide(paused = true), pausedHide)

        val emptyHide = SceneIslandPolicy.decideSource(
            inCall = false,
            candidates = emptyList(),
            ownPackage = "dev.deepal.toolbox",
            installedBridgePackage = null
        )
        assertEquals(SourceDecision.Hide(paused = false), emptyHide)
    }

    @Test
    fun buildsTitleAndLyricContentWithCleanFallbackAndDedup() {
        val track = candidate("com.netease.cloudmusic", "网易云音乐", "  故事的\uFFFD小黄花 \n", " 周杰伦 ", isPlaying = true)

        val titleModeContent = SceneIslandPolicy.buildContent(
            mode = SceneIslandDisplayMode.TITLE,
            candidate = track,
            currentLyric = "从出生那年就飘着",
            iconKey = "netease"
        )
        assertEquals("故事的 小黄花", titleModeContent.title)
        assertEquals("周杰伦", titleModeContent.subText)
        assertFalse(titleModeContent.showingLyric)

        val lyricFallback = SceneIslandPolicy.buildContent(
            mode = SceneIslandDisplayMode.LYRICS,
            candidate = track,
            currentLyric = "   ",
            iconKey = "netease"
        )
        assertEquals("故事的 小黄花", lyricFallback.title)
        assertEquals("周杰伦", lyricFallback.subText)
        assertFalse(lyricFallback.showingLyric)

        val lyricActive = SceneIslandPolicy.buildContent(
            mode = SceneIslandDisplayMode.LYRICS,
            candidate = track,
            currentLyric = "从出生那年就飘着",
            iconKey = "netease"
        )
        assertEquals("从出生那年就飘着", lyricActive.title)
        assertEquals("故事的 小黄花", lyricActive.subText)
        assertTrue(lyricActive.showingLyric)

        assertTrue(SceneIslandPolicy.shouldRepublish(null, titleModeContent))
        assertFalse(SceneIslandPolicy.shouldRepublish(titleModeContent, titleModeContent.copy()))
        assertTrue(SceneIslandPolicy.shouldRepublish(titleModeContent, lyricActive))
        assertTrue(SceneIslandPolicy.shouldRepublish(titleModeContent, titleModeContent.copy(iconKey = "kugou")))
        assertTrue(SceneIslandPolicy.shouldRepublish(titleModeContent, titleModeContent.copy(targetPackage = "com.kugou.android")))
    }

    @Test
    fun badgesAndStatusSummariesCoverAllStates() {
        val missingPerm = SceneIslandPolicy.badgeFor(
            SceneIslandState(enabled = true),
            hasNotificationAccess = false,
            hasPostNotifications = true,
            serviceRunning = false
        )
        assertEquals("需授权", missingPerm.label)
        assertEquals(IslandBadgeTone.WARNING, missingPerm.tone)

        val disabled = SceneIslandPolicy.badgeFor(
            SceneIslandState(enabled = false),
            hasNotificationAccess = true,
            hasPostNotifications = true,
            serviceRunning = false
        )
        assertEquals("已关闭", disabled.label)

        val activeTitle = SceneIslandState(
            enabled = true,
            displayModeId = SceneIslandDisplayMode.TITLE.id,
            lastOutcome = SceneIslandSettings.OUTCOME_SHOWING_TITLE,
            lastPackage = "com.kugou.android",
            lastAppLabel = "酷狗音乐",
            lastTitle = "稻香",
            lastDisplayText = "稻香",
            lastHeartbeat = System.currentTimeMillis()
        )
        val showBadge = SceneIslandPolicy.badgeFor(activeTitle, true, true, true)
        assertEquals("显示中", showBadge.label)
        assertEquals(IslandBadgeTone.SUCCESS, showBadge.tone)
        assertTrue(SceneIslandPolicy.statusSummary(activeTitle, true, true, true).contains("稻香"))

        val pausedState = activeTitle.copy(lastOutcome = SceneIslandSettings.OUTCOME_PAUSED)
        assertEquals("待机", SceneIslandPolicy.badgeFor(pausedState, true, true, true).label)
        assertTrue(SceneIslandPolicy.statusSummary(pausedState, true, true, true).contains("立即收起"))

        val yieldState = activeTitle.copy(
            lastOutcome = SceneIslandSettings.OUTCOME_YIELD_NATIVE,
            lastYieldReason = YieldReason.NATIVE_QQ.label
        )
        assertEquals("已避让", SceneIslandPolicy.badgeFor(yieldState, true, true, true).label)
        assertTrue(SceneIslandPolicy.statusSummary(yieldState, true, true, true).contains("已避让"))
    }

    private fun candidate(
        pkg: String,
        label: String,
        title: String,
        artist: String,
        isPlaying: Boolean,
        isPaused: Boolean = false,
        isBluetooth: Boolean = false
    ) = MediaCandidate(
        packageName = pkg,
        appLabel = label,
        title = title,
        artist = artist,
        isPlaying = isPlaying,
        isPaused = isPaused,
        isBluetooth = isBluetooth
    )
}
