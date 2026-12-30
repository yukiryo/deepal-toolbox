package dev.deepal.toolbox.ui.home

import java.util.Locale

enum class CarHomeLayout(
    val key: String,
    val title: String,
    val subtitle: String,
    val shortTag: String
) {
    TILE_DECK(
        key = "tile_deck",
        title = "灵动磁贴盘",
        subtitle = "曲奇大字计数与 Android 16 态形变磁贴",
        shortTag = "默认"
    ),
    VEHICLE_STAGE(
        key = "vehicle_stage",
        title = "L06 雕塑展台",
        subtitle = "实色几何拱门衬托官方深蓝 L06 车头",
        shortTag = "方案 B"
    ),
    EDITORIAL_BENTO(
        key = "editorial_bento",
        title = "Editorial Bento",
        subtitle = "四叶草品牌卡与全圆深蓝大数字胶囊",
        shortTag = "方案 C"
    ),
    CLASSIC_EXPRESSIVE(
        key = "classic_expressive",
        title = "经典正统重构",
        subtitle = "经典格局升级正统 HCT 三色与三联底栏",
        shortTag = "方案 A"
    );

    companion object {
        const val PREF_KEY = "car_home_layout"
        val DEFAULT: CarHomeLayout = TILE_DECK

        fun parse(raw: String?): CarHomeLayout {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT)
            if (normalized.isNullOrEmpty()) return DEFAULT
            return entries.firstOrNull { it.key == normalized } ?: DEFAULT
        }
    }
}
