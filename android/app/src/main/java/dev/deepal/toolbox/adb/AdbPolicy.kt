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

/** 纯内存数字 IP 字面量解析与格式化，避免在主线程调用 InetAddress.getByName 触发系统拦截。 */
internal object AdbIpLiteralParser {
    fun parseIpv4Bytes(literal: String): ByteArray? {
        if (literal.isEmpty()) return null
        val parts = literal.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            bytes[i] = value.toByte()
        }
        return bytes
    }

    fun parseIpv6Bytes(literal: String): ByteArray? {
        if (literal.isEmpty() || literal.contains('%') || literal.contains(":::")) return null
        val pieces = literal.split("::", limit = 3)
        if (pieces.size > 2) return null
        val hasCompression = pieces.size == 2
        val leftGroups = if (pieces[0].isEmpty()) {
            if (!hasCompression) return null
            emptyList()
        } else {
            parseHextetGroups(pieces[0], allowTrailingIpv4 = !hasCompression) ?: return null
        }
        val rightGroups = if (!hasCompression) {
            emptyList()
        } else if (pieces[1].isEmpty()) {
            emptyList()
        } else {
            parseHextetGroups(pieces[1], allowTrailingIpv4 = true) ?: return null
        }
        val totalProvided = leftGroups.size + rightGroups.size
        val missingZeros = if (hasCompression) {
            if (totalProvided >= 8) return null
            8 - totalProvided
        } else {
            if (totalProvided != 8) return null
            0
        }
        val bytes = ByteArray(16)
        var groupIndex = 0
        fun putGroup(value: Int) {
            bytes[groupIndex * 2] = ((value ushr 8) and 0xff).toByte()
            bytes[groupIndex * 2 + 1] = (value and 0xff).toByte()
            groupIndex++
        }
        leftGroups.forEach(::putGroup)
        repeat(missingZeros) { putGroup(0) }
        rightGroups.forEach(::putGroup)
        return bytes
    }

    fun parseNumeric(literal: String): InetAddress? {
        val clean = literal.trim().removeSurrounding("[", "]").substringBefore('%')
        if (clean.isEmpty()) return null
        val bytes = (if (':' in clean) parseIpv6Bytes(clean) else parseIpv4Bytes(clean)) ?: return null
        return InetAddress.getByAddress(null, bytes)
    }

    fun formatHost(address: InetAddress): String = when (address) {
        is Inet6Address -> {
            val base = formatIpv6(address.address)
            if (address.isLinkLocalAddress && address.scopeId > 0) "$base%${address.scopeId}" else base
        }
        else -> address.hostAddress ?: ""
    }

    fun formatIpv6(bytes: ByteArray): String {
        require(bytes.size == 16)
        val groups = IntArray(8) { i ->
            ((bytes[i * 2].toInt() and 0xff) shl 8) or (bytes[i * 2 + 1].toInt() and 0xff)
        }
        var bestStart = -1
        var bestLen = 0
        var curStart = -1
        var curLen = 0
        for (i in 0 until 8) {
            if (groups[i] == 0) {
                if (curStart < 0) {
                    curStart = i
                    curLen = 1
                } else {
                    curLen++
                }
                if (curLen > bestLen) {
                    bestStart = curStart
                    bestLen = curLen
                }
            } else {
                curStart = -1
                curLen = 0
            }
        }
        if (bestLen < 2) bestStart = -1
        val out = StringBuilder()
        var i = 0
        while (i < 8) {
            if (i == bestStart) {
                out.append("::")
                i += bestLen
                continue
            }
            if (out.isNotEmpty() && out.last() != ':') out.append(':')
            out.append(groups[i].toString(16))
            i++
        }
        return out.toString()
    }

    fun formatIpv6Prefix(address: Inet6Address, prefixLength: Int): String {
        val raw = address.address.copyOf()
        val prefix = prefixLength.coerceIn(0, 128)
        for (bit in prefix until 128) {
            raw[bit / 8] = (raw[bit / 8].toInt() and (1 shl (7 - bit % 8)).inv()).toByte()
        }
        return "${formatIpv6(raw)}/$prefix"
    }

    private fun parseHextetGroups(text: String, allowTrailingIpv4: Boolean): List<Int>? {
        val parts = text.split(':')
        val groups = ArrayList<Int>(parts.size + 1)
        for (i in parts.indices) {
            val part = parts[i]
            if (part.isEmpty()) return null
            if ('.' in part) {
                if (!allowTrailingIpv4 || i != parts.lastIndex) return null
                val ipv4 = parseIpv4Bytes(part) ?: return null
                groups += ((ipv4[0].toInt() and 0xff) shl 8) or (ipv4[1].toInt() and 0xff)
                groups += ((ipv4[2].toInt() and 0xff) shl 8) or (ipv4[3].toInt() and 0xff)
            } else {
                if (part.length > 4 || !part.all(::isHexDigit)) return null
                groups += part.toInt(16)
            }
        }
        return groups
    }

    private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
}

/** 识别局域网与个人热点网卡名称，排除蜂窝移动网、回环及 VPN 隧道接口。 */
object AdbLocalInterfaceFilter {
    private val allowedPrefixes = listOf(
        "ap", "softap", "swlan", "sap", "wlan", "eth", "en", "rndis", "usb", "ncm", "br", "bridge", "tether", "p2p"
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
        val addr = AdbIpLiteralParser.parseNumeric(local.host.substringBefore('%')) as? Inet4Address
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

/** 局域网 IPv6 候选目标推导与系统邻居表纯字符串解析。 */
internal object AdbIpv6DiscoveryPolicy {
    const val MAX_TARGETS_PER_NETWORK = 128

    fun isUsableUnicastIpv6(address: InetAddress): Boolean {
        if (address !is Inet6Address) return false
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isMulticastAddress) return false
        val bytes = address.address
        val isIpv4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
            (bytes[10].toInt() and 0xff) == 0xff &&
            (bytes[11].toInt() and 0xff) == 0xff
        return !isIpv4Mapped
    }

    fun isUniqueLocalIpv6(address: Inet6Address): Boolean = (address.address[0].toInt() and 0xfe) == 0xfc

    fun applyOnLinkIpv6Routes(
        addresses: List<AdbLocalAddress>,
        onLinkRoutes: List<AdbLocalAddress>
    ): List<AdbLocalAddress> {
        if (addresses.isEmpty() || onLinkRoutes.isEmpty()) return addresses
        val validRoutes = onLinkRoutes.mapNotNull { route ->
            if (route.prefixLength !in 64..127) return@mapNotNull null
            val addr = AdbIpLiteralParser.parseNumeric(route.host.substringBefore('%')) as? Inet6Address
                ?: return@mapNotNull null
            if (!isUsableUnicastIpv6(addr) || addr.isLinkLocalAddress) return@mapNotNull null
            route
        }
        if (validRoutes.isEmpty()) return addresses
        return addresses.map { local ->
            if (local.prefixLength != 128) return@map local
            val localAddr = AdbIpLiteralParser.parseNumeric(local.host.substringBefore('%')) as? Inet6Address
                ?: return@map local
            if (!isUsableUnicastIpv6(localAddr) || localAddr.isLinkLocalAddress) return@map local
            val matched = validRoutes
                .filter { route -> AdbNetworkPolicy.belongsTo(localAddr, route) }
                .maxByOrNull { it.prefixLength }
                ?: return@map local
            local.copy(prefixLength = matched.prefixLength)
        }
    }

    fun describeLocalIpv6Capability(networks: List<AdbLanNetwork>): String {
        var hasGua64 = false
        var hasGua128 = false
        var hasGuaOther = false
        var hasUla = false
        var hasLl = false
        networks.forEach { network ->
            network.addresses.forEach { local ->
                val addr = AdbIpLiteralParser.parseNumeric(local.host.substringBefore('%')) as? Inet6Address
                    ?: return@forEach
                if (!isUsableUnicastIpv6(addr)) return@forEach
                when {
                    addr.isLinkLocalAddress -> hasLl = true
                    isUniqueLocalIpv6(addr) -> hasUla = true
                    local.prefixLength == 64 -> hasGua64 = true
                    local.prefixLength == 128 -> hasGua128 = true
                    else -> hasGuaOther = true
                }
            }
        }
        val tags = listOfNotNull(
            "gua64".takeIf { hasGua64 },
            "gua128".takeIf { hasGua128 },
            "gua_other".takeIf { hasGuaOther },
            "ula".takeIf { hasUla },
            "ll".takeIf { hasLl }
        )
        return if (tags.isEmpty()) "none" else tags.joinToString("_")
    }

    fun prefixedErrorToken(prefix: String, token: String): String =
        if (token.startsWith("${prefix}_")) token else "${prefix}_$token"

    fun summarizeChannelStatus(statuses: Collection<String>): String {
        val normalized = statuses.filter { it.isNotBlank() && it != "skip" }
        if (normalized.isEmpty()) return "skip"
        val hasOk = "ok" in normalized
        val firstError = normalized.firstOrNull { it != "ok" }
        return when {
            firstError == null -> "ok"
            hasOk -> "partial_${firstError.removePrefix("partial_")}"
            else -> firstError
        }
    }

    fun resolveProbeOutcome(
        hasPeers: Boolean,
        cancelled: Boolean,
        recvErrorToken: String?,
        pollError: Boolean = false
    ): String = when {
        hasPeers -> "ok"
        cancelled -> "skip"
        !recvErrorToken.isNullOrBlank() -> recvErrorToken
        pollError -> "recv_poll_err"
        else -> "ok"
    }

    fun resolveWaitTimeoutStatus(cancelled: Boolean): String =
        if (cancelled) "skip" else "timeout"

    fun deriveTargets(
        peerAddresses: Collection<InetAddress>,
        network: AdbLanNetwork,
        port: Int = AdbSubnetScannerPolicy.DEFAULT_LEGACY_PORT
    ): List<AdbScanTarget> {
        if (port !in 1..65535) return emptyList()
        val ownBytes = HashSet<List<Byte>>()
        val localGlobalSlash64Prefixes = mutableListOf<ByteArray>()
        network.addresses.forEach { local ->
            val parsed = AdbIpLiteralParser.parseNumeric(local.host.substringBefore('%')) as? Inet6Address ?: return@forEach
            if (!isUsableUnicastIpv6(parsed)) return@forEach
            ownBytes += parsed.address.toList()
            if (!parsed.isLinkLocalAddress && local.prefixLength == 64) {
                localGlobalSlash64Prefixes += parsed.address.copyOfRange(0, 8)
            }
        }
        val deduplicatedPrefixes = localGlobalSlash64Prefixes.distinctBy { it.toList() }
        val globalHosts = LinkedHashSet<String>()
        val linkLocalHosts = LinkedHashSet<String>()

        peerAddresses.forEach { rawPeer ->
            val peer = rawPeer as? Inet6Address ?: return@forEach
            if (!isUsableUnicastIpv6(peer)) return@forEach
            val peerBytes = peer.address
            if (peerBytes.toList() in ownBytes) return@forEach
            if (peer.isLinkLocalAddress) {
                if (peer.scopeId > 0 && network.interfaceIndex > 0 && peer.scopeId != network.interfaceIndex) return@forEach
                deduplicatedPrefixes.forEach { prefix ->
                    val derived = ByteArray(16)
                    System.arraycopy(prefix, 0, derived, 0, 8)
                    System.arraycopy(peerBytes, 8, derived, 8, 8)
                    if (derived.toList() !in ownBytes) {
                        globalHosts += AdbIpLiteralParser.formatIpv6(derived)
                    }
                }
                if (network.interfaceIndex > 0 && peerBytes.toList() !in ownBytes) {
                    linkLocalHosts += "${AdbIpLiteralParser.formatIpv6(peerBytes)}%${network.interfaceIndex}"
                }
            } else {
                val belongs = network.addresses.any { local -> AdbNetworkPolicy.belongsTo(peer, local) }
                if (belongs && peerBytes.toList() !in ownBytes) {
                    globalHosts += AdbIpLiteralParser.formatIpv6(peerBytes)
                }
                if (network.interfaceIndex > 0) {
                    val derivedLinkLocal = ByteArray(16)
                    derivedLinkLocal[0] = 0xfe.toByte()
                    derivedLinkLocal[1] = 0x80.toByte()
                    System.arraycopy(peerBytes, 8, derivedLinkLocal, 8, 8)
                    if (derivedLinkLocal.toList() !in ownBytes) {
                        linkLocalHosts += "${AdbIpLiteralParser.formatIpv6(derivedLinkLocal)}%${network.interfaceIndex}"
                    }
                }
            }
        }

        val combined = (globalHosts.asSequence() + linkLocalHosts.asSequence())
            .distinct()
            .take(MAX_TARGETS_PER_NETWORK)
            .map { host -> AdbScanTarget(host, port, network) }
            .toList()
        return combined
    }

    fun parseLinuxIpv6Neighbors(output: String, interfaceName: String, interfaceIndex: Int): List<Inet6Address> {
        if (interfaceIndex <= 0 || output.isBlank()) return emptyList()
        val results = LinkedHashMap<String, Inet6Address>()
        val validStates = setOf("REACHABLE", "STALE", "DELAY", "PROBE", "PERMANENT", "NOARP")
        output.lineSequence().forEach { line ->
            val fields = line.trim().split(' ', '\t').filter { it.isNotEmpty() }
            if (fields.size < 2) return@forEach
            if ("FAILED" in fields || "INCOMPLETE" in fields) return@forEach
            if (fields.none { it in validStates }) return@forEach
            val devIdx = fields.indexOf("dev")
            if (devIdx >= 0 && (devIdx < 1 || devIdx + 1 >= fields.size || fields[devIdx + 1] != interfaceName)) {
                return@forEach
            }
            val literal = fields[0].substringBefore('%')
            val bytes = AdbIpLiteralParser.parseIpv6Bytes(literal) ?: return@forEach
            val base = InetAddress.getByAddress(null, bytes) as? Inet6Address ?: return@forEach
            if (!isUsableUnicastIpv6(base)) return@forEach
            val normalized = if (base.isLinkLocalAddress) {
                Inet6Address.getByAddress(null, bytes, interfaceIndex)
            } else {
                base
            }
            results.putIfAbsent(normalized.hostAddress ?: literal, normalized)
            if (results.size >= AdbNetworkPolicy.MAX_CANDIDATES) return results.values.toList()
        }
        return results.values.toList()
    }
}

object AdbNetworkPolicy {
    const val MAX_CANDIDATES = 1024
    val SERVICE_TYPES = mapOf(
        "_adb._tcp." to AdbServiceKind.LEGACY,
        "_adb-tls-connect._tcp." to AdbServiceKind.TLS_CONNECT,
        "_adb-tls-pairing._tcp." to AdbServiceKind.PAIRING
    )

    fun matchesMode(endpoint: AdbEndpoint, mode: AdbMode): Boolean = when (mode) {
        AdbMode.L06_COMPATIBLE -> endpoint.kind == AdbServiceKind.LEGACY
        AdbMode.STANDARD -> endpoint.kind == AdbServiceKind.PAIRING || endpoint.kind == AdbServiceKind.TLS_CONNECT
    }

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
                    zone.isEmpty() || zone.toIntOrNull() == network.interfaceIndex || zone.equals(network.name, ignoreCase = true)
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
            val bytes = AdbIpLiteralParser.parseIpv6Bytes(literal)
                ?: throw IllegalArgumentException("请输入数字 IPv4 或 IPv6 地址。")
            InetAddress.getByAddress(null, bytes)
        } else {
            val bytes = AdbIpLiteralParser.parseIpv4Bytes(literal)
                ?: throw IllegalArgumentException("请输入数字 IPv4 或 IPv6 地址，端口请单独填写。")
            InetAddress.getByAddress(null, bytes)
        }
        require(!address.isAnyLocalAddress && !address.isMulticastAddress) { "设备地址无效。" }
        if (address !is Inet6Address) {
            require(scopeText.isEmpty()) { "IPv4 地址不需要网卡标识。" }
            return address
        }
        val scope = if (scopeText.isEmpty()) 0 else scopeText.toIntOrNull()
            ?: runCatching {
                if (scopeText.length <= 32 && scopeText.none { it == ':' || it == '/' || it.isWhitespace() }) {
                    NetworkInterface.getByName(scopeText)?.index
                } else null
            }.getOrNull()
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
        val own = AdbIpLiteralParser.parseNumeric(local.host.substringBefore('%')) ?: return false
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
        val raw = AdbIpLiteralParser.parseNumeric(host.substringBefore('%')) ?: return null
        if (raw.isLoopbackAddress || raw.isAnyLocalAddress || raw.isMulticastAddress) return null
        val scopeText = host.substringAfter('%', "")
        val owners = if (announced != null) listOf(announced) else networks.filter { network ->
            val scopeMatches = scopeText.isEmpty() ||
                scopeText.toIntOrNull() == network.interfaceIndex ||
                scopeText.equals(network.name, ignoreCase = true)
            scopeMatches && network.addresses.any { belongsTo(raw, it) }
        }
        val owner = owners.singleOrNull() ?: return null
        if (raw is Inet6Address && raw.isLinkLocalAddress && owner.interfaceIndex <= 0) return null
        val address = runCatching { numericAddress(host, owner.interfaceIndex) }.getOrNull() ?: return null
        return AdbEndpoint(AdbIpLiteralParser.formatHost(address).ifEmpty { return null }, port, kind, name.take(160), owner.interfaceIndex, owner.id)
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
        return AdbEndpoint(AdbIpLiteralParser.formatHost(address).ifEmpty { host }, port, kind, interfaceIndex = owner?.interfaceIndex ?: 0, networkId = owner?.id ?: 0)
    }

    fun manualEndpoint(host: String, port: Int, kind: AdbServiceKind): AdbEndpoint {
        val address = numericAddress(host)
        require(port in 1..65535) { "端口应在 1–65535 之间。" }
        if (address is Inet6Address && address.isLinkLocalAddress) {
            require(address.scopeId > 0) { "IPv6 本地地址需要 % 后的网卡编号，请从设备搜索结果中选择。" }
            return AdbEndpoint(AdbIpLiteralParser.formatHost(address), port, kind, interfaceIndex = address.scopeId)
        }
        return AdbEndpoint(AdbIpLiteralParser.formatHost(address), port, kind)
    }

    fun isPrivateIpv4(address: InetAddress): Boolean {
        if (address !is Inet4Address || address.isLinkLocalAddress || address.isLoopbackAddress) return false
        val bytes = address.address
        val b0 = bytes[0].toInt() and 0xff
        val b1 = bytes[1].toInt() and 0xff
        return b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168) || (b0 == 100 && b1 in 64..127)
    }

    fun localBindAddress(network: AdbLanNetwork, target: InetAddress): InetAddress? =
        network.addresses.firstNotNullOfOrNull { local ->
            val candidate = runCatching { numericAddress(local.host, network.interfaceIndex) }.getOrNull()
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
                val addr = AdbIpLiteralParser.parseNumeric(local.host.substringBefore('%')) as? Inet4Address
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
            }.distinct()
            val ipv6Prefixes = network.addresses.mapNotNull { local ->
                val addr = AdbIpLiteralParser.parseNumeric(local.host.substringBefore('%')) as? Inet6Address
                    ?: return@mapNotNull null
                if (!AdbIpv6DiscoveryPolicy.isUsableUnicastIpv6(addr) || addr.isLinkLocalAddress || local.prefixLength !in 1..128) {
                    return@mapNotNull null
                }
                AdbIpLiteralParser.formatIpv6Prefix(addr, local.prefixLength)
            }.distinct()
            val hasLinkLocalIpv6 = network.addresses.any { local ->
                val addr = AdbIpLiteralParser.parseNumeric(local.host.substringBefore('%')) as? Inet6Address
                addr != null && addr.isLinkLocalAddress
            }
            val ipv6Part = when {
                ipv6Prefixes.isNotEmpty() -> "IPv6 ${ipv6Prefixes.joinToString("、")}"
                hasLinkLocalIpv6 -> "IPv6 本地链路"
                else -> null
            }
            when {
                ipv4.isNotEmpty() && ipv6Part != null -> listOf("${ipv4.joinToString("、")} · $ipv6Part（$kindLabel）")
                ipv4.isNotEmpty() -> ipv4.map { "$it（$kindLabel）" }
                ipv6Part != null -> listOf("$ipv6Part（$kindLabel）")
                else -> listOf("${network.name}（$kindLabel）")
            }
        }.distinct()
        return labels.joinToString("、")
    }

    fun filterAndMergeDiscoveredEndpoints(
        endpoints: Collection<AdbEndpoint>,
        networks: List<AdbLanNetwork>,
        mode: AdbMode? = null
    ): List<AdbEndpoint> {
        val filtered = endpoints.filter { endpoint ->
            (mode == null || matchesMode(endpoint, mode)) &&
                candidateBelongsTo(endpoint, networks, allConnected = true)
        }
        return mergeDiscoveredEndpoints(filtered)
    }

    fun mergeDiscoveredEndpoints(endpoints: Collection<AdbEndpoint>): List<AdbEndpoint> {
        val dedupByAddress = LinkedHashMap<String, AdbEndpoint>()
        endpoints.forEach { endpoint ->
            val hostBytes = AdbIpLiteralParser.parseNumeric(endpoint.host)?.address?.joinToString("") { "%02x".format(it.toInt() and 0xff) }
                ?: endpoint.host
            val scopeKey = endpoint.host.substringAfter('%', "")
            val key = "${endpoint.networkId}|${endpoint.kind.ordinal}|$hostBytes|$scopeKey|${endpoint.port}"
            val existing = dedupByAddress[key]
            dedupByAddress[key] = if (existing == null) endpoint else pickMergedEndpoint(existing, endpoint)
        }

        val mergedByPeer = LinkedHashMap<String, AdbEndpoint>()
        dedupByAddress.values.forEach { endpoint ->
            val ipv6Bytes = AdbIpLiteralParser.parseIpv6Bytes(endpoint.host.substringBefore('%'))
            val groupKey = if (ipv6Bytes != null) {
                val iidHex = ipv6Bytes.copyOfRange(8, 16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
                "v6|${endpoint.networkId}|${endpoint.kind.ordinal}|${endpoint.port}|$iidHex"
            } else {
                "v4|${endpoint.networkId}|${endpoint.kind.ordinal}|${endpoint.host}|${endpoint.port}"
            }
            val existing = mergedByPeer[groupKey]
            mergedByPeer[groupKey] = if (existing == null) endpoint else mergeSamePeerEndpoints(existing, endpoint)
        }

        return mergedByPeer.values.sortedWith(
            compareBy<AdbEndpoint> { it.networkId }
                .thenBy { it.kind.ordinal }
                .thenBy { sortKeyForAddress(it.host) }
                .thenBy { it.port }
        )
    }

    private fun pickMergedEndpoint(first: AdbEndpoint, second: AdbEndpoint): AdbEndpoint =
        first.copy(name = preferredName(first.name, second.name))

    private fun mergeSamePeerEndpoints(first: AdbEndpoint, second: AdbEndpoint): AdbEndpoint {
        val rankFirst = addressPriorityRank(first.host)
        val rankSecond = addressPriorityRank(second.host)
        val winner = if (rankSecond < rankFirst) second else first
        return winner.copy(name = preferredName(first.name, second.name))
    }

    private fun addressPriorityRank(host: String): Int {
        val addr = AdbIpLiteralParser.parseNumeric(host) as? Inet6Address ?: return 3
        return when {
            !addr.isLinkLocalAddress && !AdbIpv6DiscoveryPolicy.isUniqueLocalIpv6(addr) -> 0
            !addr.isLinkLocalAddress -> 1
            else -> 2
        }
    }

    private fun preferredName(first: String, second: String): String {
        fun isMeaningful(name: String) = name.isNotBlank() && name != "局域网 ADB 设备"
        return when {
            isMeaningful(first) -> first
            isMeaningful(second) -> second
            first.isNotBlank() -> first
            else -> second
        }
    }

    private fun sortKeyForAddress(host: String): String {
        val raw = AdbIpLiteralParser.parseNumeric(host)?.address ?: return host
        return raw.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun isExplicitSuccess(output: String, exitCode: Int): Boolean =
        exitCode == 0 && output.lineSequence().any { it.trim() == "Success" }
}

data class AdbDiagnosticRecord(
    val stage: String, val result: String, val mode: String,
    val count: Int = 0, val elapsedMs: Long = 0, val errorType: String = "",
    val detail: String = ""
) {
    fun format(): String {
        val base = "mode=${safeToken(mode)} count=${count.coerceAtLeast(0)} elapsed_ms=${elapsedMs.coerceAtLeast(0)} error_type=${safeToken(errorType)}"
        val extra = safeDetail(detail)
        return if (extra.isEmpty()) base else "$base $extra"
    }

    /** 不含 count 的附加信息，供上层在自己的计数后缀后追加，避免重复 count。 */
    fun formatExtra(): String = buildList {
        add("mode=${safeToken(mode)}")
        add("elapsed_ms=${elapsedMs.coerceAtLeast(0)}")
        val error = safeToken(errorType)
        if (error.isNotEmpty()) add("error=$error")
        val extra = safeDetail(detail)
        if (extra.isNotEmpty()) add(extra)
    }.joinToString(" ")

    private companion object {
        fun safeToken(value: String) = value.take(60).filter { (it.isLetterOrDigit() && it.code < 128) || it == '_' }
        fun safeDetail(value: String) = value.take(240).filter {
            (it.isLetterOrDigit() && it.code < 128) || it == '_' || it == '=' || it == ' ' || it == '-' || it == ','
        }.trim()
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
