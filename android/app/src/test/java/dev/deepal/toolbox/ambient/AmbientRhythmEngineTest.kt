package dev.deepal.toolbox.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AmbientRhythmEngineTest {

    private fun buildFft(bassMag: Int, midMag: Int, highMag: Int): ByteArray {
        val fft = ByteArray(512)
        fft[0] = (bassMag / 2).coerceIn(-127, 127).toByte()
        for (k in 1..5) {
            fft[2 * k] = bassMag.coerceIn(-127, 127).toByte()
            fft[2 * k + 1] = 0
        }
        for (k in 6..64) {
            fft[2 * k] = midMag.coerceIn(-127, 127).toByte()
            fft[2 * k + 1] = 0
        }
        for (k in 65..200) {
            fft[2 * k] = highMag.coerceIn(-127, 127).toByte()
            fft[2 * k + 1] = 0
        }
        return fft
    }

    @Test
    fun volumeFlashRespondsFastAndIsNotSlowedDownBySmoothFlow() {
        val engine = AmbientRhythmEngine()
        var now = 10_000L
        engine.reset(
            baseColorValue = 9,
            initialBright = 20,
            style = AmbientRhythmEngine.Style.STOCK_BALANCED,
            brightness = AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH,
            colorTransition = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW,
            nowMs = now
        )
        // 先喂静音压低起始点
        now += 2000L
        val lowFft = buildFft(bassMag = 3, midMag = 3, highMag = 2)
        engine.feedFft(lowFft, now)
        val quietStep = engine.nextStep(now + 50L)

        // 突然强音量到来：即使开着 SMOOTH_FLOW 换色，也应在 2 帧(100ms)内快起冲高
        now += 600L // 让 fadeIn 完成
        val loudFft = buildFft(bassMag = 90, midMag = 75, highMag = 65)
        engine.feedFft(loudFft, now)
        val flash1 = engine.nextStep(now + 50L)
        engine.feedFft(loudFft, now + 100L)
        val flash2 = engine.nextStep(now + 100L)
        assertTrue(
            "强音下应快速亮起而非被 SMOOTH_FLOW 拖慢：quiet=${quietStep.bright}, flash2=${flash2.bright}",
            flash2.bright >= 75 && flash2.bright > quietStep.bright + 35
        )
        assertTrue(flash1.bright > quietStep.bright + 20)

        // 音量骤降或短暂停顿（未到 1.8s 兜底），亮度应迅速回落形成清晰闪烁反差
        var settled = flash2
        for (i in 1..4) {
            settled = engine.nextStep(now + 100L + i * 120L)
        }
        assertTrue("拍间隙应迅速收暗：settled=${settled.bright}", settled.bright <= 35)
    }

    @Test
    fun beatStrobePulsesBrightlyOnBeatsAndDropsBackQuickly() {
        val engine = AmbientRhythmEngine()
        var now = 10_000L
        engine.reset(
            baseColorValue = 9,
            initialBright = 100,
            style = AmbientRhythmEngine.Style.BASS_PUNCH,
            brightness = AmbientRhythmEngine.BrightnessMode.BEAT_STROBE,
            colorTransition = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW,
            nowMs = now
        )
        now += 600L // 越过淡入
        val idleFft = buildFft(bassMag = 4, midMag = 4, highMag = 4)
        repeat(6) {
            now += 50L
            engine.feedFft(idleFft, now)
            engine.nextStep(now)
        }
        val baseIdle = engine.nextStep(now)
        assertTrue("平常应压在极暗底：${baseIdle.bright}", baseIdle.bright <= 15)

        val punchFft = buildFft(bassMag = 110, midMag = 30, highMag = 20)
        now += 150L
        engine.feedFft(punchFft, now)
        val strobeHit = engine.nextStep(now)
        assertTrue("遇重音应猛闪冲顶：${strobeHit.bright}", strobeHit.bright >= 85)

        // 随后无重音几帧快速回暗
        var after = strobeHit
        repeat(5) {
            now += 50L
            engine.feedFft(idleFft, now)
            after = engine.nextStep(now)
        }
        assertTrue("爆闪后应快速收暗回底：${after.bright}", after.bright <= 15)
    }

    @Test
    fun slowBreathAndSteadyModesNeverFlashWithMusicSpikes() {
        val loudFft = buildFft(bassMag = 115, midMag = 90, highMag = 80)

        // 1) 温和慢呼吸（不闪）严格在 45..85 区间内平缓移动
        val slowEngine = AmbientRhythmEngine()
        var now = 20_000L
        slowEngine.reset(
            baseColorValue = 12,
            initialBright = 60,
            style = AmbientRhythmEngine.Style.MOOD_FLOW,
            brightness = AmbientRhythmEngine.BrightnessMode.SLOW_BREATH,
            colorTransition = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW,
            nowMs = now
        )
        var maxBright = 0
        var minBright = 100
        repeat(20) {
            now += 50L
            slowEngine.feedFft(loudFft, now)
            val out = slowEngine.nextStep(now)
            if (out.bright > maxBright) maxBright = out.bright
            if (out.bright < minBright) minBright = out.bright
        }
        assertTrue("慢呼吸不应爆闪到90+：max=$maxBright", maxBright <= 86)
        assertTrue("慢呼吸不应骤暗到40以下：min=$minBright", minBright >= 44)

        // 2) 恒定亮度（不闪）全程锁定 72
        val steadyEngine = AmbientRhythmEngine()
        now = 20_000L
        steadyEngine.reset(
            baseColorValue = 12,
            initialBright = 72,
            style = AmbientRhythmEngine.Style.BASS_PUNCH,
            brightness = AmbientRhythmEngine.BrightnessMode.STEADY,
            colorTransition = AmbientRhythmEngine.ColorTransitionMode.VALLEY_SWAP,
            nowMs = now
        )
        repeat(20) {
            now += 150L
            steadyEngine.feedFft(loudFft, now)
            val out = steadyEngine.nextStep(now)
            assertEquals("恒定亮度应锁定 72", 72, out.bright)
        }
    }

    @Test
    fun analogousColorConstraintHoldsAcrossAllStylesAndTransitions() {
        val loudFft = buildFft(bassMag = 100, midMag = 70, highMag = 70)
        for (style in AmbientRhythmEngine.Style.entries) {
            for (transition in AmbientRhythmEngine.ColorTransitionMode.entries) {
                val engine = AmbientRhythmEngine()
                var now = 5_000L
                val baseColor = 14
                val baseHue = L06AmbientPalette.hueOf(baseColor)
                engine.reset(
                    baseColorValue = baseColor,
                    initialBright = 80,
                    style = style,
                    brightness = AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH,
                    colorTransition = transition,
                    nowMs = now
                )
                var prevColor = baseColor
                repeat(80) { step ->
                    now += 150L
                    if (step % 3 == 0) engine.feedFft(loudFft, now)
                    val out = engine.nextStep(now)
                    if (out.colorToSend > 0) {
                        val hueJump = L06AmbientPalette.shortestHueDistance(
                            L06AmbientPalette.hueOf(prevColor),
                            L06AmbientPalette.hueOf(out.currentColor)
                        )
                        val maxAllowedHueJump = if (transition == AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW) 24f else 36f
                        assertTrue(
                            "$style / $transition 出现跨色相突跳 hueJump=$hueJump (${prevColor}->${out.currentColor})",
                            hueJump <= maxAllowedHueJump
                        )
                        if (transition == AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW) {
                            val satJump = abs(
                                L06AmbientPalette.saturationOf(prevColor) -
                                    L06AmbientPalette.saturationOf(out.currentColor)
                            )
                            assertTrue(
                                "$style 顺滑变色不应出现饱和度锯齿跳变 satJump=$satJump",
                                satJump <= 0.35f
                            )
                        }
                    }
                    prevColor = out.currentColor
                    if (style == AmbientRhythmEngine.Style.ANALOGOUS_SWAY) {
                        val hueOffset = L06AmbientPalette.shortestHueDistance(baseHue, L06AmbientPalette.hueOf(out.currentColor))
                        assertTrue("同系邻色偏离过大 hueOffset=$hueOffset", hueOffset <= AmbientRhythmEngine.ANALOGOUS_HUE_BAND_DEG + 12f)
                    }
                    if (style == AmbientRhythmEngine.Style.BASE_COLOR_BEAT) {
                        assertEquals("原色纯拍不得变色", baseColor, out.currentColor)
                    }
                }
            }
        }
    }

    @Test
    fun noAudioEntersFallbackAfterDebounceAndFadeOutRestoresBaseline() {
        val engine = AmbientRhythmEngine()
        var now = 1_000L
        engine.reset(
            baseColorValue = 9,
            initialBright = 95,
            style = AmbientRhythmEngine.Style.STOCK_BALANCED,
            brightness = AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH,
            colorTransition = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW,
            fallback = true,
            nowMs = now
        )
        val initial = engine.nextStep(now)
        assertEquals("柔和兜底", initial.modeTag)

        // 有有效信号时切到真声跟拍
        now += 500L
        engine.feedFft(buildFft(bassMag = 50, midMag = 40, highMag = 30), now)
        val active = engine.nextStep(now + 20L)
        assertEquals("真声跟拍", active.modeTag)

        // 超过 1800ms 无信号切回柔和兜底
        now += 2_000L
        val fallbackAgain = engine.nextStep(now)
        assertEquals("柔和兜底", fallbackAgain.modeTag)

        // 10 步淡出最终归位到基线亮度和基线色号
        var fadeOut = fallbackAgain
        for (i in 0 until 10) {
            fadeOut = engine.computeFadeOutStep(i, 10, targetBaseBright = 95, targetBaseColor = 9)
        }
        assertEquals("淡出归位", fadeOut.modeTag)
        assertEquals(9, fadeOut.currentColor)
        assertEquals(95, fadeOut.bright)
    }

    @Test
    fun albumCoverStyleLocksPrimaryWithoutAccentFlashOrQuickPushAndFallsBackOnAchromatic() {
        val engine = AmbientRhythmEngine()
        var now = 30_000L
        engine.reset(
            baseColorValue = 9,
            initialBright = 80,
            style = AmbientRhythmEngine.Style.ALBUM_COVER,
            brightness = AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH,
            colorTransition = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW,
            nowMs = now
        )

        // 切入青绿封面（主色 104，辅助色故意给暖橙 48）：应一步直达主色 104，不触发 quickPushColor（绝不发 NODE_CLOSE）
        val greenPalette = AmbientAlbumColorExtractor.AlbumColorPalette(
            primaryCarColor = 104,
            accentCarColor = 48,
            primaryHueDeg = 122,
            accentHueDeg = 30,
            isAchromatic = false
        )
        engine.updateAlbumPalette(greenPalette, now)
        now += 40L
        engine.feedFft(buildFft(bassMag = 65, midMag = 45, highMag = 30), now)
        val switched = engine.nextStep(now)
        assertTrue("专辑封面模式应标记封面色生效", switched.albumColorApplied)
        assertEquals("应直接落位青绿主色 104", 104, switched.currentColor)
        assertTrue("运行态换色绝不能再触发 quickPushColor（防 NODE_CLOSE 锁死亮度）", !switched.quickPushColor)

        // 连续强拍冲击 40 帧：应全程稳锁主色 104，绝不乱闪到辅助色 48（橙色）
        val heavyBeat = buildFft(bassMag = 120, midMag = 80, highMag = 60)
        repeat(40) {
            now += 40L
            engine.feedFft(heavyBeat, now)
            val out = engine.nextStep(now)
            assertEquals("强拍期间必须稳锁封面主色 104，不得跳辅助杂色", 104, out.currentColor)
            assertTrue("运行态任何帧不得触发 quickPushColor", !out.quickPushColor)
        }

        // 切歌到红色封面（色号 52）：直接落位 52 且不发 NODE_CLOSE
        val redPalette = AmbientAlbumColorExtractor.AlbumColorPalette(
            primaryCarColor = 52,
            accentCarColor = 48,
            primaryHueDeg = 2,
            accentHueDeg = 30,
            isAchromatic = false
        )
        engine.updateAlbumPalette(redPalette, now)
        now += 40L
        val afterSwitch = engine.nextStep(now)
        assertEquals("切歌后应直接切至红色主色 52", 52, afterSwitch.currentColor)
        assertTrue(!afterSwitch.quickPushColor)

        // 切入黑白封面时应优雅回退原车基线色 9
        val monoPalette = AmbientAlbumColorExtractor.AlbumColorPalette(0, 0, 0, 0, isAchromatic = true)
        engine.updateAlbumPalette(monoPalette, now + 40L)
        now += 80L
        val afterMono = engine.nextStep(now)
        assertTrue("黑白封面不应再标记封面取色生效", !afterMono.albumColorApplied)
    }

    @Test
    fun loudWallOfSoundMusicMaintainsWideBrightnessSwingWithoutPinningAtCeiling() {
        val engine = AmbientRhythmEngine()
        var now = 50_000L
        engine.reset(
            baseColorValue = 14,
            initialBright = 80,
            style = AmbientRhythmEngine.Style.ALBUM_COVER,
            brightness = AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH,
            colorTransition = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW,
            nowMs = now
        )
        engine.updateAlbumPalette(
            AmbientAlbumColorExtractor.AlbumColorPalette(
                primaryCarColor = 104,
                accentCarColor = 48,
                primaryHueDeg = 122,
                accentHueDeg = 30,
                isAchromatic = false
            ),
            now
        )
        now += 600L // 越过淡入

        // 模拟高响度压缩音乐（即使拍隙 bass=42, mid=34, high=24 仍远高于静音，鼓点 bass=115, mid=65, high=45）
        val troughFft = buildFft(bassMag = 42, midMag = 34, highMag = 24)
        val kickFft = buildFft(bassMag = 115, midMag = 65, highMag = 45)
        var minBright = 100
        var maxBright = 0
        // 先跑 1 秒预热滚动峰谷基线，再统计后续 3 秒亮度波动区间
        for (frame in 0 until 100) {
            now += 40L
            val isKick = (frame % 12) in 0..1 // 125 BPM 鼓点
            engine.feedFft(if (isKick) kickFft else troughFft, now)
            val out = engine.nextStep(now)
            assertEquals("专辑封面模式高响度播歌全程锁主色 104", 104, out.currentColor)
            if (frame >= 25) {
                if (out.bright < minBright) minBright = out.bright
                if (out.bright > maxBright) maxBright = out.bright
            }
        }
        assertTrue(
            "高响度连续音乐绝不能再被顶死在 90..100，应有明显鼓点起伏：min=$minBright max=$maxBright",
            maxBright >= 85 && minBright <= 35 && (maxBright - minBright) >= 50
        )
    }

    @Test
    fun smoothFlowNeverTriggersQuickPushOnNonAlbumStyles() {
        val engine = AmbientRhythmEngine()
        var now = 40_000L
        engine.reset(
            baseColorValue = 9,
            initialBright = 80,
            style = AmbientRhythmEngine.Style.DYNAMIC_SPECTRUM,
            brightness = AmbientRhythmEngine.BrightnessMode.VOLUME_FLASH,
            colorTransition = AmbientRhythmEngine.ColorTransitionMode.SMOOTH_FLOW,
            nowMs = now
        )
        val loud = buildFft(bassMag = 105, midMag = 80, highMag = 75)
        repeat(60) {
            now += 40L
            engine.feedFft(loud, now)
            val out = engine.nextStep(now)
            assertTrue("普通流光模式不应触发 quickPushColor 打断顺滑过渡", !out.quickPushColor)
        }
    }
}
