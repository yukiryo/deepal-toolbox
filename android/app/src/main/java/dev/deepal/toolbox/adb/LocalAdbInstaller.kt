package dev.deepal.toolbox.adb

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.CancellationException
import java.io.EOFException
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedChannelException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class LocalAdbProbeResult(
    val reachable: Boolean,
    val port: Int,
    val matchedKind: String?,
    val candidate: LocalAdbCandidate?,
    val candidateCount: Int,
    val message: String
)

data class LocalAdbInstallResult(
    val matchedKind: String,
    val port: Int,
    val selfUpdate: Boolean,
    val relaunchScheduled: Boolean,
    val message: String
)

internal fun Context.isSelfPackageApk(apkFile: File): Boolean {
    if (!apkFile.isFile || apkFile.length() <= 0L) return false
    return runCatching {
        val pm = packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
        }
        info?.packageName == packageName
    }.getOrDefault(false)
}

object LocalAdbInstaller {
    private const val MODULE = "local_adb"
    private const val DEFAULT_PROBE_TIMEOUT_MS = 650
    private const val DEFAULT_CONNECT_TIMEOUT_MS = 2_500

    private val inFlight = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val probeCancelled = AtomicBoolean(false)
    private val activeClient = AtomicReference<L06AdbClient?>(null)
    private val activeProbeSocket = AtomicReference<Socket?>(null)

    fun cancelProbe() {
        probeCancelled.set(true)
        LocalAdbRuntime.cancelProbe()
        runCatching { activeProbeSocket.getAndSet(null)?.close() }
        ToolboxDiagnostics.event(MODULE, "probe_cancel", DiagnosticResult.FAILURE, "已停止本机 ADB 探测")
    }

    fun cancel() {
        cancelled.set(true)
        probeCancelled.set(true)
        LocalAdbRuntime.cancelOperations()
        runCatching { activeProbeSocket.getAndSet(null)?.close() }
        runCatching { activeClient.get()?.cancelInstall() }
        ToolboxDiagnostics.event(MODULE, "cancel", DiagnosticResult.FAILURE, "已请求取消本机 ADB 操作")
    }

    fun isBusy(): Boolean = inFlight.get()

    internal fun submittedInstallHint(error: Throwable): String {
        val disconnected = generateSequence(error) { it.cause }.take(10).any {
            it is SocketException || it is SocketTimeoutException || it is EOFException || it is ClosedChannelException ||
                it.message == "设备关闭了调试通道。" || it.message == "设备关闭了 ADB 连接。" ||
                it.message?.contains("连接中断") == true
        }
        return if (disconnected) {
            "安装命令已提交到本机 ADB，但等待结果时连接中断，请检查应用列表后再决定是否重试"
        } else {
            "安装命令已提交到本机 ADB，但安装结果未确认，请先核对应用版本再决定是否重试"
        }
    }

    fun isSelfPackageApk(context: Context, apkFile: File) = context.isSelfPackageApk(apkFile)

    fun probe(
        context: Context,
        port: Int = LocalAdbPolicy.DEFAULT_PORT,
        timeoutMs: Int = DEFAULT_PROBE_TIMEOUT_MS
    ): LocalAdbProbeResult {
        val app = context.applicationContext
        ToolboxDiagnostics.initialize(app)
        if (port !in 1..65535) {
            return LocalAdbProbeResult(
                reachable = false,
                port = port,
                matchedKind = null,
                candidate = null,
                candidateCount = 0,
                message = "端口应在 1–65535 之间"
            )
        }
        val started = System.nanoTime()
        probeCancelled.set(false)
        val networks = runCatching { AndroidAdbSubnetSource(app).connectedNetworks() }.getOrDefault(emptyList())
        val candidates = LocalAdbPolicy.buildCandidates(port, networks)
        var matched: LocalAdbCandidate? = null

        for (candidate in candidates) {
            if (probeCancelled.get() || (inFlight.get() && cancelled.get()) || Thread.currentThread().isInterrupted) break
            val socket = Socket()
            activeProbeSocket.set(socket)
            val ok = runCatching {
                val addr = AdbNetworkPolicy.numericAddress(candidate.host, candidate.interfaceIndex)
                socket.connect(InetSocketAddress(addr, candidate.port), timeoutMs)
                true
            }.getOrDefault(false)
            runCatching { socket.close() }
            if (activeProbeSocket.get() === socket) {
                activeProbeSocket.set(null)
            }
            if (ok) {
                matched = candidate
                break
            }
        }

        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        val reachable = matched != null
        val summary = LocalAdbPolicy.formatProbeSummary(reachable, port, matched?.kindLabel, candidates.size)
        ToolboxDiagnostics.event(
            MODULE,
            "probe",
            if (reachable) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            LocalAdbPolicy.formatDiagnosticDetail(
                stage = "probe",
                port = port,
                kindLabel = matched?.kindLabel,
                selfUpdate = false,
                elapsedMs = elapsedMs,
                errorType = if (reachable) "" else "Unreachable"
            )
        )
        return LocalAdbProbeResult(
            reachable = reachable,
            port = port,
            matchedKind = matched?.kindLabel,
            candidate = matched,
            candidateCount = candidates.size,
            message = summary
        )
    }

    fun install(
        context: Context,
        apkFile: File,
        port: Int = LocalAdbSettings.getPort(context),
        verification: CharArray? = null,
        relaunchSelfOnSuccess: Boolean = true,
        onStage: (String) -> Unit = {}
    ): LocalAdbInstallResult {
        val app = context.applicationContext
        ToolboxDiagnostics.initialize(app)
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            verification?.fill('\u0000')
            throw IllegalStateException("安装包文件不存在或为空")
        }
        if (port !in 1..65535) {
            verification?.fill('\u0000')
            throw IllegalArgumentException("本机 ADB 端口应在 1–65535 之间")
        }
        if (!inFlight.compareAndSet(false, true)) {
            verification?.fill('\u0000')
            ToolboxDiagnostics.event(MODULE, "install", DiagnosticResult.FAILURE, "已有本机 ADB 安装任务正在进行")
            throw IllegalStateException("已有本机 ADB 安装任务正在进行，请等待完成后重试")
        }

        cancelled.set(false)
        val started = System.nanoTime()
        val selfUpdate = isSelfPackageApk(app, apkFile)
        val relaunchComponent = if (selfUpdate && relaunchSelfOnSuccess) {
            "${app.packageName}/dev.deepal.toolbox.MainActivity"
        } else {
            null
        }
        var client: L06AdbClient? = null
        var matchedKind: String? = null
        var installCommandSent = false

        try {
            ToolboxDiagnostics.event(
                MODULE,
                "install",
                DiagnosticResult.START,
                LocalAdbPolicy.formatDiagnosticDetail("start", port, null, selfUpdate, 0L)
            )
            onStage("正在检测本机 ADB（端口 $port）…")
            val probeResult = probe(app, port)
            if (cancelled.get()) {
                throw CancellationException("已取消本机 ADB 安装")
            }
            val candidate = probeResult.candidate
            if (candidate == null) {
                if (verification == null && LocalAdbSettings.isWirelessEnabled(app)) {
                    val wirelessResult = runCatching {
                        LocalAdbRuntime.installOverWireless(app, apkFile, relaunchComponent, onStage)
                    }
                    if (wirelessResult.isSuccess) {
                        val res = wirelessResult.getOrThrow()
                        matchedKind = res.matchedKind
                        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                        ToolboxDiagnostics.event(
                            MODULE,
                            "install",
                            DiagnosticResult.SUCCESS,
                            LocalAdbPolicy.formatDiagnosticDetail("success_wireless", res.port, res.matchedKind, selfUpdate, elapsedMs)
                        )
                        return res
                    }
                    val wirelessErr = wirelessResult.exceptionOrNull()
                    // 无线安装可能已提交。必须传播它的真实异常，不能重新抛出直连的未提交错误触发二次安装。
                    if (wirelessErr != null) throw wirelessErr
                }
                throw LocalAdbUnavailableException(probeResult.message)
            }
            matchedKind = candidate.kindLabel

            val keyDirectory = File(app.filesDir, "adb/l06-keys")
            val endpoint = AdbEndpoint(
                host = candidate.host,
                port = candidate.port,
                kind = AdbServiceKind.LEGACY,
                interfaceIndex = candidate.interfaceIndex
            )
            val wirelessFallbackAllowed = verification == null && LocalAdbSettings.isWirelessEnabled(app)
            var directFailure: Throwable? = null
            var directSucceeded = false

            LocalAdbRuntime.withDirectSessionLock {
                val adbClient = L06AdbClient(
                    endpoint = endpoint,
                    network = null,
                    keyDirectory = keyDirectory,
                    selected = { !cancelled.get() },
                    currentSession = { 1L },
                    connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS
                )
                client = adbClient
                activeClient.set(adbClient)

                try {
                    onStage("正在连接本机 ADB（首次使用若弹出调试授权请点击允许）…")
                    try {
                        adbClient.connect(1L)
                    } catch (error: Throwable) {
                        if (error is CancellationException || cancelled.get()) {
                            throw CancellationException("已取消本机 ADB 安装")
                        }
                        val reason = error.message?.takeIf { it.isNotBlank() } ?: "无法连接到本机 ADB 服务"
                        val unavailable = LocalAdbUnavailableException(reason, error)
                        if (LocalAdbPolicy.shouldFallbackDirectToWireless(
                                directEstablished = false,
                                wirelessEnabled = wirelessFallbackAllowed,
                                error = unavailable
                            )
                        ) {
                            directFailure = unavailable
                            return@withDirectSessionLock
                        }
                        throw unavailable
                    }

                    if (cancelled.get()) {
                        throw CancellationException("已取消本机 ADB 安装")
                    }

                    try {
                        adbClient.install(
                            apk = apkFile,
                            verification = verification?.copyOf(),
                            autoSubmitDefaultOnPrompt = true,
                            relaunchComponentOnSelfUpdate = relaunchComponent,
                            onBeforeInstallCommand = {
                                installCommandSent = true
                                ToolboxDiagnostics.eventSync(
                                    MODULE,
                                    "install_commit",
                                    DiagnosticResult.START,
                                    LocalAdbPolicy.formatDiagnosticDetail(
                                        stage = "commit",
                                        port = port,
                                        kindLabel = matchedKind,
                                        selfUpdate = selfUpdate,
                                        elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                                    )
                                )
                                ToolboxDiagnostics.flush(500L)
                            },
                            progress = { stage, percent ->
                                val text = if (percent in 1..99 && stage.contains("传送")) {
                                    "$stage $percent%"
                                } else {
                                    stage
                                }
                                onStage(text)
                            }
                        )
                        LocalAdbRuntime.clearDirectHandshakeFailure()
                        directSucceeded = true
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: AdbVerificationRequiredException) {
                        throw error
                    } catch (error: AdbVerificationRejectedException) {
                        throw error
                    } catch (error: LocalAdbPackageRejectedException) {
                        throw error
                    } catch (error: Throwable) {
                        if (cancelled.get()) {
                            throw CancellationException("已取消本机 ADB 安装")
                        }
                        if (installCommandSent) {
                            throw IllegalStateException(submittedInstallHint(error), error)
                        }
                        val reason = error.message?.takeIf { it.isNotBlank() } ?: "本机 ADB 安装通道异常"
                        val unavailable = LocalAdbUnavailableException(reason, error)
                        if (LocalAdbPolicy.shouldFallbackDirectToWireless(
                                directEstablished = false,
                                wirelessEnabled = wirelessFallbackAllowed,
                                error = unavailable
                            )
                        ) {
                            directFailure = unavailable
                            return@withDirectSessionLock
                        }
                        throw unavailable
                    }
                } finally {
                    runCatching { adbClient.close() }
                    activeClient.compareAndSet(adbClient, null)
                    client = null
                }
            }

            if (!directSucceeded) {
                val failure = directFailure ?: LocalAdbUnavailableException("本机 ADB 连接失败")
                if (wirelessFallbackAllowed && !cancelled.get()) {
                    LocalAdbRuntime.markDirectHandshakeFailed()
                    ToolboxDiagnostics.eventChain(
                        MODULE,
                        "install_direct_fallback",
                        "本机直连安装未建立，尝试降级本机无线调试",
                        failure
                    )
                    val wirelessResult = runCatching {
                        LocalAdbRuntime.installOverWireless(app, apkFile, relaunchComponent, onStage)
                    }
                    if (wirelessResult.isSuccess) {
                        val res = wirelessResult.getOrThrow()
                        matchedKind = res.matchedKind
                        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                        ToolboxDiagnostics.event(
                            MODULE,
                            "install",
                            DiagnosticResult.SUCCESS,
                            LocalAdbPolicy.formatDiagnosticDetail("success_wireless", res.port, res.matchedKind, selfUpdate, elapsedMs)
                        )
                        return res
                    }
                    val wirelessErr = wirelessResult.exceptionOrNull()
                    // 无线安装可能已提交。必须传播它的真实异常，不能重新抛出直连的未提交错误触发二次安装。
                    if (wirelessErr != null) throw wirelessErr
                }
                throw failure
            }

            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            ToolboxDiagnostics.event(
                MODULE,
                "install",
                DiagnosticResult.SUCCESS,
                LocalAdbPolicy.formatDiagnosticDetail("success", port, matchedKind, selfUpdate, elapsedMs)
            )
            val resultMessage = if (relaunchComponent != null) {
                "已通过本机 ADB 完成安装，即将重新打开工具箱"
            } else {
                "已通过本机 ADB 完成安装"
            }
            return LocalAdbInstallResult(
                matchedKind = candidate.kindLabel,
                port = port,
                selfUpdate = selfUpdate,
                relaunchScheduled = relaunchComponent != null,
                message = resultMessage
            )
        } catch (cancelledError: CancellationException) {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            ToolboxDiagnostics.event(
                MODULE,
                "install",
                DiagnosticResult.FAILURE,
                LocalAdbPolicy.formatDiagnosticDetail("cancelled", port, matchedKind, selfUpdate, elapsedMs, "Cancelled")
            )
            throw cancelledError
        } catch (error: Throwable) {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            ToolboxDiagnostics.eventChain(
                MODULE,
                "install",
                LocalAdbPolicy.formatDiagnosticDetail(
                    stage = "failure",
                    port = port,
                    kindLabel = matchedKind,
                    selfUpdate = selfUpdate,
                    elapsedMs = elapsedMs,
                    errorType = error.javaClass.simpleName
                ),
                error
            )
            throw error
        } finally {
            verification?.fill('\u0000')
            if (client != null) {
                runCatching { client.close() }
                activeClient.compareAndSet(client, null)
            }
            inFlight.set(false)
        }
    }
}
