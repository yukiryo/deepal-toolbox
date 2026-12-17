package dev.deepal.toolbox.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientRhythmPolicyTest {

    @Test
    fun detectsCallAndCommunicationAudioModes() {
        assertFalse(AmbientRhythmPolicy.isCallOrCommAudioMode(AmbientRhythmPolicy.AUDIO_MODE_NORMAL))
        assertTrue(AmbientRhythmPolicy.isCallOrCommAudioMode(AmbientRhythmPolicy.AUDIO_MODE_RINGTONE))
        assertTrue(AmbientRhythmPolicy.isCallOrCommAudioMode(AmbientRhythmPolicy.AUDIO_MODE_IN_CALL))
        assertTrue(AmbientRhythmPolicy.isCallOrCommAudioMode(AmbientRhythmPolicy.AUDIO_MODE_IN_COMMUNICATION))
        assertTrue(AmbientRhythmPolicy.isCallOrCommAudioMode(AmbientRhythmPolicy.AUDIO_MODE_CALL_SCREENING))
    }

    @Test
    fun yieldPrecedenceRespectsCallOverQqTakeover() {
        assertEquals(
            AmbientRhythmPolicy.YieldReason.NONE,
            AmbientRhythmPolicy.decideYield(inCall = false, qqMusicPlaying = false, takeOverQqMusic = false)
        )
        assertEquals(
            AmbientRhythmPolicy.YieldReason.QQ_MUSIC,
            AmbientRhythmPolicy.decideYield(inCall = false, qqMusicPlaying = true, takeOverQqMusic = false)
        )
        assertEquals(
            AmbientRhythmPolicy.YieldReason.NONE,
            AmbientRhythmPolicy.decideYield(inCall = false, qqMusicPlaying = true, takeOverQqMusic = true)
        )
        assertEquals(
            AmbientRhythmPolicy.YieldReason.CALL,
            AmbientRhythmPolicy.decideYield(inCall = true, qqMusicPlaying = true, takeOverQqMusic = true)
        )
    }

    @Test
    fun qqMusicPackageCheckIsCaseInsensitive() {
        assertTrue(AmbientRhythmPolicy.isQqMusicPackage("com.tinnove.qqmusic"))
        assertTrue(AmbientRhythmPolicy.isQqMusicPackage(" COM.TINNOVE.QQMUSIC "))
        assertFalse(AmbientRhythmPolicy.isQqMusicPackage("com.tencent.qqmusic"))
        assertFalse(AmbientRhythmPolicy.isQqMusicPackage(null))
    }

    @Test
    fun carAmbientSnapshotSummarizesNumericStateAndOnlyReportsChanges() {
        val initial = AmbientRhythmPolicy.CarAmbientSnapshot(
            sceneMode = 2, alModeReq = 0, normalBright = 101,
            rhythmCtl = 1, lightModeCtl = -1, colorbarCtl = 9, brightnessCtl = 101
        )
        assertTrue(initial.rhythmSceneActive)
        val summary = initial.summary()
        assertTrue(summary.contains("scene=2"))
        assertTrue(summary.contains("al_mode=0"))
        assertTrue(summary.contains("normal_bright=101"))
        assertTrue(summary.contains("rhythm_ctl=1"))
        assertTrue(summary.contains("light_mode=-1"))
        assertTrue(summary.contains("colorbar=9"))
        assertTrue(summary.contains("brightness=101"))

        assertNull(AmbientRhythmPolicy.carAmbientChange(initial, initial.copy()))
        val off = initial.copy(sceneMode = 1, alModeReq = 1)
        assertFalse(off.rhythmSceneActive)
        assertEquals(off.summary(), AmbientRhythmPolicy.carAmbientChange(initial, off))
        assertNotNull(AmbientRhythmPolicy.carAmbientChange(null, initial))
    }

    @Test
    fun badgesAndStatusSummariesCoverAllKeyStates() {
        val needPerm = AmbientRhythmPolicy.badgeFor(
            AmbientRhythmState(enabled = false),
            hasAudioPermission = false,
            serviceRunning = false
        )
        assertEquals("需授权", needPerm.label)
        assertEquals(AmbientRhythmPolicy.AmbientBadgeTone.NEUTRAL, needPerm.tone)

        val disabled = AmbientRhythmPolicy.badgeFor(
            AmbientRhythmState(enabled = false),
            hasAudioPermission = true,
            serviceRunning = false
        )
        assertEquals("已关闭", disabled.label)

        val activeState = AmbientRhythmState(
            enabled = true,
            lastOutcome = AmbientRhythmSettings.OUTCOME_ACTIVE,
            lastCarModel = "C518",
            lastBright = 88,
            lastColor = 14,
            lastHeartbeat = System.currentTimeMillis()
        )
        val activeBadge = AmbientRhythmPolicy.badgeFor(activeState, hasAudioPermission = true, serviceRunning = true)
        assertEquals("跟拍中", activeBadge.label)
        assertEquals(AmbientRhythmPolicy.AmbientBadgeTone.SUCCESS, activeBadge.tone)
        val activeText = AmbientRhythmPolicy.statusSummary(activeState, hasAudioPermission = true, serviceRunning = true)
        assertTrue(activeText.contains("真声跟拍中"))
        assertTrue(activeText.contains("亮88 / 色14"))

        val fallbackState = activeState.copy(lastOutcome = AmbientRhythmSettings.OUTCOME_FALLBACK, lastBright = 52)
        assertEquals("兜底呼吸", AmbientRhythmPolicy.badgeFor(fallbackState, true, true).label)
        assertTrue(AmbientRhythmPolicy.statusSummary(fallbackState, true, true).contains("柔和兜底中"))

        val yieldQqState = activeState.copy(lastOutcome = AmbientRhythmSettings.OUTCOME_YIELD_QQ)
        assertEquals("已避让", AmbientRhythmPolicy.badgeFor(yieldQqState, true, true).label)
        assertTrue(AmbientRhythmPolicy.statusSummary(yieldQqState, true, true).contains("接管 QQ 音乐"))
    }
}
