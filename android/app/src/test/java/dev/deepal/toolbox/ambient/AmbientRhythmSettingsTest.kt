package dev.deepal.toolbox.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AmbientRhythmSettingsTest {

    @Test
    fun defaultsSelectVolumeFlashAndSmoothFlow() {
        val state = AmbientRhythmState()
        assertFalse(state.enabled)
        assertFalse(state.takeOverQqMusic)
        assertEquals(AmbientRhythmEngine.Style.STOCK_BALANCED, state.style)
        assertEquals(AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH, state.brightnessMode)
        assertEquals(AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW, state.colorTransitionMode)
        assertEquals(AmbientAudioSourceMode.SYSTEM_MIX, state.audioSourceMode)
    }

    @Test
    fun idNormalizationFallsBackSafely() {
        assertEquals(1, AmbientRhythmSettings.normalizeStyleId(999))
        assertEquals(4, AmbientRhythmSettings.normalizeStyleId(4))
        assertEquals(7, AmbientRhythmSettings.normalizeStyleId(7))

        assertEquals(1, AmbientRhythmSettings.normalizeBrightnessModeId(-5))
        assertEquals(5, AmbientRhythmSettings.normalizeBrightnessModeId(5))

        assertEquals(1, AmbientRhythmSettings.normalizeColorTransitionId(42))
        assertEquals(0, AmbientRhythmSettings.normalizeColorTransitionId(0))
        assertEquals(2, AmbientRhythmSettings.normalizeColorTransitionId(2))

        assertEquals(1, AmbientRhythmSettings.normalizeAudioSourceModeId(99))
        assertEquals(1, AmbientRhythmSettings.normalizeAudioSourceModeId(1))
        assertEquals(2, AmbientRhythmSettings.normalizeAudioSourceModeId(2))
    }
}
