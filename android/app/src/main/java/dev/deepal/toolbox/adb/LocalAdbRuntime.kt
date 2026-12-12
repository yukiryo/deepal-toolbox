package dev.deepal.toolbox.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.CancellationException
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

data class LocalWirelessEndpoint(
    val host: String,
    val port: Int,
    val serviceName: String,
    val isPairing: Boolean
) {
    val address: String get() = LocalAdbPolicy.formatSocketAddress(host, port)
}

data class LocalWirelessDiscoveryResult(
    val pairingEndpoints: List<LocalWirelessEndpoint>,
    val connectEndpoints: List<LocalWirelessEndpoint>
)

interface LocalShellSession {
    val transport: LocalAdbTransportKind
    fun exec(command: String, timeoutMs: Int = 15_000): LocalShellResult
    fun stream(command: String, timeoutMs: Int = 20_000, onLine: (String) -> Unit): Int
}

/**
 * 全工程统一的本机 ADB 双路径运行时：
 * 1. 默认优先本机直连端口（车机默认 5555：::1 / 127.0.0.1 / 本机网卡）；
 * 2. 直连不可用时，可选走本机无线调试（_adb-tls-pairing._tcp / _adb-tls-connect._tcp）。
 */
object LocalAdbRuntime {
    private const val MODULE = "local_adb"
    private const val DEFAULT_PROBE_TIMEOUT_MS = 450
    private const val DEFAULT_CONNECT_TIMEOUT_MS = 2_500
    private const val DIRECT_HANDSHAKE_COOLDOWN_MS = 15_000L

    private val serverLock = Any()
    private val directSessionLock = ReentrantLock(true)
    @Volatile
    private var sharedServer: PrivateAdbServer? = null
    private val probeGeneration = AtomicLong(0L)
    private val activeProbeSockets = CopyOnWriteArraySet<Socket>()
    private val activeShellClients = CopyOnWriteArraySet<L06AdbClient>()

    @Volatile
    private var lastStatusSignature = ""
    @Volatile
    private var cachedStatus: LocalAdbStatus? = null
    @Volatile
    private var lastWirelessCheckElapsedMs = 0L
    @Volatile
    private var lastVerifiedWirelessSerial: String? = null
    @Volatile
    private var directHandshakeFailedAtMs = 0L

    fun cachedStatus(): LocalAdbStatus? = cachedStatus

    internal inline fun <T> withDirectSessionLock(block: () -> T): T {
        try {
            directSessionLock.lockInterruptibly()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("已取消本机 ADB 操作", interrupted)
        }
        try {
            return block()
        } finally {
            directSessionLock.unlock()
        }
    }

    internal fun markDirectHandshakeFailed() {
        directHandshakeFailedAtMs = monotonicNowMs()
    }

    internal fun clearDirectHandshakeFailure() {
        directHandshakeFailedAtMs = 0L
    }

    internal fun isDirectHandshakeCoolingDown(): Boolean {
        val failedAt = directHandshakeFailedAtMs
        if (failedAt <= 0L) return false
        val now = monotonicNowMs()
        if (now < failedAt) {
            directHandshakeFailedAtMs = 0L
            return false
        }
        val active = (now - failedAt) < DIRECT_HANDSHAKE_COOLDOWN_MS
        if (!active) directHandshakeFailedAtMs = 0L
        return active
    }

    private fun monotonicNowMs(): Long {
        val elapsed = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)
        return if (elapsed > 0L) elapsed else System.currentTimeMillis()
    }

    fun cancelProbe() {
        probeGeneration.incrementAndGet()
        activeProbeSockets.forEach { socket -> runCatching { socket.close() } }
    }

    fun cancelOperations() {
        cancelProbe()
        activeShellClients.forEach { runCatching { it.close() } }
        runCatching { sharedServer?.cancelCommands() }
    }

    fun invalidateWirelessCache() {
        lastWirelessCheckElapsedMs = 0L
        lastVerifiedWirelessSerial = null
        clearDirectHandshakeFailure()
    }

    internal fun server(context: Context): PrivateAdbServer {
        sharedServer?.let { return it }
        synchronized(serverLock) {
            sharedServer?.let { return it }
            return PrivateAdbServer(context.applicationContext).also { sharedServer = it }
        }
    }

    fun probe(
        context: Context,
        portOverride: Int? = null,
        forceWirelessDiscovery: Boolean = false
    ): LocalAdbStatus {
        val app = context.applicationContext
        ToolboxDiagnostics.initialize(app)
        if (forceWirelessDiscovery) clearDirectHandshakeFailure()
        val started = System.nanoTime()
        val directPort = portOverride ?: LocalAdbSettings.getPort(app)
        val wirelessConfigured = LocalAdbSettings.isWirelessEnabled(app)
        if (directPort !in 1..65535) {
            val invalid = LocalAdbStatus(
                ready = false,
                transport = LocalAdbTransportKind.NONE,
                directPort = directPort,
                wirelessConfigured = wirelessConfigured,
                message = "本机 ADB 端口应在 1–65535 之间"
            )
            recordStatus(invalid, elapsedMs(started))
            return invalid
        }

        val (directCandidate, _) = probeDirectCandidate(app, directPort, DEFAULT_PROBE_TIMEOUT_MS)
        if (directCandidate != null) {
            if (wirelessConfigured && isDirectHandshakeCoolingDown()) {
                val wirelessReady = tryEnsureWirelessConnected(
                    context = app,
                    allowNsdScan = false,
                    scanTimeoutMs = 1_500L
                )
                if (wirelessReady != null) {
                    val wirelessPort = LocalAdbSettings.getWirelessConnectPort(app).takeIf { it > 0 }
                        ?: wirelessReady.substringAfterLast(':').toIntOrNull()
                    val status = LocalAdbStatus(
                        ready = true,
                        transport = LocalAdbTransportKind.WIRELESS_DEBUG,
                        directPort = directPort,
                        matchedChannel = "wireless_debug",
                        wirelessPort = wirelessPort,
                        wirelessConfigured = true,
                        message = LocalAdbPolicy.formatStatusSummary(
                            ready = true,
                            transport = LocalAdbTransportKind.WIRELESS_DEBUG,
                            directPort = directPort,
                            matchedChannel = "wireless_debug",
                            wirelessPort = wirelessPort,
                            wirelessConfigured = true
                        )
                    )
                    recordStatus(status, elapsedMs(started))
                    return status
                }
            }
            val status = LocalAdbStatus(
                ready = true,
                transport = LocalAdbTransportKind.DIRECT_5555,
                directPort = directPort,
                matchedChannel = directCandidate.kindLabel,
                wirelessPort = LocalAdbSettings.getWirelessConnectPort(app).takeIf { it > 0 },
                wirelessConfigured = wirelessConfigured,
                message = LocalAdbPolicy.formatStatusSummary(
                    ready = true,
                    transport = LocalAdbTransportKind.DIRECT_5555,
                    directPort = directPort,
                    matchedChannel = directCandidate.kindLabel,
                    wirelessPort = null,
                    wirelessConfigured = wirelessConfigured
                )
            )
            recordStatus(status, elapsedMs(started))
            return status
        }

        if (wirelessConfigured || forceWirelessDiscovery) {
            val wirelessReady = tryEnsureWirelessConnected(
                context = app,
                allowNsdScan = forceWirelessDiscovery,
                scanTimeoutMs = 2_000L
            )
            if (wirelessReady != null) {
                val wirelessPort = LocalAdbSettings.getWirelessConnectPort(app).takeIf { it > 0 }
                    ?: wirelessReady.substringAfterLast(':').toIntOrNull()
                val status = LocalAdbStatus(
                    ready = true,
                    transport = LocalAdbTransportKind.WIRELESS_DEBUG,
                    directPort = directPort,
                    matchedChannel = "wireless_debug",
                    wirelessPort = wirelessPort,
                    wirelessConfigured = true,
                    message = LocalAdbPolicy.formatStatusSummary(
                        ready = true,
                        transport = LocalAdbTransportKind.WIRELESS_DEBUG,
                        directPort = directPort,
                        matchedChannel = "wireless_debug",
                        wirelessPort = wirelessPort,
                        wirelessConfigured = true
                    )
                )
                recordStatus(status, elapsedMs(started))
                return status
            }
        }

        val status = LocalAdbStatus(
            ready = false,
            transport = LocalAdbTransportKind.NONE,
            directPort = directPort,
            wirelessPort = LocalAdbSettings.getWirelessConnectPort(app).takeIf { it > 0 },
            wirelessConfigured = wirelessConfigured,
            message = LocalAdbPolicy.formatStatusSummary(
                ready = false,
                transport = LocalAdbTransportKind.NONE,
                directPort = directPort,
                matchedChannel = null,
                wirelessPort = null,
                wirelessConfigured = wirelessConfigured
            )
        )
        recordStatus(status, elapsedMs(started))
        return status
    }

    internal fun probeDirectCandidate(
        context: Context,
        port: Int,
        timeoutMs: Int = DEFAULT_PROBE_TIMEOUT_MS
    ): Pair<LocalAdbCandidate?, Int> {
        val app = context.applicationContext
        val generation = probeGeneration.get()
        val networks = runCatching { AndroidAdbSubnetSource(app).connectedNetworks() }.getOrDefault(emptyList())
        val candidates = LocalAdbPolicy.buildCandidates(port, networks)
        for (candidate in candidates) {
            if (probeGeneration.get() != generation || Thread.currentThread().isInterrupted) break
            if (canConnectTcp(candidate.host, candidate.port, candidate.interfaceIndex, timeoutMs)) {
                return candidate to candidates.size
            }
        }
        return null to candidates.size
    }

    fun discoverLocalWirelessServices(
        context: Context,
        timeoutMs: Long = 2_600L
    ): LocalWirelessDiscoveryResult {
        val app = context.applicationContext
        ToolboxDiagnostics.initialize(app)
        val manager = app.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return LocalWirelessDiscoveryResult(emptyList(), emptyList())
        val networks = runCatching { AndroidAdbSubnetSource(app).connectedNetworks() }.getOrDefault(emptyList())
        val pairingMap = ConcurrentHashMap<String, LocalWirelessEndpoint>()
        val connectMap = ConcurrentHashMap<String, LocalWirelessEndpoint>()
        val seenServices = ConcurrentHashMap.newKeySet<String>()
        val activeResolvers = ConcurrentHashMap.newKeySet<NsdManager.ResolveListener>()
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceIn(800L, 6_000L))

        val serviceTypes = listOf(
            "_adb-tls-pairing._tcp." to true,
            "_adb-tls-connect._tcp." to false
        )

        try {
            serviceTypes.forEach { (serviceType, isPairing) ->
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(type: String) = Unit
                    override fun onDiscoveryStopped(type: String) = Unit
                    override fun onStartDiscoveryFailed(type: String, errorCode: Int) = Unit
                    override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit

                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        val name = serviceInfo.serviceName?.takeIf { it.isNotBlank() } ?: return
                        if (!seenServices.add("$serviceType|$name")) return
                        val resolver = object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                activeResolvers.remove(this)
                                seenServices.remove("$serviceType|$name")
                            }

                            override fun onServiceResolved(info: NsdServiceInfo) {
                                activeResolvers.remove(this)
                                val port = info.port
                                if (port !in 1..65535) return
                                val addresses = if (Build.VERSION.SDK_INT >= 34) {
                                    info.hostAddresses.orEmpty()
                                } else {
                                    listOfNotNull(info.host)
                                }
                                val matchedOwnHost = addresses.mapNotNull { it.hostAddress }
                                    .firstOrNull { addr -> LocalAdbPolicy.isOwnHostAddress(addr, networks) }
                                    ?: if (canConnectTcp("127.0.0.1", port, 0, 250)) "127.0.0.1" else return
                                val preferredHost = if (canConnectTcp("127.0.0.1", port, 0, 250)) {
                                    "127.0.0.1"
                                } else {
                                    matchedOwnHost.substringBefore('%')
                                }
                                val endpoint = LocalWirelessEndpoint(
                                    host = preferredHost,
                                    port = port,
                                    serviceName = name.take(80),
                                    isPairing = isPairing
                                )
                                val targetMap = if (isPairing) pairingMap else connectMap
                                targetMap["$preferredHost:$port"] = endpoint
                            }
                        }
                        if (Build.VERSION.SDK_INT >= 34) activeResolvers.add(resolver)
                        runCatching {
                            if (Build.VERSION.SDK_INT >= 34) {
                                manager.resolveService(serviceInfo, app.mainExecutor, resolver)
                            } else {
                                @Suppress("DEPRECATION")
                                manager.resolveService(serviceInfo, resolver)
                            }
                        }.onFailure {
                            activeResolvers.remove(resolver)
                            seenServices.remove("$serviceType|$name")
                        }
                    }

                    override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                        val name = serviceInfo.serviceName ?: return
                        seenServices.remove("$serviceType|$name")
                    }
                }
                listeners += listener
                runCatching {
                    manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                }
            }

            while (System.nanoTime() < deadline) {
                if (Thread.currentThread().isInterrupted) break
                Thread.sleep(100L)
            }
        } finally {
            if (Build.VERSION.SDK_INT >= 34) {
                activeResolvers.forEach { resolver -> runCatching { manager.stopServiceResolution(resolver) } }
            }
            listeners.forEach { listener -> runCatching { manager.stopServiceDiscovery(listener) } }
        }

        val pairing = pairingMap.values.sortedBy { it.port }
        val connect = connectMap.values.sortedBy { it.port }
        ToolboxDiagnostics.event(
            MODULE,
            "wireless_discover",
            DiagnosticResult.SUCCESS,
            "扫描本机无线调试服务；配对端口数=${pairing.size}；连接端口数=${connect.size}"
        )
        return LocalWirelessDiscoveryResult(pairingEndpoints = pairing, connectEndpoints = connect)
    }

    fun pairLocalWireless(
        context: Context,
        port: Int,
        pairingCode: CharArray,
        host: String? = null
    ): Result<String> {
        val app = context.applicationContext
        ToolboxDiagnostics.initialize(app)
        return try {
            require(port in 1..65535) { "配对端口应在 1–65535 之间" }
            val codeText = String(pairingCode)
            require(codeText.matches(Regex("\\d{6}"))) { "请输入 6 位数字配对码" }
            val candidates = localWirelessHosts(app, host)
            val adbServer = server(app)
            var pairedHost: String? = null
            var lastReason = "配对未完成，请核对系统显示的配对码与端口"
            for (candidateHost in candidates) {
                if (!canConnectTcp(candidateHost, port, 0, 500)) continue
                val address = LocalAdbPolicy.formatSocketAddress(candidateHost, port)
                val result = adbServer.run(
                    arguments = listOf("pair", address),
                    stdin = pairingCode.copyOf(),
                    timeoutSeconds = 25
                )
                if (result.exitCode == 0 && result.output.contains("Successfully paired", ignoreCase = true)) {
                    pairedHost = candidateHost
                    break
                }
                if (result.output.isNotBlank()) {
                    lastReason = "配对失败，请确认本机无线调试仍开启且配对码未过期"
                }
            }
            val matchedHost = pairedHost ?: throw IllegalStateException(lastReason)
            LocalAdbSettings.setWirelessEnabled(app, true)
            LocalAdbSettings.setWirelessHost(app, matchedHost)
            invalidateWirelessCache()
            // 配对成功后自动尝试发现并连接本机连接端口
            val connectedSerial = tryEnsureWirelessConnected(app, allowNsdScan = true, scanTimeoutMs = 2_200L)
            ToolboxDiagnostics.event(
                MODULE,
                "wireless_pair",
                DiagnosticResult.SUCCESS,
                "本机无线调试配对成功；自动连接=${connectedSerial != null}"
            )
            Result.success(
                if (connectedSerial != null) {
                    "配对成功，并已自动连接本机无线调试"
                } else {
                    "配对成功，请点击「连接无线调试」或填写连接端口"
                }
            )
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            ToolboxDiagnostics.eventChain(MODULE, "wireless_pair", "本机无线调试配对失败", error)
            Result.failure(IllegalStateException(error.message ?: "无线配对失败", error))
        } finally {
            pairingCode.fill('\u0000')
        }
    }

    fun connectLocalWireless(
        context: Context,
        port: Int,
        host: String? = null
    ): Result<LocalAdbStatus> {
        val app = context.applicationContext
        ToolboxDiagnostics.initialize(app)
        return runCatching {
            require(port in 1..65535) { "无线调试连接端口应在 1–65535 之间" }
            val serial = connectWirelessTarget(app, port, host)
                ?: throw IllegalStateException("无法连接本机无线调试端口 $port，请确认「无线调试」已开启且本机已完成配对")
            LocalAdbSettings.setWirelessEnabled(app, true)
            LocalAdbSettings.setWirelessConnectPort(app, port)
            val boundHost = serial.substringBeforeLast(':').removeSurrounding("[", "]")
            if (boundHost.isNotBlank()) LocalAdbSettings.setWirelessHost(app, boundHost)
            lastVerifiedWirelessSerial = serial
            lastWirelessCheckElapsedMs = android.os.SystemClock.elapsedRealtime()
            val status = LocalAdbStatus(
                ready = true,
                transport = LocalAdbTransportKind.WIRELESS_DEBUG,
                directPort = LocalAdbSettings.getPort(app),
                matchedChannel = "wireless_debug",
                wirelessPort = port,
                wirelessConfigured = true,
                message = LocalAdbPolicy.formatStatusSummary(
                    ready = true,
                    transport = LocalAdbTransportKind.WIRELESS_DEBUG,
                    directPort = LocalAdbSettings.getPort(app),
                    matchedChannel = "wireless_debug",
                    wirelessPort = port,
                    wirelessConfigured = true
                )
            )
            recordStatus(status, 0L)
            ToolboxDiagnostics.event(MODULE, "wireless_connect", DiagnosticResult.SUCCESS, "本机无线调试已连接")
            status
        }.onFailure { error ->
            if (error is CancellationException) throw error
            ToolboxDiagnostics.eventChain(MODULE, "wireless_connect", "连接本机无线调试失败", error)
        }
    }

    fun <T> runSession(
        context: Context,
        portOverride: Int? = null,
        verification: CharArray? = null,
        block: (LocalShellSession) -> T
    ): T {
        val app = context.applicationContext
        ToolboxDiagnostics.initialize(app)
        val directPort = portOverride ?: LocalAdbSettings.getPort(app)
        try {
            val (directCandidate, candidateCount) = probeDirectCandidate(app, directPort, DEFAULT_PROBE_TIMEOUT_MS)
            var directFailureToRethrow: Throwable? = null
            var fallbackWireless = false

            if (directCandidate != null) {
                val wirelessEnabled = LocalAdbSettings.isWirelessEnabled(app)
                val directOutcome = withDirectSessionLock {
                    val endpoint = AdbEndpoint(
                        host = directCandidate.host,
                        port = directCandidate.port,
                        kind = AdbServiceKind.LEGACY,
                        interfaceIndex = directCandidate.interfaceIndex
                    )
                    val keyDir = File(app.filesDir, "adb/l06-keys")
                    val client = L06AdbClient(
                        endpoint = endpoint,
                        network = null,
                        keyDirectory = keyDir,
                        selected = { true },
                        currentSession = { 1L },
                        connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS
                    )
                    var directEstablished = false
                    activeShellClients.add(client)
                    try {
                        client.connect(1L)
                        client.authorizeShell(
                            verification = verification?.copyOf(),
                            autoSubmitDefaultOnPrompt = true
                        )
                        directEstablished = true
                        clearDirectHandshakeFailure()
                        val session = object : LocalShellSession {
                            override val transport: LocalAdbTransportKind = LocalAdbTransportKind.DIRECT_5555

                            override fun exec(command: String, timeoutMs: Int): LocalShellResult =
                                client.execShell(
                                    command,
                                    timeoutMs = timeoutMs,
                                    verification = null,
                                    autoSubmitDefaultOnPrompt = false
                                )

                            override fun stream(command: String, timeoutMs: Int, onLine: (String) -> Unit): Int =
                                client.streamShell(
                                    command,
                                    timeoutMs = timeoutMs,
                                    verification = null,
                                    autoSubmitDefaultOnPrompt = false,
                                    onLine = onLine
                                )
                        }
                        Result.success(block(session))
                    } catch (directError: Throwable) {
                        if (directEstablished || directError is CancellationException) {
                            throw directError
                        }
                        if (portOverride == null && LocalAdbPolicy.shouldFallbackDirectToWireless(
                                directEstablished = false,
                                wirelessEnabled = wirelessEnabled,
                                error = directError
                            )
                        ) {
                            markDirectHandshakeFailed()
                            ToolboxDiagnostics.eventChain(
                                MODULE,
                                "direct_session_fallback",
                                "本机直连握手或认证失败，尝试降级本机无线调试",
                                directError
                            )
                            Result.failure(directError)
                        } else {
                            throw directError
                        }
                    } finally {
                        activeShellClients.remove(client)
                        runCatching { client.close() }
                    }
                }
                if (directOutcome.isSuccess) {
                    return directOutcome.getOrThrow()
                }
                directFailureToRethrow = directOutcome.exceptionOrNull()
                fallbackWireless = true
            }

            if (fallbackWireless || LocalAdbSettings.isWirelessEnabled(app)) {
                val serial = tryEnsureWirelessConnected(app, allowNsdScan = false, scanTimeoutMs = 1_500L)
                    ?: tryEnsureWirelessConnected(app, allowNsdScan = true, scanTimeoutMs = 2_000L)
                if (serial != null) {
                    if (directFailureToRethrow != null) {
                        ToolboxDiagnostics.event(
                            MODULE,
                            "direct_session_fallback_ok",
                            DiagnosticResult.SUCCESS,
                            "本机直连降级至无线调试成功"
                        )
                    }
                    val adbServer = server(app)
                    val session = WirelessShellSession(adbServer, serial)
                    return block(session)
                }
            }

            if (directFailureToRethrow != null) {
                throw directFailureToRethrow
            }
            throw LocalAdbUnavailableException(
                LocalAdbPolicy.formatProbeSummary(false, directPort, null, candidateCount)
            )
        } finally {
            verification?.fill('\u0000')
        }
    }

    fun execShell(
        context: Context,
        command: String,
        timeoutMs: Int = 15_000,
        portOverride: Int? = null,
        verification: CharArray? = null
    ): LocalShellResult = runSession(context, portOverride, verification) { session ->
        session.exec(command, timeoutMs)
    }

    fun streamShell(
        context: Context,
        command: String,
        timeoutMs: Int = 20_000,
        portOverride: Int? = null,
        verification: CharArray? = null,
        onLine: (String) -> Unit
    ): Int = runSession(context, portOverride, verification) { session ->
        session.stream(command, timeoutMs, onLine)
    }

    internal fun installOverWireless(
        context: Context,
        apkFile: File,
        relaunchComponent: String?,
        onStage: (String) -> Unit
    ): LocalAdbInstallResult {
        val app = context.applicationContext
        val serial = tryEnsureWirelessConnected(app, allowNsdScan = true, scanTimeoutMs = 2_000L)
            ?: throw LocalAdbUnavailableException("本机无线调试未就绪")
        val wirelessPort = LocalAdbSettings.getWirelessConnectPort(app).takeIf { it > 0 }
            ?: serial.substringAfterLast(':').toIntOrNull()
            ?: 0
        val adbServer = server(app)
        val remoteTmp = "/data/local/tmp/deepal-toolbox-${UUID.randomUUID().toString().replace("-", "")}.apk"
        var transferDone = false
        var cleanupHandled = false
        try {
            onStage("正在通过本机无线调试上传安装包…")
            val pushRes = adbServer.run(
                arguments = listOf("-s", serial, "push", apkFile.absolutePath, remoteTmp),
                timeoutSeconds = 120,
                redactOutput = false
            )
            if (pushRes.exitCode != 0) {
                throw LocalAdbUnavailableException("本机无线调试推送 APK 失败")
            }
            transferDone = true
            onStage("正在通过本机无线调试安装应用…")
            val installCmd = LocalAdbPolicy.buildInstallCommand(remoteTmp, relaunchComponent)
            if (relaunchComponent != null) {
                cleanupHandled = true
                ToolboxDiagnostics.eventSync(
                    MODULE,
                    "wireless_install_commit",
                    DiagnosticResult.START,
                    "通过本机无线调试提交自更新安装；relaunch=true"
                )
                ToolboxDiagnostics.flush(500L)
            }
            val shellRes = WirelessShellSession(adbServer, serial).exec(installCmd, timeoutMs = 180_000)
            val combined = shellRes.stdout + "\n" + shellRes.stderr
            if (!AdbNetworkPolicy.isExplicitSuccess(combined, shellRes.exitCode)) {
                val failureCode = LocalAdbPolicy.extractPackageFailureCode(combined)
                if (failureCode != null) {
                    throw LocalAdbPackageRejectedException(
                        LocalAdbPolicy.describePackageFailure(failureCode),
                        failureCode
                    )
                }
                throw IllegalStateException("设备未返回 Success 安装标记。")
            }
            return LocalAdbInstallResult(
                matchedKind = "wireless_debug",
                port = wirelessPort,
                selfUpdate = relaunchComponent != null,
                relaunchScheduled = relaunchComponent != null,
                message = if (relaunchComponent != null) {
                    "已通过本机无线调试完成安装，即将重新打开工具箱"
                } else {
                    "已通过本机无线调试完成安装"
                }
            )
        } finally {
            if (transferDone && !cleanupHandled) {
                runCatching {
                    adbServer.run(listOf("-s", serial, "shell", "rm -f -- '$remoteTmp'"), timeoutSeconds = 5)
                }
            }
        }
    }

    internal fun tryEnsureWirelessConnected(
        context: Context,
        allowNsdScan: Boolean,
        scanTimeoutMs: Long
    ): String? {
        val app = context.applicationContext
        val savedPort = LocalAdbSettings.getWirelessConnectPort(app)
        val savedHost = LocalAdbSettings.getWirelessHost(app).ifBlank { null }
        val now = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)
        val cachedSerial = lastVerifiedWirelessSerial
        if (!allowNsdScan && cachedSerial != null && savedPort in 1..65535 &&
            (now - lastWirelessCheckElapsedMs) in 0L..4_000L
        ) {
            val hostPart = cachedSerial.substringBeforeLast(':').removeSurrounding("[", "]")
            val portPart = cachedSerial.substringAfterLast(':').toIntOrNull()
            if (hostPart.isNotBlank() && portPart == savedPort && canConnectTcp(hostPart, portPart, 0, 250)) {
                return cachedSerial
            }
            invalidateWirelessCache()
        }
        if (savedPort in 1..65535) {
            val serial = connectWirelessTarget(app, savedPort, savedHost)
            if (serial != null) {
                lastVerifiedWirelessSerial = serial
                lastWirelessCheckElapsedMs = now
                return serial
            }
        }
        if (!allowNsdScan) return null
        val discovery = discoverLocalWirelessServices(app, timeoutMs = scanTimeoutMs)
        for (endpoint in discovery.connectEndpoints) {
            val serial = connectWirelessTarget(app, endpoint.port, endpoint.host)
            if (serial != null) {
                LocalAdbSettings.setWirelessEnabled(app, true)
                LocalAdbSettings.setWirelessConnectPort(app, endpoint.port)
                LocalAdbSettings.setWirelessHost(app, endpoint.host)
                lastVerifiedWirelessSerial = serial
                lastWirelessCheckElapsedMs = now
                return serial
            }
        }
        invalidateWirelessCache()
        return null
    }

    private fun connectWirelessTarget(context: Context, port: Int, preferredHost: String?): String? {
        val adbServer = server(context)
        val hosts = localWirelessHosts(context, preferredHost)
        for (host in hosts) {
            if (!canConnectTcp(host, port, 0, 450)) continue
            val serial = LocalAdbPolicy.formatSocketAddress(host, port)
            val stateCheck = runCatching {
                adbServer.run(listOf("-s", serial, "get-state"), timeoutSeconds = 4)
            }.getOrNull()
            if (stateCheck?.exitCode == 0 && stateCheck.output.trim() == "device") {
                val proof = runCatching {
                    adbServer.run(listOf("-s", serial, "shell", "true"), timeoutSeconds = 4)
                }.getOrNull()
                if (proof?.exitCode == 0) return serial
            }
            val connRes = runCatching {
                adbServer.run(listOf("connect", serial), timeoutSeconds = 6)
            }.getOrNull() ?: continue
            if (connRes.exitCode != 0) continue
            val afterState = runCatching {
                adbServer.run(listOf("-s", serial, "get-state"), timeoutSeconds = 4)
            }.getOrNull()
            if (afterState?.exitCode == 0 && afterState.output.trim() == "device") {
                val proof = runCatching {
                    adbServer.run(listOf("-s", serial, "shell", "true"), timeoutSeconds = 4)
                }.getOrNull()
                if (proof?.exitCode == 0) return serial
            }
        }
        return null
    }

    private fun localWirelessHosts(context: Context, preferredHost: String?): List<String> {
        val result = LinkedHashSet<String>()
        preferredHost?.trim()?.removeSurrounding("[", "]")?.substringBefore('%')
            ?.takeIf { it.isNotEmpty() }?.let { result += it }
        result += "127.0.0.1"
        val networks = runCatching { AndroidAdbSubnetSource(context).connectedNetworks() }.getOrDefault(emptyList())
        networks.forEach { net ->
            net.addresses.forEach { local ->
                val raw = local.host.substringBefore('%')
                val parsed = AdbIpLiteralParser.parseNumeric(raw)
                if (parsed is Inet4Address && !parsed.isLoopbackAddress && !parsed.isLinkLocalAddress) {
                    result += raw
                }
            }
        }
        return result.toList()
    }

    private fun canConnectTcp(host: String, port: Int, interfaceIndex: Int, timeoutMs: Int): Boolean {
        val socket = Socket()
        activeProbeSockets.add(socket)
        return try {
            val addr = AdbNetworkPolicy.numericAddress(host, interfaceIndex)
            socket.connect(InetSocketAddress(addr, port), timeoutMs)
            true
        } catch (_: Throwable) {
            false
        } finally {
            activeProbeSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun recordStatus(status: LocalAdbStatus, elapsedMs: Long) {
        cachedStatus = status
        val sig = "${status.ready}|${status.transport.name}|${status.directPort}|${status.matchedChannel}|${status.wirelessPort}|${status.wirelessConfigured}"
        if (sig == lastStatusSignature) return
        lastStatusSignature = sig
        ToolboxDiagnostics.event(
            MODULE,
            "runtime_status",
            if (status.ready) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "ready=${status.ready} transport=${status.transport.name} port=${status.directPort} wireless=${status.wirelessConfigured} elapsed_ms=$elapsedMs"
        )
    }

    private fun elapsedMs(startedNanos: Long): Long =
        TimeUnit.NANOSECONDS.toMillis((System.nanoTime() - startedNanos).coerceAtLeast(0L))

    private class WirelessShellSession(
        private val server: PrivateAdbServer,
        private val serial: String
    ) : LocalShellSession {
        override val transport: LocalAdbTransportKind = LocalAdbTransportKind.WIRELESS_DEBUG

        override fun exec(command: String, timeoutMs: Int): LocalShellResult {
            val out = StringBuilder()
            val code = stream(command, timeoutMs) { line ->
                if (out.isNotEmpty()) out.append('\n')
                out.append(line)
            }
            return LocalShellResult(
                exitCode = code,
                stdout = out.toString().trimEnd('\n'),
                transport = transport
            )
        }

        override fun stream(command: String, timeoutMs: Int, onLine: (String) -> Unit): Int {
            val token = UUID.randomUUID().toString().replace("-", "")
            val startMarker = "__DEEPAL_S_$token"
            val endMarker = "__DEEPAL_E_$token"
            val wrapped = LocalAdbPolicy.buildMarkedShellCommand(command, startMarker, endMarker).trimEnd('\n')
            val timeoutSec = ((timeoutMs + 999) / 1000L).coerceAtLeast(3L)
            var capturing = false
            var exitCode: Int? = null
            val rawExit = server.stream(
                arguments = listOf("-s", serial, "shell", wrapped),
                timeoutSeconds = timeoutSec,
                redactOutput = false
            ) { rawLine ->
                val clean = rawLine.trimEnd('\r')
                if (!capturing) {
                    if (clean == startMarker) capturing = true
                    return@stream
                }
                if (exitCode != null) return@stream
                if (clean.startsWith("$endMarker:")) {
                    exitCode = clean.substring(endMarker.length + 1).trim().toIntOrNull()
                } else {
                    onLine(clean)
                }
            }
            return exitCode ?: if (rawExit == 0) 0 else rawExit
        }
    }
}
