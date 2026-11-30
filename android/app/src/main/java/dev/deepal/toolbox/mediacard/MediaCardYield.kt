package dev.deepal.toolbox.mediacard

import java.util.Locale

enum class MediaCardYieldDecision { TAKE, YIELD, IDLE }

/**
 * 判断工具箱该不该把当前候选会话发布到主页卡片。
 *
 * 车机已经能自己认出来源的播放器（TINNOVE 定制、酷狗车机版、网易云 IoT、喜马拉雅、海贝等）
 * 正在播放时，桥主动让位，避免和车机原生卡片抢同一块位置。
 */
object MediaCardYield {
    private val RECOGNIZED_EXACT = setOf(
        "com.kugou.android.auto",
        "com.netease.cloudmusic.iot",
        "com.hiby.music"
    )
    private val RECOGNIZED_PREFIXES = listOf(
        "com.tinnove.",
        "com.ximalaya."
    )

    /** 车机已认来源，命中即让位。 */
    fun isCarSource(packageName: String?): Boolean {
        val target = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (target.isEmpty()) return false
        if (RECOGNIZED_EXACT.any { target == it }) return true
        return RECOGNIZED_PREFIXES.any { target.startsWith(it) }
    }

    /**
     * @param candidatePackage 当前候选媒体会话包名，没有会话时传 null/空
     * @param playing 候选会话是否正在播放（含缓冲/连接中）
     * @param installedBridgePackage 当前工具箱装好的桥槽位包名
     */
    fun decide(
        candidatePackage: String?,
        playing: Boolean,
        installedBridgePackage: String?
    ): MediaCardYieldDecision {
        val target = candidatePackage?.trim().orEmpty()
        if (target.isEmpty()) return MediaCardYieldDecision.IDLE
        val bridge = installedBridgePackage?.trim().orEmpty()
        if (bridge.isNotEmpty() && target == bridge) return MediaCardYieldDecision.YIELD
        if (isCarSource(target)) return MediaCardYieldDecision.YIELD
        return if (playing) MediaCardYieldDecision.TAKE else MediaCardYieldDecision.IDLE
    }

    /** 让位原因，写进状态行；包名可以记录，不涉及任何隐私内容。 */
    fun reason(candidatePackage: String?, installedBridgePackage: String?): String {
        val target = candidatePackage?.trim().orEmpty()
        if (target.isEmpty()) return ""
        val bridge = installedBridgePackage?.trim().orEmpty()
        if (bridge.isNotEmpty() && target == bridge) return "卡片桥自身会话"
        if (isCarSource(target)) return "车机原生来源：$target"
        return ""
    }
}
