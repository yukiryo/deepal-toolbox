package dev.deepal.toolbox.ambient

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 氛围灯音频分析与瞬态底鼓检测器（纯 Kotlin，无 Android 依赖，可独立宿主单测）。
 *
 * 能力边界：
 * 1. 支持系统混音双路输入（FFT + 时域 Waveform）与车内麦克风 16-bit PCM 流输入；
 * 2. 采用频段滑动峰值 + 滚动谷底基线自适应归一化：无论大音量墙式响度电音还是轻声前奏，
 *    都能稳定拉开鼓点峰值与拍隙谷底之间的动态反差，绝不出现正常播歌时削顶焊死在 90%~100%；
 * 3. 时域低通底鼓检测与 FFT 低频瞬态突跳/正谱通量检测双路并联互补（共享冷却防重触），
 *    确保在任何播放器或采样率下都能稳定提取底鼓瞬态脉冲 punch（0..1）；
 * 4. 麦克风支路内置二阶 110Hz 巴特沃斯高通滤除车内胎噪/风噪轰鸣，并配合自适应稳态路噪抑制。
 */
class AmbientAudioAnalyzer {

    data class FrameMetrics(
        val hasSignal: Boolean = false,
        val level: Float = 0f,
        val bass: Float = 0f,
        val mid: Float = 0f,
        val high: Float = 0f,
        val punch: Float = 0f,
        val beatDetected: Boolean = false,
        val centroid: Float = 0.5f,
        val recommendedGamma: Float = DEFAULT_GAMMA,
        val estimatedBpm: Int = 0,
        val rawEnergy: Int = 0,
        val bassEnergy: Int = 0,
        val highEnergy: Int = 0,
        val onsetDelta: Float = 0f,
        val origLevel: Int = 4,
        val lastSignalAtMs: Long = 0L
    )

    private var metrics = FrameMetrics()

    // 滑动峰值 + 滚动谷底动态范围（FFT 域）
    private var fullPeakFft = MIN_FFT_PEAK
    private var bassPeakFft = MIN_FFT_PEAK
    private var midPeakFft = MIN_FFT_PEAK * 0.85f
    private var highPeakFft = MIN_FFT_PEAK * 0.70f
    private var rollingFullFloor = 0f
    private var rollingBassFloor = 0f
    private var prevRelBass = 0f
    private var lastFftPeakMs = 0L

    // 滑动峰值 + 滚动谷底动态范围（PCM / Waveform 域）
    private var fullPeakPcm = MIN_PCM_PEAK
    private var bassPeakPcm = MIN_PCM_PEAK
    private var highPeakPcm = MIN_PCM_PEAK
    private var rollingPcmFloor = 0f
    private var lastPcmPeakMs = 0L

    private var lastFftSignalMs = 0L
    private var lastWaveSignalMs = 0L
    private var fftFrameCount = 0

    // 频谱状态与正谱通量
    private var prevLowFluxBins = FloatArray(12)
    private var spectralFluxEma = 0f
    private var emaRawEnergy = 0f
    private var origLevel = 4
    private var origFftPrev = 0f
    private var lastCentroid = 0.5f

    // 麦克风二阶 110Hz 巴特沃斯高通状态（-12dB/oct 强力滤除车内胎噪/风噪轰鸣）
    private var hpfSampleRate = 0
    private var hpB0 = 0f
    private var hpB1 = 0f
    private var hpB2 = 0f
    private var hpA1 = 0f
    private var hpA2 = 0f
    private var hpZ1 = 0f
    private var hpZ2 = 0f
    private var micRmsNoiseFloor = 0.012f
    private var micRmsEma = 0.012f
    private var micRmsDev = 0f

    // 时域二阶低通底鼓滤波器（双二阶 Direct Form II）
    private var lpfSampleRate = 0
    private var b0 = 0f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private var z1 = 0f
    private var z2 = 0f

    // 底鼓快慢包络、滞回防重触、脉冲与 BPM 追踪
    private var kickFastEnv = 0f
    private var kickSlowEnv = 0.015f
    private var kickArmed = true
    private var punchEnv = 0f
    private var lastKickMs = 0L
    private var kickIntervalsMs = LongArray(6)
    private var kickIntervalCount = 0
    private var kickIntervalWriteIdx = 0
    private var estimatedBpm = 0

    // 自适应场景对比度状态
    private var rhythmicActivity = 0.45f
    private var levelAvgShort = 0f
    private var levelDevShort = 0.15f
    private var smoothedGamma = DEFAULT_GAMMA

    // 连续低中高频状态（供双路回调融合）
    private var latestLevel = 0f
    private var latestBass = 0f
    private var latestMid = 0f
    private var latestHigh = 0f
    private var latestRawEnergy = 0
    private var latestBassEnergy = 0
    private var latestHighEnergy = 0
    private var latestOnsetDelta = 0f
    private var pendingBeat = false

    fun reset() {
        metrics = FrameMetrics()
        fullPeakFft = MIN_FFT_PEAK
        bassPeakFft = MIN_FFT_PEAK
        midPeakFft = MIN_FFT_PEAK * 0.85f
        highPeakFft = MIN_FFT_PEAK * 0.70f
        rollingFullFloor = 0f
        rollingBassFloor = 0f
        prevRelBass = 0f
        lastFftPeakMs = 0L
        fullPeakPcm = MIN_PCM_PEAK
        bassPeakPcm = MIN_PCM_PEAK
        highPeakPcm = MIN_PCM_PEAK
        rollingPcmFloor = 0f
        lastPcmPeakMs = 0L
        lastFftSignalMs = 0L
        lastWaveSignalMs = 0L
        fftFrameCount = 0
        prevLowFluxBins.fill(0f)
        spectralFluxEma = 0f
        emaRawEnergy = 0f
        origLevel = 4
        origFftPrev = 0f
        lastCentroid = 0.5f
        hpfSampleRate = 0
        hpZ1 = 0f
        hpZ2 = 0f
        micRmsNoiseFloor = 0.012f
        micRmsEma = 0.012f
        micRmsDev = 0f
        lpfSampleRate = 0
        z1 = 0f
        z2 = 0f
        kickFastEnv = 0f
        kickSlowEnv = 0.015f
        kickArmed = true
        punchEnv = 0f
        lastKickMs = 0L
        kickIntervalsMs.fill(0L)
        kickIntervalCount = 0
        kickIntervalWriteIdx = 0
        estimatedBpm = 0
        rhythmicActivity = 0.45f
        levelAvgShort = 0f
        levelDevShort = 0.15f
        smoothedGamma = DEFAULT_GAMMA
        latestLevel = 0f
        latestBass = 0f
        latestMid = 0f
        latestHigh = 0f
        latestRawEnergy = 0
        latestBassEnergy = 0
        latestHighEnergy = 0
        latestOnsetDelta = 0f
        pendingBeat = false
    }

    /** 读取当前最新分析帧（不消耗任何状态）。 */
    fun snapshot(): FrameMetrics = metrics

    /** 步进衰减瞬态包络（按渲染周期调用，确保无新音频帧时脉冲利落回落）。 */
    fun decayTransient(dtMs: Long) {
        val factor = 0.40f.pow((dtMs.coerceIn(10L, 120L) / 40f))
        punchEnv *= factor
        if (punchEnv < 0.005f) punchEnv = 0f
        if (pendingBeat) {
            pendingBeat = false
        }
        metrics = metrics.copy(punch = punchEnv, beatDetected = false)
    }

    /** 处理 Visualizer(0) FFT 回调（兼容任意 captureSize，如 512 / 1024）。 */
    fun feedVisualizerFft(fft: ByteArray?, nowMs: Long): FrameMetrics {
        if (fft == null || fft.size < 4) return metrics
        val binCount = fft.size / 2
        if (binCount < 4) return metrics

        val dc = abs(fft[0].toFloat())
        var maxMag = dc
        val origEndBin = min(binCount, 512)
        val mags = FloatArray(origEndBin)
        mags[0] = dc
        for (k in 1 until origEndBin) {
            val re = fft[2 * k].toFloat()
            val im = fft[2 * k + 1].toFloat()
            val mag = hypot(re.toDouble(), im.toDouble()).toFloat()
            mags[k] = mag
            if (mag > maxMag) maxMag = mag
        }

        val maxAnalysisBin = min(binCount - 1, 256)
        var nonZeroMags = if (dc > 1.0f) 1 else 0
        var sumFull = 0.0
        var countFull = 0
        var sumBass = 0.0
        var countBass = 0
        var peakBass = 0f
        var sumMid = 0.0
        var countMid = 0
        var peakMid = 0f
        var sumHigh = 0.0
        var countHigh = 0
        var peakHigh = 0f
        var weightedFreq = 0.0
        var totalWeight = 0.0

        // 低频正谱通量（覆盖约 43Hz ~ 520Hz 的前 12 个 bin，捕捉底鼓与军鼓起音）
        var posLowFlux = 0f
        val fluxLimit = min(prevLowFluxBins.size, maxAnalysisBin)
        for (k in 1..maxAnalysisBin) {
            val mag = mags[k]
            if (mag > 1.2f) nonZeroMags++
            sumFull += mag
            countFull++
            when {
                k <= 5 -> {
                    // 聚焦 43~215Hz 低频主干
                    sumBass += mag
                    countBass++
                    if (mag > peakBass) peakBass = mag
                }
                k <= 48 -> {
                    // 250~2060Hz 人声与旋律中频
                    sumMid += mag
                    countMid++
                    if (mag > peakMid) peakMid = mag
                }
                else -> {
                    sumHigh += mag
                    countHigh++
                    if (mag > peakHigh) peakHigh = mag
                }
            }
            if (k <= fluxLimit) {
                val idx = k - 1
                val delta = mag - prevLowFluxBins[idx]
                if (delta > 0f) {
                    val weight = if (k <= 5) 1.6f else 0.7f
                    posLowFlux += delta * weight
                }
                prevLowFluxBins[idx] = mag
            }
            if (k <= 192) {
                val w = (mag * mag).toDouble()
                weightedFreq += w * (k / 192.0)
                totalWeight += w
            }
        }

        val signal = maxMag >= 2.0f && nonZeroMags >= 2
        if (signal) {
            lastFftSignalMs = nowMs
        }

        val fullMean = if (countFull > 0) (sumFull / countFull).toFloat() else 0f
        val bassMean = if (countBass > 0) (sumBass / countBass).toFloat() else 0f
        val midMean = if (countMid > 0) (sumMid / countMid).toFloat() else 0f
        val highMean = if (countHigh > 0) (sumHigh / countHigh).toFloat() else 0f

        // 峰值为主、均值为辅，避免 256 个高频空 bin 稀释低频底鼓冲击
        val bassVal = peakBass * 0.72f + bassMean * 0.28f
        val midVal = peakMid * 0.48f + midMean * 0.52f
        val highVal = peakHigh * 0.45f + highMean * 0.55f
        val compositeVal = bassVal * 0.58f + midVal * 0.30f + highVal * 0.12f

        val fullNorm = clampInt((fullMean * 3.8f).roundToInt(), 0, 100)
        val bassNorm = clampInt((bassMean * 2.2f).roundToInt(), 0, 100)
        val highNorm = clampInt((highMean * 5.2f).roundToInt(), 0, 100)
        val currentEnergy = if (signal) max(fullNorm, bassNorm / 2) else 0

        latestOnsetDelta = max(0f, currentEnergy - emaRawEnergy)
        emaRawEnergy = emaRawEnergy * 0.72f + currentEnergy * 0.28f
        latestRawEnergy = currentEnergy
        latestBassEnergy = if (signal) bassNorm else 0
        latestHighEnergy = if (signal) highNorm else 0
        if (totalWeight > 1e-3 && signal) {
            lastCentroid = clampFloat((weightedFreq / totalWeight).toFloat(), 0f, 1f)
        }

        if (signal) {
            val limit = min(256, mags.size)
            for (i in 0 until limit) {
                val cur = mags[i]
                val diff = abs(cur - origFftPrev)
                if (diff > 1f) {
                    val steps = max(1, (abs(diff - 1f) / 25f).toInt())
                    origLevel = if (cur > origFftPrev) {
                        clampInt(origLevel + steps, 0, 10)
                    } else {
                        clampInt(origLevel - steps, 0, 10)
                    }
                    origFftPrev = cur
                    break
                }
            }
        }

        // 滑动峰值 + 滚动谷底基线自适应归一化（彻底消除高响度歌曲亮度顶死在 90%~100%）
        val dtSec = if (lastFftPeakMs > 0L) ((nowMs - lastFftPeakMs) / 1000f).coerceIn(0.01f, 0.5f) else 0.04f
        lastFftPeakMs = nowMs
        val peakDecay = 0.55f.pow(dtSec)
        fullPeakFft = max(MIN_FFT_PEAK, max(compositeVal, fullPeakFft * peakDecay))
        bassPeakFft = max(MIN_FFT_PEAK, max(bassVal, bassPeakFft * peakDecay))
        midPeakFft = max(MIN_FFT_PEAK * 0.85f, max(midVal, midPeakFft * peakDecay))
        highPeakFft = max(MIN_FFT_PEAK * 0.70f, max(highVal, highPeakFft * peakDecay))

        val normLevel: Float
        val normBass: Float
        val normMid: Float
        val normHigh: Float
        val relBass: Float
        if (signal) {
            fftFrameCount++
            val relFull = clampFloat(compositeVal / fullPeakFft, 0f, 1f)
            relBass = clampFloat(bassVal / bassPeakFft, 0f, 1f)
            val relMid = clampFloat(midVal / midPeakFft, 0f, 1f)
            val relHigh = clampFloat(highVal / highPeakFft, 0f, 1f)

            // 滚动谷底追踪：快降慢升且封顶 0.58，把高响度压缩段（拍隙 0.45 vs 鼓点 1.0）自然拉成 0.05..1.0
            rollingFullFloor = updateRollingFloor(rollingFullFloor, relFull, dtSec)
            rollingBassFloor = updateRollingFloor(rollingBassFloor, relBass, dtSec)

            normLevel = stretchFromFloor(relFull, rollingFullFloor)
            normBass = stretchFromFloor(relBass, rollingBassFloor)
            normMid = stretchFromFloor(relMid, rollingFullFloor * 0.75f)
            normHigh = stretchFromFloor(relHigh, rollingFullFloor * 0.65f)
        } else {
            relBass = 0f
            rollingFullFloor *= 0.85f
            rollingBassFloor *= 0.85f
            normLevel = 0f
            normBass = 0f
            normMid = 0f
            normHigh = 0f
        }

        // FFT 瞬态鼓点检测始终与时域检测并联运行（不再因 waveform 回调存在而被禁用），共享冷却防重触
        var beatFromFft = false
        if (signal) {
            spectralFluxEma = spectralFluxEma * 0.80f + posLowFlux * 0.20f
            if (fftFrameCount >= 2 && (nowMs - lastKickMs) >= MIN_KICK_INTERVAL_MS && bassVal >= 14f) {
                val fluxRatio = posLowFlux / max(10f, spectralFluxEma * 1.24f)
                val relJump = relBass >= 0.54f && (relBass >= prevRelBass * 1.32f || (relBass - prevRelBass) >= 0.20f)
                val fluxHit = normBass >= 0.42f && fluxRatio >= 1.32f
                if (relJump || fluxHit) {
                    val strength = clampFloat(
                        max(relBass * 0.72f + (relBass - prevRelBass) * 0.65f, normBass * 0.65f + (fluxRatio - 1.1f) * 0.45f),
                        0.45f,
                        1f
                    )
                    triggerKick(strength, nowMs)
                    beatFromFft = true
                }
            }
        }
        if (beatFromFft) pendingBeat = true
        prevRelBass = relBass

        latestLevel = normLevel
        latestBass = normBass
        latestMid = normMid
        latestHigh = normHigh
        updateMusicality(normLevel, beatFromFft || pendingBeat)
        publishMetrics(signal, beatFromFft || pendingBeat, nowMs)
        return metrics
    }

    /**
     * 处理 Visualizer(0) 时域 Waveform 回调（无符号 8-bit，中心值 128）。
     * 注意：Visualizer(0) 每次回调为 21ms 间断快照，送入二阶低通前需清零滤波器延迟状态避免边界阶跃伪影。
     */
    fun feedVisualizerWaveform(waveform: ByteArray?, sampleRateHz: Int, nowMs: Long): FrameMetrics {
        if (waveform == null || waveform.size < 32) return metrics
        val sr = sampleRateHz.coerceIn(8_000, 48_000)
        val floats = FloatArray(waveform.size)
        var sumSq = 0.0
        var peakAbs = 0f
        for (i in waveform.indices) {
            val v = ((waveform[i].toInt() and 0xFF) - 128) / 128f
            floats[i] = v
            val a = abs(v)
            if (a > peakAbs) peakAbs = a
            sumSq += (v * v).toDouble()
        }
        val rms = sqrt(sumSq / waveform.size).toFloat()
        val hasWaveSignal = rms >= 0.008f && peakAbs >= 0.02f
        if (hasWaveSignal) {
            lastWaveSignalMs = nowMs
        }
        val beat = analyzeTimeDomainKick(
            samples = floats,
            count = floats.size,
            sampleRateHz = sr,
            rms = rms,
            peakAbs = peakAbs,
            hasSignal = hasWaveSignal,
            discontinuousSnapshot = true,
            nowMs = nowMs
        )
        // 如果纯 Waveform 在工作但 FFT 还没来，更新基础能量兜底
        if (hasWaveSignal && nowMs - lastFftSignalMs > 300L) {
            val dtSec = if (lastPcmPeakMs > 0L) ((nowMs - lastPcmPeakMs) / 1000f).coerceIn(0.01f, 0.5f) else 0.04f
            lastPcmPeakMs = nowMs
            val decay = 0.55f.pow(dtSec)
            fullPeakPcm = max(MIN_PCM_PEAK, max(rms, fullPeakPcm * decay))
            val rel = clampFloat(rms / fullPeakPcm, 0f, 1f)
            rollingPcmFloor = updateRollingFloor(rollingPcmFloor, rel, dtSec)
            latestLevel = stretchFromFloor(rel, rollingPcmFloor)
            latestRawEnergy = clampInt((latestLevel * 100f).roundToInt(), 0, 100)
        }
        if (beat) pendingBeat = true
        updateMusicality(latestLevel, beat || pendingBeat)
        publishMetrics(hasWaveSignal || (nowMs - lastFftSignalMs <= 250L), beat || pendingBeat, nowMs)
        return metrics
    }

    /**
     * 处理 16-bit PCM 音频流（用于「车内麦克风」音源，支持二阶 110Hz 抗胎噪/风噪高通滤波与稳态路噪自适应抑制）。
     */
    fun feedPcmSamples(
        samples: ShortArray?,
        count: Int,
        sampleRateHz: Int,
        applyMicDenoise: Boolean,
        nowMs: Long
    ): FrameMetrics {
        if (samples == null || count < 32) return metrics
        val n = min(count, samples.size)
        val sr = sampleRateHz.coerceIn(8_000, 48_000)
        val floats = FloatArray(n)

        if (applyMicDenoise) {
            ensureHighPassCoefficients(sr)
        }

        var sumSq = 0.0
        var peakAbs = 0f
        var highDiffSq = 0.0
        var prevFiltered = 0f
        for (i in 0 until n) {
            val raw = samples[i] / 32768f
            val filtered = if (applyMicDenoise) {
                val y = hpB0 * raw + hpZ1
                hpZ1 = hpB1 * raw - hpA1 * y + hpZ2
                hpZ2 = hpB2 * raw - hpA2 * y
                y
            } else {
                raw
            }
            floats[i] = filtered
            val a = abs(filtered)
            if (a > peakAbs) peakAbs = a
            sumSq += (filtered * filtered).toDouble()
            if (i > 0) {
                val d = filtered - prevFiltered
                highDiffSq += (d * d).toDouble()
            }
            prevFiltered = filtered
        }

        val rms = sqrt(sumSq / n).toFloat()
        val highRms = sqrt(highDiffSq / max(1, n - 1)).toFloat()

        // 麦克风支路自适应路噪抑制
        val effectiveRms: Float
        val hasSignal: Boolean
        if (applyMicDenoise) {
            micRmsEma = micRmsEma * 0.85f + rms * 0.15f
            micRmsDev = micRmsDev * 0.85f + abs(rms - micRmsEma) * 0.15f
            val isSteadyNoise = micRmsEma > 1e-4f && (micRmsDev / micRmsEma) < 0.14f
            micRmsNoiseFloor = when {
                rms < micRmsNoiseFloor -> micRmsNoiseFloor * 0.90f + rms * 0.10f
                isSteadyNoise -> micRmsNoiseFloor * 0.90f + rms * 0.10f
                else -> micRmsNoiseFloor * 0.996f + min(rms, micRmsNoiseFloor * 1.6f) * 0.004f
            }
            micRmsNoiseFloor = clampFloat(micRmsNoiseFloor, 0.004f, 0.18f)
            effectiveRms = max(0f, rms - micRmsNoiseFloor * 1.18f)
            hasSignal = effectiveRms >= 0.008f && peakAbs >= micRmsNoiseFloor * 1.45f
        } else {
            effectiveRms = rms
            hasSignal = rms >= 0.005f && peakAbs >= 0.015f
        }

        if (hasSignal) {
            lastWaveSignalMs = nowMs
            lastFftSignalMs = nowMs
        }

        val beat = analyzeTimeDomainKick(
            samples = floats,
            count = n,
            sampleRateHz = sr,
            rms = effectiveRms,
            peakAbs = peakAbs,
            hasSignal = hasSignal,
            discontinuousSnapshot = false,
            nowMs = nowMs
        )

        val dtSec = if (lastPcmPeakMs > 0L) ((nowMs - lastPcmPeakMs) / 1000f).coerceIn(0.01f, 0.5f) else 0.032f
        lastPcmPeakMs = nowMs
        val decay = 0.55f.pow(dtSec)
        fullPeakPcm = max(MIN_PCM_PEAK, max(effectiveRms, fullPeakPcm * decay))
        bassPeakPcm = max(MIN_PCM_PEAK, max(kickFastEnv, bassPeakPcm * decay))
        highPeakPcm = max(MIN_PCM_PEAK, max(highRms, highPeakPcm * decay))

        if (hasSignal) {
            val relFull = clampFloat(effectiveRms / fullPeakPcm, 0f, 1f)
            val relBass = clampFloat(kickFastEnv / bassPeakPcm, 0f, 1f)
            val relHigh = clampFloat(highRms / highPeakPcm, 0f, 1f)
            rollingPcmFloor = updateRollingFloor(rollingPcmFloor, relFull, dtSec)

            latestLevel = stretchFromFloor(relFull, rollingPcmFloor)
            latestBass = stretchFromFloor(relBass, rollingPcmFloor * 0.85f)
            latestHigh = stretchFromFloor(relHigh, rollingPcmFloor * 0.70f)
            latestMid = clampFloat(latestLevel * 0.85f + (1f - abs(latestBass - latestHigh)) * 0.15f, 0f, 1f)
            latestRawEnergy = clampInt((latestLevel * 100f).roundToInt(), 0, 100)
            latestBassEnergy = clampInt((latestBass * 100f).roundToInt(), 0, 100)
            latestHighEnergy = clampInt((latestHigh * 100f).roundToInt(), 0, 100)
            latestOnsetDelta = max(0f, latestRawEnergy - emaRawEnergy)
            emaRawEnergy = emaRawEnergy * 0.72f + latestRawEnergy * 0.28f
            val denom = max(1e-4f, effectiveRms + highRms)
            lastCentroid = clampFloat(highRms / denom, 0f, 1f)
            origLevel = clampInt((latestLevel * 10f).roundToInt(), 0, 10)
        } else {
            rollingPcmFloor *= 0.85f
            latestLevel = 0f
            latestBass = 0f
            latestMid = 0f
            latestHigh = 0f
            latestRawEnergy = 0
            latestBassEnergy = 0
            latestHighEnergy = 0
            latestOnsetDelta = 0f
        }

        if (beat) pendingBeat = true
        updateMusicality(latestLevel, beat)
        publishMetrics(hasSignal, beat, nowMs)
        return metrics
    }

    private fun analyzeTimeDomainKick(
        samples: FloatArray,
        count: Int,
        sampleRateHz: Int,
        rms: Float,
        peakAbs: Float,
        hasSignal: Boolean,
        discontinuousSnapshot: Boolean,
        nowMs: Long
    ): Boolean {
        ensureLowPassCoefficients(sampleRateHz)
        if (discontinuousSnapshot) {
            // Visualizer(0) 快照之间存在采样间隔，清零 IIR 延迟寄存器防止边界跳变误触发
            z1 = 0f
            z2 = 0f
        }
        var lowSumSq = 0.0
        var lowPeak = 0f
        for (i in 0 until count) {
            val x = samples[i]
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            val ay = abs(y)
            if (ay > lowPeak) lowPeak = ay
            lowSumSq += (y * y).toDouble()
        }
        val lowRms = sqrt(lowSumSq / max(1, count)).toFloat()

        kickFastEnv = if (lowRms > kickFastEnv) {
            kickFastEnv * 0.35f + lowRms * 0.65f
        } else {
            kickFastEnv * 0.78f + lowRms * 0.22f
        }
        kickSlowEnv = if (hasSignal) {
            kickSlowEnv * 0.94f + lowRms * 0.06f
        } else {
            kickSlowEnv * 0.90f + 0.008f * 0.10f
        }
        kickSlowEnv = max(kickSlowEnv, 0.006f)

        if (!hasSignal) {
            kickArmed = true
            return false
        }

        val ratio = kickFastEnv / kickSlowEnv
        if (!kickArmed && ratio <= 1.15f) {
            kickArmed = true
        }
        val crest = if (lowRms > 1e-4f) lowPeak / lowRms else 1f
        val globalCrest = if (rms > 1e-4f) peakAbs / rms else 1f
        val dtSinceLastKick = nowMs - lastKickMs

        val expectedIntervalMs = if (estimatedBpm in 65..185) 60_000L / estimatedBpm else 0L
        val onExpectedBeat = expectedIntervalMs > 0L &&
            abs(dtSinceLastKick - expectedIntervalMs) <= (expectedIntervalMs * 0.16f).toLong()
        val ratioThreshold = if (onExpectedBeat) 1.38f else 1.55f

        val isKick = kickArmed &&
            dtSinceLastKick >= MIN_KICK_INTERVAL_MS &&
            lowRms >= 0.025f &&
            ratio >= ratioThreshold &&
            (crest >= 1.30f || globalCrest >= 1.65f)

        if (isKick) {
            kickArmed = false
            val rawStrength = (ratio - 1.15f) * 0.55f + min(1f, lowRms * 3.8f) * 0.45f
            triggerKick(clampFloat(rawStrength, 0.42f, 1f), nowMs)
            return true
        }
        return false
    }

    private fun triggerKick(strength: Float, nowMs: Long) {
        if (lastKickMs > 0L) {
            val interval = nowMs - lastKickMs
            if (interval in 280L..1000L) {
                kickIntervalsMs[kickIntervalWriteIdx] = interval
                kickIntervalWriteIdx = (kickIntervalWriteIdx + 1) % kickIntervalsMs.size
                if (kickIntervalCount < kickIntervalsMs.size) kickIntervalCount++
                if (kickIntervalCount >= 3) {
                    val sorted = kickIntervalsMs.copyOf(kickIntervalCount).also { it.sort() }
                    val median = sorted[sorted.size / 2]
                    if (median > 0L) {
                        val bpm = (60_000L / median).toInt().coerceIn(60, 195)
                        estimatedBpm = if (estimatedBpm == 0) bpm else ((estimatedBpm * 3 + bpm) / 4)
                    }
                }
            }
        }
        lastKickMs = nowMs
        punchEnv = max(punchEnv, clampFloat(strength, 0.42f, 1f))
    }

    private fun ensureHighPassCoefficients(sampleRateHz: Int) {
        if (hpfSampleRate == sampleRateHz) return
        hpfSampleRate = sampleRateHz
        val omega = 2.0 * PI * MIC_HPF_HZ / sampleRateHz.toDouble()
        val sinW = sin(omega)
        val cosW = cos(omega)
        val alpha = sinW / (2.0 * 0.70710678)
        val invA0 = 1.0 / (1.0 + alpha)
        hpB0 = (((1.0 + cosW) * 0.5) * invA0).toFloat()
        hpB1 = (-(1.0 + cosW) * invA0).toFloat()
        hpB2 = hpB0
        hpA1 = ((-2.0 * cosW) * invA0).toFloat()
        hpA2 = ((1.0 - alpha) * invA0).toFloat()
        hpZ1 = 0f
        hpZ2 = 0f
    }

    private fun ensureLowPassCoefficients(sampleRateHz: Int) {
        if (lpfSampleRate == sampleRateHz) return
        lpfSampleRate = sampleRateHz
        val omega = 2.0 * PI * KICK_LPF_HZ / sampleRateHz.toDouble()
        val sinW = sin(omega)
        val cosW = cos(omega)
        val alpha = sinW / (2.0 * 0.70710678)
        val invA0 = 1.0 / (1.0 + alpha)
        b0 = (((1.0 - cosW) * 0.5) * invA0).toFloat()
        b1 = ((1.0 - cosW) * invA0).toFloat()
        b2 = b0
        a1 = ((-2.0 * cosW) * invA0).toFloat()
        a2 = ((1.0 - alpha) * invA0).toFloat()
        z1 = 0f
        z2 = 0f
    }

    /** 滚动谷底基线：快降慢升且封顶 0.58，避免把拍隙托高，同时保证稳态纯音不会归零。 */
    private fun updateRollingFloor(currentFloor: Float, rel: Float, dtSec: Float): Float {
        val dtNorm = (dtSec / 0.04f).coerceIn(0.3f, 4f)
        val next = if (rel < currentFloor) {
            val downAlpha = (0.30f * dtNorm).coerceIn(0.10f, 0.85f)
            currentFloor + (rel - currentFloor) * downAlpha
        } else {
            val target = min(rel * 0.90f, MAX_ROLLING_FLOOR)
            val upAlpha = (0.04f * dtNorm).coerceIn(0.01f, 0.25f)
            currentFloor + (target - currentFloor) * upAlpha
        }
        return clampFloat(next, 0f, MAX_ROLLING_FLOOR)
    }

    private fun stretchFromFloor(rel: Float, floor: Float): Float {
        val f = clampFloat(floor, 0f, MAX_ROLLING_FLOOR)
        val span = max(0.35f, 1f - f)
        return clampFloat((rel - f) / span, 0f, 1f)
    }

    /**
     * 自适应音乐场景对比度：
     * - 强鼓点/电音：提高 gamma 至 ~2.65，底鼓间隙压低、重拍爆发；
     * - 抒情/人声/钢琴：平滑回落 gamma 至 ~1.60，防止整体偏暗发木。
     */
    private fun updateMusicality(level: Float, beatHit: Boolean) {
        val targetAct = if (beatHit) 1f else 0f
        rhythmicActivity = if (beatHit) {
            rhythmicActivity * 0.76f + targetAct * 0.24f
        } else {
            rhythmicActivity * 0.985f
        }
        levelAvgShort = levelAvgShort * 0.95f + level * 0.05f
        levelDevShort = levelDevShort * 0.94f + abs(level - levelAvgShort) * 0.06f

        val loudnessCompressedBoost = if (rhythmicActivity > 0.25f && levelAvgShort > 0.65f && levelDevShort < 0.16f) {
            0.35f
        } else {
            0f
        }
        val targetGamma = clampFloat(
            1.58f + rhythmicActivity * 1.05f + loudnessCompressedBoost,
            1.55f,
            2.75f
        )
        smoothedGamma = smoothedGamma * 0.90f + targetGamma * 0.10f
    }

    private fun publishMetrics(hasSignal: Boolean, beat: Boolean, nowMs: Long) {
        val latestSignalTs = max(lastFftSignalMs, lastWaveSignalMs)
        metrics = FrameMetrics(
            hasSignal = hasSignal,
            level = latestLevel,
            bass = latestBass,
            mid = latestMid,
            high = latestHigh,
            punch = punchEnv,
            beatDetected = beat,
            centroid = lastCentroid,
            recommendedGamma = smoothedGamma,
            estimatedBpm = estimatedBpm,
            rawEnergy = latestRawEnergy,
            bassEnergy = latestBassEnergy,
            highEnergy = latestHighEnergy,
            onsetDelta = latestOnsetDelta,
            origLevel = origLevel,
            lastSignalAtMs = if (hasSignal) nowMs else latestSignalTs
        )
    }

    companion object {
        const val DEFAULT_GAMMA = 2.15f
        private const val KICK_LPF_HZ = 115.0
        private const val MIC_HPF_HZ = 110.0
        private const val MIN_KICK_INTERVAL_MS = 200L
        private const val MIN_FFT_PEAK = 24f
        private const val MIN_PCM_PEAK = 0.045f
        private const val MAX_ROLLING_FLOOR = 0.58f

        private fun clampInt(v: Int, lo: Int, hi: Int): Int = min(hi, max(lo, v))
        private fun clampFloat(v: Float, lo: Float, hi: Float): Float = min(hi, max(lo, v))
    }
}
