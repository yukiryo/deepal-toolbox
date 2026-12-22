package dev.deepal.toolbox.ambient

/**
 * 氛围灯音乐律动策略决策与状态展示（纯 Kotlin，可独立单测）。
 */
object AmbientRhythmPolicy {
    const val NATIVE_QQ_MUSIC = "com.tinnove.qqmusic"

    // 与 Android AudioManager 常量保持一致，避免纯 JVM 单测强依赖运行时对象
    const val AUDIO_MODE_NORMAL = 0
    const val AUDIO_MODE_RINGTONE = 1
    const val AUDIO_MODE_IN_CALL = 2
    const val AUDIO_MODE_IN_COMMUNICATION = 3
    const val AUDIO_MODE_CALL_SCREENING = 4

    const val REOPEN_MAX_ATTEMPTS = 3
    val REOPEN_BACKOFF_MS = longArrayOf(2_500L, 5_000L, 10_000L)

    enum class YieldReason(val label: String) {
        NONE(""),
        CALL("通话或语音占用中，已自动恢复原车灯"),
        QQ_MUSIC("检测到车机 QQ 音乐播放，已自动避让")
    }

    enum class CarLightPowerState { ON, OFF, UNKNOWN }

    enum class CarLightRecoveryAction {
        NONE,
        PAUSE_CAR_LIGHT_OFF,
        REOPEN_CAR_LIGHT_ON,
        REOPEN_SCENE_DROPPED,
        EXHAUSTED
    }

    data class CarLightRecoveryDecision(
        val action: CarLightRecoveryAction,
        val nextAttempts: Int,
        val resetAttempts: Boolean = false
    )

    enum class AmbientBadgeTone { NEUTRAL, ACTIVE, SUCCESS, WARNING, ERROR }

    data class BadgeSpec(val label: String, val tone: AmbientBadgeTone)

    fun isCallOrCommAudioMode(audioMode: Int): Boolean =
        audioMode == AUDIO_MODE_RINGTONE ||
            audioMode == AUDIO_MODE_IN_CALL ||
            audioMode == AUDIO_MODE_IN_COMMUNICATION ||
            audioMode == AUDIO_MODE_CALL_SCREENING

    fun isQqMusicPackage(packageName: String?): Boolean =
        packageName?.trim()?.equals(NATIVE_QQ_MUSIC, ignoreCase = true) == true

    fun decideYield(
        inCall: Boolean,
        qqMusicPlaying: Boolean,
        takeOverQqMusic: Boolean
    ): YieldReason = when {
        inCall -> YieldReason.CALL
        qqMusicPlaying && !takeOverQqMusic -> YieldReason.QQ_MUSIC
        else -> YieldReason.NONE
    }

    /** 车机端氛围灯状态快照：仅用于诊断原车氛围灯开关/原厂律动关开后律动失效，只含数值与布尔状态。 */
    data class CarAmbientSnapshot(
        val sceneMode: Int = -1,
        val alModeReq: Int = -1,
        val normalBright: Int = -1,
        val rhythmCtl: Int = -1,
        val lightModeCtl: Int = -1,
        val colorbarCtl: Int = -1,
        val brightnessCtl: Int = -1,
        val sceneModeAct: Int = -1,
        val atmoLightOn: Int = -1,
        val zone0Bright: Int = -1,
        val zone1Bright: Int = -1,
        val zone2Bright: Int = -1,
        val atmoLampMode: Int = -1,
        val alModeMusic: Int = -1,
        val rhythmMode: Int = -1,
        val atomAlive: Boolean = false,
        val propAlive: Boolean = false,
        val propConnected: Boolean = false
    ) {
        val rhythmSceneActive: Boolean get() = sceneMode == 2 || sceneModeAct == 2

        val carLightPowerState: CarLightPowerState
            get() = classifyCarLightPower(zone0Bright, zone1Bright, zone2Bright)

        fun summary(): String =
            "scene=$sceneMode scene_act=$sceneModeAct light_on=$atmoLightOn " +
                "z_bright=$zone0Bright/$zone1Bright/$zone2Bright lamp_mode=$atmoLampMode " +
                "al_mode=$alModeReq al_music=$alModeMusic normal_bright=$normalBright " +
                "rhythm_ctl=$rhythmCtl rhythm_mode=$rhythmMode light_mode=$lightModeCtl " +
                "colorbar=$colorbarCtl brightness=$brightnessCtl " +
                "atom=$atomAlive prop=$propAlive/$propConnected"
    }

    /** 返回当前快照摘要；与上一次相同则返回 null，避免高频刷屏。 */
    fun carAmbientChange(previous: CarAmbientSnapshot?, current: CarAmbientSnapshot): String? =
        if (previous == current) null else current.summary()

    /**
     * 依据 256 色三区亮度（0x314027fd，原厂采用 亮度+1 编码，关灯写 1、100% 写 101）
     * 识别原车氛围灯电源状态；非车机或读不到时返回 UNKNOWN，避免误拦截模拟器或非三区车型。
     */
    fun classifyCarLightPower(zone0: Int, zone1: Int, zone2: Int): CarLightPowerState = when {
        zone0 >= 2 || zone1 >= 2 || zone2 >= 2 -> CarLightPowerState.ON
        zone0 in 0..1 || zone1 in 0..1 || zone2 in 0..1 -> CarLightPowerState.OFF
        else -> CarLightPowerState.UNKNOWN
    }

    /** 将原厂「亮度+1」编码的三区亮度和系统总亮度解码为 5..100 的真实基线亮度，关灯时回退 100。 */
    fun decodeThreeZoneBaseBrightness(
        zone0: Int,
        zone1: Int,
        zone2: Int,
        globalBrightnessCtl: Int = -1
    ): Int {
        val raw = when {
            zone0 >= 2 -> zone0 - 1
            zone1 >= 2 -> zone1 - 1
            zone2 >= 2 -> zone2 - 1
            globalBrightnessCtl >= 2 -> globalBrightnessCtl - 1
            else -> 100
        }
        return raw.coerceIn(5, 100)
    }

    /**
     * 运行中判定原车灯关开及场景异常退出的恢复动作：
     * - 关灯时静默暂停发帧；
     * - 原车灯重开时立即重读基线并释放占位重握手；
     * - 原车灯亮着但场景意外退回普通灯时，按 2.5s/5s/10s 观察退避最多补救 3 次。
     */
    fun decideCarLightRecovery(
        carHardwareReady: Boolean,
        inYield: Boolean,
        waitingForCarLightOn: Boolean,
        snapshot: CarAmbientSnapshot,
        nowMs: Long,
        lastOpenOrReopenMs: Long,
        reopenAttempts: Int,
        exhaustedLogged: Boolean
    ): CarLightRecoveryDecision {
        if (!carHardwareReady || inYield) {
            return CarLightRecoveryDecision(CarLightRecoveryAction.NONE, reopenAttempts)
        }
        return when (snapshot.carLightPowerState) {
            CarLightPowerState.OFF -> CarLightRecoveryDecision(
                action = if (!waitingForCarLightOn) CarLightRecoveryAction.PAUSE_CAR_LIGHT_OFF else CarLightRecoveryAction.NONE,
                nextAttempts = 0,
                resetAttempts = true
            )
            CarLightPowerState.UNKNOWN -> CarLightRecoveryDecision(CarLightRecoveryAction.NONE, reopenAttempts)
            CarLightPowerState.ON -> when {
                waitingForCarLightOn -> CarLightRecoveryDecision(
                    action = CarLightRecoveryAction.REOPEN_CAR_LIGHT_ON,
                    nextAttempts = 1,
                    resetAttempts = true
                )
                snapshot.rhythmSceneActive -> CarLightRecoveryDecision(
                    action = CarLightRecoveryAction.NONE,
                    nextAttempts = 0,
                    resetAttempts = reopenAttempts > 0 || exhaustedLogged
                )
                snapshot.sceneMode < 0 -> CarLightRecoveryDecision(CarLightRecoveryAction.NONE, reopenAttempts)
                reopenAttempts >= REOPEN_MAX_ATTEMPTS -> CarLightRecoveryDecision(
                    action = if (!exhaustedLogged) CarLightRecoveryAction.EXHAUSTED else CarLightRecoveryAction.NONE,
                    nextAttempts = reopenAttempts
                )
                else -> {
                    val waitMs = REOPEN_BACKOFF_MS[reopenAttempts.coerceIn(0, REOPEN_BACKOFF_MS.lastIndex)]
                    if (nowMs - lastOpenOrReopenMs >= waitMs) {
                        CarLightRecoveryDecision(
                            action = CarLightRecoveryAction.REOPEN_SCENE_DROPPED,
                            nextAttempts = reopenAttempts + 1
                        )
                    } else {
                        CarLightRecoveryDecision(CarLightRecoveryAction.NONE, reopenAttempts)
                    }
                }
            }
        }
    }

    data class FrameWriteDiagnostic(
        val signature: String,
        val isFailure: Boolean,
        val detail: String
    )

    /** 将单帧写入结果归纳为稳定的脱敏诊断状态，确保仅 prop 拒写或仅 atom 失败也会记录。 */
    fun classifyFrameWrite(
        previewOnly: Boolean,
        atomOk: Boolean,
        atomFallbackBright: Boolean,
        propBrightRet: Int,
        error: String?
    ): FrameWriteDiagnostic {
        val errorToken = error.orEmpty()
            .substringBefore(':')
            .trim()
            .filter { (it.isLetterOrDigit() && it.code < 128) || it == '_' }
            .take(32)
        val propRetText = if (propBrightRet == Int.MIN_VALUE) "none" else propBrightRet.toString()
        val propRejected = propBrightRet != Int.MIN_VALUE && propBrightRet != 0
        val issue = when {
            previewOnly -> "preview_only"
            errorToken.isNotEmpty() -> "error=$errorToken"
            !atomOk && propRejected -> "write_rejected"
            !atomOk -> "atom_failed"
            propRejected -> "prop_ret=$propRetText"
            atomFallbackBright -> "atom_fallback"
            else -> "ok"
        }
        val isFailure = issue != "ok" && issue != "preview_only"
        val detail = "issue=$issue prop_ret=$propRetText atom_ok=$atomOk fallback=$atomFallbackBright"
        return FrameWriteDiagnostic(
            signature = issue,
            isFailure = isFailure,
            detail = detail
        )
    }

    enum class StopFinalizeAction { COMPLETE_STOP, ABORT_STALE_STOP }

    enum class StartDispatchAction { START_NEW_SESSION, REINIT_ON_EXISTING_WORKER, RELOAD_CONFIG_ONLY }

    /** 判定异步停止收尾时是否仍属当前最新代际且开关确实关闭，防止快速关开时旧停止误杀新会话。 */
    fun decideStopFinalize(
        stopGeneration: Long,
        currentGeneration: Long,
        enabledNow: Boolean
    ): StopFinalizeAction =
        if (stopGeneration == currentGeneration && !enabledNow) {
            StopFinalizeAction.COMPLETE_STOP
        } else {
            StopFinalizeAction.ABORT_STALE_STOP
        }

    /** 判定收到启动请求时是新建线程、复用现有线程重新握手，还是仅热更新配置。 */
    fun decideStartDispatch(
        workerReady: Boolean,
        started: Boolean,
        stopping: Boolean,
        sessionActive: Boolean,
        refreshOnly: Boolean
    ): StartDispatchAction = when {
        !workerReady -> StartDispatchAction.START_NEW_SESSION
        stopping || !started || !sessionActive -> StartDispatchAction.REINIT_ON_EXISTING_WORKER
        refreshOnly -> StartDispatchAction.RELOAD_CONFIG_ONLY
        else -> StartDispatchAction.RELOAD_CONFIG_ONLY
    }

    fun badgeFor(
        state: AmbientRhythmState,
        hasAudioPermission: Boolean,
        serviceRunning: Boolean
    ): BadgeSpec = when {
        !hasAudioPermission ->
            BadgeSpec("需授权", if (state.enabled) AmbientBadgeTone.WARNING else AmbientBadgeTone.NEUTRAL)
        !state.enabled ->
            BadgeSpec("已关闭", AmbientBadgeTone.NEUTRAL)
        state.lastError.isNotBlank() && state.lastOutcome == AmbientRhythmSettings.OUTCOME_ERROR ->
            BadgeSpec("异常", AmbientBadgeTone.ERROR)
        !state.running && !serviceRunning ->
            BadgeSpec("待启动", AmbientBadgeTone.WARNING)
        state.lastOutcome == AmbientRhythmSettings.OUTCOME_YIELD_CALL ||
            state.lastOutcome == AmbientRhythmSettings.OUTCOME_YIELD_QQ ->
            BadgeSpec("已避让", AmbientBadgeTone.ACTIVE)
        state.lastOutcome == AmbientRhythmSettings.OUTCOME_CAR_LIGHT_OFF ->
            BadgeSpec("原车灯关", AmbientBadgeTone.NEUTRAL)
        state.lastOutcome == AmbientRhythmSettings.OUTCOME_ACTIVE ->
            BadgeSpec("跟拍中", AmbientBadgeTone.SUCCESS)
        state.lastOutcome == AmbientRhythmSettings.OUTCOME_FALLBACK ->
            BadgeSpec("兜底呼吸", AmbientBadgeTone.ACTIVE)
        state.lastOutcome == AmbientRhythmSettings.OUTCOME_PREVIEW ->
            BadgeSpec("预览模式", AmbientBadgeTone.ACTIVE)
        else ->
            BadgeSpec("运行中", AmbientBadgeTone.ACTIVE)
    }

    fun statusSummary(
        state: AmbientRhythmState,
        hasAudioPermission: Boolean,
        serviceRunning: Boolean,
        hasNotificationAccess: Boolean = true
    ): String {
        val styleTitle = state.style.shortTitle
        val brightLabel = state.brightnessMode.label
        val colorLabel = state.colorTransitionMode.label
        val sourceTag = if (state.audioSourceMode == AmbientAudioSourceMode.CABIN_MIC) " · 车内麦克风" else ""
        val albumNote = when {
            state.style != AmbientRhythmEngine.Style.ALBUM_COVER -> ""
            !hasNotificationAccess -> "（需开启通知使用权以读取封面，当前暂用原车基线色）"
            state.lastAlbumColorActive -> " · 封面主色已匹配"
            else -> " · 等待歌曲封面"
        }
        return when {
            !hasAudioPermission ->
                "未允许音频节拍权限：请点击下方按钮授权后开启氛围灯音乐律动。"
            !state.enabled ->
                "已关闭（当前选择：$styleTitle · $brightLabel · $colorLabel$sourceTag）。开启开关或随开机自动恢复生效。"
            state.lastError.isNotBlank() && state.lastOutcome == AmbientRhythmSettings.OUTCOME_ERROR ->
                state.lastError
            !state.running && !serviceRunning ->
                "正在启动氛围灯音乐律动服务…"
            state.lastOutcome == AmbientRhythmSettings.OUTCOME_YIELD_CALL ->
                "已避让：${state.lastYieldReason.ifBlank { YieldReason.CALL.label }}。"
            state.lastOutcome == AmbientRhythmSettings.OUTCOME_YIELD_QQ ->
                "已避让：${state.lastYieldReason.ifBlank { YieldReason.QQ_MUSIC.label }}（如需统一接管，可打开下方「接管 QQ 音乐」）。"
            state.lastOutcome == AmbientRhythmSettings.OUTCOME_CAR_LIGHT_OFF ->
                "原车氛围灯已关闭：已自动暂停律动，重新打开原车氛围灯后将自动恢复。"
            state.lastOutcome == AmbientRhythmSettings.OUTCOME_PREVIEW -> {
                val live = if (state.lastBright > 0) " · 预览 亮${state.lastBright}/色${state.lastColor}" else ""
                "非车机硬件环境（仅预览状态：$styleTitle · $brightLabel$sourceTag$albumNote$live）。"
            }
            state.lastOutcome == AmbientRhythmSettings.OUTCOME_ACTIVE -> {
                val car = state.lastCarModel.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                "真声跟拍中：$styleTitle · $brightLabel · $colorLabel$sourceTag$albumNote（亮${state.lastBright} / 色${state.lastColor}$car）"
            }
            state.lastOutcome == AmbientRhythmSettings.OUTCOME_FALLBACK -> {
                val car = state.lastCarModel.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                "柔和兜底中（当前无音源或未抓到波形）：$styleTitle$sourceTag$albumNote · 亮${state.lastBright} / 色${state.lastColor}$car"
            }
            else ->
                "运行中：$styleTitle · $brightLabel · $colorLabel$sourceTag$albumNote"
        }
    }
}
