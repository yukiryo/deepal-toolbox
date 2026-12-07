package dev.deepal.toolbox.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SceneIslandSettingsTest {

    @Test
    fun defaultsSelectTitleModeAndDisabled() {
        val state = SceneIslandState()
        assertFalse(state.enabled)
        assertEquals(SceneIslandDisplayMode.TITLE, state.displayMode)
        assertEquals("title", state.displayModeId)
    }

    @Test
    fun displayModeParsingNormalizesAndFallsBackToTitle() {
        assertEquals(SceneIslandDisplayMode.TITLE, SceneIslandDisplayMode.fromId(null))
        assertEquals(SceneIslandDisplayMode.TITLE, SceneIslandDisplayMode.fromId(""))
        assertEquals(SceneIslandDisplayMode.TITLE, SceneIslandDisplayMode.fromId("unknown"))
        assertEquals(SceneIslandDisplayMode.TITLE, SceneIslandDisplayMode.fromId(" TITLE "))
        assertEquals(SceneIslandDisplayMode.LYRICS, SceneIslandDisplayMode.fromId("lyrics"))
        assertEquals(SceneIslandDisplayMode.LYRICS, SceneIslandDisplayMode.fromId(" LYRICS "))
    }
}
