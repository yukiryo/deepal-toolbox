package dev.deepal.toolbox.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneIslandIconsTest {

    @Test
    fun resolvesValidPackageAndIconResourceIdDirectly() {
        val spec = SceneIslandIcons.resolveForResId("  com.netease.cloudmusic.iot  ", 0x7f0d0001)
        assertFalse(spec.isFallback)
        assertEquals("com.netease.cloudmusic.iot", spec.sourcePackage)
        assertEquals(0x7f0d0001, spec.resId)
        assertEquals("app:com.netease.cloudmusic.iot:7f0d0001", spec.key)
    }

    @Test
    fun generatesDistinctKeyWhenPackageIconResourceIdChanges() {
        val v1 = SceneIslandIcons.resolveForResId("com.kugou.android.auto", 0x7f080010)
        val v2 = SceneIslandIcons.resolveForResId("com.kugou.android.auto", 0x7f080011)
        assertTrue(v1.key != v2.key)
    }

    @Test
    fun fallsBackToGenericIconForBlankPackageOrZeroResourceId() {
        val cases = listOf(
            SceneIslandIcons.resolveForResId(null, 0x7f0d0001),
            SceneIslandIcons.resolveForResId("", 0x7f0d0001),
            SceneIslandIcons.resolveForResId("   ", 0x7f0d0001),
            SceneIslandIcons.resolveForResId("com.mytv.mymusic", 0)
        )
        for (spec in cases) {
            assertTrue(spec.isFallback)
            assertEquals("fallback", spec.key)
            assertNull(spec.sourcePackage)
            assertEquals(SceneIslandIcons.FALLBACK_SPEC.resId, spec.resId)
            assertTrue(spec.resId != 0)
        }
    }
}
