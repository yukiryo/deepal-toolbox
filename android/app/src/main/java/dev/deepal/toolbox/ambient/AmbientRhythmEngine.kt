package dev.deepal.toolbox.ambient

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * 氛围灯音乐律动核心算法引擎（纯 Kotlin，无 Android 依赖，可独立单测）。
 *
 * 设计要点：
 * 1. 保留全部 6 种相近色风格，杜绝跨色系突兀跳变（任何模式单次色跳 |Δ| ≤ 10）；
 * 2. 「亮度方式」与「换色过渡」彻底解耦：默认「音量随动闪」快起快收响应音量，不被「平滑流光」拖慢；
 * 3. 无音源或暂停连续 1.8s 自动切换柔和呼吸兜底；停止或避让支持 500ms 平滑淡出归位。
 */
class AmbientRhythmEngine {

    enum class Style(
        val id: Int,
        val shortTitle: String,
        val description: String,
        val baseTickMs: Int
    ) {
        STOCK_BALANCED(1, "1.原厂均衡", "标准音浪跟拍，每 1.2 秒向相近色挪 +4", 100),
        BASS_PUNCH(2, "2.动感重低音", "偏重低音鼓点触发，踩中强鼓向相近色步进 +8", 60),
        SOFT_AURORA(3, "3.柔和流光", "柔化音量曲线，每 1.8 秒向相近色挪 +2 极光缓流", 100),
        ANALOGOUS_SWAY(4, "4.同系邻色", "围绕原车颜色 ±18 相近色带内往复流动", 60),
        MOOD_FLOW(5, "5.情绪缓流", "随音乐能量与高音明度快慢调节相近色流转", 80),
        BASE_COLOR_BEAT(6, "6.原色纯拍", "锁定原车颜色不变，纯靠亮度明暗律动", 70);

        companion object {
            fun fromId(id: Int): Style = entries.firstOrNull { it.id == id } ?: STOCK_BALANCED
        }
    }

    enum class BrightnessMode(
        val id: Int,
        val label: String,
        val summaryLabel: String,
        val description: String
    ) {
        VOLUME_FLASH(1, "音量随动闪", "音量随动闪（快起快收 · 默认）", "亮度随实时音量快起快收，明暗反差大"),
        BEAT_STROBE(2, "重音爆闪", "重音爆闪（极暗底遇重音猛闪）", "平时压暗蓄力，遇强鼓/重音瞬间满亮秒收暗"),
        SOFT_FOLLOW(3, "柔和跟拍", "柔和跟拍（微呼吸阻尼）", "吸气渐亮、呼气缓落，节奏更柔和舒缓"),
        SLOW_BREATH(4, "温和慢呼吸", "温和慢呼吸（不闪）", "亮度固定约 4 秒一次轻缓呼吸（45%～85%），不跟音乐闪动"),
        STEADY(5, "恒定亮度", "恒定亮度（不闪）", "维持原车亮度不忽明忽暗，纯靠相近色流转表现节奏");

        companion object {
            fun fromId(id: Int): BrightnessMode = entries.firstOrNull { it.id == id } ?: VOLUME_FLASH
        }
    }

    enum class ColorTransitionMode(
        val id: Int,
        val label: String,
        val summaryLabel: String,
        val description: String
    ) {
        SMOOTH_FLOW(1, "平滑流光", "平滑流光（逐帧滑移 · 默认）", "相近色逐帧 ≤ 1 格顺滑渐变，不拖慢亮度闪烁"),
        VALLEY_SWAP(2, "波谷换色", "波谷换色（暗处切相近色）", "换色时短暂暗潜至波谷切换相近色，再立刻回跟亮度"),
        OFF(0, "关闭", "关闭（直接切相近色）", "不插值，直接切换相近色（单次 |Δ| ≤ 10）");

        companion object {
            fun fromId(id: Int): ColorTransitionMode = entries.firstOrNull { it.id == id } ?: SMOOTH_FLOW
        }
    }

    data class StepOutput(
        val bright: Int,
        val colorToSend: Int,
        val currentColor: Int,
        val modeTag: String,
        val hasAudioSignal: Boolean,
        val beatDetected: Boolean,
        val displayEnergy: Int,
        val valleySwaps: Int,
        val lastSwapDelta: Int
    )

    private var currentStyle = Style.STOCK_BALANCED
    private var brightnessMode = BrightnessMode.VOLUME_FLASH
    private var colorMode = ColorTransitionMode.SMOOTH_FLOW
    private var fallbackEnabled = true
    private var baseColor = 9
    private var baseBright = 100

    // 音频状态
    private var lastSignalAtMs = 0L
    private var freshNonZeroFft = false
    private var lastRawEnergy = 0
    private var lastBassEnergy = 0
    private var lastHighEnergy = 0
    private var lastCentroid = 0.5f
    private var emaRawEnergy = 0f
    private var onsetDelta = 0f
    private var origLevel = 4
    private var origFftPrev = 0f

    // 闪烁 / 风格包络
    private var slowFlashPeak = 42f
    private var agcPeak = 24f
    private var bassAvg = 12f
    private var strobeEnv = 8f
    private var lastStrobeMs = 0L
    private var bassPunchEnv = 16f
    private var lastPunchBurstMs = 0L
    private var lastBassJumpMs = 0L
    private var auroraBright = 48f
    private var moodBright = 35f
    private var baseBeatBright = 30f

    // 4.同系邻色往复偏移
    private var swayOffset = 0
    private var swayDir = 1

    private var desiredColor = 9
    private var lastRawColorStepMs = 0L
    private var fallbackStartedAtMs = 0L
    private var forceStyleTransition = false

    // 渲染连续状态
    private var startBrightF = 20f
    private var fadeInStartMs = 0L
    private var renderedBrightF = 20f
    private var renderedColorF = 9f
    private var lastSentColor = 9
    private var valleyState = VALLEY_NORMAL
    private var pendingSwapColor = 9
    private var lastValleySwapMs = 0L
    private var valleyRisingStartedMs = 0L
    private var valleySwaps = 0
    private var lastSwapDelta = 0

    @Synchronized
    fun reset(
        baseColorValue: Int,
        initialBright: Int,
        style: Style,
        brightness: BrightnessMode,
        colorTransition: ColorTransitionMode,
        fallback: Boolean = true,
        nowMs: Long
    ) {
        baseColor = normalizeColor(if (baseColorValue <= 0) 9 else baseColorValue)
        baseBright = clamp(if (initialBright <= 0) 100 else initialBright, 10, 100)
        currentStyle = style
        brightnessMode = brightness
        colorMode = colorTransition
        fallbackEnabled = fallback

        desiredColor = baseColor
        lastRawColorStepMs = 0L
        lastSignalAtMs = 0L
        freshNonZeroFft = false
        lastRawEnergy = 0
        lastBassEnergy = 0
        lastHighEnergy = 0
        lastCentroid = 0.5f
        emaRawEnergy = 0f
        onsetDelta = 0f
        origLevel = 4
        origFftPrev = 0f

        slowFlashPeak = 42f
        agcPeak = 24f
        bassAvg = 12f
        strobeEnv = 8f
        lastStrobeMs = 0L
        bassPunchEnv = 16f
        lastPunchBurstMs = 0L
        lastBassJumpMs = 0L
        auroraBright = 48f
        moodBright = 35f
        baseBeatBright = 30f
        swayOffset = 0
        swayDir = 1
        fallbackStartedAtMs = nowMs
        forceStyleTransition = false

        startBrightF = clampFloat(baseBright.toFloat(), 5f, 100f)
        fadeInStartMs = nowMs
        renderedBrightF = startBrightF
        renderedColorF = baseColor.toFloat()
        lastSentColor = baseColor
        valleyState = VALLEY_NORMAL
        pendingSwapColor = baseColor
        lastValleySwapMs = nowMs - 800L
        valleyRisingStartedMs = 0L
        valleySwaps = 0
        lastSwapDelta = 0
    }

    @Synchronized
    fun updateConfig(
        style: Style,
        brightness: BrightnessMode,
        colorTransition: ColorTransitionMode,
        nowMs: Long
    ) {
        setStyle(style, nowMs)
        setBrightnessMode(brightness)
        setColorTransitionMode(colorTransition, nowMs)
    }

    @Synchronized
    fun setStyle(style: Style, nowMs: Long) {
        if (style == currentStyle) return
        currentStyle = style
        lastRawColorStepMs = 0L
        when (style) {
            Style.BASE_COLOR_BEAT -> {
                desiredColor = baseColor
                forceStyleTransition = (lastSentColor != baseColor)
            }
            Style.ANALOGOUS_SWAY -> {
                val offsetFromBase = shortestColorDelta(baseColor, lastSentColor)
                if (abs(offsetFromBase) <= ANALOGOUS_BAND_HALF) {
                    swayOffset = offsetFromBase
                    desiredColor = normalizeColor(baseColor + swayOffset)
                    forceStyleTransition = false
                } else {
                    swayOffset = if (offsetFromBase > 0) ANALOGOUS_BAND_HALF else -ANALOGOUS_BAND_HALF
                    swayDir = if (offsetFromBase > 0) -1 else 1
                    desiredColor = normalizeColor(baseColor + swayOffset)
                    forceStyleTransition = true
                }
            }
            else -> {
                desiredColor = lastSentColor
                forceStyleTransition = false
            }
        }
    }

    @Synchronized
    fun setBrightnessMode(mode: BrightnessMode) {
        if (mode == brightnessMode) return
        brightnessMode = mode
        if (mode == BrightnessMode.BEAT_STROBE) {
            strobeEnv = min(renderedBrightF, 12f)
        }
        valleyState = VALLEY_NORMAL
    }

    @Synchronized
    fun setColorTransitionMode(mode: ColorTransitionMode, nowMs: Long) {
        if (mode == colorMode) return
        colorMode = mode
        valleyState = VALLEY_NORMAL
        lastValleySwapMs = nowMs - 800L
        lastRawColorStepMs = 0L
    }

    @Synchronized
    fun getRecommendedTickMs(): Int =
        if (colorMode == ColorTransitionMode.OFF &&
            (brightnessMode == BrightnessMode.SLOW_BREATH || brightnessMode == BrightnessMode.STEADY)
        ) {
            currentStyle.baseTickMs
        } else {
            50
        }

    @Synchronized
    fun feedFft(fft: ByteArray?, nowMs: Long) {
        if (fft == null || fft.size < 4) return
        val binCount = fft.size / 2
        if (binCount < 4) return

        val dc = abs(fft[0].toFloat())
        var maxMag = dc
        var sumFull = 0.0
        var countFull = 0
        var sumBass = 0.0
        var countBass = 0
        var sumHigh = 0.0
        var countHigh = 0
        var weightedFreq = 0.0
        var totalWeight = 0.0

        val maxAnalysisBin = min(binCount - 1, 256)
        val origEndBin = min(binCount, 512)
        val magsForOrig = FloatArray(origEndBin)
        magsForOrig[0] = dc
        for (k in 1 until origEndBin) {
            val re = fft[2 * k].toFloat()
            val im = fft[2 * k + 1].toFloat()
            val mag = hypot(re.toDouble(), im.toDouble()).toFloat()
            magsForOrig[k] = mag
            if (mag > maxMag) maxMag = mag
        }

        var nonZeroMags = if (dc > 1.0f) 1 else 0
        for (k in 1..maxAnalysisBin) {
            val mag = magsForOrig[k]
            if (mag > 1.2f) nonZeroMags++
            sumFull += mag
            countFull++
            if (k <= 5) {
                sumBass += mag
                countBass++
            } else if (k > 64) {
                sumHigh += mag
                countHigh++
            }
            if (k <= 192) {
                val w = (mag * mag).toDouble()
                weightedFreq += w * (k / 192.0)
                totalWeight += w
            }
        }

        val signal = maxMag >= 2.0f && nonZeroMags >= 2
        if (signal) {
            lastSignalAtMs = nowMs
            freshNonZeroFft = true
            fallbackStartedAtMs = 0L
        }

        val fullNorm = if (countFull > 0) clamp(((sumFull / countFull) * 3.8).roundToInt(), 0, 100) else 0
        val bassNorm = if (countBass > 0) clamp(((sumBass / countBass) * 2.2).roundToInt(), 0, 100) else 0
        val highNorm = if (countHigh > 0) clamp(((sumHigh / countHigh) * 5.2).roundToInt(), 0, 100) else 0

        val currentEnergy = if (signal) max(fullNorm, bassNorm / 2) else 0
        onsetDelta = max(0f, currentEnergy - emaRawEnergy)
        emaRawEnergy = emaRawEnergy * 0.72f + currentEnergy * 0.28f

        lastRawEnergy = currentEnergy
        lastBassEnergy = if (signal) bassNorm else 0
        lastHighEnergy = if (signal) highNorm else 0
        if (totalWeight > 1e-3 && signal) {
            lastCentroid = clampFloat((weightedFreq / totalWeight).toFloat(), 0f, 1f)
        }

        if (signal) {
            val limit = min(256, magsForOrig.size)
            for (i in 0 until limit) {
                val cur = magsForOrig[i]
                val diff = abs(cur - origFftPrev)
                if (diff > 1f) {
                    val steps = max(1, (abs(diff - 1f) / 25f).toInt())
                    origLevel = if (cur > origFftPrev) {
                        clamp(origLevel + steps, 0, 10)
                    } else {
                        clamp(origLevel - steps, 0, 10)
                    }
                    origFftPrev = cur
                    break
                }
            }
        }
    }

    @Synchronized
    fun consumeFreshAudioFlag(): Boolean {
        val v = freshNonZeroFft
        freshNonZeroFft = false
        return v
    }

    @Synchronized
    fun nextStep(nowMs: Long): StepOutput {
        val audioActive = lastSignalAtMs > 0L && (nowMs - lastSignalAtMs <= SILENT_DEBOUNCE_MS)
        val hasSignalRightNow = lastSignalAtMs > 0L && (nowMs - lastSignalAtMs <= 300L)

        val desiredBright: Float
        var rawColorChanged = false
        var beatDetected = false
        val displayEnergy: Int
        val modeTag: String

        if (!audioActive) {
            if (!fallbackEnabled) {
                modeTag = "静音待机"
                desiredBright = if (brightnessMode == BrightnessMode.STEADY) baseBright.toFloat() else 15f
                displayEnergy = 0
                if (currentStyle == Style.BASE_COLOR_BEAT && desiredColor != baseColor) {
                    desiredColor = baseColor
                    rawColorChanged = true
                }
                renderedBrightF = desiredBright
            } else {
                modeTag = "柔和兜底"
                if (fallbackStartedAtMs == 0L) fallbackStartedAtMs = nowMs
                if (brightnessMode == BrightnessMode.STEADY) {
                    desiredBright = baseBright.toFloat()
                    displayEnergy = 0
                } else {
                    val phase = ((nowMs - fallbackStartedAtMs) % 3200L) / 3200.0
                    val wave = 0.5 - 0.5 * cos(2.0 * Math.PI * phase)
                    desiredBright = clampFloat((28.0 + wave * 57.0).toFloat(), 28f, 85f)
                    displayEnergy = (wave * 100.0).roundToInt()
                }
                rawColorChanged = updateFallbackDesiredColor(nowMs)
                val diff = desiredBright - renderedBrightF
                renderedBrightF = clampFloat(renderedBrightF + diff * 0.25f, 5f, 100f)
            }
        } else {
            modeTag = "真声跟拍"
            val raw = max(lastRawEnergy.toFloat(), 0f)
            val effectiveRaw = if (hasSignalRightNow) raw else raw * 0.15f

            if (hasSignalRightNow) {
                agcPeak = if (raw >= agcPeak) raw else max(18f, agcPeak * 0.985f)
                slowFlashPeak = if (raw >= slowFlashPeak) raw else max(42f, slowFlashPeak * 0.996f)
                bassAvg = bassAvg * 0.88f + lastBassEnergy * 0.12f
            }

            val normFull = clampFloat((effectiveRaw / max(18f, agcPeak)) * 100f, 0f, 100f)
            val bassNorm = clampFloat((lastBassEnergy / max(20f, bassAvg * 1.4f)) * 75f, 0f, 100f)
            beatDetected = hasSignalRightNow &&
                (lastBassEnergy > bassAvg * 1.38f + 10f) &&
                (lastBassEnergy > 25)

            val flashVolRatio = clampFloat(effectiveRaw / max(42f, slowFlashPeak), 0f, 1f)
            val flashBassRatio = clampFloat(lastBassEnergy / max(36f, slowFlashPeak * 0.92f), 0f, 1f)
            displayEnergy = max(lastRawEnergy, normFull.roundToInt())

            // 1) 更新各风格目标颜色（含对不闪模式的动态调速）
            rawColorChanged = updateActiveDesiredColor(
                nowMs = nowMs,
                normFull = normFull,
                volRatio = flashVolRatio,
                beatDetected = beatDetected
            )

            // 2) 计算与更新当前选择的「亮度方式」（完全独立于平滑流光）
            updateActiveBrightness(
                nowMs = nowMs,
                hasSignalRightNow = hasSignalRightNow,
                effectiveRaw = effectiveRaw,
                normFull = normFull,
                bassNorm = bassNorm,
                volRatio = flashVolRatio,
                bassRatio = flashBassRatio,
                beatDetected = beatDetected
            )
        }

        // 3) 独立换色处理器（平滑流光绝对不再拖慢亮度；波谷换色只在需要切色时短暂压暗）
        val sendColor = applyColorTransition(nowMs, rawColorChanged)

        return StepOutput(
            bright = clamp(renderedBrightF.roundToInt(), 5, 100),
            colorToSend = sendColor,
            currentColor = lastSentColor,
            modeTag = modeTag,
            hasAudioSignal = hasSignalRightNow,
            beatDetected = beatDetected,
            displayEnergy = displayEnergy,
            valleySwaps = valleySwaps,
            lastSwapDelta = lastSwapDelta
        )
    }

    private fun updateActiveDesiredColor(
        nowMs: Long,
        normFull: Float,
        volRatio: Float,
        beatDetected: Boolean
    ): Boolean {
        val nonFlashMode = brightnessMode == BrightnessMode.SLOW_BREATH || brightnessMode == BrightnessMode.STEADY
        return when (currentStyle) {
            Style.STOCK_BALANCED -> {
                val interval = if (nonFlashMode) {
                    if (volRatio >= 0.55f) 750L else 1450L
                } else {
                    1200L
                }
                if (lastRawColorStepMs == 0L || nowMs - lastRawColorStepMs >= interval) {
                    desiredColor = advanceColor(desiredColor, if (lastRawColorStepMs == 0L) 0 else 4)
                    lastRawColorStepMs = nowMs
                    true
                } else {
                    false
                }
            }
            Style.BASS_PUNCH -> {
                if (beatDetected && (nowMs - lastBassJumpMs >= 450L)) {
                    desiredColor = advanceColor(desiredColor, 8)
                    lastBassJumpMs = nowMs
                    lastRawColorStepMs = nowMs
                    true
                } else if (lastRawColorStepMs == 0L || nowMs - lastRawColorStepMs >= 2000L) {
                    desiredColor = advanceColor(desiredColor, if (lastRawColorStepMs == 0L) 0 else 3)
                    lastRawColorStepMs = nowMs
                    true
                } else {
                    false
                }
            }
            Style.SOFT_AURORA -> {
                val interval = if (nonFlashMode) {
                    if (volRatio >= 0.50f) 950L else 1900L
                } else {
                    1800L
                }
                if (lastRawColorStepMs == 0L || nowMs - lastRawColorStepMs >= interval) {
                    desiredColor = advanceColor(desiredColor, if (lastRawColorStepMs == 0L) 0 else 2)
                    lastRawColorStepMs = nowMs
                    true
                } else {
                    false
                }
            }
            Style.ANALOGOUS_SWAY -> {
                val stepInterval = if (normFull >= 68f || volRatio >= 0.60f) 450L else 650L
                if (lastRawColorStepMs == 0L || nowMs - lastRawColorStepMs >= stepInterval) {
                    if (lastRawColorStepMs != 0L) stepSwayColor(3)
                    else desiredColor = normalizeColor(baseColor + swayOffset)
                    lastRawColorStepMs = nowMs
                    true
                } else {
                    false
                }
            }
            Style.MOOD_FLOW -> {
                val highMood = normFull >= 60f || lastHighEnergy >= 45 || lastCentroid >= 0.58f
                val interval = if (highMood) 700L else 1200L
                val delta = if (highMood) 6 else 3
                if (lastRawColorStepMs == 0L || nowMs - lastRawColorStepMs >= interval) {
                    desiredColor = advanceColor(desiredColor, if (lastRawColorStepMs == 0L) 0 else delta)
                    lastRawColorStepMs = nowMs
                    true
                } else {
                    false
                }
            }
            Style.BASE_COLOR_BEAT -> {
                desiredColor = baseColor
                if (lastRawColorStepMs == 0L || nowMs - lastRawColorStepMs >= 1200L) {
                    lastRawColorStepMs = nowMs
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun updateActiveBrightness(
        nowMs: Long,
        hasSignalRightNow: Boolean,
        effectiveRaw: Float,
        normFull: Float,
        bassNorm: Float,
        volRatio: Float,
        bassRatio: Float,
        beatDetected: Boolean
    ) {
        when (brightnessMode) {
            BrightnessMode.VOLUME_FLASH -> {
                val composite = when (currentStyle) {
                    Style.BASS_PUNCH -> clampFloat(0.65f * bassRatio + 0.35f * volRatio, 0f, 1f)
                    Style.BASE_COLOR_BEAT -> clampFloat(0.60f * bassRatio + 0.40f * volRatio, 0f, 1f)
                    else -> volRatio
                }
                val shaped = composite.toDouble().pow(1.45).toFloat()
                val rawTarget = when (currentStyle) {
                    Style.SOFT_AURORA -> 10f + shaped * 80f
                    else -> 5f + shaped * 95f
                }
                val target = applyFadeInEnvelope(rawTarget, nowMs)
                val coef = if (target > renderedBrightF) 0.88f else 0.48f
                renderedBrightF = clampFloat(renderedBrightF + (target - renderedBrightF) * coef, 5f, 100f)
            }
            BrightnessMode.BEAT_STROBE -> {
                val onsetTrigger = hasSignalRightNow && onsetDelta >= 14f && effectiveRaw >= 22f
                val floor = clampFloat(5f + volRatio * 7f, 5f, 12f)
                if ((beatDetected || onsetTrigger) && (nowMs - lastStrobeMs >= 120L)) {
                    strobeEnv = clampFloat(95f + effectiveRaw * 0.05f, 95f, 100f)
                    lastStrobeMs = nowMs
                } else {
                    strobeEnv = max(floor, strobeEnv * 0.52f)
                }
                renderedBrightF = clampFloat(applyFadeInEnvelope(strobeEnv, nowMs), 5f, 100f)
            }
            BrightnessMode.SOFT_FOLLOW -> {
                val styleTarget = computeLegacySoftStyleBright(normFull, bassNorm, beatDetected, nowMs)
                val breathWave = (4.0 * sin(2.0 * Math.PI * ((nowMs % 3600L) / 3600.0))).toFloat()
                val target = clampFloat(applyFadeInEnvelope(styleTarget, nowMs) + breathWave, 5f, 100f)
                val diff = target - renderedBrightF
                val step = if (diff > 0f) {
                    min(10f, max(min(diff, 0.5f), diff * 0.34f))
                } else {
                    max(-4.5f, min(max(diff, -0.35f), diff * 0.14f))
                }
                renderedBrightF = clampFloat(renderedBrightF + step, 5f, 100f)
            }
            BrightnessMode.SLOW_BREATH -> {
                val phase = (nowMs % 4000L) / 4000.0
                val wave = 0.5 - 0.5 * cos(2.0 * Math.PI * phase)
                val target = clampFloat((45.0 + wave * 40.0).toFloat(), 45f, 85f)
                renderedBrightF = clampFloat(renderedBrightF + (target - renderedBrightF) * 0.25f, 5f, 100f)
            }
            BrightnessMode.STEADY -> {
                renderedBrightF = baseBright.toFloat()
            }
        }
    }

    private fun computeLegacySoftStyleBright(
        normFull: Float,
        bassNorm: Float,
        beatDetected: Boolean,
        nowMs: Long
    ): Float = when (currentStyle) {
        Style.STOCK_BALANCED -> clampFloat(max(10, origLevel * 10).toFloat(), 10f, 100f)
        Style.BASS_PUNCH -> {
            val floor = 12f + (lastBassEnergy * 0.16f)
            if (beatDetected && (nowMs - lastPunchBurstMs >= 150L)) {
                bassPunchEnv = min(100f, 94f + max(0f, (lastBassEnergy - 25f) / 12f))
                lastPunchBurstMs = nowMs
            } else {
                bassPunchEnv = max(floor, bassPunchEnv * 0.72f)
            }
            clampFloat(bassPunchEnv, 12f, 100f)
        }
        Style.SOFT_AURORA -> {
            val target = 32f + normFull * 0.56f
            val coef = if (target > auroraBright) 0.22f else 0.10f
            auroraBright += (target - auroraBright) * coef
            clampFloat(auroraBright, 32f, 88f)
        }
        Style.ANALOGOUS_SWAY -> clampFloat(10f + normFull * 0.90f, 10f, 100f)
        Style.MOOD_FLOW -> {
            val target = 15f + normFull * 0.85f
            moodBright += (target - moodBright) * 0.45f
            clampFloat(moodBright, 15f, 100f)
        }
        Style.BASE_COLOR_BEAT -> {
            val composite = 0.6f * bassNorm + 0.4f * normFull
            val target = 10f + composite * 0.90f
            val coef = if (target > baseBeatBright) 0.70f else 0.45f
            baseBeatBright += (target - baseBeatBright) * coef
            clampFloat(baseBeatBright, 10f, 100f)
        }
    }

    private fun applyColorTransition(nowMs: Long, rawColorChanged: Boolean): Int {
        var sendColor = -1
        when (colorMode) {
            ColorTransitionMode.OFF -> {
                forceStyleTransition = false
                val rawDelta = shortestColorDelta(lastSentColor, desiredColor)
                if (rawDelta != 0 && (rawColorChanged || abs(rawDelta) > 0)) {
                    val clampedDelta = clamp(rawDelta, -MAX_ANALOGOUS_STEP, MAX_ANALOGOUS_STEP)
                    val nextC = advanceColor(lastSentColor, clampedDelta)
                    lastSwapDelta = clampedDelta
                    lastSentColor = nextC
                    renderedColorF = nextC.toFloat()
                    sendColor = nextC
                }
            }
            ColorTransitionMode.SMOOTH_FLOW -> {
                forceStyleTransition = false
                val cDelta = shortestColorDeltaFloat(renderedColorF, desiredColor.toFloat())
                if (abs(cDelta) >= 0.35f) {
                    var stepMag = clampFloat(abs(cDelta) * 0.10f, 0.35f, 1.0f)
                    if (stepMag > abs(cDelta)) stepMag = abs(cDelta)
                    renderedColorF = normalizeColorFloat(renderedColorF + sign(cDelta) * stepMag)
                }
                val intColor = normalizeColor(renderedColorF.roundToInt())
                if (intColor != lastSentColor) {
                    lastSwapDelta = shortestColorDelta(lastSentColor, intColor)
                    lastSentColor = intColor
                    sendColor = intColor
                }
            }
            ColorTransitionMode.VALLEY_SWAP -> {
                val colorDist = abs(shortestColorDelta(lastSentColor, desiredColor))
                val allowDip = brightnessMode != BrightnessMode.STEADY
                if (!allowDip) {
                    forceStyleTransition = false
                    if (colorDist >= 3 && (nowMs - lastValleySwapMs >= VALLEY_COOLDOWN_MS)) {
                        val rawDelta = shortestColorDelta(lastSentColor, desiredColor)
                        val clampedDelta = clamp(rawDelta, -MAX_ANALOGOUS_STEP, MAX_ANALOGOUS_STEP)
                        val swapTo = advanceColor(lastSentColor, clampedDelta)
                        renderedColorF = swapTo.toFloat()
                        lastSwapDelta = clampedDelta
                        lastSentColor = swapTo
                        sendColor = swapTo
                        valleySwaps++
                        lastValleySwapMs = nowMs
                    }
                    return sendColor
                }
                when (valleyState) {
                    VALLEY_NORMAL -> {
                        if (colorDist >= 3 && (forceStyleTransition || (nowMs - lastValleySwapMs >= VALLEY_COOLDOWN_MS))) {
                            valleyState = VALLEY_DIPPING
                            pendingSwapColor = desiredColor
                            forceStyleTransition = false
                        } else {
                            forceStyleTransition = false
                        }
                    }
                    VALLEY_DIPPING -> {
                        pendingSwapColor = if (currentStyle == Style.BASE_COLOR_BEAT) baseColor else desiredColor
                        if (shortestColorDelta(lastSentColor, pendingSwapColor) == 0 && !forceStyleTransition) {
                            valleyState = VALLEY_NORMAL
                        } else {
                            renderedBrightF = max(12f, renderedBrightF - 7.5f)
                            if (renderedBrightF <= 15f) {
                                val rawDelta = shortestColorDelta(lastSentColor, pendingSwapColor)
                                val clampedDelta = clamp(rawDelta, -MAX_ANALOGOUS_STEP, MAX_ANALOGOUS_STEP)
                                val swapTo = advanceColor(lastSentColor, clampedDelta)
                                renderedColorF = swapTo.toFloat()
                                lastSwapDelta = clampedDelta
                                lastSentColor = swapTo
                                sendColor = swapTo
                                valleySwaps++
                                lastValleySwapMs = nowMs
                                valleyRisingStartedMs = nowMs
                                valleyState = VALLEY_RISING
                            }
                        }
                    }
                    else -> { // VALLEY_RISING
                        if (nowMs - valleyRisingStartedMs >= VALLEY_RISING_MAX_MS || renderedBrightF >= 30f) {
                            valleyState = VALLEY_NORMAL
                        }
                    }
                }
            }
        }
        return sendColor
    }

    @Synchronized
    fun computeFadeOutStep(
        stepIndex: Int,
        totalSteps: Int,
        targetBaseBright: Int,
        targetBaseColor: Int
    ): StepOutput {
        val safeBaseColor = normalizeColor(if (targetBaseColor <= 0) baseColor else targetBaseColor)
        val safeBaseBright = clamp(if (targetBaseBright <= 0) 100 else targetBaseBright, 5, 100)
        val t = clampFloat((stepIndex + 1f) / max(1, totalSteps), 0f, 1f)
        var sendColor = -1

        if (colorMode == ColorTransitionMode.VALLEY_SWAP && brightnessMode != BrightnessMode.STEADY) {
            val dist = abs(shortestColorDelta(lastSentColor, safeBaseColor))
            if (dist >= 3 && t < 0.55f) {
                renderedBrightF = max(12f, renderedBrightF + (12f - renderedBrightF) * 0.45f)
            } else {
                if (lastSentColor != safeBaseColor) {
                    lastSwapDelta = shortestColorDelta(lastSentColor, safeBaseColor)
                    lastSentColor = safeBaseColor
                    renderedColorF = safeBaseColor.toFloat()
                    sendColor = safeBaseColor
                }
                val phase = max(0f, (t - 0.45f) / 0.55f)
                renderedBrightF += (safeBaseBright - renderedBrightF) * clampFloat(phase, 0.2f, 1f)
            }
        } else {
            val cDelta = shortestColorDeltaFloat(renderedColorF, safeBaseColor.toFloat())
            if (abs(cDelta) > 0.2f) {
                val step = cDelta * clampFloat(0.25f + t * 0.75f, 0.25f, 1f)
                renderedColorF = normalizeColorFloat(renderedColorF + step)
            }
            if (t >= 0.99f) renderedColorF = safeBaseColor.toFloat()
            val intColor = normalizeColor(renderedColorF.roundToInt())
            if (intColor != lastSentColor) {
                lastSwapDelta = shortestColorDelta(lastSentColor, intColor)
                lastSentColor = intColor
                sendColor = intColor
            }
            renderedBrightF += (safeBaseBright - renderedBrightF) * clampFloat(0.20f + t * 0.80f, 0.2f, 1f)
        }

        return StepOutput(
            bright = clamp(renderedBrightF.roundToInt(), 5, 100),
            colorToSend = sendColor,
            currentColor = lastSentColor,
            modeTag = "淡出归位",
            hasAudioSignal = false,
            beatDetected = false,
            displayEnergy = 0,
            valleySwaps = valleySwaps,
            lastSwapDelta = lastSwapDelta
        )
    }

    private fun stepSwayColor(stepMag: Int) {
        swayOffset += swayDir * stepMag
        if (swayOffset >= ANALOGOUS_BAND_HALF) {
            swayOffset = ANALOGOUS_BAND_HALF
            swayDir = -1
        } else if (swayOffset <= -ANALOGOUS_BAND_HALF) {
            swayOffset = -ANALOGOUS_BAND_HALF
            swayDir = 1
        }
        desiredColor = normalizeColor(baseColor + swayOffset)
    }

    private fun applyFadeInEnvelope(rawTargetBright: Float, nowMs: Long): Float {
        if (fadeInStartMs <= 0L) return rawTargetBright
        val elapsed = nowMs - fadeInStartMs
        if (elapsed >= FADE_IN_DURATION_MS) return rawTargetBright
        val t = clampFloat(elapsed / FADE_IN_DURATION_MS.toFloat(), 0f, 1f)
        val easeOut = 1f - (1f - t) * (1f - t)
        return startBrightF + (rawTargetBright - startBrightF) * easeOut
    }

    private fun updateFallbackDesiredColor(nowMs: Long): Boolean {
        if (currentStyle == Style.BASE_COLOR_BEAT) {
            if (desiredColor != baseColor || lastRawColorStepMs == 0L) {
                desiredColor = baseColor
                lastRawColorStepMs = nowMs
                return true
            }
            return false
        }
        if (currentStyle == Style.ANALOGOUS_SWAY) {
            if (lastRawColorStepMs == 0L || nowMs - lastRawColorStepMs >= 900L) {
                if (lastRawColorStepMs != 0L) stepSwayColor(3)
                else desiredColor = normalizeColor(baseColor + swayOffset)
                lastRawColorStepMs = nowMs
                return true
            }
            return false
        }
        val intervalMs = if (currentStyle == Style.SOFT_AURORA) 1500L else 1200L
        val step = if (currentStyle == Style.SOFT_AURORA) 2 else 4
        if (lastRawColorStepMs == 0L || nowMs - lastRawColorStepMs >= intervalMs) {
            desiredColor = advanceColor(desiredColor, if (lastRawColorStepMs == 0L) 0 else step)
            lastRawColorStepMs = nowMs
            return true
        }
        return false
    }

    companion object {
        private const val SILENT_DEBOUNCE_MS = 1800L
        private const val FADE_IN_DURATION_MS = 450L
        private const val VALLEY_COOLDOWN_MS = 1400L
        private const val VALLEY_RISING_MAX_MS = 420L
        const val MAX_ANALOGOUS_STEP = 10
        const val ANALOGOUS_BAND_HALF = 18

        private const val VALLEY_NORMAL = 0
        private const val VALLEY_DIPPING = 1
        private const val VALLEY_RISING = 2

        fun normalizeColor(c: Int): Int = (((c - 1) % 256) + 256) % 256 + 1

        private fun normalizeColorFloat(c: Float): Float {
            var shifted = (c - 1f) % 256f
            if (shifted < 0f) shifted += 256f
            return shifted + 1f
        }

        private fun advanceColor(current: Int, delta: Int): Int = normalizeColor(current + delta)

        fun shortestColorDelta(from: Int, to: Int): Int {
            var d = normalizeColor(to) - normalizeColor(from)
            if (d > 128) d -= 256
            if (d < -128) d += 256
            return d
        }

        private fun shortestColorDeltaFloat(from: Float, to: Float): Float {
            var d = normalizeColorFloat(to) - normalizeColorFloat(from)
            if (d > 128f) d -= 256f
            if (d < -128f) d += 256f
            return d
        }

        private fun clamp(v: Int, minVal: Int, maxVal: Int): Int = max(minVal, min(maxVal, v))

        private fun clampFloat(v: Float, minVal: Float, maxVal: Float): Float = max(minVal, min(maxVal, v))
    }
}
