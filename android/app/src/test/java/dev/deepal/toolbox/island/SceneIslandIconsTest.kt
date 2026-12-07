package dev.deepal.toolbox.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneIslandIconsTest {

    @Test
    fun mapsMajorMusicPackagesAndSubPackagesToExpectedKeys() {
        assertEquals("netease", SceneIslandIcons.resolveKey("com.netease.cloudmusic"))
        assertEquals("netease", SceneIslandIcons.resolveKey(" COM.NETEASE.CLOUDMUSIC.IOT "))
        assertEquals("kugou", SceneIslandIcons.resolveKey("com.kugou.android.auto"))
        assertEquals("kugou", SceneIslandIcons.resolveKey("com.kugou.android"))
        assertEquals("kuwo", SceneIslandIcons.resolveKey("cn.kuwo.kwmusiccar"))
        assertEquals("kuwo", SceneIslandIcons.resolveKey("cn.kuwo.player"))
        assertEquals("soda", SceneIslandIcons.resolveKey("com.luna.music"))
        assertEquals("apple", SceneIslandIcons.resolveKey("com.apple.android.music"))
        assertEquals("spotify", SceneIslandIcons.resolveKey("com.spotify.music"))
        assertEquals("qqmusic", SceneIslandIcons.resolveKey("com.tencent.qqmusic"))
        assertEquals("qqmusic", SceneIslandIcons.resolveKey("com.tencent.qqmusicpad"))
        assertEquals("ximalaya", SceneIslandIcons.resolveKey("com.ximalaya.ting.android.car"))
        assertEquals("bilibili", SceneIslandIcons.resolveKey("tv.danmaku.bili"))
        assertEquals("bilibili", SceneIslandIcons.resolveKey("com.bilibili.app.hd"))
        assertEquals("youtube", SceneIslandIcons.resolveKey("com.google.android.apps.youtube.music"))
    }

    @Test
    fun fallsBackToGenericForUnknownOrBlankPackagesAndProvidesDistinctResources() {
        assertEquals("generic", SceneIslandIcons.resolveKey(null))
        assertEquals("generic", SceneIslandIcons.resolveKey(""))
        assertEquals("generic", SceneIslandIcons.resolveKey("   "))
        assertEquals("generic", SceneIslandIcons.resolveKey("com.example.unknownplayer"))

        val distinctDrawables = listOf(
            "com.netease.cloudmusic",
            "com.kugou.android",
            "cn.kuwo.player",
            "com.luna.music",
            "com.apple.android.music",
            "com.spotify.music",
            "com.tencent.qqmusic",
            "com.ximalaya.ting.android",
            "tv.danmaku.bili",
            "com.google.android.apps.youtube.music",
            "com.example.unknown"
        ).map { SceneIslandIcons.resolve(it).drawableRes }

        assertTrue(distinctDrawables.all { it != 0 })
        assertEquals(11, distinctDrawables.toSet().size)
    }
}
