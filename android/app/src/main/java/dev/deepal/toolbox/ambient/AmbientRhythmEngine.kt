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
 * 2. 亮度模式与换色方式解耦：默认「动感跟拍（音量随动闪）+ 顺滑变色」兼具快起快落高反差与柔和流光换色；
 * 3. 支持「专辑封面色」：始终稳锁当前歌曲封面主色（切歌直接落位目标主色、绝不在强拍跳辅色闪杂色、
 *    运行态不发 NODE_CLOSE），无封面或纯黑白封面平滑回退原车基线色；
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
    private var flowHueDeg: Float = 215f
    private var flowTargetHueDeg: Float = 215f
    private var flowSat: Float = 0.90f
    private var fadeStartColor: Int = DEFAULT_BASE_COLOR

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

    @Synchronized
    fun updateStyle(newStyle: Style) {
        style = newStyle
        if (newStyle == Style.BASE_COLOR_BEAT) {
            targetColor = baseColor
            pendingSwap = false
        } else if (newStyle == Style.ALBUM_COVER) {
            syncAlbumTargetColor(nowMs = lastStepMs)
        }
    }

    @Synchronized
    fun updateBrightnessMode(newMode: BrightnessMode) {
        brightnessMode = newMode
    }

    @Synchronized
    fun updateColorTransitionMode(newMode: ColorTransitionMode) {
        colorTransitionMode = newMode
        if (newMode == ColorTransitionMode.FIXED_BASE && style != Style.ALBUM_COVER) {
            targetColor = baseColor
            pendingSwap = false
        }
    }

    @Synchronized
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

    @Synchronized
    fun updateAlbumPalette(palette: AmbientAlbumColorExtractor.AlbumColorPalette?, nowMs: Long = lastStepMs) {
        val valid = palette?.takeIf { !it.isAchromatic && it.primaryCarColor in 1..COLOR_RING_SIZE }
        val changed = valid?.primaryCarColor != albumPalette?.primaryCarColor
        albumPalette = valid
        if (changed && style == Style.ALBUM_COVER) {
            syncAlbumTargetColor(nowMs)
        }
    }

    @Synchronized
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
        this.lastSwapTimeMs = nowMs
        this.lastFlowStepMs = nowMs
        this.lastStepMs = nowMs
        this.flowHueDeg = L06AmbientPalette.hueOf(this.baseColor)
        this.flowTargetHueDeg = this.flowHueDeg
        this.flowSat = L06AmbientPalette.saturationOf(this.baseColor).coerceIn(0.45f, 1.0f)
        this.fadeStartColor = this.baseColor
        if (style == Style.ALBUM_COVER) {
            syncAlbumTargetColor(nowMs)
        }
    }

    @Synchronized
    fun feedFft(fft: ByteArray?, nowMs: Long) {
        val m = analyzer.feedVisualizerFft(fft, nowMs)
        if (m.hasSignal) {
            useFallback = false
        }
    }

    @Synchronized
    fun feedWaveform(waveform: ByteArray?, sampleRateHz: Int, nowMs: Long) {
        val m = analyzer.feedVisualizerWaveform(waveform, sampleRateHz, nowMs)
        if (m.hasSignal) {
            useFallback = false
        }
    }

    @Synchronized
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
    @Synchronized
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
        val albumApplied = isAlbumColorApplied()

        if (style == Style.ALBUM_COVER && albumApplied) {
            val res = stepAlbumCoverColor()
            colorOrNeg = res.colorOrNeg
            swapDelta = res.swapDelta
        } else {
            val allowColorChange = style != Style.BASE_COLOR_BEAT &&
                style != Style.ALBUM_COVER &&
                colorTransitionMode != ColorTransitionMode.FIXED_BASE

            if (!allowColorChange) {
                if (lastColor != baseColor) {
                    val step = L06AmbientPalette.interpolateToward(lastColor, baseColor, 0.25f)
                    val resolved = if (step == lastColor) baseColor else step
                    swapDelta = shortestColorDelta(lastColor, resolved)
                    lastColor = resolved
                    colorOrNeg = resolved
                }
                targetColor = baseColor
                flowHueDeg = L06AmbientPalette.hueOf(lastColor)
                flowTargetHueDeg = flowHueDeg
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
                    val nextHue = pickNextFlowTargetHue(live, m)
                    flowTargetHueDeg = nextHue
                    targetColor = L06AmbientPalette.findClosestColor(nextHue, flowSat, minSaturation = 0.30f)
                    lastSwapTimeMs = nowMs
                    pendingSwap = (targetColor != lastColor) ||
                        L06AmbientPalette.shortestHueDistance(flowHueDeg, flowTargetHueDeg) >= 2f
                }

                if (colorTransitionMode == ColorTransitionMode.SMOOTH_FLOW) {
                    val hueDiff = signedHueDelta(flowHueDeg, flowTargetHueDeg)
                    if (abs(hueDiff) >= 1.5f && (nowMs - lastFlowStepMs) >= flowStepIntervalMs()) {
                        val stepDeg = clampFloat(hueDiff, -MAX_SMOOTH_HUE_STEP_DEG, MAX_SMOOTH_HUE_STEP_DEG)
                        flowHueDeg = L06AmbientPalette.normalizeHue(flowHueDeg + stepDeg)
                        val nextCar = L06AmbientPalette.findClosestColor(flowHueDeg, flowSat, minSaturation = 0.30f)
                        lastFlowStepMs = nowMs
                        if (nextCar != lastColor) {
                            swapDelta = shortestColorDelta(lastColor, nextCar)
                            lastColor = nextCar
                            colorOrNeg = nextCar
                        }
                        if (abs(signedHueDelta(flowHueDeg, flowTargetHueDeg)) < 1.5f) {
                            pendingSwap = false
                        }
                    }
                } else if (pendingSwap && targetColor != lastColor) {
                    // 波谷暗换：亮暗下探或超时保护时在相邻色相内切换
                    val inValley = b <= 40 || (nowMs - lastSwapTimeMs) > 900L || brightnessMode == BrightnessMode.STEADY
                    if (inValley) {
                        val hueDiff = signedHueDelta(flowHueDeg, flowTargetHueDeg)
                        val stepDeg = clampFloat(hueDiff, -MAX_VALLEY_HUE_STEP_DEG, MAX_VALLEY_HUE_STEP_DEG)
                        flowHueDeg = L06AmbientPalette.normalizeHue(flowHueDeg + stepDeg)
                        val nextCar = L06AmbientPalette.findClosestColor(flowHueDeg, flowSat, minSaturation = 0.30f)
                        swapDelta = shortestColorDelta(lastColor, nextCar)
                        lastColor = nextCar
                        colorOrNeg = nextCar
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
            quickPushColor = false,
            albumColorApplied = albumApplied,
            estimatedBpm = m.estimatedBpm,
            recommendedGamma = m.recommendedGamma
        )
    }

    /** 停止时执行柔和淡出归位（约 10 步 = 500ms），逐步回到用户原车亮度和原车色号。 */
    @Synchronized
    fun computeFadeOutStep(
        stepIndex: Int,
        totalSteps: Int,
        targetBaseBright: Int,
        targetBaseColor: Int
    ): StepOutput {
        if (stepIndex <= 0) {
            fadeStartColor = lastColor
        }
        val ratio = clampFloat((stepIndex + 1f) / max(1, totalSteps).toFloat(), 0f, 1f)
        val tb = clampInt(targetBaseBright, 5, 100)
        val tc = normalizeColor(targetBaseColor)
        val b = clampInt((lastBright + (tb - lastBright) * ratio).roundToInt(), 5, 100)
        val c = if (stepIndex + 1 >= totalSteps) tc else L06AmbientPalette.interpolateToward(fadeStartColor, tc, ratio)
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
        val swapDelta: Int
    )

    private fun syncAlbumTargetColor(@Suppress("UNUSED_PARAMETER") nowMs: Long) {
        val p = albumPalette
        targetColor = if (p != null && !p.isAchromatic && p.primaryCarColor in 1..COLOR_RING_SIZE) {
            normalizeColor(p.primaryCarColor)
        } else {
            baseColor
        }
        pendingSwap = targetColor != lastColor
    }

    /**
     * 专辑封面取色：始终稳锁当前歌曲封面主色（不在强拍跳辅助杂色），
     * 切歌或初次匹配时直接一步落位目标主色（普通色号写入，不触发 NODE_CLOSE，不经过无关中间色）。
     */
    private fun stepAlbumCoverColor(): AlbumStepResult {
        val p = albumPalette ?: return AlbumStepResult(-1, 0)
        val primary = normalizeColor(p.primaryCarColor)
        targetColor = primary
        if (lastColor == primary) {
            pendingSwap = false
            return AlbumStepResult(-1, 0)
        }
        val delta = shortestColorDelta(lastColor, primary)
        lastColor = primary
        pendingSwap = false
        return AlbumStepResult(colorOrNeg = primary, swapDelta = delta)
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

        // 根据风格与频段融合连续驱动强度（0..1），完全依赖滑动峰值相对动态，不再被绝对能量顶死
        val rawDrive = if (!signalFresh) {
            // 节拍空隙（未到 1.8s 静音兜底）：快速收暗以凸显拍隙反差
            0f
        } else {
            val blended = when (style) {
                Style.BASS_PUNCH ->
                    m.bass * 0.56f + m.punch * 0.72f + m.level * 0.16f
                Style.DYNAMIC_SPECTRUM ->
                    m.level * 0.50f + m.high * 0.26f + m.bass * 0.28f + m.punch * 0.45f
                Style.MOOD_FLOW ->
                    m.level * 0.62f + m.mid * 0.30f + m.bass * 0.14f
                Style.STOCK_BALANCED,
                Style.ANALOGOUS_SWAY,
                Style.BASE_COLOR_BEAT,
                Style.ALBUM_COVER -> {
                    // 低频驱动节拍反差 + 全频/中频承托抒情旋律 + 底鼓瞬态爆发
                    m.level * 0.52f + m.bass * 0.34f + m.punch * 0.48f
                }
            }
            clampFloat(blended, 0f, 1f)
        }

        // 模式 2：重音爆闪（平常极暗底 6..12，底鼓/重拍一击爆闪直冲 92..100，拍后秒落）
        if (brightnessMode == BrightnessMode.BEAT_STROBE) {
            val beatHit = signalFresh && (
                m.beatDetected ||
                    m.punch >= 0.34f ||
                    m.onsetDelta >= 14f ||
                    m.bass >= 0.86f
                )
            strobeEnv = if (beatHit) {
                val peak = max(0.88f, clampFloat(rawDrive * 0.65f + m.punch * 0.60f, 0.88f, 1f))
                max(strobeEnv, peak)
            } else {
                // 约 4~5 帧利落收暗回底
                strobeEnv * 0.40f.pow(dtMs / 40f)
            }
            val bright = 7f + 93f * strobeEnv.pow(1.15f)
            smoothBright = bright
            return clampInt(bright.roundToInt(), 6, 100)
        }

        // 模式 1：音量随动闪（默认推荐）——快起快落强反差，绝不顶死在 90..100
        if (brightnessMode == BrightnessMode.VOLUME_FLASH) {
            val attack = if (rawDrive > flashEnv) 0.95f else 0.48f
            val dtScale = (dtMs / 40f).coerceIn(0.6f, 2.5f)
            flashEnv = if (rawDrive > flashEnv) {
                flashEnv + (rawDrive - flashEnv) * attack
            } else {
                flashEnv * (1f - attack).pow(dtScale) + rawDrive * (1f - (1f - attack).pow(dtScale))
            }
            // 按风格与当前曲目自适应调整幂次：重低音/电音更锐利（近三次方反差），抒情流光更饱满
            val gamma = when (style) {
                Style.BASS_PUNCH -> clampFloat(m.recommendedGamma + 0.35f, 2.00f, 2.95f)
                Style.MOOD_FLOW -> clampFloat(m.recommendedGamma - 0.35f, 1.40f, 2.10f)
                else -> clampFloat(m.recommendedGamma + 0.15f, 1.65f, 2.80f)
            }
            val curved = flashEnv.coerceIn(0f, 1f).pow(gamma)
            val punchBoost = if (signalFresh) m.punch * 28f else 0f
            val target = clampFloat(6f + 94f * curved + punchBoost, 5f, 100f)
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

    private fun pickNextFlowTargetHue(live: Boolean, m: AmbientAudioAnalyzer.FrameMetrics): Float {
        if (style == Style.BASE_COLOR_BEAT || style == Style.ALBUM_COVER || colorTransitionMode == ColorTransitionMode.FIXED_BASE) {
            return L06AmbientPalette.hueOf(baseColor)
        }
        val maxDeg = when (style) {
            Style.ANALOGOUS_SWAY -> 18f
            Style.MOOD_FLOW -> 22f
            Style.STOCK_BALANCED -> 24f
            Style.BASS_PUNCH -> 28f
            Style.DYNAMIC_SPECTRUM -> 32f
            Style.BASE_COLOR_BEAT, Style.ALBUM_COVER -> 0f
        }
        val desiredDeg = if (!live) {
            if (sin(moodPhase.toDouble()) >= 0.0) 12f else -12f
        } else {
            val dir = if (m.centroid >= 0.5f) 1f else -1f
            val mag = when {
                m.beatDetected || m.punch >= 0.55f || m.bassEnergy >= 65 -> maxDeg
                m.rawEnergy >= 45 -> max(10f, maxDeg * 0.72f)
                else -> max(6f, maxDeg * 0.45f)
            }
            dir * mag
        }
        val candidate = L06AmbientPalette.normalizeHue(flowHueDeg + desiredDeg)
        return if (style == Style.ANALOGOUS_SWAY) {
            val baseHue = L06AmbientPalette.hueOf(baseColor)
            val offset = signedHueDelta(baseHue, candidate)
            if (abs(offset) <= ANALOGOUS_HUE_BAND_DEG) {
                candidate
            } else {
                L06AmbientPalette.normalizeHue(baseHue + clampFloat(offset, -ANALOGOUS_HUE_BAND_DEG, ANALOGOUS_HUE_BAND_DEG))
            }
        } else {
            candidate
        }
    }

    private fun signedHueDelta(fromDeg: Float, toDeg: Float): Float {
        var d = L06AmbientPalette.normalizeHue(toDeg) - L06AmbientPalette.normalizeHue(fromDeg)
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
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
        const val ANALOGOUS_HUE_BAND_DEG = 38f
        const val MAX_SMOOTH_HUE_STEP_DEG = 6f
        const val MAX_VALLEY_HUE_STEP_DEG = 24f
        const val SIGNAL_TIMEOUT_MS = 1_800L
        const val FRESH_AUDIO_WINDOW_MS = 240L

        private const val FADE_IN_DURATION_MS = 450L
        private const val FALLBACK_SWAP_MS = 1_800L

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
