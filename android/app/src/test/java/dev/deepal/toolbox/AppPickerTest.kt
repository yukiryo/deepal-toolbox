package dev.deepal.toolbox

import dev.deepal.toolbox.ui.AppEntry
import dev.deepal.toolbox.ui.AppPickerDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPickerTest {
    private val sampleApps = listOf(
        AppEntry("com.tencent.qqmusic", "QQ音乐"),
        AppEntry("com.netease.cloudmusic", "网易云音乐"),
        AppEntry("com.kugou.android", "酷狗音乐"),
        AppEntry("com.autonavi.amapauto", "高德地图车机版"),
        AppEntry("dev.deepal.toolbox", "深蓝工具箱")
    )

    @Test
    fun filterByAppName() {
        val matched = AppPickerDialog.filterApps(sampleApps, "网易")
        assertEquals(1, matched.size)
        assertEquals("网易云音乐", matched[0].label)
    }

    @Test
    fun filterByPackageName() {
        val matched = AppPickerDialog.filterApps(sampleApps, "tencent")
        assertEquals(1, matched.size)
        assertEquals("com.tencent.qqmusic", matched[0].packageName)
    }

    @Test
    fun filterCaseInsensitive() {
        val matched = AppPickerDialog.filterApps(sampleApps, "  QQ  ")
        assertEquals(1, matched.size)
        assertEquals("QQ音乐", matched[0].label)
    }

    @Test
    fun filterEmptyReturnsAll() {
        val matched = AppPickerDialog.filterApps(sampleApps, "   ")
        assertEquals(5, matched.size)
    }

    @Test
    fun filterNoMatchReturnsEmpty() {
        val matched = AppPickerDialog.filterApps(sampleApps, "notfoundxyz")
        assertTrue(matched.isEmpty())
    }
}
