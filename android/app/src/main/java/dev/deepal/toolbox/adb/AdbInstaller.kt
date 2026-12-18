package dev.deepal.toolbox.adb

import android.content.Context
import android.net.ConnectivityManager
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit

class AdbInstaller private constructor(
    private val app: Context?,
    private val discovery: AdbDiscoveryPort,
    private val subnetSource: AdbSubnetSource,
    initialMode: AdbMode,
    private val diagnostic: AdbDiagnosticSink,
    private val keyDirectory: File,
    private val l06ClientFactory: ((AdbEndpoint, () -> Boolean, () -> Long, (() -> Unit)?) -> L06AdbClient)?
) {
    constructor(
        context: Context,
        discovery: AdbDiscoveryPort = AdbDiscovery(context),
        subnetSource: AdbSubnetSource = AndroidAdbSubnetSource(context),
        initialMode: AdbMode = AdbMode.STANDARD,
        diagnostic: AdbDiagnosticSink = AdbDiagnosticSink { record ->
            ToolboxDiagnostics.event("adb", record.stage,
                if (record.result == "success") DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                record.format())
        }
    ) : this(context.applicationContext, discovery, subnetSource, initialMode, diagnostic,
        File(context.applicationContext.filesDir, "adb/l06-keys"), null)

    internal constructor(
        keyDirectory: File,
        discovery: AdbDiscoveryPort,
        subnetSource: AdbSubnetSource,
        initialMode: AdbMode = AdbMode.L06_COMPATIBLE,
        diagnostic: AdbDiagnosticSink = AdbDiagnosticSink { },
        l06ClientFactory: (AdbEndpoint, () -> Boolean, () -> Long, (() -> Unit)?) -> L06AdbClient
    ) : this(null, discovery, subnetSource, initialMode, diagnostic, keyDirectory, l06ClientFactory)

    private val serverHolder = lazy { PrivateAdbServer(checkNotNull(app)) }
    private val server by serverHolder
    private fun cancelCommands() { if (serverHolder.isInitialized()) server.cancelCommands() }
    private val verificationScope = AdbVerificationScope()
    private val selectedSessionId = java.util.concurrent.atomic.AtomicLong(0)
    private val operationLock = AdbOperationLock()
    private val operationLockOwner = Any()
    @Volatile private var connected: AdbEndpoint? = null
    @Volatile private var connectionMode: AdbMode = initialMode
    @Volatile private var l06Session: L06AdbClient? = null
    @Volatile private var standardRelay: AdbNetworkRelay? = null
    @Volatile private var connectingSession: L06AdbClient? = null
    @Volatile private var connectingRelay: AdbNetworkRelay? = null
    @Volatile private var selectedCandidate: AdbEndpoint? = null
    @Volatile private var selectedNetwork: AdbLanNetwork? = null

    private fun sessionIsCurrent(sessionId: Long, endpoint: AdbEndpoint, mode: AdbMode): Boolean =
        AdbSessionCommitPolicy.mayPublishConnection(
            sessionId, selectedSessionId.get(), endpoint, selectedCandidate, mode, connectionMode
        )

    private fun requireCurrentSession(sessionId: Long, endpoint: AdbEndpoint, mode: AdbMode) {
        check(sessionIsCurrent(sessionId, endpoint, mode)) { "所选设备或连接模式已变化。" }
    }

    fun select(endpoint: AdbEndpoint?) {
        if (selectedCandidate != endpoint) {
            selectedSessionId.incrementAndGet()
            disconnect()
        }
        selectedCandidate = endpoint
        selectedNetwork = null
    }

    fun selectManual(host: String, port: Int, kind: AdbServiceKind, allConnectedNetworks: Boolean): AdbEndpoint {
        val networks = AdbNetworkPolicy.searchNetworks(subnetSource.connectedNetworks(), allConnectedNetworks)
        val endpoint = AdbNetworkPolicy.manualEndpoint(host, port, kind, networks)
        if (selectedCandidate != endpoint) {
            selectedSessionId.incrementAndGet()
            disconnect()
        }
        selectedCandidate = endpoint
        selectedNetwork = networks.singleOrNull { network ->
            (endpoint.networkId != 0L && network.id == endpoint.networkId) ||
                endpoint.networkId == 0L && AdbNetworkPolicy.candidateBelongsTo(endpoint, listOf(network), allConnected = true)
        }
        return endpoint
    }

    fun selectManualCandidate(endpoint: AdbEndpoint, allConnectedNetworks: Boolean) {
        val networks = AdbNetworkPolicy.searchNetworks(subnetSource.connectedNetworks(), allConnectedNetworks)
        require(AdbNetworkPolicy.candidateBelongsTo(endpoint, networks, allConnected = true)) {
            "所选设备不属于当前搜索范围内的已连接局域网。"
        }
        val owner = networks.single { it.id == endpoint.networkId }
        selectCandidate(endpoint, owner)
    }

    fun selectManualPairingEndpoint(host: String, portText: String, allConnectedNetworks: Boolean): AdbEndpoint {
        val port = portText.trim().toIntOrNull()
            ?: throw IllegalArgumentException("请填写设备当前显示的配对端口。")
        val endpoint = selectManual(host, port, AdbServiceKind.PAIRING, allConnectedNetworks)
        return endpoint
    }

    fun resolveManualEndpoint(host: String, portText: String, mode: AdbMode, allConnectedNetworks: Boolean): AdbEndpoint {
        val typedPort = portText.trim().toIntOrNull()
        val allowedKinds = if (mode == AdbMode.L06_COMPATIBLE) listOf(AdbServiceKind.LEGACY)
            else listOf(AdbServiceKind.TLS_CONNECT, AdbServiceKind.LEGACY)
        val candidate = if (typedPort == null && mode == AdbMode.STANDARD) {
            discover(allConnectedNetworks, mode = mode).firstOrNull { endpoint ->
                endpoint.host == host.trim() && endpoint.kind in allowedKinds && endpointBelongsToSelectedNetwork(endpoint, allConnectedNetworks)
            }
        } else null
        val resolved = candidate ?: selectManual(
            host, AdbManualPortPolicy.resolve(typedPort), allowedKinds.last(), allConnectedNetworks
        )
        val knownNetwork = AdbNetworkPolicy.searchNetworks(subnetSource.connectedNetworks(), allConnectedNetworks)
            .firstOrNull { it.id == resolved.networkId }
        selectCandidate(resolved, knownNetwork)
        return resolved
    }

    fun currentEndpoint(): AdbEndpoint? = connected
    fun selectedEndpoint(): AdbEndpoint? = selectedCandidate
    fun currentMode(): AdbMode = connectionMode
    fun isConnected(): Boolean = connected != null
    fun isOperationInProgress(): Boolean = operationLock.isBusyFor(operationLockOwner) ||
        connectingSession?.isInstallInProgress() == true || l06Session?.isInstallInProgress() == true

    fun awaitOperationEnd(timeoutMs: Long = 10_000): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0))
        while (isOperationInProgress() && System.nanoTime() < deadline) Thread.sleep(25)
        return !isOperationInProgress()
    }
    fun connectedNetworks(): List<AdbLanNetwork> = subnetSource.connectedNetworks()
    fun endpointBelongsToSelectedNetwork(endpoint: AdbEndpoint, allConnectedNetworks: Boolean): Boolean {
        val networks = AdbNetworkPolicy.searchNetworks(subnetSource.connectedNetworks(), allConnectedNetworks)
        return AdbNetworkPolicy.candidateBelongsTo(endpoint, networks, allConnected = true)
    }
    fun discoverUsesCurrentNetworkFallback(allConnectedNetworks: Boolean): Boolean =
        allConnectedNetworks && android.os.Build.VERSION.SDK_INT < 33

    fun discoverableNetworkSummary(allConnectedNetworks: Boolean): String =
        AdbNetworkPolicy.describeNetworks(subnetSource.connectedNetworks(), allConnectedNetworks)

    fun discover(
        allConnectedNetworks: Boolean,
        timeoutMs: Long? = null,
        mode: AdbMode = connectionMode,
        onProgress: AdbDiscoveryListener? = null
    ): List<AdbEndpoint> {
        val started = System.nanoTime()
        val effectiveTimeoutMs = timeoutMs ?: if (mode == AdbMode.L06_COMPATIBLE) 8_000L else 4_500L
        val effectiveMode = when {
            discoverUsesCurrentNetworkFallback(allConnectedNetworks) -> "current_network_compat_${mode.name.lowercase()}"
            allConnectedNetworks -> "all_connected_${mode.name.lowercase()}"
            else -> "current_network_${mode.name.lowercase()}"
        }
        val metrics = java.util.concurrent.atomic.AtomicReference("")
        var networkCount = 0
        return try {
            val networks = AdbNetworkPolicy.searchNetworks(subnetSource.connectedNetworks(), allConnectedNetworks)
            networkCount = networks.size
            discovery.discover(networks, effectiveTimeoutMs, mode, onProgress) { metricText ->
                metrics.set(metricText)
            }
                .filter { AdbNetworkPolicy.candidateBelongsTo(it, networks, allConnected = true) }
                .take(AdbNetworkPolicy.MAX_CANDIDATES)
                .also {
                    diagnostic.record(
                        AdbDiagnosticRecord("discovery", "success", effectiveMode, it.size, elapsed(started), detail = metrics.get())
                    )
                }
        } catch (error: Throwable) {
            diagnostic.record(
                AdbDiagnosticRecord(
                    "discovery", "failure", effectiveMode, 0, elapsed(started),
                    error.javaClass.simpleName, detail = metrics.get().ifBlank { "nets=$networkCount" }
                )
            )
            throw error
        }
    }

    fun selectCandidate(endpoint: AdbEndpoint, network: AdbLanNetwork? = null) {
        if (selectedCandidate != endpoint) {
            selectedSessionId.incrementAndGet()
            disconnect()
        }
        selectedCandidate = endpoint
        selectedNetwork = network
    }

    fun pair(endpoint: AdbEndpoint, pairingCode: String, allConnectedNetworks: Boolean = false): String {
        require(selectedCandidate == endpoint) { "请先在无线调试搜索结果中选择这台设备。" }
        require(endpointBelongsToSelectedNetwork(endpoint, allConnectedNetworks)) { "所选配对设备不属于当前搜索范围。" }
        endpoint.validatePairTarget()
        require(pairingCode.matches(Regex("\\d{6}"))) { "请输入设备当前显示的 6 位配对码。" }
        val relay = createRelay(endpoint)
        val started = System.nanoTime()
        val pairingCodeChars = pairingCode.toCharArray()
        return try {
            val result = server.run(listOf("pair", relay.localAddress), pairingCodeChars, timeoutSeconds = 60)
            if (result.exitCode != 0 || !result.output.contains("Successfully paired", ignoreCase = true)) {
                throw IllegalStateException("配对未完成，请核对设备显示的配对码和配对端口。")
            }
            diagnostic.record(AdbDiagnosticRecord("pair", "success", "standard", 1, elapsed(started)))
            endpoint.host
        } catch (error: Throwable) {
            diagnostic.record(AdbDiagnosticRecord("pair", "failure", "standard", 0, elapsed(started), error.javaClass.simpleName))
            throw IllegalStateException("配对未完成，请核对设备显示的配对码和配对端口。")
        } finally {
            pairingCodeChars.fill('\u0000')
            relay.close()
        }
    }

    fun connect(endpoint: AdbEndpoint, requestedMode: AdbMode) {
        connect(endpoint, requestedMode, null)
    }

    fun connect(endpoint: AdbEndpoint, requestedMode: AdbMode, onAwaitingDeviceAuth: (() -> Unit)?) {
        connect(endpoint, requestedMode, onAwaitingDeviceAuth, isCancelled = { false })
    }

    internal fun connect(endpoint: AdbEndpoint, requestedMode: AdbMode, onAwaitingDeviceAuth: (() -> Unit)?, isCancelled: () -> Boolean) {
        check(operationLock.tryBegin(operationLockOwner)) { "另一项 ADB 操作仍在结束。" }
        var localRelay: AdbNetworkRelay? = null
        var localSession: L06AdbClient? = null
        var sessionId = -1L
        try {
            check(!isCancelled()) { "车机连接已取消。" }
            require(selectedCandidate == endpoint) { "请先显式选中自己的设备，不能自动尝试其他候选。" }
            require(endpoint.kind != AdbServiceKind.PAIRING) { "配对端口不能用于连接或安装。" }
            endpoint.validateConnectTarget()
            require(connectionMode == requestedMode) { "连接模式已改变，请重新发起连接。" }
            val currentNetwork = selectedNetwork
            sessionId = selectedSessionId.get()
            val requestedModeBeforeConnect = connectionMode
            disconnect()
            requireCurrentSession(sessionId, endpoint, requestedMode)
            val possibleNetworks = AdbNetworkPolicy.searchNetworks(subnetSource.connectedNetworks(), allConnected = true)
            val matchingNetworkIds = if (endpoint.networkId != 0L) possibleNetworks.map { it.id }
                else possibleNetworks.filter { network ->
                    currentNetwork?.id == network.id || currentNetwork == null && AdbNetworkPolicy.candidateBelongsTo(
                        endpoint, listOf(network), allConnected = true
                    )
                }.map { it.id }
            val selectedNetworkId = AdbNetworkRoutePolicy.selectedNetworkId(endpoint, matchingNetworkIds)
                ?: throw IllegalStateException("无法唯一确认所选设备所在网络，请仅连接一个匹配的网络。")
            selectedNetwork = possibleNetworks.singleOrNull { it.id == selectedNetworkId }
                ?: throw IllegalStateException("所选设备对应网络已断开，请重新搜索并选择。")
            verificationScope.connect(endpoint, requestedMode)
            val started = System.nanoTime()
            AdbConnectionTransaction.connect(
                endpoint = endpoint,
                requestedMode = requestedMode,
                isCurrent = { !isCancelled() && sessionIsCurrent(sessionId, endpoint, requestedMode) },
                connectStandard = {
                    createRelay(endpoint).also { relay ->
                        localRelay = relay
                        connectingRelay = relay
                    }
                },
                connectL06 = {
                    require(endpoint.kind == AdbServiceKind.LEGACY) { "L06 兼容模式仅支持传统 ADB 连接端口。" }
                    val selected = selectedNetwork
                    val network = if (l06ClientFactory == null && selected != null && selected.isSystemNetwork) {
                        val connectivity = app?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                        connectivity?.allNetworks?.firstOrNull { candidateNetwork -> candidateNetwork.networkHandle == selected.id }
                            ?: throw IllegalStateException("所选设备对应网络已断开，请重新选择。")
                    } else null
                    val localBindAddr = if (l06ClientFactory == null && selected != null && !selected.isSystemNetwork) {
                        val targetInet = AdbNetworkPolicy.numericAddress(endpoint.host, endpoint.interfaceIndex)
                        AdbNetworkPolicy.localBindAddress(selected, targetInet)
                            ?: throw IllegalStateException("所选热点网络已断开或地址不匹配，请重新选择。")
                    } else null
                    val stillSelected = { !isCancelled() && selectedCandidate == endpoint && selectedSessionId.get() == sessionId }
                    val sessionGeneration = { selectedSessionId.get() }
                    (l06ClientFactory?.invoke(endpoint, stillSelected, sessionGeneration, onAwaitingDeviceAuth) ?: L06AdbClient(
                        endpoint,
                        network,
                        keyDirectory,
                        selected = stillSelected,
                        currentSession = sessionGeneration,
                        localBindAddress = localBindAddr,
                        onAwaitingDeviceAuth = onAwaitingDeviceAuth
                    )).also { session ->
                        localSession = session
                        connectingSession = session
                        check(!isCancelled()) { "车机连接已取消。" }
                        requireCurrentSession(sessionId, endpoint, requestedMode)
                        session.connect(sessionId)
                    }
                },
                publication = AdbConnectionPublication(endpoint, requestedMode, sessionId),
                publish = { expected, relay, session ->
                    check(!isCancelled() && sessionIsCurrent(expected.sessionId, expected.endpoint, expected.mode)) {
                        "所选设备或连接模式已变化。"
                    }
                    standardRelay = relay?.let { require(it is AdbNetworkRelay); it }
                    l06Session = session
                    connected = expected.endpoint
                    connectionMode = expected.mode
                    if (connectingRelay === relay) connectingRelay = null
                    if (connectingSession === session) connectingSession = null
                },
                runCommand = AdbConnectionCommandPort { arguments, timeoutSeconds ->
                    server.run(arguments, timeoutSeconds = timeoutSeconds)
                }
            )
            diagnostic.record(AdbDiagnosticRecord("connect", "success", requestedMode.name.lowercase(), 1, elapsed(started)))
        } catch (error: Throwable) {
            localRelay?.close()
            localSession?.close()
            if (connectingRelay === localRelay) connectingRelay = null
            if (connectingSession === localSession) connectingSession = null
            if (sessionId >= 0 && sessionIsCurrent(sessionId, endpoint, requestedMode)) {
                selectedSessionId.incrementAndGet()
                selectedCandidate = null
                selectedNetwork = null
                connected = null
                standardRelay = null
                l06Session = null
                verificationScope.invalidate()
            }
            throw error
        } finally {
            operationLock.end(operationLockOwner)
        }
    }

    fun switchMode(selectedMode: AdbMode) {
        if (!AdbConnectionPolicy.requiresDisconnect(connectionMode, selectedMode)) return
        selectedSessionId.incrementAndGet()
        disconnect()
        selectedCandidate = null
        selectedNetwork = null
        verificationScope.invalidate()
        connectionMode = selectedMode
    }

    fun install(apk: File, verification: CharArray?, applyFlag: Boolean, progress: (String, Int) -> Unit): String =
        install(apk, verification, applyFlag, false, null, progress)

    fun install(
        apk: File,
        verification: CharArray?,
        applyFlag: Boolean,
        autoSubmitDefaultOnPrompt: Boolean,
        relaunchComponent: String?,
        progress: (String, Int) -> Unit
    ): String {
        check(operationLock.tryBegin(operationLockOwner)) { "另一项 ADB 操作仍在结束。" }
        var endpoint: AdbEndpoint? = null
        var sessionId = -1L
        var requestedMode = connectionMode
        val started = System.nanoTime()
        var lastPhase = "prepare"
        var lastPercent = 0
        try {
            val commandGeneration = if (requestedMode == AdbMode.STANDARD) server.commandGeneration() else null
            endpoint = connected ?: throw IllegalStateException("请先选择自己的设备并完成配对或主机授权。")
            sessionId = selectedSessionId.get()
            requestedMode = connectionMode
            require(endpoint == selectedCandidate) { "当前连接与已选设备不一致，请重新选择并连接。" }
            require(requestedMode == AdbMode.L06_COMPATIBLE || verificationScope.matches(endpoint, requestedMode)) {
                "设备连接或授权已变化，请重新连接并重新确认。"
            }
            require(apk.isFile && apk.extension.equals("apk", true) && apk.length() > 0) { "所选 APK 不可用。" }
            requireCurrentSession(sessionId, endpoint, requestedMode)
            val output = if (requestedMode == AdbMode.STANDARD) {
                require(!autoSubmitDefaultOnPrompt && relaunchComponent == null) { "自动认证和安装后拉起仅支持 L06 兼容模式。" }
                val address = standardRelay?.localAddress ?: throw IllegalStateException("所选设备 relay 连接已断开，请重新连接。")
                requireCurrentSession(sessionId, endpoint, requestedMode)
                val result = server.run(
                    listOf("-s", address, "install", "-r", "--no-streaming", apk.absolutePath),
                    timeoutSeconds = 300,
                    expectedGeneration = commandGeneration
                )
                requireCurrentSession(sessionId, endpoint, requestedMode)
                if (!AdbNetworkPolicy.isExplicitSuccess(result.output, result.exitCode)) {
                    val failureCode = LocalAdbPolicy.extractPackageFailureCode(result.output)
                    if (failureCode != null) {
                        throw LocalAdbPackageRejectedException(
                            LocalAdbPolicy.describePackageFailure(failureCode),
                            failureCode
                        )
                    }
                    throw IllegalStateException("设备未返回 Success 标记。")
                }
                "Success"
            } else {
                val session = l06Session ?: throw IllegalStateException("L06 兼容连接已断开，请重新连接。")
                val trackedProgress: (String, Int) -> Unit = { message, percent ->
                    lastPhase = installPhase(message)
                    lastPercent = percent.coerceIn(0, 100)
                    progress(message, percent)
                }
                try {
                    session.install(
                        apk = apk,
                        verification = verification,
                        autoSubmitDefaultOnPrompt = autoSubmitDefaultOnPrompt,
                        relaunchComponentOnSelfUpdate = relaunchComponent,
                        onBeforeInstallCommand = null,
                        progress = trackedProgress
                    ).also {
                        requireCurrentSession(sessionId, endpoint, requestedMode)
                        if (session.isShellAuthorized()) verificationScope.authorize(endpoint, requestedMode)
                    }
                } catch (error: AdbVerificationRequiredException) {
                    requireCurrentSession(sessionId, endpoint, requestedMode)
                    verificationScope.requireVerification(endpoint, requestedMode)
                    throw error
                } catch (error: AdbVerificationRejectedException) {
                    if (!autoSubmitDefaultOnPrompt) session.invalidatePendingVerification()
                    requireCurrentSession(sessionId, endpoint, requestedMode)
                    verificationScope.requireVerification(endpoint, requestedMode)
                    throw error
                }
            }
            requireCurrentSession(sessionId, endpoint, requestedMode)
            progress("Success", 100)
            diagnostic.record(AdbDiagnosticRecord("install", "success", requestedMode.name.lowercase(), 1, elapsed(started)))
            return output
        } catch (error: Throwable) {
            val failureCode = (error as? LocalAdbPackageRejectedException)
                ?.failureCode?.let(LocalAdbPolicy::formatPackageFailureToken).orEmpty()
            val detail = buildList {
                if (failureCode.isNotEmpty()) add("failure_code=$failureCode")
                add("phase=$lastPhase")
                if (lastPhase == "upload") add("percent=$lastPercent")
            }.joinToString(" ")
            diagnostic.record(AdbDiagnosticRecord(
                "install", "failure", requestedMode.name.lowercase(), 0, elapsed(started),
                error.javaClass.simpleName, detail
            ))
            val failedEndpoint = endpoint
            if (failedEndpoint != null && sessionIsCurrent(sessionId, failedEndpoint, requestedMode)) {
                val keepPasswordSession = autoSubmitDefaultOnPrompt && error is AdbVerificationRejectedException
                if (error !is AdbVerificationRequiredException && error !is LocalAdbPackageRejectedException && !keepPasswordSession) disconnect()
            }
            throw error
        } finally {
            verification?.fill('\u0000')
            operationLock.end(operationLockOwner)
        }
    }

    /** 伴侣功能共用的远端 shell 入口，统一走当前已认证会话。 */
    fun executeShell(command: String, timeoutMs: Int = 30_000): LocalShellResult {
        require(command.isNotBlank()) { "远端命令不能为空。" }
        check(operationLock.tryBegin(operationLockOwner)) { "另一项 ADB 操作仍在进行。" }
        try {
            val endpoint = connected ?: throw IllegalStateException("请先连接车机。")
            return if (connectionMode == AdbMode.L06_COMPATIBLE) {
                l06Session?.execShell(command, timeoutMs)
                    ?: throw IllegalStateException("L06 兼容连接已断开。")
            } else {
                val address = standardRelay?.localAddress ?: throw IllegalStateException("ADB 连接已断开。")
                val result = server.run(listOf("-s", address, "shell", "sh", "-c", command),
                    timeoutSeconds = (timeoutMs / 1000L).coerceAtLeast(1L), redactOutput = false)
                LocalShellResult(result.exitCode, result.output.trimEnd(), transport = LocalAdbTransportKind.WIRELESS_DEBUG)
            }.also { require(endpoint == connected) { "车机连接已变化。" } }
        } finally { operationLock.end(operationLockOwner) }
    }

    fun remoteStat(remotePath: String): L06RemoteStat {
        check(connectionMode == AdbMode.L06_COMPATIBLE) { "文件协议只支持 L06 兼容连接。" }
        check(operationLock.tryBegin(operationLockOwner)) { "另一项 ADB 操作仍在进行。" }
        return try { l06Session?.syncStat(remotePath) ?: throw IllegalStateException("L06 兼容连接已断开。") }
        finally { operationLock.end(operationLockOwner) }
    }

    fun pushStream(input: java.io.InputStream, remotePath: String, totalBytes: Long? = null,
        progress: (Long, Long?) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }) {
        check(connectionMode == AdbMode.L06_COMPATIBLE) { "流式文件传输只支持 L06 兼容连接。" }
        check(operationLock.tryBegin(operationLockOwner)) { "另一项 ADB 操作仍在进行。" }
        try { l06Session?.syncPush(input, remotePath, totalBytes = totalBytes, progress = progress, isCancelled = isCancelled)
            ?: throw IllegalStateException("L06 兼容连接已断开。") }
        finally { operationLock.end(operationLockOwner) }
    }

    fun receiveStream(remotePath: String, output: java.io.OutputStream, expectedBytes: Long? = null,
        progress: (Long, Long?) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }) {
        check(connectionMode == AdbMode.L06_COMPATIBLE) { "流式文件传输只支持 L06 兼容连接。" }
        check(operationLock.tryBegin(operationLockOwner)) { "另一项 ADB 操作仍在进行。" }
        try { l06Session?.syncRecv(remotePath, output, expectedBytes, progress, isCancelled)
            ?: throw IllegalStateException("L06 兼容连接已断开。") }
        finally { operationLock.end(operationLockOwner) }
    }

    fun cancelInstall() {
        val cancelSessionId = selectedSessionId.get()
        val connectingAtCancel = connectingSession
        val l06AtCancel = l06Session
        val relayAtCancel = standardRelay
        val connectingRelayAtCancel = connectingRelay
        selectedSessionId.incrementAndGet()
        cancelCommands()
        connectingAtCancel?.cancelInstall()
        l06AtCancel?.cancelInstall()
        if (connectingSession === connectingAtCancel) connectingSession = null
        if (connectingRelay === connectingRelayAtCancel) connectingRelay = null
        if (l06Session === connectingAtCancel || l06Session === l06AtCancel) l06Session = null
        if (standardRelay === relayAtCancel) standardRelay = null
        connectingRelayAtCancel?.close()
        relayAtCancel?.close()
        if (selectedSessionId.get() == cancelSessionId + 1 && connected != null) {
            connected = null
            verificationScope.invalidate()
        }
    }

    fun cancelOperationAndAwait() {
        val cancelSessionId = selectedSessionId.get()
        val connectingAtCancel = connectingSession
        val l06AtCancel = l06Session
        val relayAtCancel = standardRelay
        val connectingRelayAtCancel = connectingRelay
        selectedSessionId.incrementAndGet()
        cancelCommands()
        connectingAtCancel?.cancelInstall()
        l06AtCancel?.cancelInstall()
        val ownedL06Sessions = setOfNotNull(connectingAtCancel, l06AtCancel)
        val ownedRelays = setOfNotNull(relayAtCancel, connectingRelayAtCancel)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            val sessionsBusy = ownedL06Sessions.any { it.isInstallInProgress() }
            val operationBusy = operationLock.isBusyFor(operationLockOwner)
            if (!sessionsBusy && !operationBusy) break
            Thread.sleep(25)
        }
        ownedL06Sessions.forEach { it.close() }
        ownedRelays.forEach { it.close() }
        if (selectedSessionId.get() == cancelSessionId + 1) {
            if (connectingSession in ownedL06Sessions) connectingSession = null
            if (l06Session in ownedL06Sessions) l06Session = null
            if (connectingRelay in ownedRelays) connectingRelay = null
            if (standardRelay in ownedRelays) standardRelay = null
            connected = null
            verificationScope.invalidate()
        }
    }

    fun disconnect() {
        cancelCommands()
        connectingSession?.cancelInstall()
        connectingSession?.close()
        connectingSession = null
        connectingRelay?.close()
        connectingRelay = null
        val endpoint = connected
        connected = null
        verificationScope.invalidate()
        if (endpoint != null || connectionMode != AdbMode.L06_COMPATIBLE) {
            l06Session?.invalidateAuthorization()
            l06Session?.close()
            l06Session = null
        }
        if (endpoint != null && connectionMode == AdbMode.STANDARD) {
            standardRelay?.localAddress?.let { address ->
                runCatching { server.run(listOf("disconnect", address), timeoutSeconds = 5) }
            }
            standardRelay?.close()
            standardRelay = null
        }
        if (endpoint != null && connectionMode == AdbMode.L06_COMPATIBLE) selectedCandidate = null
        if (endpoint != null) diagnostic.record(AdbDiagnosticRecord("disconnect", "success", connectionMode.name.lowercase(), 1))
    }

    fun close() {
        disconnect()
        if (serverHolder.isInitialized()) server.close()
    }

    private fun elapsed(started: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

    private fun createRelay(endpoint: AdbEndpoint): AdbNetworkRelay {
        val selected = selectedNetwork ?: throw IllegalStateException("无法确认所选设备所在的已连接网络，请重新搜索或填写设备地址。")
        if (selected.isSystemNetwork) {
            val network = (app?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                ?.allNetworks
                ?.firstOrNull { it.networkHandle == selected.id }
                ?: throw IllegalStateException("所选设备对应的网络已断开，请重新搜索。")
            return AdbNetworkRelay(endpoint.host, endpoint.port, endpoint.interfaceIndex) { socket -> network.bindSocket(socket) }
        }
        val activeHotspot = subnetSource.connectedNetworks().firstOrNull { it.id == selected.id }
            ?: throw IllegalStateException("所选热点网络已断开，请重新搜索。")
        val targetInet = AdbNetworkPolicy.numericAddress(endpoint.host, endpoint.interfaceIndex)
        val localBind = AdbNetworkPolicy.localBindAddress(activeHotspot, targetInet)
            ?: throw IllegalStateException("所选热点网络已断开，请重新搜索。")
        return AdbNetworkRelay(endpoint.host, endpoint.port, endpoint.interfaceIndex) { socket ->
            socket.bind(InetSocketAddress(localBind, 0))
        }
    }

    fun canReuseVerification(endpoint: AdbEndpoint): Boolean = verificationScope.canReuse(endpoint, connectionMode)

    /** 只把内部安装进度文案归类为稳定的脱敏阶段名，供失败诊断定位卡点。 */
    private fun installPhase(message: String): String = when {
        message == "sync_opened" -> "sync_opened"
        message.contains("确认设备文件传输") -> "detect_sync"
        message.contains("传送") -> "upload"
        message.contains("安装") -> "install_command"
        message == "Success" -> "done"
        else -> "prepare"
    }
}

internal class AdbVerificationScope {
    private var endpoint: AdbEndpoint? = null
    private var mode: AdbMode? = null
    private var valid = false
    private var pending = false

    fun connect(target: AdbEndpoint, connectionMode: AdbMode) {
        endpoint = target
        mode = connectionMode
        valid = false
        pending = false
    }

    fun matches(target: AdbEndpoint, connectionMode: AdbMode): Boolean = endpoint == target && mode == connectionMode

    fun requireVerification(target: AdbEndpoint, connectionMode: AdbMode) {
        if (!matches(target, connectionMode)) invalidate() else pending = true
    }

    fun authorize(target: AdbEndpoint, connectionMode: AdbMode) {
        if (matches(target, connectionMode)) {
            valid = true
            pending = false
        }
    }

    fun canReuse(target: AdbEndpoint, connectionMode: AdbMode): Boolean = matches(target, connectionMode) && valid && !pending

    fun invalidate() {
        endpoint = null
        mode = null
        valid = false
        pending = false
    }
}
