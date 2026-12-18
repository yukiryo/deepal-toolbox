package dev.deepal.toolbox.adb

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.File
import java.util.concurrent.TimeUnit

object DeviceRoleDetector {
    private val recordedSignatures = mutableSetOf<Triple<Boolean, Int, Boolean>>()

    fun detect(context: Context): DeviceRole {
        val launcher = try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.getPackageInfo("com.tinnove.launcher", PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo("com.tinnove.launcher", 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) { false }
        catch (_: SecurityException) { false }
        val configuration = context.resources.configuration
        val carMode = configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_CAR
        val role = DeviceRolePolicy.detect(launcher, configuration.densityDpi, carMode)
        val signature = Triple(launcher, configuration.densityDpi, carMode)
        val record = synchronized(recordedSignatures) { recordedSignatures.add(signature) }
        if (record) ToolboxDiagnostics.event("quick_car_install", "device_role", DiagnosticResult.SUCCESS,
            QuickCarInstallDiagnostics.formatDetail("device_role", role = role))
        return role
    }
}

object SelfApkLocator {
    data class SelfApkDescriptor(val file: File, val sizeBytes: Long)

    fun resolve(context: Context): Result<SelfApkDescriptor> {
        val result = runCatching {
            val info = context.applicationInfo
            val file = info.sourceDir?.takeIf { it.isNotBlank() }?.let(::File)
            val size = SelfApkPolicy.validate(info.sourceDir, file?.isFile == true && file.canRead(),
                file?.length() ?: 0L, info.splitSourceDirs).getOrThrow()
            SelfApkDescriptor(checkNotNull(file), size)
        }.recoverCatching {
            // 不向界面或诊断链传递系统异常的私有路径。
            throw IllegalStateException("无法读取完整工具箱安装包，请重新安装完整版后重试。")
        }
        ToolboxDiagnostics.event("quick_car_install", "self_apk",
            if (result.isSuccess) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            QuickCarInstallDiagnostics.formatDetail("self_apk",
                detailCode = if (result.isSuccess) "resolved" else "self_apk_unavailable",
                errorType = result.exceptionOrNull()?.javaClass?.simpleName.orEmpty()))
        return result
    }
}

sealed interface QuickCarInstallStage {
    object CheckingPrerequisites : QuickCarInstallStage
    data class Scanning(val message: String, val progress: AdbDiscoveryProgress?, val candidates: List<AdbEndpoint>) : QuickCarInstallStage
    data class MultipleCandidates(val candidates: List<AdbEndpoint>) : QuickCarInstallStage
    data class Connecting(val endpoint: AdbEndpoint) : QuickCarInstallStage
    data class AwaitingCarAuth(val endpoint: AdbEndpoint) : QuickCarInstallStage
    data class UploadingAndInstalling(val endpoint: AdbEndpoint, val message: String, val percent: Int) : QuickCarInstallStage
    data class PasswordRequired(val endpoint: AdbEndpoint, val rejectedManual: Boolean) : QuickCarInstallStage
    data class Succeeded(val endpoint: AdbEndpoint, val relaunchComponent: String) : QuickCarInstallStage
    data class MissingNetwork(val message: String) : QuickCarInstallStage
    data class NoDeviceFound(val message: String) : QuickCarInstallStage
    data class Failed(val message: String, val errorType: String, val failureCode: String = "") : QuickCarInstallStage
    data class Cancelled(val message: String) : QuickCarInstallStage
}

/** 回调在任务线程执行，界面接入时由调用方切回主线程。等待选择/密码期间不持有 ADB 操作锁。 */
class QuickCarInstallCoordinator(
    private val installer: AdbInstaller,
    private val networkProbe: () -> List<AdbLanNetwork>,
    private val selfApk: () -> Result<SelfApkLocator.SelfApkDescriptor>,
    private val relaunchComponent: String,
    private val source: QuickInstallSource,
    private val diagnostic: (String, DiagnosticResult, String) -> Unit = { stage, result, detail ->
        ToolboxDiagnostics.event("quick_car_install", stage, result, detail)
    },
    private val onStage: (QuickCarInstallStage) -> Unit
) {
    constructor(
        context: Context,
        source: QuickInstallSource,
        installer: AdbInstaller = AdbInstaller(context),
        networkProbe: () -> List<AdbLanNetwork> = { installer.connectedNetworks() },
        diagnostic: (String, DiagnosticResult, String) -> Unit = { stage, result, detail ->
            ToolboxDiagnostics.event("quick_car_install", stage, result, detail)
        },
        onStage: (QuickCarInstallStage) -> Unit
    ) : this(installer, networkProbe, { SelfApkLocator.resolve(context.applicationContext) },
        "${context.packageName}/dev.deepal.toolbox.MainActivity", source, diagnostic, onStage)

    private class Run {
        lateinit var thread: Thread
        @Volatile var cancelled = false
        var choices: List<AdbEndpoint> = emptyList()
        var selected: AdbEndpoint? = null
        var awaitingPassword = false
        var password: CharArray? = null
        val started = System.nanoTime()
    }

    private val monitor = Object()
    private var active: Run? = null
    private val operationGateOwner = Any()

    fun start() {
        synchronized(monitor) {
            check(active == null) { "安装任务仍在进行，请先取消或完成当前任务。" }
            check(AdbCompanionOperationGate.tryBegin(operationGateOwner)) { "另一项车机 ADB 操作仍在进行，请稍后再试。" }
            val run = Run()
            run.thread = Thread({ execute(run) }, "quick-car-install").apply { isDaemon = true }
            active = run
            try { run.thread.start() } catch (error: Throwable) {
                active = null
                AdbCompanionOperationGate.end(operationGateOwner)
                throw error
            }
        }
    }

    fun continueWithSelectedEndpoint(endpoint: AdbEndpoint) {
        synchronized(monitor) {
            val run = checkNotNull(active) { "当前没有等待选择的安装任务。" }
            check(!run.cancelled && run.choices.isNotEmpty() && run.selected == null) { "当前不在选择车机阶段。" }
            require(endpoint in run.choices) { "请选择本次搜索结果中的车机。" }
            run.selected = endpoint
            monitor.notifyAll()
        }
    }

    fun retryWithPassword(verification: CharArray) {
        try {
            synchronized(monitor) {
                val run = checkNotNull(active) { "当前没有等待验证的安装任务。" }
                check(!run.cancelled && run.awaitingPassword && run.password == null) { "当前不在输入密码阶段。" }
                run.password = verification.copyOf()
                run.awaitingPassword = false
                monitor.notifyAll()
            }
        } finally { verification.fill('\u0000') }
    }

    fun cancel() {
        val run = synchronized(monitor) {
            val current = active ?: return
            if (!current.cancelled) {
                current.cancelled = true
                current.password?.fill('\u0000')
                current.password = null
                // 与任务结束/重开互斥，旧任务的取消不能误关新任务的连接。
                installer.cancelInstall()
                current.thread.interrupt()
                monitor.notifyAll()
            }
            current
        }
        if (run.thread !== Thread.currentThread()) run.thread.join(5_000)
    }

    private fun execute(run: Run) {
        var terminal: QuickCarInstallStage? = null
        try {
            record(run, "start", DiagnosticResult.START)
            emit(run, QuickCarInstallStage.CheckingPrerequisites)
            record(run, "preflight", DiagnosticResult.START)
            val networks = networkProbe().filter { it.addresses.isNotEmpty() }
            checkActive(run)
            if (networks.isEmpty()) {
                record(run, "preflight", DiagnosticResult.FAILURE, "missing_network")
                terminal = QuickCarInstallStage.MissingNetwork("请先让手机与车机连接同一 Wi-Fi、以太网或个人热点。")
            } else {
                val apk = selfApk().getOrThrow()
                SelfApkPolicy.validate(apk.file.path, apk.file.isFile && apk.file.canRead(), apk.file.length(), null).getOrThrow()
                checkActive(run)
                record(run, "preflight", DiagnosticResult.SUCCESS)
                installer.switchMode(AdbMode.L06_COMPATIBLE)
                record(run, "scan", DiagnosticResult.START)
                emit(run, QuickCarInstallStage.Scanning("正在搜索车机…", null, emptyList()))
                val endpoints = installer.discover(allConnectedNetworks = true, mode = AdbMode.L06_COMPATIBLE,
                    onProgress = AdbDiscoveryListener { progress, candidates ->
                        checkActive(run)
                        val visible = candidateList(QuickCarTargetPolicy.decide(candidates, networks))
                        record(run, "scan", DiagnosticResult.START, "scan_progress", visible.size)
                        emit(run, QuickCarInstallStage.Scanning(progress.phaseLabel, progress, visible))
                    })
                checkActive(run)
                val decision = QuickCarTargetPolicy.decide(endpoints, networks)
                record(run, "scan", DiagnosticResult.SUCCESS, "scan_complete", candidateList(decision).size)
                val endpoint = when (decision) {
                    QuickCarCandidateDecision.NoneFound -> null
                    is QuickCarCandidateDecision.AutoSelectSingle -> decision.endpoint.also {
                        record(run, "select_target", DiagnosticResult.SUCCESS, "single", 1)
                    }
                    is QuickCarCandidateDecision.ChooseFromMultiple -> awaitSelection(run, decision.endpoints)
                }
                terminal = if (endpoint == null) {
                    record(run, "select_target", DiagnosticResult.FAILURE, "no_device", 0)
                    QuickCarInstallStage.NoDeviceFound("未找到可连接的车机，请确认车机已开启 ADB 并与手机处于同一局域网。")
                } else {
                    connectAndInstall(run, endpoint, apk, networks)
                    QuickCarInstallStage.Succeeded(endpoint, relaunchComponent)
                }
            }
        } catch (error: Throwable) {
            if (!run.cancelled) {
                val code = packageFailureCode(error)
                record(run, "failure", DiagnosticResult.FAILURE, errorType = error.javaClass.simpleName, failureCode = code)
                terminal = QuickCarInstallStage.Failed(failureMessage(error), safeErrorType(error), code)
            }
        } finally {
            Thread.interrupted()
            run.password?.fill('\u0000')
            run.password = null
            // install 返回时已收到安装及拉起命令的最终标记，之后才可关闭连接。
            try { installer.disconnect() }
            finally { AdbCompanionOperationGate.end(operationGateOwner) }
            synchronized(monitor) {
                if (active === run) {
                    if (run.cancelled) {
                        record(run, "cancel", DiagnosticResult.SUCCESS)
                        terminal = QuickCarInstallStage.Cancelled("安装任务已取消。")
                    } else if (terminal is QuickCarInstallStage.Succeeded) {
                        record(run, "success", DiagnosticResult.SUCCESS, "complete")
                    }
                    active = null
                    terminal?.let { onStage(it) }
                }
            }
        }
    }

    private fun awaitSelection(run: Run, endpoints: List<AdbEndpoint>): AdbEndpoint {
        synchronized(monitor) { checkActive(run); run.choices = endpoints.toList() }
        record(run, "select_target", DiagnosticResult.START, "multiple", endpoints.size)
        emit(run, QuickCarInstallStage.MultipleCandidates(endpoints.toList()))
        return synchronized(monitor) {
            while (run.selected == null) { checkActive(run); monitor.wait() }
            checkActive(run)
            run.choices = emptyList()
            checkNotNull(run.selected).also { record(run, "select_target", DiagnosticResult.SUCCESS, "selected", 1) }
        }
    }

    private fun connectAndInstall(run: Run, endpoint: AdbEndpoint, apk: SelfApkLocator.SelfApkDescriptor,
        networks: List<AdbLanNetwork>) {
        checkActive(run)
        installer.selectCandidate(endpoint, networks.firstOrNull { it.id == endpoint.networkId })
        emit(run, QuickCarInstallStage.Connecting(endpoint))
        record(run, "connect", DiagnosticResult.START)
        checkActive(run)
        installer.connect(endpoint, AdbMode.L06_COMPATIBLE) {
            checkActive(run)
            record(run, "await_auth", DiagnosticResult.START)
            emit(run, QuickCarInstallStage.AwaitingCarAuth(endpoint))
        }
        checkActive(run)
        record(run, "connect", DiagnosticResult.SUCCESS, "connected")
        var verification: CharArray? = null
        try {
            while (true) {
                checkActive(run)
                record(run, "install", DiagnosticResult.START)
                val manual = verification?.isNotEmpty() == true
                try {
                    installer.install(apk.file, verification, applyFlag = true, autoSubmitDefaultOnPrompt = true,
                        relaunchComponent = relaunchComponent) { message, percent ->
                        checkActive(run)
                        emit(run, QuickCarInstallStage.UploadingAndInstalling(endpoint, message, percent.coerceIn(0, 100)))
                    }
                    checkActive(run)
                    record(run, "install", DiagnosticResult.SUCCESS)
                    return
                } catch (error: AdbVerificationRequiredException) {
                    verification = awaitPassword(run, endpoint, false)
                } catch (error: AdbVerificationRejectedException) {
                    verification = awaitPassword(run, endpoint, manual)
                }
            }
        } finally { verification?.fill('\u0000') }
    }

    private fun awaitPassword(run: Run, endpoint: AdbEndpoint, rejectedManual: Boolean): CharArray {
        checkActive(run)
        check(installer.isConnected()) { "车机连接已断开，请重新开始安装。" }
        synchronized(monitor) { checkActive(run); run.awaitingPassword = true }
        record(run, "password_prompt", DiagnosticResult.START, if (rejectedManual) "manual_rejected" else "manual_required")
        emit(run, QuickCarInstallStage.PasswordRequired(endpoint, rejectedManual))
        return synchronized(monitor) {
            while (run.password == null) { checkActive(run); monitor.wait() }
            checkActive(run)
            checkNotNull(run.password).also { run.password = null }
        }
    }

    private fun emit(run: Run, stage: QuickCarInstallStage) {
        synchronized(monitor) { checkActive(run); onStage(stage) }
    }

    private fun checkActive(run: Run) {
        check(!run.cancelled && !Thread.currentThread().isInterrupted) { "安装任务已取消。" }
    }

    private fun record(run: Run, stage: String, result: DiagnosticResult, detail: String = "", count: Int? = null,
        errorType: String = "", failureCode: String = "") {
        runCatching { diagnostic(stage, result, QuickCarInstallDiagnostics.formatDetail(stage, source,
            detailCode = detail, count = count,
            elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - run.started), errorType = errorType,
            failureCode = failureCode)) }
    }

    private fun candidateList(decision: QuickCarCandidateDecision): List<AdbEndpoint> = when (decision) {
        QuickCarCandidateDecision.NoneFound -> emptyList()
        is QuickCarCandidateDecision.AutoSelectSingle -> listOf(decision.endpoint)
        is QuickCarCandidateDecision.ChooseFromMultiple -> decision.endpoints
    }

    private fun safeErrorType(error: Throwable): String = QuickCarInstallDiagnostics.formatDetail("failure",
        errorType = error.javaClass.simpleName).substringAfter("error_type=", "Other")

    private fun packageFailureCode(error: Throwable): String = (error as? LocalAdbPackageRejectedException)
        ?.failureCode?.let(LocalAdbPolicy::formatPackageFailureToken).orEmpty()

    private fun failureMessage(error: Throwable): String = when (error) {
        is java.net.SocketTimeoutException, is java.util.concurrent.TimeoutException ->
            "等待车机响应超时，请确认手机与车机仍在同一网络，并检查车机调试授权后重试。"
        is java.io.IOException -> "与车机的连接中断，请检查网络后重试。"
        is LocalAdbPackageRejectedException ->
            LocalAdbPolicy.describePackageFailureForUser(error.failureCode)?.let { "车机未接受安装：$it" }
                ?: "车机未接受安装，请检查已装版本、签名和剩余空间后重试。"
        else -> "安装未完成，请检查完整安装包、网络和车机调试状态后重试。"
    }
}
