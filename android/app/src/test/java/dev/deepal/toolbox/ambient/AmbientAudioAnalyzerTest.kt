package dev.deepal.toolbox.ambient

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class AmbientAudioAnalyzerTest {

    @Test
    fun waveformKickDetectorFiresOn120BpmKicksAndEstimatesBpm() {
        val analyzer = AmbientAudioAnalyzer()
        val sr = 16_000
        val chunkLen = 512 // 32ms
        var now = 1_000L
        var hits = 0
        var maxPunch = 0f

        // 模拟 4 秒 120 BPM（每 500ms 一次 65Hz 底鼓冲击，其余为极低背景音）
        for (frame in 0 until 125) {
            val posInBeatMs = (frame * 32) % 500
            val isKickWindow = posInBeatMs < 64
            val wave = ByteArray(chunkLen)
            for (i in 0 until chunkLen) {
                val t = (frame * chunkLen + i).toDouble() / sr
                val amp = if (isKickWindow) 0.85 else 0.04
                val sample = amp * sin(2.0 * PI * 65.0 * t)
                wave[i] = (128 + (sample * 120.0).roundToInt()).coerceIn(0, 255).toByte()
            }
            val m = analyzer.feedVisualizerWaveform(wave, sr, now)
            if (m.beatDetected) hits++
            if (m.punch > maxPunch) maxPunch = m.punch
            analyzer.decayTransient(32L)
            now += 32L
        }

        assertTrue("120 BPM 底鼓序列应多次检出击打：hits=$hits", hits >= 4)
        assertTrue("底鼓应产生明显瞬态脉冲：maxPunch=$maxPunch", maxPunch >= 0.45f)
        val snap = analyzer.snapshot()
        assertTrue("应估算出接近 120 的 BPM：bpm=${snap.estimatedBpm}", snap.estimatedBpm in 95..145)
    }

    @Test
    fun mic100HzHighPassSuppressesSteadyLowRoadRumbleButPassesMusic() {
        val analyzer = AmbientAudioAnalyzer()
        val sr = 16_000
        val n = 512
        var now = 5_000L

        // 先喂 1.5 秒 50Hz 稳态低频胎噪轰鸣，让底噪与高通稳定
        val rumble = ShortArray(n)
        var lastRumbleMetrics = AmbientAudioAnalyzer.FrameMetrics()
        repeat(45) { step ->
            for (i in 0 until n) {
                val t = (step * n + i).toDouble() / sr
                rumble[i] = (sin(2.0 * PI * 50.0 * t) * 4200.0).roundToInt().toShort()
            }
            lastRumbleMetrics = analyzer.feedPcmSamples(rumble, n, sr, applyMicDenoise = true, nowMs = now)
            now += 32L
        }
        assertFalse("稳态 50Hz 胎噪经过降噪后不应误判为强烈有效音源：level=${lastRumbleMetrics.level}", lastRumbleMetrics.level > 0.35f)

        // 随后切入 440Hz + 180Hz 音乐信号，应立刻识别为有效信号
        val music = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            val s = 0.55 * sin(2.0 * PI * 440.0 * t) + 0.35 * sin(2.0 * PI * 180.0 * t)
            music[i] = (s * 24000.0).roundToInt().toShort()
        }
        val musicMetrics = analyzer.feedPcmSamples(music, n, sr, applyMicDenoise = true, nowMs = now + 32L)
        assertTrue("正常音乐信号应穿透高通清晰检出", musicMetrics.hasSignal)
        assertTrue("正常音乐信号电平应明显高于稳态胎噪：${musicMetrics.level}", musicMetrics.level >= 0.45f)
    }

    @Test
    fun autoContrastRaisesGammaForRhythmicEdmAndRelaxesForSteadyBallad() {
        // 1) 抒情稳态中频段（无强底鼓冲击）
        val ballad = AmbientAudioAnalyzer()
        val steadyFft = ByteArray(512).apply {
            for (k in 8..50) this[2 * k] = 36
        }
        var t1 = 1_000L
        repeat(60) {
            ballad.feedVisualizerFft(steadyFft, t1)
            t1 += 40L
        }
        val balladGamma = ballad.snapshot().recommendedGamma

        // 2) 重鼓点电音段（周期性底鼓冲击）
        val edm = AmbientAudioAnalyzer()
        val quietFft = ByteArray(512).apply {
            for (k in 1..6) this[2 * k] = 6
        }
        val kickFft = ByteArray(512).apply {
            for (k in 1..4) this[2 * k] = 105
            for (k in 8..40) this[2 * k] = 45
        }
        var t2 = 1_000L
        repeat(80) { idx ->
            val fft = if (idx % 6 == 0) kickFft else quietFft
            edm.feedVisualizerFft(fft, t2)
            edm.decayTransient(40L)
            t2 += 40L
        }
        val edmGamma = edm.snapshot().recommendedGamma

        assertTrue(
            "电音重鼓自适应 gamma($edmGamma) 应显著高于平稳抒情段($balladGamma)",
            edmGamma > balladGamma + 0.18f
        )
        assertTrue("抒情段 gamma 不应过高导致发暗：$balladGamma", balladGamma <= 1.85f)

        val diagSample = "bright=12..98 span=86 live=245/250 color=104 prop_ret=0 src=mix"
        assertTrue(
            "rhythm_metrics 脱敏诊断不得被误脱敏",
            dev.deepal.toolbox.diagnostics.DiagnosticRedactor.redact(diagSample) == diagSample
        )
    }
}
