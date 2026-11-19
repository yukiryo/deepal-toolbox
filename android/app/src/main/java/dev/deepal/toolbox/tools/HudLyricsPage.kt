package dev.deepal.toolbox.tools

import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.hud.HudDisplayOptions
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.hud.HudState
import dev.deepal.toolbox.ui.InlineInputField
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.addCard
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.inlineInput
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.materialSwitch
import dev.deepal.toolbox.ui.scroll
import dev.deepal.toolbox.ui.ExpandableOptionView
import dev.deepal.toolbox.ui.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class HudLyricsPage(private val activity: MainActivity) : ToolPage {
    override val isBusy: Boolean = false
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var disposed = false
    private var updating = false
    private var lastEnsureAt = 0L
    private var state = HudGateway.state(activity)
    private var toggle: MaterialSwitch? = null
    private var status: MaterialTextView? = null
    private var nowPlaying: MaterialTextView? = null
    private var lyric: MaterialTextView? = null
    private var connection: MaterialTextView? = null
    private var permission: MaterialTextView? = null
    private var error: MaterialTextView? = null
    private var openAccess: com.google.android.material.button.MaterialButton? = null
    private var pureDisplayOptionView: ExpandableOptionView? = null
    private var pureCustomInput: InlineInputField? = null
    private var pureSaveJob: Job? = null
    private var unmatchedDisplayOptionView: ExpandableOptionView? = null
    private var unmatchedCustomInput: InlineInputField? = null
    private var unmatchedSaveJob: Job? = null

    init {
        refreshLayout()
        startPolling()
    }

    override fun refreshLayout() {
        if (disposed) return
        val context = activity.uiContext
        updating = false
        val column = context.column()
        column.addView(context.text("HUD 歌词桥", TextStyles.HeadlineMedium))
        context.addSpace(column, 8)
        column.addView(context.text("读取正在播放的音乐，把同步歌词送到车机 HUD。", TextStyles.BodyLarge))
        context.addSpace(column, 20)

        val main = context.column(20)
        toggle = context.materialSwitch("同步歌词到 HUD", state.enabled) { value ->
            if (updating || disposed) return@materialSwitch
            if (!value) logAction("hud", "toggle", "用户关闭 HUD 歌词桥")
            else logAction("hud", "toggle", "用户开启 HUD 歌词桥")
            applyState(HudGateway.setEnabled(activity, value))
        }.apply { contentDescription = "开启或关闭 HUD 歌词桥" }
        main.addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(main, 12)
        status = context.text("", TextStyles.TitleMedium).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        main.addView(status)
        context.addCard(column, main)

        context.addSpace(column, 20)
        val display = context.column(20)
        display.addView(context.text("歌词显示", TextStyles.TitleLarge))
        context.addSpace(display, 8)
        display.addView(context.text("纯音乐或未匹配到歌词时，HUD 歌词区域显示的内容。", TextStyles.BodyMedium))
        context.addSpace(display, 12)
        val pureLabels = listOf(HudDisplayOptions.PURE_MUSIC_DEFAULT, "歌名", "自定义", "不显示")
        pureDisplayOptionView = ExpandableOptionView(context).apply {
            contentDescription = "设置纯音乐时显示内容"
            setHeaderText("纯音乐时显示：" + HudDisplayOptions.summary(
                state.pureMusicDisplay,
                state.pureMusicCustom,
                HudDisplayOptions.PURE_MUSIC_DEFAULT
            ).compact())
            setItems(pureLabels, pureModes.indexOf(HudDisplayOptions.mode(state.pureMusicDisplay))) { which ->
                if (disposed || which !in pureModes.indices) return@setItems
                val mode = pureModes[which]
                pureSaveJob?.cancel()
                if (mode == HudDisplayOptions.MODE_CUSTOM) {
                    pureCustomInput?.visibility = View.VISIBLE
                    pureCustomInput?.requestFocusAndKeyboard()
                    val currentText = pureCustomInput?.text.orEmpty()
                    saveDisplay(true, HudDisplayOptions.MODE_CUSTOM, currentText)
                } else {
                    pureCustomInput?.visibility = View.GONE
                    saveDisplay(true, mode, "")
                }
            }
            onExpandListener = {
                unmatchedDisplayOptionView?.collapse()
            }
        }
        display.addView(
            pureDisplayOptionView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        pureCustomInput = context.inlineInput(
            display,
            hint = "自定义纯音乐显示内容",
            value = state.pureMusicCustom,
            maxLength = HudDisplayOptions.MAX_CUSTOM_LENGTH,
            helperText = "最多 ${HudDisplayOptions.MAX_CUSTOM_LENGTH} 个字符，实时保存"
        ) { text ->
            if (state.pureMusicDisplay == HudDisplayOptions.MODE_CUSTOM) {
                scheduleSaveCustom(true, text)
            }
        }.apply {
            visibility = if (state.pureMusicDisplay == HudDisplayOptions.MODE_CUSTOM) View.VISIBLE else View.GONE
        }
        context.addSpace(display, 8)
        val unmatchedLabels = listOf(HudDisplayOptions.UNMATCHED_DEFAULT, "歌名", "自定义", "不显示")
        unmatchedDisplayOptionView = ExpandableOptionView(context).apply {
            contentDescription = "设置未匹配到歌词时显示内容"
            setHeaderText("未匹配到歌词时显示：" + HudDisplayOptions.summary(
                state.unmatchedDisplay,
                state.unmatchedCustom,
                HudDisplayOptions.UNMATCHED_DEFAULT
            ).compact())
            setItems(unmatchedLabels, unmatchedModes.indexOf(HudDisplayOptions.mode(state.unmatchedDisplay))) { which ->
                if (disposed || which !in unmatchedModes.indices) return@setItems
                val mode = unmatchedModes[which]
                unmatchedSaveJob?.cancel()
                if (mode == HudDisplayOptions.MODE_CUSTOM) {
                    unmatchedCustomInput?.visibility = View.VISIBLE
                    unmatchedCustomInput?.requestFocusAndKeyboard()
                    val currentText = unmatchedCustomInput?.text.orEmpty()
                    saveDisplay(false, HudDisplayOptions.MODE_CUSTOM, currentText)
                } else {
                    unmatchedCustomInput?.visibility = View.GONE
                    saveDisplay(false, mode, "")
                }
            }
            onExpandListener = {
                pureDisplayOptionView?.collapse()
            }
        }
        display.addView(
            unmatchedDisplayOptionView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        unmatchedCustomInput = context.inlineInput(
            display,
            hint = "自定义未匹配显示内容",
            value = state.unmatchedCustom,
            maxLength = HudDisplayOptions.MAX_CUSTOM_LENGTH,
            helperText = "最多 ${HudDisplayOptions.MAX_CUSTOM_LENGTH} 个字符，实时保存"
        ) { text ->
            if (state.unmatchedDisplay == HudDisplayOptions.MODE_CUSTOM) {
                scheduleSaveCustom(false, text)
            }
        }.apply {
            visibility = if (state.unmatchedDisplay == HudDisplayOptions.MODE_CUSTOM) View.VISIBLE else View.GONE
        }
        context.addCard(column, display)

        context.addSpace(column, 20)
        val current = context.column(20)
        current.addView(context.text("正在播放", TextStyles.TitleLarge))
        context.addSpace(current, 12)
        nowPlaying = context.text("", TextStyles.BodyLarge).apply { setTextIsSelectable(true) }
        current.addView(nowPlaying)
        context.addSpace(current, 12)
        lyric = context.text("", TextStyles.BodyLarge).apply { setTextIsSelectable(true) }
        current.addView(lyric)
        context.addSpace(current, 12)
        connection = context.text("", TextStyles.BodyLarge).apply { setTextIsSelectable(true) }
        current.addView(connection)
        context.addCard(column, current)

        context.addSpace(column, 20)
        val access = context.column(20)
        access.addView(context.text("媒体读取权限", TextStyles.TitleLarge))
        context.addSpace(access, 12)
        permission = context.text("", TextStyles.BodyLarge)
        access.addView(permission)
        context.addSpace(access, 12)
        openAccess = context.button("允许读取正在播放的音乐") {
            val result = HudGateway.openAccessSettings(activity)
            if (result.isFailure) activity.showError("未能打开媒体读取权限页面，请在系统设置中进入通知使用权。")
            update()
        }
        access.addView(openAccess, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(access, 12)
        access.addView(context.text("在系统列表中找到“深蓝工具箱”，打开通知使用权。工具箱只读取媒体标题、歌手、专辑、播放状态和进度，不读取通知正文。", TextStyles.BodyMedium))
        context.addCard(column, access)

        context.addSpace(column, 16)
        error = context.text("", TextStyles.BodyMedium).apply { setTextIsSelectable(true) }
        column.addView(error)
        context.addSpace(column, 16)
        column.addView(context.text("支持使用系统媒体控制、并公开歌名、歌手和播放进度的大多数播放器。纯音乐、歌曲没有同步歌词或无法联网匹配时，HUD 会根据上方设置显示替代内容或不显示。歌词会按歌名、歌手和时长依次尝试网易云音乐、QQ 音乐、酷狗音乐，最后使用 LRCLIB 兜底，并缓存在本机。车机定制 QQ 音乐或蓝牙播放时，工具箱会自动避让，不与车机原生显示冲突。", TextStyles.BodyMedium))
        view = context.scroll(column)
        applyState(state)
    }

    private fun startPolling() {
        scope.launch {
            while (!disposed) {
                delay(1000)
                if (disposed) break
                update()
            }
        }
    }

    private fun update() {
        if (disposed) return
        val next = HudGateway.state(activity)
        applyState(next)
        val now = SystemClock.elapsedRealtime()
        if (next.enabled && next.notificationAccess && !next.running && now - lastEnsureAt >= 4000) {
            lastEnsureAt = now
            logAction("hud", "ensure", "HUD 服务未运行，尝试自动恢复")
            applyState(HudGateway.ensure(activity))
        }
    }

    private fun applyState(next: HudState) {
        if (disposed) return
        state = next
        updating = true
        try {
            toggle?.isChecked = next.enabled
            status?.text = statusText(next)
            nowPlaying?.text = nowPlayingText(next)
            lyric?.text = lyricText(next)
            if (pureCustomInput?.isFocused != true) {
                pureDisplayOptionView?.setHeaderText("纯音乐时显示：" + HudDisplayOptions.summary(
                    next.pureMusicDisplay,
                    next.pureMusicCustom,
                    HudDisplayOptions.PURE_MUSIC_DEFAULT
                ).compact())
                pureDisplayOptionView?.setSelectedIndex(pureModes.indexOf(HudDisplayOptions.mode(next.pureMusicDisplay)))
                pureCustomInput?.visibility = if (next.pureMusicDisplay == HudDisplayOptions.MODE_CUSTOM) View.VISIBLE else View.GONE
                pureCustomInput?.text = next.pureMusicCustom
            }
            if (unmatchedCustomInput?.isFocused != true) {
                unmatchedDisplayOptionView?.setHeaderText("未匹配到歌词时显示：" + HudDisplayOptions.summary(
                    next.unmatchedDisplay,
                    next.unmatchedCustom,
                    HudDisplayOptions.UNMATCHED_DEFAULT
                ).compact())
                unmatchedDisplayOptionView?.setSelectedIndex(unmatchedModes.indexOf(HudDisplayOptions.mode(next.unmatchedDisplay)))
                unmatchedCustomInput?.visibility = if (next.unmatchedDisplay == HudDisplayOptions.MODE_CUSTOM) View.VISIBLE else View.GONE
                unmatchedCustomInput?.text = next.unmatchedCustom
            }
            connection?.text = connectionText(next)
            permission?.text = if (next.notificationAccess) "已允许读取系统媒体会话。" else if (next.enabled) "尚未允许。开启后需要在这里完成一次系统授权。" else "尚未允许。"
            openAccess?.visibility = if (next.notificationAccess) View.GONE else View.VISIBLE
            error?.text = next.lastError
            error?.visibility = if (next.lastError.isBlank()) View.GONE else View.VISIBLE
        } finally {
            updating = false
        }
    }

    private fun statusText(state: HudState): String = when {
        !state.enabled -> "已关闭。"
        !state.notificationAccess -> "已开启，等待媒体读取权限。"
        !state.running -> "正在启动 HUD 歌词桥…"
        state.lyricState == "native" -> "车机 QQ 音乐正在使用原生 HUD 歌词。"
        state.lyricState == "bluetooth" -> "正在使用蓝牙播放，HUD 已主动避让。"
        state.lyricState == "waiting" -> "等待音乐播放。"
        state.songTitle.isBlank() -> "正在读取正在播放的音乐…"
        state.lyricState == "instrumental" -> if (state.pureMusicDisplay == HudDisplayOptions.MODE_OFF) {
            "已识别为纯音乐，HUD 不显示歌词。"
        } else {
            "已识别为纯音乐，HUD 正在显示替代内容。"
        }
        state.lyricState == "searching" -> "正在匹配同步歌词…"
        state.lyricState == "missing" -> state.lyricsMessage.ifBlank {
            if (state.unmatchedDisplay == HudDisplayOptions.MODE_OFF) {
                "歌曲已识别，但没有可用的同步歌词，HUD 不显示歌词。"
            } else {
                "歌曲已识别，但没有可用的同步歌词，HUD 正在显示替代内容。"
            }
        }
        state.lyricState == "error" || state.lyricState == "blocked" -> state.lyricsMessage.ifBlank { "歌词暂不可用。" }
        state.focusGranted -> "歌词已发送到 HUD。"
        else -> "歌词已匹配，正在申请 HUD 显示。"
    }

    private fun nowPlayingText(state: HudState): String {
        if (state.songTitle.isBlank()) return "尚未检测到正在播放的音乐。"
        val app = state.appLabel.ifBlank { state.packageName }
        return buildString {
            append("歌名：").append(state.songTitle)
            if (state.artist.isNotBlank()) append("\n歌手：").append(state.artist)
            if (app.isNotBlank()) append("\n播放器：").append(app)
        }
    }

    private fun lyricText(state: HudState): String {
        if (state.currentLyric.isNotBlank()) {
            return buildString {
                append("当前歌词：").append(state.currentLyric)
                if (state.nextLyric.isNotBlank()) append("\n下一句：").append(state.nextLyric)
                if (state.next2Lyric.isNotBlank()) append("\n下下句：").append(state.next2Lyric)
                append("\n歌词来源：").append(
                    if (state.cached) "本机缓存"
                    else state.lyricsMessage.ifBlank { "在线匹配" }
                )
            }
        }
        return when (state.lyricState) {
            "instrumental" -> buildString {
                append(state.lyricsMessage.ifBlank { "这首歌是纯音乐。" })
                append("\nHUD 显示：").append(
                    HudDisplayOptions.summary(
                        state.pureMusicDisplay,
                        state.pureMusicCustom,
                        HudDisplayOptions.PURE_MUSIC_DEFAULT
                    )
                )
            }
            "searching" -> "正在在线匹配同步歌词…"
            "missing" -> buildString {
                append(state.lyricsMessage.ifBlank { "没有找到同步歌词。" })
                append("\nHUD 显示：").append(
                    HudDisplayOptions.summary(
                        state.unmatchedDisplay,
                        state.unmatchedCustom,
                        HudDisplayOptions.UNMATCHED_DEFAULT
                    )
                )
            }
            "native" -> "车机定制 QQ 音乐会自行显示歌词。"
            "bluetooth" -> "正在使用蓝牙播放，HUD 不显示歌词防止冲突。"
            "blocked" -> "需要媒体读取权限。"
            "error" -> buildString {
                append(state.lyricsMessage.ifBlank { "歌词匹配暂时失败。" })
                append("\nHUD 显示：").append(
                    HudDisplayOptions.summary(
                        state.unmatchedDisplay,
                        state.unmatchedCustom,
                        HudDisplayOptions.UNMATCHED_DEFAULT
                    )
                )
            }
            else -> "播放音乐后会在这里显示当前三句歌词。"
        }
    }

    private fun scheduleSaveCustom(pureMusic: Boolean, text: String) {
        val optionView = if (pureMusic) pureDisplayOptionView else unmatchedDisplayOptionView
        val defaultText = if (pureMusic) HudDisplayOptions.PURE_MUSIC_DEFAULT else HudDisplayOptions.UNMATCHED_DEFAULT
        val prefix = if (pureMusic) "纯音乐时显示：" else "未匹配到歌词时显示："
        optionView?.setHeaderText(prefix + HudDisplayOptions.summary(HudDisplayOptions.MODE_CUSTOM, text, defaultText).compact())

        val oldJob = if (pureMusic) pureSaveJob else unmatchedSaveJob
        oldJob?.cancel()
        val newJob = scope.launch {
            delay(180)
            if (disposed) return@launch
            saveDisplay(pureMusic, HudDisplayOptions.MODE_CUSTOM, text)
        }
        if (pureMusic) pureSaveJob = newJob else unmatchedSaveJob = newJob
    }

    private fun saveDisplay(pureMusic: Boolean, mode: String, custom: String) {
        val next = if (pureMusic) {
            HudGateway.setPureMusicDisplay(activity, mode, custom)
        } else {
            HudGateway.setUnmatchedDisplay(activity, mode, custom)
        }
        applyState(next)
        val savedMode = if (pureMusic) next.pureMusicDisplay else next.unmatchedDisplay
        val savedCustom = if (pureMusic) next.pureMusicCustom else next.unmatchedCustom
        val saved = savedMode == HudDisplayOptions.mode(mode) &&
            HudDisplayOptions.cleanCustom(savedCustom) == HudDisplayOptions.cleanCustom(custom)
        if (!saved) activity.showError("歌词显示设置未能保存，请重试。")
    }

    private fun connectionText(state: HudState): String {
        if (!state.enabled) return "仪表通道：未启动"
        if (!state.running) return "仪表通道：等待启动"
        if (!state.dsiConnected) return "仪表通道：正在连接"
        return if (state.focusGranted) "仪表通道：已连接并取得 HUD 焦点" else "仪表通道：已连接，等待 HUD 焦点"
    }

    override fun cancel() = dispose()

    override fun dispose() {
        if (disposed) return
        disposed = true
        if (pureCustomInput?.isFocused == true) {
            saveDisplay(true, HudDisplayOptions.MODE_CUSTOM, pureCustomInput?.text.orEmpty())
        }
        if (unmatchedCustomInput?.isFocused == true) {
            saveDisplay(false, HudDisplayOptions.MODE_CUSTOM, unmatchedCustomInput?.text.orEmpty())
        }
        pureSaveJob?.cancel()
        unmatchedSaveJob?.cancel()
        scope.cancel(CancellationException("页面已关闭"))
    }

    companion object {
        private val pureModes = arrayOf(
            HudDisplayOptions.MODE_DEFAULT,
            HudDisplayOptions.MODE_TITLE,
            HudDisplayOptions.MODE_CUSTOM,
            HudDisplayOptions.MODE_OFF
        )
        private val unmatchedModes = arrayOf(
            HudDisplayOptions.MODE_DEFAULT,
            HudDisplayOptions.MODE_TITLE,
            HudDisplayOptions.MODE_CUSTOM,
            HudDisplayOptions.MODE_OFF
        )
    }
}

private fun String.compact(limit: Int = 32): String =
    if (length <= limit) this else take(limit - 1) + "…"
