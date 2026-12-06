package dev.deepal.toolbox.adb

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

enum class AdbServiceKind(val label: String) {
    LEGACY("传统 ADB 连接"), TLS_CONNECT("无线调试连接"), PAIRING("无线调试配对")
}
enum class AdbMode { STANDARD, L06_COMPATIBLE }
object AdbConnectionPolicy {
    fun requiresDisconnect(currentMode: AdbMode, selectedMode: AdbMode): Boolean = currentMode != selectedMode
}

internal object AdbSessionCommitPolicy {
    fun mayPublishConnection(
        expectedSessionId: Long,
        currentSessionId: Long,
        endpoint: AdbEndpoint,
        selectedEndpoint: AdbEndpoint?,
        requestedMode: AdbMode,
        currentMode: AdbMode
    ): Boolean = expectedSessionId == currentSessionId && endpoint == selectedEndpoint && requestedMode == currentMode
}

internal class AdbOperationLock {
    private val busyOwner = java.util.concurrent.atomic.AtomicReference<Any?>(null)

    fun tryBegin(owner: Any): Boolean = busyOwner.compareAndSet(null, owner)
    fun end(owner: Any) { busyOwner.compareAndSet(owner, null) }
    fun isBusy(): Boolean = busyOwner.get() != null
    fun isBusyFor(owner: Any): Boolean = busyOwner.get() === owner
}

internal fun interface AdbConnectionCommandPort {
    fun run(arguments: List<String>, timeoutSeconds: Long): AdbCommandResult
}

internal interface AdbConnectionRelay : AutoCloseable {
    val localAddress: String
}

internal data class AdbConnectionPublication(
    val endpoint: AdbEndpoint,
    val mode: AdbMode,
    val sessionId: Long
)

internal fun interface AdbUpdateCancellationPort {
    fun cancelAndAwait()
}

internal object AdbUpdateCancellation {
    fun cancel(port: AdbUpdateCancellationPort, completeUi: () -> Unit) {
        Thread {
            port.cancelAndAwait()
            completeUi()
        }.apply { isDaemon = true; name = "adb-update-cancel" }.start()
    }
}

internal object AdbConnectionTransaction {
    fun connect(
        endpoint: AdbEndpoint,
        requestedMode: AdbMode,
        isCurrent: () -> Boolean,
        connectStandard: () -> AdbConnectionRelay,
        connectL06: () -> L06AdbClient,
        publish: (AdbConnectionPublication, AdbConnectionRelay?, L06AdbClient?) -> Unit,
        publication: AdbConnectionPublication,
        runCommand: AdbConnectionCommandPort
    ) {
        var relay: AdbConnectionRelay? = null
        var session: L06AdbClient? = null
        var published = false
        try {
            check(isCurrent()) { "所选设备或连接模式已变化。" }
            if (requestedMode == AdbMode.STANDARD) {
                relay = connectStandard()
                check(isCurrent()) { "所选设备或连接模式已变化。" }
                val result = runCommand.run(listOf("connect", relay.localAddress), 30)
                check(isCurrent()) { "所选设备或连接模式已变化。" }
                if (result.exitCode != 0) throw IllegalStateException("ADB 连接未完成。")
                val state = runCommand.run(listOf("-s", relay.localAddress, "get-state"), 30)
                check(isCurrent()) { "所选设备或连接模式已变化。" }
                if (state.exitCode != 0 || state.output.trim() != "device") {
                    runCommand.run(listOf("disconnect", relay.localAddress), 5)
                    throw IllegalStateException("设备尚未确认主机调试授权。")
                }
            } else {
                session = connectL06()
                check(isCurrent()) { "所选设备或连接模式已变化。" }
            }
            check(isCurrent()) { "所选设备或连接模式已变化。" }
            publish(publication, relay, session)
            published = true
        } finally {
            if (!published) {
                relay?.close()
                session?.close()
            }
        }
    }
}

data class AdbEndpoint(
    val host: String,
    val port: Int,
    val kind: AdbServiceKind = AdbServiceKind.LEGACY,
    val name: String = "",
    val interfaceIndex: Int = 0,
    val networkId: Long = 0
) {
    val address: String get() = if (host.contains(':')) "[$host]:$port" else "$host:$port"
    fun validate() {
        require(port in 1..65535) { "端口应在 1–65535 之间。" }
        AdbNetworkPolicy.numericAddress(host, interfaceIndex)
    }

    fun validateConnectTarget() {
        validate()
        require(kind != AdbServiceKind.PAIRING) { "配对端口只能用于配对，不能用于连接或安装。" }
    }

    fun validatePairTarget() {
        validate()
        require(kind == AdbServiceKind.PAIRING) { "请选择无线调试配对服务端口。" }
    }
}

/** 识别局域网与个人热点网卡名称，排除蜂窝移动网、回环及 VPN 隧道接口。 */
object AdbLocalInterfaceFilter {
    private val allowedPrefixes = listOf(
        "ap", "softap", "swlan", "wlan", "eth", "en", "rndis", "usb", "ncm", "br", "bridge"
    )
    private val blockedPrefixes = listOf(
        "lo", "rmnet", "ccmni", "pdp", "clat", "tun", "tap", "ppp", "ipsec", "v4-", "dummy", "sit", "gre", "ip6tnl"
    )

    fun isHotspotOrLanInterface(name: String): Boolean {
        val lower = name.trim().lowercase()
        if (lower.isEmpty()) return false
        if (blockedPrefixes.any { lower.startsWith(it) }) return false
        return allowedPrefixes.any { lower.startsWith(it) }
    }
}

data class AdbScanTarget(
    val host: String,
    val port: Int,
    val network: AdbLanNetwork
)

/** 生成当前网段待探测的局域网主机 IPv4 列表（自动跳过网络号、广播地址与本机自身）。 */
object AdbSubnetScannerPolicy {
    const val DEFAULT_LEGACY_PORT = 5555

    fun ipv4TargetsFor(local: AdbLocalAddress): List<String> {
        val addr = runCatching { InetAddress.getByName(local.host.substringBefore('%')) }.getOrNull() as? Inet4Address
            ?: return emptyList()
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) {
            return emptyList()
        }
        val prefix = local.prefixLength
        if (prefix !in 1..32 || prefix == 32) return emptyList()
        val raw = addr.address
        val ownIp = ((raw[0].toInt() and 0xff) shl 24) or
            ((raw[1].toInt() and 0xff) shl 16) or
            ((raw[2].toInt() and 0xff) shl 8) or
            (raw[3].toInt() and 0xff)

        if (prefix == 31) {
            val peer = ownIp xor 1
            return listOf(formatIpv4(peer))
        }

        // 超宽子网（< /24，例如 10.0.0.0/8 或 172.16.0.0/16）自动收窄到本机所在的 /24，控制单次扫描在几秒内完成。
        val effectivePrefix = prefix.coerceAtLeast(24)
        val mask = (-1 shl (32 - effectivePrefix))
        val networkBase = ownIp and mask
        val hostCount = 1 shl (32 - effectivePrefix)
        val result = ArrayList<String>((hostCount - 3).coerceAtLeast(0))
        for (offset in 1 until hostCount - 1) {
            val candidate = networkBase + offset
            if (candidate != ownIp) result += formatIpv4(candidate)
        }
        return result
    }

    fun scanTargets(networks: List<AdbLanNetwork>, port: Int = DEFAULT_LEGACY_PORT): List<AdbScanTarget> {
        if (port !in 1..65535) return emptyList()
        val seen = HashSet<String>()
        val targets = mutableListOf<AdbScanTarget>()
        networks.distinctBy { it.id }.forEach { network ->
            network.addresses.forEach { local ->
                ipv4TargetsFor(local).forEach { host ->
                    val key = "${network.id}|$host|$port"
                    if (seen.add(key)) {
                        targets += AdbScanTarget(host, port, network)
                    }
                }
            }
        }
        return targets
    }

    private fun formatIpv4(value: Int): String =
        "${(value ushr 24) and 0xff}.${(value ushr 16) and 0xff}.${(value ushr 8) and 0xff}.${value and 0xff}"
}

object AdbNetworkPolicy {
    const val MAX_CANDIDATES = 1024
    val SERVICE_TYPES = mapOf(
        "_adb._tcp." to AdbServiceKind.LEGACY,
        "_adb-tls-connect._tcp." to AdbServiceKind.TLS_CONNECT,
        "_adb-tls-pairing._tcp." to AdbServiceKind.PAIRING
    )

    fun searchNetworks(networks: List<AdbLanNetwork>, allConnected: Boolean): List<AdbLanNetwork> =
        networks.distinctBy { it.id }.let { available ->
            if (allConnected) available else listOfNotNull(available.firstOrNull { it.isCurrent } ?: available.firstOrNull())
        }

    fun discoverableNetworks(networks: List<AdbLanNetwork>, allConnected: Boolean, networkBoundNsdAvailable: Boolean): List<AdbLanNetwork> =
        if (networkBoundNsdAvailable || !allConnected) searchNetworks(networks, allConnected) else searchNetworks(networks, false)

    fun explicitNetworkOwner(address: InetAddress, network: AdbLanNetwork): Boolean =
        (address !is Inet6Address || !address.isLinkLocalAddress || address.scopeId == network.interfaceIndex) &&
            network.addresses.any { local -> belongsTo(address, local) }

    fun candidateBelongsTo(candidate: AdbEndpoint, networks: List<AdbLanNetwork>, allConnected: Boolean): Boolean {
        val owners = searchNetworks(networks, allConnected).filter { network ->
            (candidate.networkId == 0L || candidate.networkId == network.id) &&
                (candidate.interfaceIndex == 0 || candidate.interfaceIndex == network.interfaceIndex) &&
                candidate.host.substringAfter('%', "").let { zone ->
                    zone.isEmpty() || zone.toIntOrNull() == network.interfaceIndex
                } &&
                runCatching {
                    val address = numericAddress(candidate.host, candidate.interfaceIndex)
                    network.addresses.any { local -> belongsTo(address, local) }
                }.getOrDefault(false)
        }
        return owners.size == 1
    }

    fun connectTarget(selected: AdbEndpoint?, requested: AdbEndpoint?): AdbEndpoint? =
        requested?.takeIf { selected == requested && it.kind != AdbServiceKind.PAIRING }

    fun numericAddress(text: String, expectedInterface: Int = 0): InetAddress {
        val value = text.trim().removeSurrounding("[", "]")
        val literal = value.substringBefore('%')
        val scopeText = value.substringAfter('%', "")
        val address = if (':' in literal) {
            require(literal.matches(Regex("[0-9a-fA-F:.]+"))) { "请输入数字 IPv4 或 IPv6 地址。" }
            InetAddress.getByName(literal)
        } else {
            val parts = literal.split('.')
            require(parts.size == 4 && parts.all { part ->
                part.isNotEmpty() && part.all(Char::isDigit) && part.toIntOrNull() in 0..255
            }) { "请输入数字 IPv4 或 IPv6 地址，端口请单独填写。" }
            InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray())
        }
        require(!address.isAnyLocalAddress && !address.isMulticastAddress) { "设备地址无效。" }
        if (address !is Inet6Address) {
            require(scopeText.isEmpty()) { "IPv4 地址不需要网卡标识。" }
            return address
        }
        val scope = if (scopeText.isEmpty()) 0 else scopeText.toIntOrNull()
            ?: runCatching { NetworkInterface.getByName(scopeText)?.index }.getOrNull()
            ?: throw IllegalArgumentException("IPv6 网卡标识无效，请从搜索结果选择。")
        if (address.isLinkLocalAddress) {
            require(scope == 0 || expectedInterface == 0 || scope == expectedInterface) { "IPv6 地址与所选网卡不匹配。" }
            val selected = if (scope > 0) scope else expectedInterface
            require(selected > 0) { "IPv6 本地地址需要 % 后的实际网卡编号，请从搜索结果选择。" }
            return Inet6Address.getByAddress(null, address.address, selected)
        }
        require(scope == 0 || expectedInterface == 0 || scope == expectedInterface) { "IPv6 网卡不匹配。" }
        return address
    }

    fun belongsTo(address: InetAddress, local: AdbLocalAddress): Boolean {
        val own = runCatching { InetAddress.getByName(local.host.substringBefore('%')) }.getOrNull() ?: return false
        val a = address.address
        val b = own.address
        if (a.size != b.size || local.prefixLength !in 0..a.size * 8) return false
        for (bit in 0 until local.prefixLength) {
            val mask = 1 shl (7 - bit % 8)
            if ((a[bit / 8].toInt() and mask) != (b[bit / 8].toInt() and mask)) return false
        }
        return true
    }

    fun resolvedEndpoint(
        host: String, port: Int, kind: AdbServiceKind, name: String,
        networkId: Long?, networks: List<AdbLanNetwork>
    ): AdbEndpoint? {
        if (port !in 1..65535) return null
        val announced = networkId?.let { id -> networks.singleOrNull { it.id == id } }
        if (networkId != null && announced == null) return null
        val raw = runCatching { InetAddress.getByName(host.substringBefore('%')) }.getOrNull() ?: return null
        if (raw.isLoopbackAddress || raw.isAnyLocalAddress || raw.isMulticastAddress) return null
        val scope = host.substringAfter('%', "").toIntOrNull() ?: 0
        val owners = if (announced != null) listOf(announced) else networks.filter { network ->
            (scope == 0 || scope == network.interfaceIndex) && network.addresses.any { belongsTo(raw, it) }
        }
        val owner = owners.singleOrNull() ?: return null
        if (raw is Inet6Address && raw.isLinkLocalAddress && owner.interfaceIndex <= 0) return null
        val address = runCatching { numericAddress(host, owner.interfaceIndex) }.getOrNull() ?: return null
        return AdbEndpoint(address.hostAddress ?: return null, port, kind, name.take(160), owner.interfaceIndex, owner.id)
    }

    fun manualEndpoint(host: String, port: Int, kind: AdbServiceKind, networks: List<AdbLanNetwork>): AdbEndpoint {
        require(port in 1..65535) { "端口应在 1–65535 之间。" }
        val owners = networks.filter { network ->
            runCatching {
                val address = numericAddress(host, network.interfaceIndex)
            explicitNetworkOwner(address, network)
            }.getOrDefault(false)
        }
        require(owners.size == 1) {
            if (owners.isEmpty()) "设备地址不属于当前搜索范围内的已连接局域网。"
            else "设备地址同时匹配多个已连接网络，请从搜索结果选择。"
        }
        val owner = owners.singleOrNull()
        val address = numericAddress(host, owner?.interfaceIndex ?: 0)
        if (address is Inet6Address && address.isLinkLocalAddress) {
            require(owner != null) { "无法确认该 IPv6 本地地址所属网卡，请从搜索结果选择。" }
        }
        return AdbEndpoint(address.hostAddress ?: host, port, kind, interfaceIndex = owner?.interfaceIndex ?: 0, networkId = owner?.id ?: 0)
    }

    fun manualEndpoint(host: String, port: Int, kind: AdbServiceKind): AdbEndpoint {
        val address = numericAddress(host)
        require(port in 1..65535) { "端口应在 1–65535 之间。" }
        if (address is Inet6Address && address.isLinkLocalAddress) {
            require(address.scopeId > 0) { "IPv6 本地地址需要 % 后的网卡编号，请从设备搜索结果中选择。" }
            return AdbEndpoint(address.hostAddress, port, kind, interfaceIndex = address.scopeId)
        }
        return AdbEndpoint(address.hostAddress, port, kind)
    }

    fun isPrivateIpv4(address: InetAddress): Boolean {
        if (address !is Inet4Address || address.isLinkLocalAddress || address.isLoopbackAddress) return false
        val bytes = address.address
        val b0 = bytes[0].toInt() and 0xff
        val b1 = bytes[1].toInt() and 0xff
        return b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168)
    }

    fun localBindAddress(network: AdbLanNetwork, target: InetAddress): InetAddress? =
        network.addresses.firstNotNullOfOrNull { local ->
            val candidate = runCatching { InetAddress.getByName(local.host.substringBefore('%')) }.getOrNull()
                ?: return@firstNotNullOfOrNull null
            if (candidate.javaClass == target.javaClass && belongsTo(target, local)) candidate else null
        }

    fun describeNetworks(networks: List<AdbLanNetwork>, allConnected: Boolean): String {
        val selected = searchNetworks(networks, allConnected)
        if (selected.isEmpty()) return "未检测到已连接的 Wi-Fi、以太网或个人热点"
        val labels = selected.flatMap { network ->
            val kindLabel = when {
                network.isHotspot -> "个人热点"
                network.name.startsWith("eth", ignoreCase = true) || network.name.startsWith("en", ignoreCase = true) -> "以太网"
                else -> "Wi-Fi"
            }
            val ipv4 = network.addresses.mapNotNull { local ->
                val addr = runCatching { InetAddress.getByName(local.host.substringBefore('%')) }.getOrNull() as? Inet4Address
                    ?: return@mapNotNull null
                val raw = addr.address
                val ip = ((raw[0].toInt() and 0xff) shl 24) or
                    ((raw[1].toInt() and 0xff) shl 16) or
                    ((raw[2].toInt() and 0xff) shl 8) or
                    (raw[3].toInt() and 0xff)
                val prefix = local.prefixLength.coerceIn(1, 32)
                val mask = if (prefix == 32) -1 else (-1 shl (32 - prefix))
                val base = ip and mask
                "${(base ushr 24) and 0xff}.${(base ushr 16) and 0xff}.${(base ushr 8) and 0xff}.${base and 0xff}/$prefix"
            }
            if (ipv4.isNotEmpty()) ipv4.map { "$it（$kindLabel）" }
            else listOf("${network.name}（$kindLabel）")
        }.distinct()
        return labels.joinToString("、")
    }

    fun mergeDiscoveredEndpoints(endpoints: Collection<AdbEndpoint>): List<AdbEndpoint> {
        val merged = LinkedHashMap<String, AdbEndpoint>()
        endpoints.forEach { endpoint ->
            val key = "${endpoint.networkId}|${endpoint.kind.ordinal}|${endpoint.host}|${endpoint.port}"
            val existing = merged[key]
            if (existing == null || (existing.name == "局域网 ADB 设备" && endpoint.name.isNotBlank() && endpoint.name != "局域网 ADB 设备")) {
                merged[key] = endpoint
            }
        }
        return merged.values.sortedWith(
            compareBy<AdbEndpoint> { it.networkId }
                .thenBy { it.kind.ordinal }
                .thenBy { sortKeyForAddress(it.host) }
                .thenBy { it.port }
        )
    }

    private fun sortKeyForAddress(host: String): String {
        val raw = runCatching { InetAddress.getByName(host.substringBefore('%')).address }.getOrNull() ?: return host
        return raw.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun isExplicitSuccess(output: String, exitCode: Int): Boolean =
        exitCode == 0 && output.lineSequence().any { it.trim() == "Success" }
}

data class AdbDiagnosticRecord(
    val stage: String, val result: String, val mode: String,
    val count: Int = 0, val elapsedMs: Long = 0, val errorType: String = ""
) {
    fun format(): String {
        fun safe(value: String) = value.take(60).filter { it.isLetterOrDigit() && it.code < 128 || it == '_' }
        return "mode=${safe(mode)} count=${count.coerceAtLeast(0)} elapsed_ms=${elapsedMs.coerceAtLeast(0)} error_type=${safe(errorType)}"
    }
}
fun interface AdbDiagnosticSink { fun record(record: AdbDiagnosticRecord) }

object AdbPasswordPrompt {
    private val englishPrompt = Regex("(?i)^\\s*(?:please\\s+)?(?:verify(?:\\s+(?:the|your))?\\s+(?:shell\\s+)?(?:password|passcode|code)|(?:input|enter|type)\\s+(?:the\\s+)?(?:shell\\s+)?(?:password|passcode|code)|(?:shell\\s+)?(?:password|passcode|code))\\s*[:：]?\\s*$")
    private val chinesePrompt = Regex("^\\s*(?:请输入|输入|验证)(?:车机|调试|ADB|shell)?(?:的)?(?:密码|口令|验证码|配对码)\\s*[:：]?\\s*$")

    fun isPrompt(text: String): Boolean = text.lineSequence().any { line ->
        englishPrompt.matches(line) || chinesePrompt.matches(line)
    }
}

object AdbManualPortPolicy {
    const val LEGACY_DEFAULT_PORT = 5555
    fun resolve(requestedPort: Int?): Int = requestedPort?.takeIf { it in 1..65535 } ?: LEGACY_DEFAULT_PORT
}

internal object AdbVerificationInputPolicy {
    fun candidate(input: CharArray): CharArray = input.copyOf()
}

internal object AdbPairingPolicy {
    fun canOpen(
        endpoint: AdbEndpoint?,
        selected: AdbEndpoint?,
        networks: List<AdbLanNetwork>,
        allConnectedNetworks: Boolean
    ): Boolean = endpoint != null && endpoint == selected && endpoint.kind == AdbServiceKind.PAIRING &&
        AdbNetworkPolicy.candidateBelongsTo(endpoint, networks, allConnectedNetworks)
}

internal object AdbPairingEntryPolicy {
    const val BUTTON_LABEL = "输入配对码"
    const val CONFIRM_LABEL = "配对"

    fun canOpen(
        mode: AdbMode,
        endpoint: AdbEndpoint?,
        selected: AdbEndpoint?,
        networks: List<AdbLanNetwork>,
        allConnectedNetworks: Boolean
    ): Boolean = mode == AdbMode.STANDARD &&
        AdbPairingPolicy.canOpen(endpoint, selected, networks, allConnectedNetworks)
}

internal object AdbDiscoveryScopePolicy {
    fun contains(
        endpoint: AdbEndpoint,
        networks: List<AdbLanNetwork>,
        allConnectedNetworks: Boolean,
        currentNetworkFallback: Boolean
    ): Boolean = AdbNetworkPolicy.candidateBelongsTo(
        endpoint,
        networks,
        allConnected = !currentNetworkFallback && allConnectedNetworks
    )
}

internal object AdbNetworkRoutePolicy {
    fun selectedNetworkId(endpoint: AdbEndpoint, candidateNetworkIds: List<Long>): Long? {
        val matching = candidateNetworkIds.distinct().filter { id ->
            endpoint.networkId == 0L || endpoint.networkId == id
        }
        return matching.singleOrNull()
    }
}
