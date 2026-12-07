package dev.deepal.toolbox.island

import dev.deepal.toolbox.R
import java.util.Locale

data class IslandIconSpec(
    val key: String,
    val drawableRes: Int,
    val label: String
)

/**
 * 灵动岛左侧图标映射。
 * 严格约束：车机 SystemUI 仅安全支持静态 PNG Drawable 资源 ID 作为 smallIcon，
 * 严禁任何动态 Bitmap / Icon.createWithBitmap。
 */
object SceneIslandIcons {
    private val GENERIC_SPEC = IslandIconSpec(
        key = "generic",
        drawableRes = R.drawable.ic_island_generic,
        label = "通用音符"
    )

    private val SPECS_BY_KEY = mapOf(
        "netease" to IslandIconSpec("netease", R.drawable.ic_island_netease, "网易云音乐"),
        "kugou" to IslandIconSpec("kugou", R.drawable.ic_island_kugou, "酷狗音乐"),
        "kuwo" to IslandIconSpec("kuwo", R.drawable.ic_island_kuwo, "酷我音乐"),
        "soda" to IslandIconSpec("soda", R.drawable.ic_island_soda, "汽水音乐"),
        "apple" to IslandIconSpec("apple", R.drawable.ic_island_apple, "Apple Music"),
        "spotify" to IslandIconSpec("spotify", R.drawable.ic_island_spotify, "Spotify"),
        "qqmusic" to IslandIconSpec("qqmusic", R.drawable.ic_island_qqmusic, "QQ 音乐"),
        "ximalaya" to IslandIconSpec("ximalaya", R.drawable.ic_island_ximalaya, "喜马拉雅"),
        "bilibili" to IslandIconSpec("bilibili", R.drawable.ic_island_bilibili, "哔哩哔哩"),
        "youtube" to IslandIconSpec("youtube", R.drawable.ic_island_youtube, "YouTube"),
        "generic" to GENERIC_SPEC
    )

    fun resolveKey(packageName: String?): String {
        val pkg = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (pkg.isEmpty()) return "generic"
        return when {
            pkg == "com.netease.cloudmusic" ||
                pkg.startsWith("com.netease.cloudmusic.") ||
                pkg == "com.netease.play" -> "netease"

            pkg == "com.kugou.android" ||
                pkg.startsWith("com.kugou.") -> "kugou"

            pkg == "cn.kuwo.player" ||
                pkg.startsWith("cn.kuwo.") -> "kuwo"

            pkg == "com.luna.music" ||
                pkg.startsWith("com.luna.") -> "soda"

            pkg == "com.apple.android.music" ||
                pkg.startsWith("com.apple.android.music.") -> "apple"

            pkg == "com.spotify.music" ||
                pkg.startsWith("com.spotify.") -> "spotify"

            pkg == "com.tencent.qqmusic" ||
                pkg.startsWith("com.tencent.qqmusic") ||
                pkg == "com.tencent.karaoke" -> "qqmusic"

            pkg == "com.ximalaya.ting.android" ||
                pkg.startsWith("com.ximalaya.") -> "ximalaya"

            pkg == "tv.danmaku.bili" ||
                pkg.startsWith("tv.danmaku.bili.") ||
                pkg == "com.bilibili.app.in" ||
                pkg.startsWith("com.bilibili.") -> "bilibili"

            pkg == "com.google.android.apps.youtube.music" ||
                pkg == "com.google.android.youtube" ||
                pkg.startsWith("com.google.android.apps.youtube.") -> "youtube"

            else -> "generic"
        }
    }

    fun resolve(packageName: String?): IslandIconSpec {
        val key = resolveKey(packageName)
        return SPECS_BY_KEY[key] ?: GENERIC_SPEC
    }
}
