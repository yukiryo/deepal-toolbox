package dev.deepal.toolbox.ambient

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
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
            rhythmCtl = 1, lightModeCtl = -1, colorbarCtl = 9, brightnessCtl = 101,
            sceneModeAct = 2, atmoLightOn = 1,
            zone0Bright = 101, zone1Bright = 101, zone2Bright = 101,
            atmoLampMode = 1, alModeMusic = 1, rhythmMode = 0,
            atomAlive = true, propAlive = true, propConnected = true
        )
        assertTrue(initial.rhythmSceneActive)
        val summary = initial.summary()
        assertEquals(summary, DiagnosticRedactor.redact(summary))
        assertTrue(summary.contains("scene=2"))
        assertTrue(summary.contains("scene_act=2"))
        assertTrue(summary.contains("light_on=1"))
        assertTrue(summary.contains("z_bright=101/101/101"))
        assertTrue(summary.contains("lamp_mode=1"))
        assertTrue(summary.contains("al_mode=0"))
        assertTrue(summary.contains("al_music=1"))
        assertTrue(summary.contains("normal_bright=101"))
        assertTrue(summary.contains("rhythm_ctl=1"))
        assertTrue(summary.contains("rhythm_mode=0"))
        assertTrue(summary.contains("light_mode=-1"))
        assertTrue(summary.contains("colorbar=9"))
        assertTrue(summary.contains("brightness=101"))
        assertTrue(summary.contains("atom=true"))
        assertTrue(summary.contains("prop=true/true"))

        assertNull(AmbientRhythmPolicy.carAmbientChange(initial, initial.copy()))
        val offByMainSwitch = initial.copy(sceneMode = 1, sceneModeAct = 1, zone0Bright = 1, zone1Bright = 1, zone2Bright = 1)
        assertFalse(offByMainSwitch.rhythmSceneActive)
        assertEquals(offByMainSwitch.summary(), AmbientRhythmPolicy.carAmbientChange(initial, offByMainSwitch))
        assertNotNull(AmbientRhythmPolicy.carAmbientChange(null, initial))
    }

    @Test
    fun frameWriteClassificationDistinguishesAllStatusesWithoutRedactionLoss() {
        val ok = AmbientRhythmPolicy.classifyFrameWrite(false, atomOk = true, atomFallbackBright = false, propBrightRet = 0, error = null)
        assertEquals("ok", ok.signature)
        assertFalse(ok.isFailure)
        assertEquals(ok.detail, DiagnosticRedactor.redact(ok.detail))

        val preview = AmbientRhythmPolicy.classifyFrameWrite(true, atomOk = false, atomFallbackBright = false, propBrightRet = Int.MIN_VALUE, error = null)
        assertEquals("preview_only", preview.signature)
        assertFalse(preview.isFailure)

        val propOnlyReject = AmbientRhythmPolicy.classifyFrameWrite(false, atomOk = true, atomFallbackBright = true, propBrightRet = -1, error = null)
        assertEquals("prop_ret=-1", propOnlyReject.signature)
        assertTrue(propOnlyReject.isFailure)
        assertEquals(propOnlyReject.detail, DiagnosticRedactor.redact(propOnlyReject.detail))

        val atomOnlyFail = AmbientRhythmPolicy.classifyFrameWrite(false, atomOk = false, atomFallbackBright = false, propBrightRet = 0, error = null)
        assertEquals("atom_failed", atomOnlyFail.signature)
        assertTrue(atomOnlyFail.isFailure)

        val bothReject = AmbientRhythmPolicy.classifyFrameWrite(false, atomOk = false, atomFallbackBright = true, propBrightRet = -203, error = null)
        assertEquals("write_rejected", bothReject.signature)
        assertTrue(bothReject.isFailure)

        val fallbackOnly = AmbientRhythmPolicy.classifyFrameWrite(false, atomOk = true, atomFallbackBright = true, propBrightRet = 0, error = null)
        assertEquals("atom_fallback", fallbackOnly.signature)
        assertTrue(fallbackOnly.isFailure)

        val err = AmbientRhythmPolicy.classifyFrameWrite(false, atomOk = false, atomFallbackBright = false, propBrightRet = Int.MIN_VALUE, error = "DeadObjectException:binder died")
        assertEquals("error=DeadObjectException", err.signature)
        assertTrue(err.isFailure)
        assertEquals(err.detail, DiagnosticRedactor.redact(err.detail))
    }

    @Test
    fun serviceLifecycleDecisionsPreventRapidToggleStopRace() {
        assertEquals(
            AmbientRhythmPolicy.StopFinalizeAction.COMPLETE_STOP,
            AmbientRhythmPolicy.decideStopFinalize(stopGeneration = 5L, currentGeneration = 5L, enabledNow = false)
        )
        assertEquals(
            AmbientRhythmPolicy.StopFinalizeAction.ABORT_STALE_STOP,
            AmbientRhythmPolicy.decideStopFinalize(stopGeneration = 5L, currentGeneration = 6L, enabledNow = true)
        )
        assertEquals(
            AmbientRhythmPolicy.StopFinalizeAction.ABORT_STALE_STOP,
            AmbientRhythmPolicy.decideStopFinalize(stopGeneration = 5L, currentGeneration = 5L, enabledNow = true)
        )

        assertEquals(
            AmbientRhythmPolicy.StartDispatchAction.START_NEW_SESSION,
            AmbientRhythmPolicy.decideStartDispatch(workerReady = false, started = false, stopping = false, sessionActive = false, refreshOnly = false)
        )
        assertEquals(
            AmbientRhythmPolicy.StartDispatchAction.REINIT_ON_EXISTING_WORKER,
            AmbientRhythmPolicy.decideStartDispatch(workerReady = true, started = true, stopping = true, sessionActive = false, refreshOnly = false)
        )
        assertEquals(
            AmbientRhythmPolicy.StartDispatchAction.REINIT_ON_EXISTING_WORKER,
            AmbientRhythmPolicy.decideStartDispatch(workerReady = true, started = true, stopping = false, sessionActive = false, refreshOnly = false)
        )
        assertEquals(
            AmbientRhythmPolicy.StartDispatchAction.RELOAD_CONFIG_ONLY,
            AmbientRhythmPolicy.decideStartDispatch(workerReady = true, started = true, stopping = false, sessionActive = true, refreshOnly = false)
        )
        assertEquals(
            AmbientRhythmPolicy.StartDispatchAction.RELOAD_CONFIG_ONLY,
            AmbientRhythmPolicy.decideStartDispatch(workerReady = true, started = true, stopping = false, sessionActive = true, refreshOnly = true)
        )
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
