package dev.deepal.toolbox

import dev.deepal.toolbox.mediacard.MediaCardSlot
import dev.deepal.toolbox.mediacard.MediaCardSlotPicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCardSlotPickerTest {

    private val slots = listOf(
        MediaCardSlot("com.kuwo.kwmusiccar", "酷我音乐"),
        MediaCardSlot("com.ximalaya.ting.android.car", "喜马拉雅"),
        MediaCardSlot("com.ximalaya.ting.android.carkids", "喜马拉雅儿童"),
        MediaCardSlot("com.edog.car", "com.edog.car")
    )

    @Test
    fun availableSlotsComeFirstAndKeepStableOrder() {
        val choices = MediaCardSlotPicker.choices(
            slots = slots,
            occupiedPackages = setOf("com.kuwo.kwmusiccar"),
            selectedPackage = ""
        )
        assertEquals(
            listOf(
                "com.edog.car",
                "com.ximalaya.ting.android.car",
                "com.ximalaya.ting.android.carkids",
                "com.kuwo.kwmusiccar"
            ),
            choices.map { it.slot.packageName }
        )
    }

    @Test
    fun badgesAndSelectabilityFollowOccupancyAndSelection() {
        val choices = MediaCardSlotPicker.choices(
            slots = slots,
            occupiedPackages = setOf("com.kuwo.kwmusiccar"),
            selectedPackage = "com.ximalaya.ting.android.car"
        )
        val selected = choices.first { it.slot.packageName == "com.ximalaya.ting.android.car" }
        val occupied = choices.first { it.slot.packageName == "com.kuwo.kwmusiccar" }
        val available = choices.first { it.slot.packageName == "com.edog.car" }

        assertEquals("当前已选", selected.badge)
        assertTrue(selected.selectable)
        assertEquals("已占用", occupied.badge)
        assertFalse(occupied.selectable)
        assertEquals("可用", available.badge)
        assertTrue(available.selectable)
        assertEquals("可用 3 个，已占用 1 个。已占用的来源被车机真实应用使用，不能覆盖。", MediaCardSlotPicker.summaryLine(choices))
    }

    @Test
    fun listHeightStaysUsableAcrossWindowHeights() {
        // 车机窗口在应用 dp 空间约 720dp：要够高（远大于两行），但不能超窗口
        assertEquals(420f, MediaCardSlotPicker.listHeightDp(720f))
        // 常规手机竖屏
        assertEquals(420f, MediaCardSlotPicker.listHeightDp(900f))
        assertEquals(384f, MediaCardSlotPicker.listHeightDp(480f))
        // 极端矮窗口：不能超出"窗口高度减标题/摘要/按钮"
        assertEquals(92f, MediaCardSlotPicker.listHeightDp(180f))
        // 未知高度回退
        assertEquals(160f, MediaCardSlotPicker.listHeightDp(0f))
    }
}
