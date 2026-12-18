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

    @Test
    fun carLightPowerClassificationDistinguishesOnOffAndUnknown() {
        assertEquals(
            AmbientRhythmPolicy.CarLightPowerState.ON,
            AmbientRhythmPolicy.classifyCarLightPower(101, 101, 101)
        )
        assertEquals(
            AmbientRhythmPolicy.CarLightPowerState.ON,
            AmbientRhythmPolicy.classifyCarLightPower(1, 2, 1)
        )
        assertEquals(
            AmbientRhythmPolicy.CarLightPowerState.OFF,
            AmbientRhythmPolicy.classifyCarLightPower(1, 1, 1)
        )
        assertEquals(
            AmbientRhythmPolicy.CarLightPowerState.OFF,
            AmbientRhythmPolicy.classifyCarLightPower(0, -1, -1)
        )
        assertEquals(
            AmbientRhythmPolicy.CarLightPowerState.UNKNOWN,
            AmbientRhythmPolicy.classifyCarLightPower(-1, -1, -1)
        )
        assertEquals(
            AmbientRhythmPolicy.CarLightPowerState.UNKNOWN,
            AmbientRhythmPolicy.classifyCarLightPower(-65535, -65535, -65535)
        )
    }

    @Test
    fun threeZoneBaseBrightnessDecodesOffsetAndFallsBackWhenLightOff() {
        assertEquals(100, AmbientRhythmPolicy.decodeThreeZoneBaseBrightness(101, 101, 101, 101))
        assertEquals(50, AmbientRhythmPolicy.decodeThreeZoneBaseBrightness(51, 51, 51, 51))
        assertEquals(5, AmbientRhythmPolicy.decodeThreeZoneBaseBrightness(2, 2, 2, 2))
        assertEquals(80, AmbientRhythmPolicy.decodeThreeZoneBaseBrightness(1, 81, 1, 1))
        assertEquals(72, AmbientRhythmPolicy.decodeThreeZoneBaseBrightness(1, 1, 1, 73))
        assertEquals(100, AmbientRhythmPolicy.decodeThreeZoneBaseBrightness(1, 1, 1, 1))
        assertEquals(100, AmbientRhythmPolicy.decodeThreeZoneBaseBrightness(-1, -1, -1, -1))
    }

    @Test
    fun carLightRecoveryPausesOnOffReopensOnRestoreAndBacksOffOnSceneDrop() {
        val onScene2 = AmbientRhythmPolicy.CarAmbientSnapshot(
            sceneMode = 2,
            zone0Bright = 101,
            zone1Bright = 101,
            zone2Bright = 101
        )
        val onScene1 = onScene2.copy(sceneMode = 1)
        val offSnap = onScene1.copy(zone0Bright = 1, zone1Bright = 1, zone2Bright = 1)
        val unknownSnap = AmbientRhythmPolicy.CarAmbientSnapshot()

        // 1) 非车机硬件与避让状态下不做任何干预
        assertEquals(
            AmbientRhythmPolicy.CarLightRecoveryAction.NONE,
            AmbientRhythmPolicy.decideCarLightRecovery(false, false, false, offSnap, 5_000L, 0L, 0, false).action
        )
        assertEquals(
            AmbientRhythmPolicy.CarLightRecoveryAction.NONE,
            AmbientRhythmPolicy.decideCarLightRecovery(true, true, false, offSnap, 5_000L, 0L, 0, false).action
        )

        // 2) 模拟器 / 读不到三区属性时不误判为关灯
        assertEquals(
            AmbientRhythmPolicy.CarLightRecoveryAction.NONE,
            AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, unknownSnap, 5_000L, 0L, 0, false).action
        )

        // 3) 检测到原车灯关灯 -> 首次静默暂停并重置尝试次数；持续关灯不重复触发
        val pause = AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, offSnap, 5_000L, 0L, 2, true)
        assertEquals(AmbientRhythmPolicy.CarLightRecoveryAction.PAUSE_CAR_LIGHT_OFF, pause.action)
        assertEquals(0, pause.nextAttempts)
        assertTrue(pause.resetAttempts)
        assertEquals(
            AmbientRhythmPolicy.CarLightRecoveryAction.NONE,
            AmbientRhythmPolicy.decideCarLightRecovery(true, false, true, offSnap, 6_000L, 0L, 0, false).action
        )

        // 4) 原车灯重新打开 -> 立即重握手
        val reopenOnLight = AmbientRhythmPolicy.decideCarLightRecovery(true, false, true, onScene1, 7_000L, 0L, 0, false)
        assertEquals(AmbientRhythmPolicy.CarLightRecoveryAction.REOPEN_CAR_LIGHT_ON, reopenOnLight.action)
        assertEquals(1, reopenOnLight.nextAttempts)
        assertTrue(reopenOnLight.resetAttempts)

        // 5) 原车灯亮着但 scene=1 处于 2.5s 观察窗内不误重连，超出退避窗口后按 1->2->3 次补救，达上限仅记一次 EXHAUSTED
        assertEquals(
            AmbientRhythmPolicy.CarLightRecoveryAction.NONE,
            AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, onScene1, 9_000L, 7_000L, 0, false).action
        )
        val drop1 = AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, onScene1, 9_500L, 7_000L, 0, false)
        assertEquals(AmbientRhythmPolicy.CarLightRecoveryAction.REOPEN_SCENE_DROPPED, drop1.action)
        assertEquals(1, drop1.nextAttempts)
        assertEquals(
            AmbientRhythmPolicy.CarLightRecoveryAction.NONE,
            AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, onScene1, 14_499L, 9_500L, 1, false).action
        )
        val drop2 = AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, onScene1, 14_500L, 9_500L, 1, false)
        assertEquals(AmbientRhythmPolicy.CarLightRecoveryAction.REOPEN_SCENE_DROPPED, drop2.action)
        assertEquals(2, drop2.nextAttempts)
        val drop3 = AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, onScene1, 24_500L, 14_500L, 2, false)
        assertEquals(AmbientRhythmPolicy.CarLightRecoveryAction.REOPEN_SCENE_DROPPED, drop3.action)
        assertEquals(3, drop3.nextAttempts)
        assertEquals(
            AmbientRhythmPolicy.CarLightRecoveryAction.EXHAUSTED,
            AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, onScene1, 40_000L, 24_500L, 3, false).action
        )
        assertEquals(
            AmbientRhythmPolicy.CarLightRecoveryAction.NONE,
            AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, onScene1, 45_000L, 24_500L, 3, true).action
        )

        // 6) 一旦 scene=2 稳定生效，清零尝试次数与上限标记
        val steady = AmbientRhythmPolicy.decideCarLightRecovery(true, false, false, onScene2, 12_000L, 9_500L, 2, true)
        assertEquals(AmbientRhythmPolicy.CarLightRecoveryAction.NONE, steady.action)
        assertEquals(0, steady.nextAttempts)
        assertTrue(steady.resetAttempts)
    }

    @Test
    fun carLightOffBadgeStatusAndDiagnosticLogsPreserveAllFields() {
        val carOffState = AmbientRhythmState(
            enabled = true,
            lastOutcome = AmbientRhythmSettings.OUTCOME_CAR_LIGHT_OFF,
            lastCarModel = "C518",
            lastHeartbeat = System.currentTimeMillis()
        )
        val offBadge = AmbientRhythmPolicy.badgeFor(carOffState, hasAudioPermission = true, serviceRunning = true)
        assertEquals("原车灯关", offBadge.label)
        assertEquals(AmbientRhythmPolicy.AmbientBadgeTone.NEUTRAL, offBadge.tone)
        val offSummary = AmbientRhythmPolicy.statusSummary(carOffState, hasAudioPermission = true, serviceRunning = true)
        assertTrue(offSummary.contains("原车氛围灯已关闭"))

        val samples = listOf(
            "phase=poll z_bright=1/1/1 scene=1",
            "reason=car_light_reopened attempt=1",
            "reason=car_light_reopened attempt=1 result=aborted_light_off",
            "reason=scene_dropped attempt=2 settle_ms=250 reset_scene=true reset_node=true opened=true base_c=17 base_b=100 error=DeadObjectException",
            "attempts=3 scene=1 z_bright=101/101/101"
        )
        samples.forEach { sample ->
            assertEquals("日志字段不应被脱敏误伤: $sample", sample, DiagnosticRedactor.redact(sample))
        }
    }
}
