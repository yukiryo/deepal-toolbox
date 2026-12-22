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

    @Test
    fun allTwelveSimplifiedPresetsRoundTripLosslesslyThroughLegacyFields() {
        for (effect in AmbientEffectPreset.entries) {
            for (color in AmbientColorPreset.entries) {
                val mapped = AmbientRhythmSettings.mapPresetToLegacy(effect, color)
                val state = AmbientRhythmState(
                    styleId = mapped.style.id,
                    brightnessModeId = mapped.brightnessMode.id,
                    colorTransitionId = mapped.colorTransitionMode.id
                )
                assertEquals("效果预设往返应一致: $effect / $color", effect, state.effectPreset)
                assertEquals("颜色预设往返应一致: $effect / $color", color, state.colorPreset)
            }
        }
    }

    @Test
    fun legacyConfigurationsMapSmoothlyToSimplifiedPresets() {
        val bassOld = AmbientRhythmState(
            styleId = AmbientRhythmEngine.Style.BASS_PUNCH.id,
            brightnessModeId = AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH.id,
            colorTransitionId = AmbientRhythmEngine.ColorTransitionMode.VALLEY_SWAP.id
        )
        assertEquals(AmbientEffectPreset.BASS_STROBE, bassOld.effectPreset)
        assertEquals(AmbientColorPreset.SMOOTH_FLOW, bassOld.colorPreset)

        val lockedOld = AmbientRhythmState(
            styleId = AmbientRhythmEngine.Style.BASE_COLOR_BEAT.id,
            brightnessModeId = AmbientRhythmEngine.BrightnessMode.SOFT_FOLLOW.id,
            colorTransitionId = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW.id
        )
        assertEquals(AmbientEffectPreset.SOFT_FLOW, lockedOld.effectPreset)
        assertEquals(AmbientColorPreset.LOCK_CAR_COLOR, lockedOld.colorPreset)

        val steadyOld = AmbientRhythmState(
            styleId = AmbientRhythmEngine.Style.ANALOGOUS_SWAY.id,
            brightnessModeId = AmbientRhythmEngine.BrightnessMode.STEADY.id,
            colorTransitionId = AmbientRhythmEngine.ColorTransitionMode.FIXED_BASE.id
        )
        assertEquals(AmbientEffectPreset.GENTLE_BREATH, steadyOld.effectPreset)
        assertEquals(AmbientColorPreset.LOCK_CAR_COLOR, steadyOld.colorPreset)

        val albumOld = AmbientRhythmState(
            styleId = AmbientRhythmEngine.Style.ALBUM_COVER.id,
            brightnessModeId = AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH.id,
            colorTransitionId = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW.id
        )
        assertEquals(AmbientEffectPreset.DYNAMIC_BEAT, albumOld.effectPreset)
        assertEquals(AmbientColorPreset.ALBUM_COVER, albumOld.colorPreset)
    }
}
