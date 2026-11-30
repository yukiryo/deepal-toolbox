package dev.deepal.toolbox.mediacard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCardSlotsTest {
    @Test
    fun slotsCoverAllVehicleSourcesWithUniquePackages() {
        assertEquals(26, MediaCardSlots.ALL.size)
        assertEquals(26, MediaCardSlots.ALL.map { it.packageName }.distinct().size)
        assertTrue(MediaCardSlots.ALL.all { it.packageName.isNotBlank() })
        assertTrue(MediaCardSlots.ALL.all { it.label.isNotBlank() })
        assertEquals("喜马拉雅", MediaCardSlots.ALL.first().label)
        assertEquals("com.qiwu.story", MediaCardSlots.ALL.last().packageName)
    }

    @Test
    fun findAndDisplayNameFallBackToPackage() {
        assertEquals("酷我音乐", MediaCardSlots.find("cn.kuwo.kwmusiccar")?.label)
        assertNull(MediaCardSlots.find("com.example.missing"))
        assertNull(MediaCardSlots.find(null))
        assertEquals("酷我音乐（cn.kuwo.kwmusiccar）", MediaCardSlots.displayName("cn.kuwo.kwmusiccar"))
        assertEquals("com.example.missing", MediaCardSlots.displayName("com.example.missing"))
        assertEquals("听见广播（cn.cbct.seefmcar）", MediaCardSlots.displayName("cn.cbct.seefmcar"))
        // 标题与包名相同时只显示包名一次（槽位清单已全部补成应用名，这里用合成槽位守住兜底逻辑）。
        assertEquals(
            "com.example.app",
            MediaCardSlot("com.example.app", "com.example.app").displayName
        )
        assertEquals("", MediaCardSlots.displayName(""))
    }

    @Test
    fun parseAcceptsBundledShapeAndRejectsWrongIdentity() {
        val json = """
            {
              "templatePackage": "dev.deepal.medicard.bridge.tpl",
              "authority": "dev.deepal.medicard.bridge",
              "slots": [
                { "package": "com.ximalaya.ting.android.car", "label": "喜马拉雅" },
                { "package": "com.qiwu.story", "label": "com.qiwu.story" }
              ]
            }
        """.trimIndent()
        val parsed = MediaCardSlots.parse(json)
        assertEquals(2, parsed.size)
        assertEquals("喜马拉雅", parsed[0].label)
        assertEquals("com.qiwu.story", parsed[1].label)

        val wrongTemplate = json.replace(
            "dev.deepal.medicard.bridge.tpl",
            "dev.deepal.bridge.tpl"
        )
        assertTrue(runCatching { MediaCardSlots.parse(wrongTemplate) }.isFailure)

        val wrongAuthority = json.replace(
            "\"authority\": \"dev.deepal.medicard.bridge\"",
            "\"authority\": \"dev.deepal.other.bridge\""
        )
        assertTrue(runCatching { MediaCardSlots.parse(wrongAuthority) }.isFailure)

        val unknownSlot = json.replace("com.qiwu.story", "com.example.unknown")
        assertTrue(runCatching { MediaCardSlots.parse(unknownSlot) }.isFailure)
    }
}
