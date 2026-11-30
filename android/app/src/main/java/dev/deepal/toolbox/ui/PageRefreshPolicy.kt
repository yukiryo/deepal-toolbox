package dev.deepal.toolbox.ui

/**
 * 一次页面刷新用的状态快照：把“需要动画的关键字段”和“高频进度字段”分开。
 *
 * 每秒轮询的页面（HUD 歌词桥、主页媒体卡片）用它在旧/新状态之间做差，
 * 避免没变化时反复改文本、反复触发文字动画导致的抖动与读屏刷屏。
 */
data class PageRefreshSnapshot(
    /** 曲目标识：来源包名 + 歌名。变化即切歌，允许动画。 */
    val trackKey: String = "",
    /** 播放态与运行态：启用、运行、仪表连接、歌词状态等。变化允许动画。 */
    val playState: String = "",
    /** 匹配状态：缓存来源、歌词提示、错误等。变化允许动画。 */
    val matchState: String = "",
    /** 其余关键文本：歌手、歌词换句、显示设置、测速结果等。变化只更新、不动画。 */
    val textKey: String = "",
    /** 高频进度/位置字段：只直接赋值，不参与动画判定。 */
    val progress: String = ""
)

data class PageRefreshDecision(
    /** 关键字段是否有变化：false 时页面不要碰任何文本。 */
    val updateText: Boolean,
    /** 是否允许播放文字动画：只有切歌、播放态变化、匹配状态变化才为 true。 */
    val animate: Boolean,
    /** 高频进度字段是否有变化：true 时直接赋值（不带动画）。 */
    val updateProgress: Boolean
)

object PageRefreshPolicy {
    fun compare(
        previous: PageRefreshSnapshot?,
        next: PageRefreshSnapshot
    ): PageRefreshDecision {
        if (previous == null) {
            // 首次渲染：直接铺满，不做动画。
            return PageRefreshDecision(updateText = true, animate = false, updateProgress = true)
        }
        val trackChanged = previous.trackKey != next.trackKey
        val playChanged = previous.playState != next.playState
        val matchChanged = previous.matchState != next.matchState
        val textChanged = previous.textKey != next.textKey
        return PageRefreshDecision(
            updateText = trackChanged || playChanged || matchChanged || textChanged,
            animate = trackChanged || playChanged || matchChanged,
            updateProgress = previous.progress != next.progress
        )
    }
}
