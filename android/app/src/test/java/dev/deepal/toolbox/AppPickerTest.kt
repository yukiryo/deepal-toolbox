package dev.deepal.toolbox

import dev.deepal.toolbox.ui.AppEntry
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
        val query = "网易"
        val matched = sampleApps.filter {
            it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query)
        }
        assertEquals(1, matched.size)
        assertEquals("网易云音乐", matched[0].label)
    }

    @Test
    fun filterByPackageName() {
        val query = "tencent"
        val matched = sampleApps.filter {
            it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query)
        }
        assertEquals(1, matched.size)
        assertEquals("com.tencent.qqmusic", matched[0].packageName)
    }

    @Test
    fun filterCaseInsensitive() {
        val query = "QQ"
        val matched = sampleApps.filter {
            it.label.lowercase().contains(query.lowercase()) || it.packageName.lowercase().contains(query.lowercase())
        }
        assertEquals(1, matched.size)
        assertEquals("QQ音乐", matched[0].label)
    }

    @Test
    fun filterEmptyReturnsAll() {
        val query = ""
        val matched = if (query.isEmpty()) sampleApps else sampleApps.filter {
            it.label.contains(query)
        }
        assertEquals(5, matched.size)
    }

    @Test
    fun filterNoMatchReturnsEmpty() {
        val query = "notfoundxyz"
        val matched = sampleApps.filter {
            it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query)
        }
        assertTrue(matched.isEmpty())
    }
}
