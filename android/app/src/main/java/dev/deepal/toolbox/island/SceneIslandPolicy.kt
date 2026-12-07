package dev.deepal.toolbox.island

import java.util.Locale

data class MediaCandidate(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val isPaused: Boolean,
    val isBluetooth: Boolean
)

enum class YieldReason(val outcome: String, val label: String) {
    NONE("", ""),
    CALL(SceneIslandSettings.OUTCOME_YIELD_CALL, "通话或语音占用中，灵动岛已自动避让"),
    NATIVE_QQ(SceneIslandSettings.OUTCOME_YIELD_NATIVE, "车机原生 QQ 音乐正在播放，灵动岛已自动避让"),
    BLUETOOTH(SceneIslandSettings.OUTCOME_YIELD_NATIVE, "车机蓝牙音乐正在播放，灵动岛已自动避让"),
    CAR_NATIVE_MEDIA(SceneIslandSettings.OUTCOME_YIELD_NATIVE, "车机原生媒体正在播放，灵动岛已自动避让")
}

sealed class SourceDecision {
    data class Yield(val reason: YieldReason, val detail: String) : SourceDecision()
    data class Show(val candidate: MediaCandidate) : SourceDecision()
    data class Hide(val paused: Boolean) : SourceDecision()
}

data class IslandNotificationContent(
    val title: String,
    val subText: String,
    val iconKey: String,
    val targetPackage: String,
    val showingLyric: Boolean
)

enum class IslandBadgeTone { NEUTRAL, ACTIVE, SUCCESS, WARNING, ERROR }

data class IslandBadgeSpec(val label: String, val tone: IslandBadgeTone)

/**
 * 桌面灵动岛核心决策策略（纯 Kotlin，可独立单测）。
 */
object SceneIslandPolicy {
    const val NATIVE_QQ_MUSIC = "com.tinnove.qqmusic"
    private val NATIVE_CAR_PACKAGES = setOf(
        NATIVE_QQ_MUSIC,
        "com.tinnove.mediacenter",
        "com.tinnove.music",
        "com.tinnove.radio",
        "com.tinnove.btmusic"
    )

    fun isNativeCarMediaPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (pkg.isEmpty()) return false
        if (pkg in NATIVE_CAR_PACKAGES) return true
        return pkg.startsWith("com.tinnove.") && pkg != "com.tinnove.launcher"
    }

    fun decideSource(
        inCall: Boolean,
        candidates: List<MediaCandidate>,
        ownPackage: String,
        installedBridgePackage: String?
    ): SourceDecision {
        if (inCall) {
            return SourceDecision.Yield(YieldReason.CALL, YieldReason.CALL.label)
        }

        val own = ownPackage.trim().lowercase(Locale.ROOT)
        val bridge = installedBridgePackage?.trim()?.lowercase(Locale.ROOT).orEmpty()

        val filtered = candidates.filter { item ->
            val pkg = item.packageName.trim().lowercase(Locale.ROOT)
            pkg.isNotEmpty() && pkg != own && (bridge.isEmpty() || pkg != bridge)
        }

        // 先检查正在播放的车机原生音源（蓝牙 / 原厂 QQ 音乐 / 车机媒体中心）
        for (item in filtered) {
            if (!item.isPlaying) continue
            val pkg = item.packageName.trim().lowercase(Locale.ROOT)
            if (item.isBluetooth) {
                return SourceDecision.Yield(YieldReason.BLUETOOTH, YieldReason.BLUETOOTH.label)
            }
            if (pkg == NATIVE_QQ_MUSIC) {
                return SourceDecision.Yield(YieldReason.NATIVE_QQ, YieldReason.NATIVE_QQ.label)
            }
            if (isNativeCarMediaPackage(pkg)) {
                return SourceDecision.Yield(
                    YieldReason.CAR_NATIVE_MEDIA,
                    "${YieldReason.CAR_NATIVE_MEDIA.label}（${item.packageName}）"
                )
            }
        }

        // 再挑选第一个正在播放且带歌名的第三方音乐播放器
        val activeThirdParty = filtered.firstOrNull { item ->
            !item.isBluetooth &&
                !isNativeCarMediaPackage(item.packageName) &&
                item.isPlaying &&
                cleanText(item.title, 120).isNotEmpty()
        }
        if (activeThirdParty != null) {
            return SourceDecision.Show(activeThirdParty)
        }

        val anyPaused = filtered.any { item ->
            !item.isBluetooth &&
                !isNativeCarMediaPackage(item.packageName) &&
                item.isPaused
        }
        return SourceDecision.Hide(paused = anyPaused)
    }

    fun buildContent(
        mode: SceneIslandDisplayMode,
        candidate: MediaCandidate,
        currentLyric: String?,
        iconKey: String
    ): IslandNotificationContent {
        val cleanTitle = cleanText(candidate.title, 120).ifEmpty { "正在播放" }
        val cleanArtist = cleanText(candidate.artist, 80)
        val cleanApp = cleanText(candidate.appLabel, 40)
        val fallbackSubText = cleanArtist.ifBlank { cleanApp }

        if (mode == SceneIslandDisplayMode.LYRICS) {
            val cleanLyric = cleanText(currentLyric, 120)
            if (cleanLyric.isNotEmpty()) {
                return IslandNotificationContent(
                    title = cleanLyric,
                    subText = cleanTitle,
                    iconKey = iconKey,
                    targetPackage = candidate.packageName.trim(),
                    showingLyric = true
                )
            }
        }

        return IslandNotificationContent(
            title = cleanTitle,
            subText = fallbackSubText,
            iconKey = iconKey,
            targetPackage = candidate.packageName.trim(),
            showingLyric = false
        )
    }

    fun shouldRepublish(
        previous: IslandNotificationContent?,
        next: IslandNotificationContent
    ): Boolean {
        if (previous == null) return true
        return previous.title != next.title ||
            previous.subText != next.subText ||
            previous.iconKey != next.iconKey ||
            previous.targetPackage != next.targetPackage
    }

    fun badgeFor(
        state: SceneIslandState,
        hasNotificationAccess: Boolean,
        hasPostNotifications: Boolean,
        serviceRunning: Boolean
    ): IslandBadgeSpec = when {
        !hasNotificationAccess || !hasPostNotifications ->
            IslandBadgeSpec("需授权", if (state.enabled) IslandBadgeTone.WARNING else IslandBadgeTone.NEUTRAL)

        !state.enabled ->
            IslandBadgeSpec("已关闭", IslandBadgeTone.NEUTRAL)

        state.lastError.isNotBlank() && state.lastOutcome == SceneIslandSettings.OUTCOME_ERROR ->
            IslandBadgeSpec("异常", IslandBadgeTone.ERROR)

        !state.running && !serviceRunning ->
            IslandBadgeSpec("待启动", IslandBadgeTone.WARNING)

        state.lastOutcome == SceneIslandSettings.OUTCOME_YIELD_CALL ||
            state.lastOutcome == SceneIslandSettings.OUTCOME_YIELD_NATIVE ->
            IslandBadgeSpec("已避让", IslandBadgeTone.ACTIVE)

        state.lastOutcome == SceneIslandSettings.OUTCOME_SHOWING_TITLE ||
            state.lastOutcome == SceneIslandSettings.OUTCOME_SHOWING_LYRIC ||
            state.lastOutcome == SceneIslandSettings.OUTCOME_SEARCHING ->
            IslandBadgeSpec("显示中", IslandBadgeTone.SUCCESS)

        else ->
            IslandBadgeSpec("待机", IslandBadgeTone.ACTIVE)
    }

    fun statusSummary(
        state: SceneIslandState,
        hasNotificationAccess: Boolean,
        hasPostNotifications: Boolean,
        serviceRunning: Boolean
    ): String {
        val modeLabel = state.displayMode.label
        return when {
            !hasNotificationAccess && !hasPostNotifications ->
                "缺少「媒体读取权限」与「通知权限」：请先完成下方两项授权后再开启。"

            !hasNotificationAccess ->
                "缺少「媒体读取权限（通知使用权）」：请先在下方授权读取正在播放的音乐。"

            !hasPostNotifications ->
                "缺少「通知发送权限」：桌面灵动岛依赖系统通知通道显示，请点击下方按钮开启通知权限。"

            !state.enabled ->
                "已关闭（当前选择：$modeLabel）。开启后将在第三方音乐播放时自动上岛。"

            state.lastError.isNotBlank() && state.lastOutcome == SceneIslandSettings.OUTCOME_ERROR ->
                state.lastError

            !state.running && !serviceRunning ->
                "正在启动桌面灵动岛服务…"

            state.lastOutcome == SceneIslandSettings.OUTCOME_YIELD_CALL ||
                state.lastOutcome == SceneIslandSettings.OUTCOME_YIELD_NATIVE ->
                "已避让：${state.lastYieldReason.ifBlank { "车机原生场景优先显示" }}"

            state.lastOutcome == SceneIslandSettings.OUTCOME_SHOWING_LYRIC -> {
                val app = state.lastAppLabel.ifBlank { state.lastPackage }
                val text = state.lastDisplayText.ifBlank { state.lastTitle }
                "实时歌词显示中（$app）：$text"
            }

            state.lastOutcome == SceneIslandSettings.OUTCOME_SHOWING_TITLE ||
                state.lastOutcome == SceneIslandSettings.OUTCOME_SEARCHING -> {
                val app = state.lastAppLabel.ifBlank { state.lastPackage }
                val song = state.lastTitle.ifBlank { state.lastDisplayText }
                val hint = if (state.displayMode == SceneIslandDisplayMode.LYRICS) "（歌名兜底中）" else ""
                "正在显示歌名$hint（$app）：$song"
            }

            state.lastOutcome == SceneIslandSettings.OUTCOME_PAUSED ->
                "音乐已暂停，灵动岛已立即收起；恢复播放后自动上岛。"

            else ->
                "待机中（模式：$modeLabel）：等待第三方音乐播放。"
        }
    }

    internal fun cleanText(value: String?, maxLength: Int): String {
        if (value == null || maxLength <= 0) return ""
        val result = StringBuilder(minOf(value.length, maxLength))
        var lastSpace = false
        var index = 0
        while (index < value.length && result.length < maxLength) {
            val ch = value[index]
            if (Character.isISOControl(ch) || ch == '\uFFFD') {
                if (!lastSpace && result.isNotEmpty()) {
                    result.append(' ')
                    lastSpace = true
                }
                index++
                continue
            }
            if (Character.isWhitespace(ch)) {
                if (!lastSpace && result.isNotEmpty()) {
                    result.append(' ')
                    lastSpace = true
                }
                index++
                continue
            }
            result.append(ch)
            lastSpace = false
            index++
        }
        return result.toString().trim()
    }
}
