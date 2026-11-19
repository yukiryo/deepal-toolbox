package dev.deepal.toolbox

import dev.deepal.toolbox.hud.HudDisplayOptions
import org.junit.Assert.assertEquals
import org.junit.Test

class HudDisplayOptionsTest {
    @Test
    fun unknownModeFallsBackToDefault() {
        assertEquals(HudDisplayOptions.MODE_DEFAULT, HudDisplayOptions.mode("unexpected"))
        assertEquals(
            HudDisplayOptions.UNMATCHED_DEFAULT,
            HudDisplayOptions.summary("unexpected", "自定义", HudDisplayOptions.UNMATCHED_DEFAULT)
        )
    }

    @Test
    fun customTextIsCleanedAndLimited() {
        assertEquals("一起 听听音乐", HudDisplayOptions.cleanCustom(" 一起\n听听音乐 "))
        assertEquals(80, HudDisplayOptions.cleanCustom("长".repeat(100)).length)
        assertEquals(
            HudDisplayOptions.PURE_MUSIC_DEFAULT,
            HudDisplayOptions.summary(
                HudDisplayOptions.MODE_CUSTOM,
                " \n ",
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            )
        )
    }

    @Test
    fun summariesMatchTheSelectedOption() {
        assertEquals(
            HudDisplayOptions.PURE_MUSIC_DEFAULT,
            HudDisplayOptions.summary(
                HudDisplayOptions.MODE_DEFAULT,
                "",
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            )
        )
        assertEquals(
            "歌名",
            HudDisplayOptions.summary(
                HudDisplayOptions.MODE_TITLE,
                "",
                HudDisplayOptions.UNMATCHED_DEFAULT
            )
        )
        assertEquals(
            "不显示",
            HudDisplayOptions.summary(
                HudDisplayOptions.MODE_OFF,
                "",
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            )
        )
    }

    @Test
    fun modeNormalizesOff() {
        assertEquals(HudDisplayOptions.MODE_OFF, HudDisplayOptions.mode("off"))
    }
}
