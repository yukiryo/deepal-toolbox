package dev.deepal.toolbox

import dev.deepal.toolbox.ui.AppEntry
import dev.deepal.toolbox.ui.AppMultiSelectionState
import dev.deepal.toolbox.ui.AppPickerDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPickerTest {
    private val sampleApps = listOf(
        AppEntry("com.tencent.qqmusic", "QQ音乐"),
        AppEntry("com.netease.cloudmusic", "网易云音乐"),
        AppEntry("com.kugou.android", "酷狗音乐"),
        AppEntry("com.autonavi.amapauto", "高德地图车机版"),
        AppEntry("dev.deepal.toolbox", "深蓝L06工具箱")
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

    @Test
    fun multiSelectPreservesSelectionAcrossSearchAndOutputsOriginalOrder() {
        val state = AppMultiSelectionState(
            allApps = sampleApps,
            initialSelectedPackages = setOf(
                "dev.deepal.toolbox",
                "com.tencent.qqmusic",
                "com.missing.uninstalled"
            )
        )
        assertEquals(2, state.selectedCount)
        assertTrue(state.isSelected("com.tencent.qqmusic"))
        assertTrue(state.isSelected("dev.deepal.toolbox"))
        assertFalse(state.isSelected("com.missing.uninstalled"))

        val musicFiltered = AppPickerDialog.filterApps(sampleApps, "网易")
        assertEquals(1, musicFiltered.size)
        assertTrue(state.toggle(musicFiltered[0].packageName))

        val qqFiltered = AppPickerDialog.filterApps(sampleApps, "qq")
        assertEquals(1, qqFiltered.size)
        assertFalse(state.toggle(qqFiltered[0].packageName))

        val restoredAll = AppPickerDialog.filterApps(sampleApps, "")
        assertEquals(5, restoredAll.size)
        assertEquals(2, state.selectedCount)
        assertEquals(
            listOf(
                AppEntry("com.netease.cloudmusic", "网易云音乐"),
                AppEntry("dev.deepal.toolbox", "深蓝L06工具箱")
            ),
            state.selectedApps()
        )
    }

    @Test
    fun multiSelectAllowsClearingAllSelections() {
        val state = AppMultiSelectionState(
            allApps = sampleApps,
            initialSelectedPackages = setOf("com.kugou.android")
        )
        assertEquals(1, state.selectedCount)
        assertFalse(state.toggle("com.kugou.android"))
        assertEquals(0, state.selectedCount)
        assertTrue(state.selectedApps().isEmpty())
        assertEquals("确定", AppPickerDialog.confirmButtonText(state.selectedCount))
    }

    @Test
    fun multiSelectListHeightAndStatusTextAdaptToViewport() {
        // 列表高度 = min(视口上限, 行数 × 60dp + 8dp)：少条目不撑满空白，条目多才封顶滚动
        assertEquals(8f, AppPickerDialog.computeListHeightDp(720f, 0), 0.01f)
        assertEquals(68f, AppPickerDialog.computeListHeightDp(720f, 1), 0.01f)
        assertEquals(308f, AppPickerDialog.computeListHeightDp(720f, 5), 0.01f)
        assertEquals(360f, AppPickerDialog.computeListHeightDp(720f, 6), 0.01f)
        assertEquals(240f, AppPickerDialog.computeListHeightDp(480f, 4), 0.01f)
        assertEquals(120f, AppPickerDialog.computeListHeightDp(360f, 5), 0.01f)

        assertEquals(
            "共 5 个应用 · 已选 2 个",
            AppPickerDialog.formatStatusText(5, 5, "", 2, multiSelect = true)
        )
        assertEquals(
            "找到 1 个匹配 · 已选 2 个",
            AppPickerDialog.formatStatusText(5, 1, "网易", 2, multiSelect = true)
        )
        assertEquals("确定（2）", AppPickerDialog.confirmButtonText(2))
    }

    @Test
    fun formatPrunedAppsNoticeReturnsNullWhenEmptyOrBlank() {
        assertNull(AppPickerDialog.formatPrunedAppsNotice(emptyList()))
        assertNull(AppPickerDialog.formatPrunedAppsNotice(listOf("", "   ", "\t"), "列表为空，已自动停用"))
    }

    @Test
    fun formatPrunedAppsNoticeFormatsSingleTwoAndManyApps() {
        assertEquals(
            "已自动移除已卸载应用：QQ音乐",
            AppPickerDialog.formatPrunedAppsNotice(listOf("QQ音乐"))
        )
        assertEquals(
            "已自动移除已卸载应用：QQ音乐、网易云音乐",
            AppPickerDialog.formatPrunedAppsNotice(listOf("QQ音乐", "网易云音乐"))
        )
        assertEquals(
            "已自动移除已卸载应用：QQ音乐、网易云音乐 等 3 个",
            AppPickerDialog.formatPrunedAppsNotice(listOf("QQ音乐", "网易云音乐", "酷狗音乐"))
        )
        assertEquals(
            "已自动移除已卸载应用：QQ音乐、网易云音乐 等 4 个",
            AppPickerDialog.formatPrunedAppsNotice(listOf("QQ音乐", "网易云音乐", "酷狗音乐", "高德地图车机版"))
        )
    }

    @Test
    fun formatPrunedAppsNoticeTrimsDeduplicatesAndAppendsStopNote() {
        assertEquals(
            "已自动移除已卸载应用：QQ音乐、网易云音乐",
            AppPickerDialog.formatPrunedAppsNotice(listOf("  QQ音乐 ", "", "  ", "QQ音乐", " 网易云音乐", "网易云音乐  "))
        )
        assertEquals(
            "已自动移除已卸载应用：高德地图",
            AppPickerDialog.formatPrunedAppsNotice(listOf(" 高德地图 ", "高德地图"))
        )
        assertEquals(
            "已自动移除已卸载应用：A、B 等 3 个",
            AppPickerDialog.formatPrunedAppsNotice(listOf("A", " A ", "B", "", "C", "B"))
        )
        assertEquals(
            "已自动移除已卸载应用：QQ音乐（列表为空，已自动停用）",
            AppPickerDialog.formatPrunedAppsNotice(listOf("QQ音乐"), "列表为空，已自动停用")
        )
        assertEquals(
            "已自动移除已卸载应用：QQ音乐、网易云音乐 等 3 个（列表为空，已自动停用）",
            AppPickerDialog.formatPrunedAppsNotice(listOf("QQ音乐", "网易云音乐", "酷狗音乐"), " 列表为空，已自动停用 ")
        )
        assertEquals(
            "已自动移除已卸载应用：QQ音乐",
            AppPickerDialog.formatPrunedAppsNotice(listOf("QQ音乐"), "   ")
        )
    }
}