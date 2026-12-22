package dev.deepal.toolbox.ambient

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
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
 * 2. 麦克风支路内置 100Hz 一阶高通滤除车内胎噪/风噪轰鸣，并配合自适应底噪追踪做噪声抑制；
 * 3. 时域二阶低通底鼓检测（45~125Hz）结合快慢包络比、正谱通量、波形峰值因子与 BPM 节奏估算，
 *    输出独立的瞬态击打脉冲 punch（0..1）；
 * 4. 自适应音乐场景对比度：实时衡量当前段落的瞬态鼓点活跃度，电音/重鼓自动收紧曲线增强反差，
 *    抒情/人声段落自动放宽曲线并由中频旋律补位，避免暗黑发木或满响度顶死。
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

    // 自适应对数动态范围（dB）
    private var noiseFloorDb = -40f
    private var dynamicPeakDb = -6f
    private var bassFloorDb = -42f
    private var bassPeakDb = -4f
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
        noiseFloorDb = -40f
        dynamicPeakDb = -6f
        bassFloorDb = -42f
        bassPeakDb = -4f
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
        val factor = 0.42f.pow((dtMs.coerceIn(10L, 120L) / 40f))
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
        var sumMid = 0.0
        var countMid = 0
        var sumHigh = 0.0
        var countHigh = 0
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
                k <= 4 -> {
                    // 聚焦 43~172Hz 低频主干
                    sumBass += mag
                    countBass++
                }
                k <= 64 -> {
                    sumMid += mag
                    countMid++
                }
                else -> {
                    sumHigh += mag
                    countHigh++
                }
            }
            if (k <= fluxLimit) {
                val idx = k - 1
                val delta = mag - prevLowFluxBins[idx]
                if (delta > 0f) {
                    val weight = if (k <= 4) 1.6f else 0.7f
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

        // 原厂风格步进估计（保留给「1.原厂均衡」兼容路径）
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

        // 对数域自适应底噪/顶噪压缩（1024 点 FFT 满幅度基准 128，避免轻声前奏被过放大）
        val fullDb = toDb(fullMean / 128f)
        val bassDb = toDb(bassMean / 128f)
        val midDb = toDb(midMean / 128f)
        val highDb = toDb(highMean / 96f)

        val normLevel: Float
        val normBass: Float
        val normMid: Float
        val normHigh: Float
        if (signal) {
            fftFrameCount++
            updateAdaptiveRange(fullDb, bassDb)
            normLevel = mapDbToUnit(fullDb, noiseFloorDb, dynamicPeakDb)
            normBass = mapDbToUnit(bassDb, bassFloorDb, bassPeakDb)
            normMid = mapDbToUnit(midDb, noiseFloorDb, dynamicPeakDb)
            normHigh = mapDbToUnit(highDb, noiseFloorDb - 2f, dynamicPeakDb - 2f)
        } else {
            normLevel = 0f
            normBass = 0f
            normMid = 0f
            normHigh = 0f
        }

        // 若近期没有收到时域 Waveform 回调（纯 FFT 模式或部分 ROM 仅回调 FFT），用正谱通量驱动底鼓检测兜底
        val waveFresh = nowMs - lastWaveSignalMs <= 350L
        var beatFromFft = false
        if (signal) {
            spectralFluxEma = spectralFluxEma * 0.80f + posLowFlux * 0.20f
            if (!waveFresh && fftFrameCount >= 2) {
                val fluxRatio = posLowFlux / max(12f, spectralFluxEma * 1.22f)
                val bassHit = normBass >= 0.45f &&
                    bassNorm >= 24 &&
                    fluxRatio >= 1.32f &&
                    (nowMs - lastKickMs) >= MIN_KICK_INTERVAL_MS
                if (bassHit) {
                    val strength = clampFloat((normBass * 0.65f + (fluxRatio - 1.1f) * 0.45f), 0.38f, 1f)
                    triggerKick(strength, nowMs)
                    beatFromFft = true
                }
            }
        }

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
     * 用于在免新权限的默认混音模式下直接驱动二阶低通底鼓瞬态检测。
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
        val beat = analyzeTimeDomainKick(floats, floats.size, sr, rms, peakAbs, hasWaveSignal, nowMs)
        // 如果纯 Waveform 在工作但 FFT 还没来，更新基础能量兜底
        if (hasWaveSignal && nowMs - lastFftSignalMs > 300L) {
            val db = toDb(rms * 2.4f)
            updateAdaptiveRange(db, db)
            latestLevel = mapDbToUnit(db, noiseFloorDb, dynamicPeakDb)
            latestRawEnergy = clampInt((latestLevel * 100f).roundToInt(), 0, 100)
        }
        if (beat) pendingBeat = true
        updateMusicality(latestLevel, beat)
        publishMetrics(hasWaveSignal || (nowMs - lastFftSignalMs <= 250L), beat, nowMs)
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

        // 麦克风支路自适应路噪抑制：
        // 稳态路噪/空调风噪 RMS 波动极小（micRmsDev/micRmsEma 低），快速被底噪基线吸收；
        // 真实音乐瞬态起伏大且高出底噪基线，清晰放行。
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

        val beat = analyzeTimeDomainKick(floats, n, sr, effectiveRms, peakAbs, hasSignal, nowMs)
        val fullDb = toDb(effectiveRms * 3.8f)
        val bassDb = toDb(kickFastEnv * 4.2f)
        val highDb = toDb(highRms * 3.2f)

        if (hasSignal) {
            updateAdaptiveRange(fullDb, bassDb)
            latestLevel = mapDbToUnit(fullDb, noiseFloorDb, dynamicPeakDb)
            latestBass = mapDbToUnit(bassDb, bassFloorDb, bassPeakDb)
            latestHigh = mapDbToUnit(highDb, noiseFloorDb - 2f, dynamicPeakDb)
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
        nowMs: Long
    ): Boolean {
        ensureLowPassCoefficients(sampleRateHz)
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

        // 快包络紧跟瞬态底鼓，慢包络追踪背景低音铺底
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

        // BPM 预测辅助：如果当前刚好落在估计拍点附近，略微放宽判定阈值提升跟拍稳定度
        val expectedIntervalMs = if (estimatedBpm in 65..185) 60_000L / estimatedBpm else 0L
        val onExpectedBeat = expectedIntervalMs > 0L &&
            abs(dtSinceLastKick - expectedIntervalMs) <= (expectedIntervalMs * 0.16f).toLong()
        val ratioThreshold = if (onExpectedBeat) 1.38f else 1.55f

        val isKick = kickArmed &&
            dtSinceLastKick >= MIN_KICK_INTERVAL_MS &&
            lowRms >= 0.025f &&
            ratio >= ratioThreshold &&
            (crest >= 1.32f || globalCrest >= 1.70f)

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
        punchEnv = max(punchEnv, clampFloat(strength, 0.40f, 1f))
    }

    private fun ensureHighPassCoefficients(sampleRateHz: Int) {
        if (hpfSampleRate == sampleRateHz) return
        hpfSampleRate = sampleRateHz
        // 二阶巴特沃斯高通滤波器，截止频率 110Hz（-12dB/oct，强力衰减车内低频胎噪/风噪）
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
        // 二阶巴特沃斯低通滤波器，截止频率 115Hz（专抓底鼓基频与瞬态冲击）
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

    private fun updateAdaptiveRange(fullDb: Float, bassDb: Float) {
        // 底噪快降慢升：静音/小声迅速校准基底，高潮期不被抬飞
        noiseFloorDb = if (fullDb < noiseFloorDb) {
            noiseFloorDb * 0.90f + fullDb * 0.10f
        } else {
            noiseFloorDb * 0.992f + min(fullDb, noiseFloorDb + 10f) * 0.008f
        }
        noiseFloorDb = clampFloat(noiseFloorDb, -52f, -22f)

        // 动态峰值快升、适中速度回落（约 1.5~2s 适应副歌→主歌切换，避免卡死在低亮或把轻声前奏拉爆）
        dynamicPeakDb = if (fullDb > dynamicPeakDb) {
            dynamicPeakDb * 0.72f + fullDb * 0.28f
        } else {
            dynamicPeakDb * 0.985f + max(fullDb, max(-14f, noiseFloorDb + 20f)) * 0.015f
        }
        dynamicPeakDb = max(dynamicPeakDb, max(-14f, noiseFloorDb + 20f))

        bassFloorDb = if (bassDb < bassFloorDb) {
            bassFloorDb * 0.90f + bassDb * 0.10f
        } else {
            bassFloorDb * 0.992f + min(bassDb, bassFloorDb + 10f) * 0.008f
        }
        bassFloorDb = clampFloat(bassFloorDb, -54f, -22f)

        bassPeakDb = if (bassDb > bassPeakDb) {
            bassPeakDb * 0.70f + bassDb * 0.30f
        } else {
            bassPeakDb * 0.985f + max(bassDb, max(-14f, bassFloorDb + 20f)) * 0.015f
        }
        bassPeakDb = max(bassPeakDb, max(-14f, bassFloorDb + 20f))
    }

    /**
     * 自适应音乐场景对比度：
     * - 强鼓点/电音：提高 gamma 至 ~2.65，底鼓间隙压低、重拍爆发；
     * - 抒情/人声/钢琴：平滑回落 gamma 至 ~1.60，防止整体偏暗发木；
     * - 高响度压缩段（平均电平高且波动小）：适当拉高对比度以突出细微重拍。
     */
    private fun updateMusicality(level: Float, beatHit: Boolean) {
        val targetAct = if (beatHit) 1f else 0f
        rhythmicActivity = if (beatHit) {
            rhythmicActivity * 0.78f + targetAct * 0.22f
        } else {
            rhythmicActivity * 0.985f
        }
        levelAvgShort = levelAvgShort * 0.95f + level * 0.05f
        levelDevShort = levelDevShort * 0.94f + abs(level - levelAvgShort) * 0.06f

        // 仅在存在明显鼓点活跃度的高响度压缩段（墙式响度电音/摇滚）追加反差，抒情/人声稳态段保持柔和
        val loudnessCompressedBoost = if (rhythmicActivity > 0.25f && levelAvgShort > 0.68f && levelDevShort < 0.14f) {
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

    private fun toDb(linear: Float): Float {
        val safe = max(linear, 1e-4f)
        return (20.0 * log10(safe.toDouble())).toFloat().coerceIn(-60f, 6f)
    }

    private fun mapDbToUnit(db: Float, floorDb: Float, peakDb: Float): Float {
        val span = max(12f, peakDb - floorDb)
        return clampFloat((db - floorDb) / span, 0f, 1f)
    }

    companion object {
        const val DEFAULT_GAMMA = 2.15f
        private const val KICK_LPF_HZ = 115.0
        private const val MIC_HPF_HZ = 110.0
        private const val MIN_KICK_INTERVAL_MS = 220L

        private fun clampInt(v: Int, lo: Int, hi: Int): Int = min(hi, max(lo, v))
        private fun clampFloat(v: Float, lo: Float, hi: Float): Float = min(hi, max(lo, v))
    }
}
