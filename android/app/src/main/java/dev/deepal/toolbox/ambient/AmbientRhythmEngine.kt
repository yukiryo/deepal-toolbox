package dev.deepal.toolbox.ambient

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 车机氛围灯音乐律动核心引擎（纯 Kotlin，无 Android 依赖，可独立单测）。
 *
 * 核心能力：
 * 1. 基于 AmbientAudioAnalyzer 的双路频域+时域分析（25fps / 40ms），融合底鼓瞬态脉冲与自适应对比度；
 * 2. 亮度模式与换色方式解耦：默认「音量随动闪 + 顺滑流光」兼具快起快落高反差与柔和流光换色；
 * 3. 支持「7.专辑封面取色」：自动锁死当前歌曲封面主色，强拍时与封面辅助点缀色优雅呼应，
 *    大跨度切歌色号跳变走受控瞬时切色（带最小冷却保护），无封面/黑白封面平滑回退原车基线色；
 * 4. 完整保留 1.8s 静音防抖柔和兜底呼吸、500ms 停机淡出归位与相近色环平滑约束。
 */
class AmbientRhythmEngine {

    enum class Style(
        val id: Int,
        val shortTitle: String,
        val description: String,
        val tickMs: Int
    ) {
        STOCK_BALANCED(1, "1.原厂均衡", "均衡跟拍全频能量，兼顾人声与鼓点，顺滑耐看", 40),
        BASS_PUNCH(2, "2.重低音炸拍", "聚焦低频底鼓瞬态冲击，鼓点砸满、拍隙利落沉底", 40),
        MOOD_FLOW(3, "3.柔和流光", "柔和平缓跟随旋律明暗起伏，适合抒情与夜间巡航", 40),
        ANALOGOUS_SWAY(4, "4.同系邻色", "围绕当前原车氛围灯色在相邻色相轻轻摇曳，不乱变色", 40),
        BASE_COLOR_BEAT(5, "5.原色纯拍", "锁定你设定的原车颜色不换色，只随音乐节拍改变明暗", 40),
        DYNAMIC_SPECTRUM(6, "6.动感全频", "高频提亮、底鼓点爆，能量层次分明，适合电音与摇滚", 40),
        ALBUM_COVER(7, "7.专辑封面取色", "实时提取当前歌曲专辑封面主副色，随切歌同步换色并跟拍律动", 40);

        companion object {
            fun fromId(id: Int): Style = entries.firstOrNull { it.id == id } ?: STOCK_BALANCED
        }
    }

    enum class BrightnessMode(
        val id: Int,
        val label: String,
        val description: String
    ) {
        VOLUME_FLASH(1, "音量随动闪（推荐）", "自适应曲风对比度：鼓点一拍砸满、拍隙利落收暗，抒情段落不发暗"),
        BEAT_STROBE(2, "重音爆闪", "平常压在极暗底，底鼓重击瞬间爆闪冲顶并迅速回落"),
        SOFT_FOLLOW(3, "柔和随动", "随音乐起伏在 30%～95% 区间柔滑明暗变化，不刺眼"),
        SLOW_BREATH(4, "温和慢呼吸（不闪）", "保持 45%～85% 匀速慢呼吸，只换色或微动、绝不急闪"),
        STEADY(5, "恒定亮度（不闪）", "锁定当前原车亮度，只在颜色上跟随音乐流转");

        val summaryLabel: String
            get() = "$label · $description"

        companion object {
            fun fromId(id: Int): BrightnessMode = entries.firstOrNull { it.id == id } ?: VOLUME_FLASH
        }
    }

    enum class ColorTransitionMode(
        val id: Int,
        val label: String,
        val description: String
    ) {
        VALLEY_SWAP(0, "波谷暗换", "只在节奏变暗瞬间切相邻色，避免亮灯时突兀变色"),
        SMOOTH_FLOW(1, "顺滑流光（推荐）", "逐帧以 ±1 微步顺滑滑向目标相邻色，过渡最柔和"),
        FIXED_BASE(2, "锁定原色", "保持当前原车色号不变，仅让亮度随音乐律动");

        val summaryLabel: String
            get() = "$label · $description"

        companion object {
            fun fromId(id: Int): ColorTransitionMode = entries.firstOrNull { it.id == id } ?: SMOOTH_FLOW
        }
    }

    data class StepOutput(
        val bright: Int,
        val colorOrNeg: Int,
        val currentColor: Int,
        val modeTag: String,
        val lastSwapDelta: Int = 0,
        val quickPushColor: Boolean = false,
        val albumColorApplied: Boolean = false,
        val estimatedBpm: Int = 0,
        val recommendedGamma: Float = AmbientAudioAnalyzer.DEFAULT_GAMMA
    ) {
        val colorToSend: Int
            get() = colorOrNeg
    }

    private val analyzer = AmbientAudioAnalyzer()

    @Volatile
    private var style: Style = Style.STOCK_BALANCED

    @Volatile
    private var brightnessMode: BrightnessMode = BrightnessMode.VOLUME_FLASH

    @Volatile
    private var colorTransitionMode: ColorTransitionMode = ColorTransitionMode.SMOOTH_FLOW

    @Volatile
    private var baseColor: Int = DEFAULT_BASE_COLOR

    @Volatile
    private var baseBright: Int = 100

    @Volatile
    private var lastBright: Int = 45

    @Volatile
    private var lastColor: Int = DEFAULT_BASE_COLOR

    @Volatile
    private var targetColor: Int = DEFAULT_BASE_COLOR

    @Volatile
    private var useFallback: Boolean = false

    @Volatile
    private var albumPalette: AmbientAlbumColorExtractor.AlbumColorPalette? = null

    private var albumAccentActive: Boolean = false
    private var lastAlbumAccentToggleMs: Long = 0L
    private var lastQuickPushMs: Long = 0L

    private var smoothBright: Float = 45f
    private var flashEnv: Float = 0f
    private var strobeEnv: Float = 0f
    private var moodPhase: Float = 0f
    private var slowBreathPhase: Float = 0f
    private var sessionStartMs: Long = 0L
    private var pendingSwap: Boolean = false
    private var lastSwapTimeMs: Long = 0L
    private var lastFlowStepMs: Long = 0L
    private var lastStepMs: Long = 0L

    fun getStyle(): Style = style
    fun getBrightnessMode(): BrightnessMode = brightnessMode
    fun getColorTransitionMode(): ColorTransitionMode = colorTransitionMode
    fun getRecommendedTickMs(): Int = style.tickMs
    fun getLastBright(): Int = lastBright
    fun getLastColor(): Int = lastColor
    fun isUsingFallback(): Boolean = useFallback
    fun isAlbumColorApplied(): Boolean {
        val p = albumPalette
        return style == Style.ALBUM_COVER && p != null && !p.isAchromatic && p.primaryCarColor in 1..COLOR_RING_SIZE
    }

    fun updateStyle(newStyle: Style) {
        style = newStyle
        if (newStyle == Style.BASE_COLOR_BEAT) {
            targetColor = baseColor
            pendingSwap = false
        } else if (newStyle == Style.ALBUM_COVER) {
            syncAlbumTargetColor(nowMs = lastStepMs)
        }
    }

    fun updateBrightnessMode(newMode: BrightnessMode) {
        brightnessMode = newMode
    }

    fun updateColorTransitionMode(newMode: ColorTransitionMode) {
        colorTransitionMode = newMode
        if (newMode == ColorTransitionMode.FIXED_BASE && style != Style.ALBUM_COVER) {
            targetColor = baseColor
            pendingSwap = false
        }
    }

    fun updateConfig(
        style: Style,
        brightness: BrightnessMode,
        colorTransition: ColorTransitionMode,
        nowMs: Long = lastStepMs
    ) {
        this.style = style
        this.brightnessMode = brightness
        this.colorTransitionMode = colorTransition
        if (style == Style.BASE_COLOR_BEAT) {
            targetColor = baseColor
            pendingSwap = false
        } else if (style == Style.ALBUM_COVER) {
            syncAlbumTargetColor(nowMs)
        } else if (colorTransition == ColorTransitionMode.FIXED_BASE) {
            targetColor = baseColor
            pendingSwap = false
        }
    }

    fun updateAlbumPalette(palette: AmbientAlbumColorExtractor.AlbumColorPalette?, nowMs: Long = lastStepMs) {
        val valid = palette?.takeIf { !it.isAchromatic && it.primaryCarColor in 1..COLOR_RING_SIZE }
        val changed = valid?.primaryCarColor != albumPalette?.primaryCarColor ||
            valid?.accentCarColor != albumPalette?.accentCarColor
        albumPalette = valid
        if (changed) {
            albumAccentActive = false
            lastAlbumAccentToggleMs = nowMs
            if (style == Style.ALBUM_COVER) {
                syncAlbumTargetColor(nowMs)
            }
        }
    }

    fun reset(
        baseColorValue: Int,
        initialBright: Int,
        style: Style,
        brightness: BrightnessMode,
        colorTransition: ColorTransitionMode,
        fallback: Boolean = false,
        nowMs: Long = 0L
    ) {
        this.style = style
        this.brightnessMode = brightness
        this.colorTransitionMode = colorTransition
        this.baseColor = normalizeColor(baseColorValue)
        this.baseBright = clampInt(initialBright, 5, 100)
        this.lastBright = this.baseBright
        this.smoothBright = this.baseBright.toFloat()
        this.lastColor = this.baseColor
        this.targetColor = this.baseColor
        this.useFallback = fallback
        this.analyzer.reset()
        this.flashEnv = 0f
        this.strobeEnv = 0f
        this.moodPhase = 0f
        this.slowBreathPhase = 0f
        this.sessionStartMs = nowMs
        this.pendingSwap = false
        this.albumAccentActive = false
        this.lastAlbumAccentToggleMs = nowMs
        this.lastQuickPushMs = 0L
        this.lastSwapTimeMs = nowMs
        this.lastFlowStepMs = nowMs
        this.lastStepMs = nowMs
        if (style == Style.ALBUM_COVER) {
            syncAlbumTargetColor(nowMs)
        }
    }

    fun feedFft(fft: ByteArray?, nowMs: Long) {
        val m = analyzer.feedVisualizerFft(fft, nowMs)
        if (m.hasSignal) {
            useFallback = false
        }
    }

    fun feedWaveform(waveform: ByteArray?, sampleRateHz: Int, nowMs: Long) {
        val m = analyzer.feedVisualizerWaveform(waveform, sampleRateHz, nowMs)
        if (m.hasSignal) {
            useFallback = false
        }
    }

    fun feedPcm(
        samples: ShortArray?,
        count: Int,
        sampleRateHz: Int,
        applyMicDenoise: Boolean,
        nowMs: Long
    ) {
        val m = analyzer.feedPcmSamples(samples, count, sampleRateHz, applyMicDenoise, nowMs)
        if (m.hasSignal) {
            useFallback = false
        }
    }

    /** 计算当前 tick 的输出亮度与色号（默认 40ms 周期 / 25fps）。 */
    fun nextStep(nowMs: Long): StepOutput {
        val dtMs = if (lastStepMs > 0L) (nowMs - lastStepMs).coerceIn(16L, 250L) else 40L
        lastStepMs = nowMs

        val m = analyzer.snapshot()
        val live = !useFallback && m.lastSignalAtMs > 0L && (nowMs - m.lastSignalAtMs) <= SIGNAL_TIMEOUT_MS
        if (!live && m.lastSignalAtMs > 0L && (nowMs - m.lastSignalAtMs) > SIGNAL_TIMEOUT_MS) {
            useFallback = true
        }
        val signalFresh = live && (nowMs - m.lastSignalAtMs) <= FRESH_AUDIO_WINDOW_MS

        var b = computeBrightness(live, signalFresh, m, dtMs)
        val elapsedSinceStartMs = nowMs - sessionStartMs
        if (elapsedSinceStartMs in 0L until FADE_IN_DURATION_MS && brightnessMode != BrightnessMode.STEADY) {
            val ratio = elapsedSinceStartMs / FADE_IN_DURATION_MS.toFloat()
            b = (baseBright * (1f - ratio) + b * ratio).roundToInt()
        }
        b = clampInt(b, 5, 100)

        var colorOrNeg = -1
        var swapDelta = 0
        var quickPush = false
        val albumApplied = isAlbumColorApplied()

        if (style == Style.ALBUM_COVER && albumApplied) {
            val res = stepAlbumCoverColor(live, m, b, nowMs)
            colorOrNeg = res.colorOrNeg
            swapDelta = res.swapDelta
            quickPush = res.quickPush
        } else {
            val allowColorChange = style != Style.BASE_COLOR_BEAT &&
                style != Style.ALBUM_COVER &&
                colorTransitionMode != ColorTransitionMode.FIXED_BASE

            if (!allowColorChange) {
                if (lastColor != baseColor) {
                    val step = stepOneToward(lastColor, baseColor)
                    swapDelta = shortestColorDelta(lastColor, step)
                    lastColor = step
                    colorOrNeg = step
                }
                targetColor = baseColor
                pendingSwap = false
            } else {
                val effectiveLevel = if (live) m.level else 0f
                val needNewTarget = if (live) {
                    val trigger = when (style) {
                        Style.BASS_PUNCH -> m.beatDetected || m.punch >= 0.48f || m.bassEnergy > 38
                        Style.DYNAMIC_SPECTRUM -> m.beatDetected || m.onsetDelta > 10f || m.highEnergy > 38 || effectiveLevel > 0.65f
                        else -> m.beatDetected || m.onsetDelta > 12f || m.bassEnergy > 42 || effectiveLevel > 0.68f
                    }
                    trigger && (nowMs - lastSwapTimeMs) >= swapCooldownMs()
                } else {
                    (nowMs - lastSwapTimeMs) >= FALLBACK_SWAP_MS
                }

                if (needNewTarget) {
                    targetColor = pickNextAnalogousTarget(live, m)
                    lastSwapTimeMs = nowMs
                    pendingSwap = (targetColor != lastColor)
                }

                if (colorTransitionMode == ColorTransitionMode.SMOOTH_FLOW) {
                    if (lastColor != targetColor && (nowMs - lastFlowStepMs) >= flowStepIntervalMs()) {
                        val step = stepOneToward(lastColor, targetColor)
                        swapDelta = shortestColorDelta(lastColor, step)
                        lastColor = step
                        colorOrNeg = step
                        lastFlowStepMs = nowMs
                        if (lastColor == targetColor) pendingSwap = false
                    }
                } else if (pendingSwap && targetColor != lastColor) {
                    // 波谷暗换：亮暗下探或超时保护时在相邻色范围内切换（≤ MAX_ANALOGOUS_STEP）
                    val inValley = b <= 40 || (nowMs - lastSwapTimeMs) > 900L || brightnessMode == BrightnessMode.STEADY
                    if (inValley) {
                        swapDelta = shortestColorDelta(lastColor, targetColor)
                        lastColor = targetColor
                        colorOrNeg = lastColor
                        pendingSwap = false
                    }
                }
            }
        }

        // 在渲染帧结束后再对瞬态脉冲做衰减，确保当前帧能完整享受到新到的底鼓冲击
        analyzer.decayTransient(dtMs)

        lastBright = b
        return StepOutput(
            bright = b,
            colorOrNeg = colorOrNeg,
            currentColor = lastColor,
            modeTag = if (live) "真声跟拍" else "柔和兜底",
            lastSwapDelta = swapDelta,
            quickPushColor = quickPush,
            albumColorApplied = albumApplied,
            estimatedBpm = m.estimatedBpm,
            recommendedGamma = m.recommendedGamma
        )
    }

    /** 停止时执行柔和淡出归位（约 10 步 = 500ms），逐步回到用户原车亮度和原车色号。 */
    fun computeFadeOutStep(
        stepIndex: Int,
        totalSteps: Int,
        targetBaseBright: Int,
        targetBaseColor: Int
    ): StepOutput {
        val ratio = clampFloat((stepIndex + 1f) / max(1, totalSteps).toFloat(), 0f, 1f)
        val tb = clampInt(targetBaseBright, 5, 100)
        val tc = normalizeColor(targetBaseColor)
        val b = clampInt((lastBright + (tb - lastBright) * ratio).roundToInt(), 5, 100)
        val c = if (stepIndex + 1 >= totalSteps) tc else stepOneToward(lastColor, tc)
        val delta = shortestColorDelta(lastColor, c)
        lastBright = b
        lastColor = c
        return StepOutput(
            bright = b,
            colorOrNeg = c,
            currentColor = c,
            modeTag = "淡出归位",
            lastSwapDelta = delta,
            quickPushColor = false,
            albumColorApplied = false
        )
    }

    private data class AlbumStepResult(
        val colorOrNeg: Int,
        val swapDelta: Int,
        val quickPush: Boolean
    )

    private fun syncAlbumTargetColor(nowMs: Long) {
        val p = albumPalette
        targetColor = if (p != null && !p.isAchromatic && p.primaryCarColor in 1..COLOR_RING_SIZE) {
            if (albumAccentActive && p.accentCarColor in 1..COLOR_RING_SIZE) p.accentCarColor else p.primaryCarColor
        } else {
            baseColor
        }
        pendingSwap = targetColor != lastColor
        lastAlbumAccentToggleMs = nowMs
    }

    private fun stepAlbumCoverColor(
        live: Boolean,
        m: AmbientAudioAnalyzer.FrameMetrics,
        bright: Int,
        nowMs: Long
    ): AlbumStepResult {
        val p = albumPalette ?: return AlbumStepResult(-1, 0, false)
        val primary = normalizeColor(p.primaryCarColor)
        val accent = normalizeColor(p.accentCarColor)

        // 切歌后先快速直达封面主色；播放中遇到明显强拍时在主色与封面辅助色间优雅呼应
        if (colorTransitionMode != ColorTransitionMode.FIXED_BASE && accent != primary && live) {
            val strongBeat = m.beatDetected || m.punch >= 0.56f || (m.bass >= 0.72f && m.onsetDelta > 12f)
            if (!albumAccentActive && strongBeat && (nowMs - lastAlbumAccentToggleMs) >= ALBUM_ACCENT_COOLDOWN_MS) {
                albumAccentActive = true
                lastAlbumAccentToggleMs = nowMs
            } else if (albumAccentActive && (nowMs - lastAlbumAccentToggleMs) >= ALBUM_ACCENT_HOLD_MS) {
                albumAccentActive = false
                lastAlbumAccentToggleMs = nowMs
            }
        } else if (!live && albumAccentActive) {
            albumAccentActive = false
        }

        targetColor = if (albumAccentActive) accent else primary
        if (lastColor == targetColor) {
            pendingSwap = false
            return AlbumStepResult(-1, 0, false)
        }

        val delta = shortestColorDelta(lastColor, targetColor)
        val absDelta = abs(delta)

        // 切歌导致大跨度色号跳变（例如蓝切红）：使用受控快速切色直接落位，不卡在无关中间色上
        if (absDelta >= QUICK_PUSH_MIN_DELTA && (nowMs - lastQuickPushMs) >= QUICK_PUSH_COOLDOWN_MS) {
            lastColor = targetColor
            lastQuickPushMs = nowMs
            pendingSwap = false
            return AlbumStepResult(colorOrNeg = lastColor, swapDelta = delta, quickPush = true)
        }

        // 近色号切换遵循用户选择的换色方式（流光逐帧滑移或波谷暗换）
        return if (colorTransitionMode == ColorTransitionMode.SMOOTH_FLOW) {
            if ((nowMs - lastFlowStepMs) >= 65L) {
                val step = stepOneToward(lastColor, targetColor)
                val d = shortestColorDelta(lastColor, step)
                lastColor = step
                lastFlowStepMs = nowMs
                AlbumStepResult(colorOrNeg = step, swapDelta = d, quickPush = false)
            } else {
                AlbumStepResult(-1, 0, false)
            }
        } else {
            val ready = bright <= 42 || absDelta <= MAX_ANALOGOUS_STEP || (nowMs - lastAlbumAccentToggleMs) >= 600L
            if (ready) {
                lastColor = targetColor
                pendingSwap = false
                AlbumStepResult(colorOrNeg = lastColor, swapDelta = delta, quickPush = false)
            } else {
                AlbumStepResult(-1, 0, false)
            }
        }
    }

    private fun computeBrightness(
        live: Boolean,
        signalFresh: Boolean,
        m: AmbientAudioAnalyzer.FrameMetrics,
        dtMs: Long
    ): Int {
        // 模式 5：恒定亮度（不闪）
        if (brightnessMode == BrightnessMode.STEADY) {
            smoothBright = baseBright.toFloat()
            return baseBright
        }

        // 模式 4：温和慢呼吸（不闪）严格控制在 45..85 缓慢呼吸
        if (brightnessMode == BrightnessMode.SLOW_BREATH) {
            slowBreathPhase += dtMs * 0.0018f
            val wave = (sin(slowBreathPhase.toDouble()) + 1.0) * 0.5
            val target = 45f + (wave * 40.0).toFloat()
            smoothBright += (target - smoothBright) * 0.14f
            return clampInt(smoothBright.roundToInt(), 45, 85)
        }

        // 无音源 1.8s 后进入柔和兜底呼吸（防死亮/死灭）
        if (!live) {
            moodPhase += dtMs * 0.0022f
            val wave = (sin(moodPhase.toDouble()) + 1.0) * 0.5
            val target = when (brightnessMode) {
                BrightnessMode.BEAT_STROBE -> 12f + (wave * 24.0).toFloat()
                else -> 36f + (wave * 44.0).toFloat()
            }
            smoothBright += (target - smoothBright) * 0.16f
            return clampInt(smoothBright.roundToInt(), 10, 88)
        }

        // 根据风格与频段融合连续驱动强度（0..1）
        val rawDrive = if (!signalFresh) {
            // 节拍空隙（未到 1.8s 静音兜底）：快速收暗以凸显拍隙反差
            0f
        } else {
            val blended = when (style) {
                Style.BASS_PUNCH ->
                    m.bass * 0.62f + m.punch * 0.68f + m.level * 0.20f
                Style.DYNAMIC_SPECTRUM ->
                    m.level * 0.56f + m.high * 0.28f + m.bass * 0.24f + m.punch * 0.42f
                Style.MOOD_FLOW ->
                    m.level * 0.62f + m.mid * 0.32f + m.bass * 0.14f
                Style.STOCK_BALANCED,
                Style.ANALOGOUS_SWAY,
                Style.BASE_COLOR_BEAT,
                Style.ALBUM_COVER -> {
                    // 抒情/人声段落由中频自然补位，有底鼓冲击时瞬间叠加 punch 爆发
                    val melodicFloor = max(m.level, m.mid * 0.88f)
                    melodicFloor * 0.68f + m.bass * 0.22f + m.punch * 0.46f
                }
            }
            // 兼容原厂峰值能量直推（避免纯稳态测试输入在自适应归一化初期幅度偏低）
            val energyFloor = when (style) {
                Style.BASS_PUNCH -> m.bassEnergy / 92f
                else -> max(m.rawEnergy / 88f, m.bassEnergy / 100f)
            }
            clampFloat(max(blended, energyFloor * 0.92f), 0f, 1f)
        }

        // 模式 2：重音爆闪（平常极暗底 6..12，底鼓/重拍一击爆闪直冲 92..100，拍后秒落）
        if (brightnessMode == BrightnessMode.BEAT_STROBE) {
            val beatHit = signalFresh && (
                m.beatDetected ||
                    m.punch >= 0.36f ||
                    m.onsetDelta >= 14f ||
                    (style == Style.BASS_PUNCH && m.bassEnergy >= 55) ||
                    m.rawEnergy >= 72
                )
            strobeEnv = if (beatHit) {
                val peak = max(0.88f, clampFloat(rawDrive * 0.65f + m.punch * 0.60f, 0.88f, 1f))
                max(strobeEnv, peak)
            } else {
                // 约 4~5 帧利落收暗回底
                strobeEnv * 0.42f.pow(dtMs / 40f)
            }
            val bright = 7f + 93f * strobeEnv.pow(1.15f)
            smoothBright = bright
            return clampInt(bright.roundToInt(), 6, 100)
        }

        // 模式 1：音量随动闪（默认推荐）——连续无级 + 自适应场景对比度，快起快落绝不拖泥带水
        if (brightnessMode == BrightnessMode.VOLUME_FLASH) {
            val attack = if (rawDrive > flashEnv) 0.92f else 0.44f
            val dtScale = (dtMs / 40f).coerceIn(0.6f, 2.5f)
            flashEnv = if (rawDrive > flashEnv) {
                flashEnv + (rawDrive - flashEnv) * attack
            } else {
                flashEnv * (1f - attack).pow(dtScale) + rawDrive * (1f - (1f - attack).pow(dtScale))
            }
            // 按风格与当前曲目自适应调整幂次：重低音/电音更锐利，抒情流光更饱满不断层
            val gamma = when (style) {
                Style.BASS_PUNCH -> clampFloat(m.recommendedGamma + 0.25f, 1.85f, 2.85f)
                Style.MOOD_FLOW -> clampFloat(m.recommendedGamma - 0.35f, 1.40f, 2.10f)
                else -> clampFloat(m.recommendedGamma, 1.55f, 2.70f)
            }
            val curved = flashEnv.coerceIn(0f, 1f).pow(gamma)
            val punchBoost = if (signalFresh) m.punch * 26f else 0f
            val target = clampFloat(5f + 95f * curved + punchBoost, 5f, 100f)
            smoothBright = target
            return clampInt(target.roundToInt(), 5, 100)
        }

        // 模式 3：柔和随动（30..95 平滑起伏，不刺眼）
        val target = when (style) {
            Style.MOOD_FLOW -> {
                moodPhase += dtMs * 0.0028f
                val breath = (sin(moodPhase.toDouble()) + 1.0) * 0.5
                34f + rawDrive * 46f + (breath * 14.0).toFloat()
            }
            else -> 30f + rawDrive.pow(1.25f) * 65f
        }
        val upAlpha = 0.42f
        val downAlpha = 0.20f
        smoothBright += (target - smoothBright) * if (target > smoothBright) upAlpha else downAlpha
        return clampInt(smoothBright.roundToInt(), 28, 96)
    }

    private fun pickNextAnalogousTarget(live: Boolean, m: AmbientAudioAnalyzer.FrameMetrics): Int {
        if (style == Style.BASE_COLOR_BEAT || style == Style.ALBUM_COVER || colorTransitionMode == ColorTransitionMode.FIXED_BASE) {
            return baseColor
        }
        val maxStep = when (style) {
            Style.ANALOGOUS_SWAY -> 3
            Style.MOOD_FLOW -> 4
            Style.STOCK_BALANCED -> 4
            Style.BASS_PUNCH -> 5
            Style.DYNAMIC_SPECTRUM -> 6
            Style.BASE_COLOR_BEAT, Style.ALBUM_COVER -> 0
        }
        val desiredStep = if (!live) {
            if (sin(moodPhase.toDouble()) >= 0.0) 2 else -2
        } else {
            val dir = if (m.centroid >= 0.5f) 1 else -1
            val mag = when {
                m.beatDetected || m.punch >= 0.55f || m.bassEnergy >= 65 -> maxStep
                m.rawEnergy >= 45 -> max(2, maxStep - 1)
                else -> max(1, maxStep / 2)
            }
            dir * mag
        }
        val clampedStep = clampInt(desiredStep, -MAX_ANALOGOUS_STEP, MAX_ANALOGOUS_STEP)
        val candidate = normalizeColor(lastColor + clampedStep)
        return if (style == Style.ANALOGOUS_SWAY) {
            val offsetFromBase = shortestColorDelta(baseColor, candidate)
            if (abs(offsetFromBase) <= ANALOGOUS_BAND_HALF) {
                candidate
            } else {
                normalizeColor(baseColor + clampInt(offsetFromBase, -ANALOGOUS_BAND_HALF, ANALOGOUS_BAND_HALF))
            }
        } else {
            candidate
        }
    }

    private fun swapCooldownMs(): Long = when (style) {
        Style.BASS_PUNCH -> 520L
        Style.DYNAMIC_SPECTRUM -> 480L
        Style.MOOD_FLOW -> 1_100L
        Style.ANALOGOUS_SWAY -> 780L
        else -> 680L
    }

    private fun flowStepIntervalMs(): Long = when (style) {
        Style.MOOD_FLOW -> 125L
        Style.ANALOGOUS_SWAY -> 105L
        Style.BASS_PUNCH -> 70L
        Style.DYNAMIC_SPECTRUM -> 65L
        else -> 85L
    }

    companion object {
        const val COLOR_RING_SIZE = 256
        const val DEFAULT_BASE_COLOR = 9
        const val MAX_ANALOGOUS_STEP = 6
        const val ANALOGOUS_BAND_HALF = 6
        const val SIGNAL_TIMEOUT_MS = 1_800L
        const val FRESH_AUDIO_WINDOW_MS = 240L

        private const val FADE_IN_DURATION_MS = 450L
        private const val FALLBACK_SWAP_MS = 1_800L
        private const val QUICK_PUSH_MIN_DELTA = 8
        private const val QUICK_PUSH_COOLDOWN_MS = 500L
        private const val ALBUM_ACCENT_COOLDOWN_MS = 1_200L
        private const val ALBUM_ACCENT_HOLD_MS = 900L

        fun normalizeColor(c: Int): Int {
            var r = c % COLOR_RING_SIZE
            if (r <= 0) r += COLOR_RING_SIZE
            return r
        }

        /** 计算 1..256 环形色盘上从 from 到 to 的最短有符号位移（-128..128）。 */
        fun shortestColorDelta(from: Int, to: Int): Int {
            val a = normalizeColor(from)
            val b = normalizeColor(to)
            var d = b - a
            if (d > COLOR_RING_SIZE / 2) d -= COLOR_RING_SIZE
            if (d < -COLOR_RING_SIZE / 2) d += COLOR_RING_SIZE
            return d
        }

        /** 朝目标色按最短路径移动 1 步。 */
        fun stepOneToward(from: Int, to: Int): Int {
            val d = shortestColorDelta(from, to)
            return when {
                d > 0 -> normalizeColor(from + 1)
                d < 0 -> normalizeColor(from - 1)
                else -> normalizeColor(from)
            }
        }

        private fun clampInt(v: Int, lo: Int, hi: Int): Int = min(hi, max(lo, v))
        private fun clampFloat(v: Float, lo: Float, hi: Float): Float = min(hi, max(lo, v))
    }
}
