package dev.deepal.toolbox.adb

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class AdbLocalAddress(val host: String, val prefixLength: Int)

data class AdbLanNetwork(
    val id: Long,
    val interfaceIndex: Int,
    val name: String,
    val addresses: List<AdbLocalAddress>,
    val isCurrent: Boolean,
    val isSystemNetwork: Boolean = true,
    val isHotspot: Boolean = false
)

data class AdbDiscoveryProgress(
    val scannedHosts: Int,
    val totalHosts: Int,
    val foundCount: Int,
    val subnetSummary: String,
    val phaseLabel: String
)

fun interface AdbDiscoveryListener {
    fun onUpdate(progress: AdbDiscoveryProgress, endpoints: List<AdbEndpoint>)
}

interface AdbSubnetSource {
    fun connectedNetworks(): List<AdbLanNetwork>
}

class AndroidAdbSubnetSource(context: Context) : AdbSubnetSource {
    private val app = context.applicationContext

    override fun connectedNetworks(): List<AdbLanNetwork> {
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()
        val activeHandle = manager.activeNetwork?.networkHandle
        val networks = manager.allNetworks.mapNotNull { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return@mapNotNull null
            val properties = manager.getLinkProperties(network) ?: return@mapNotNull null
            val interfaceName = properties.interfaceName.orEmpty()
            val netInterface = runCatching {
                if (interfaceName.isNotEmpty()) NetworkInterface.getByName(interfaceName) else null
            }.getOrNull()
            val interfaceIndex = netInterface?.index ?: 0
            val mutableAddresses = properties.linkAddresses.mapNotNull { link ->
                val address = link.address ?: return@mapNotNull null
                if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isMulticastAddress) return@mapNotNull null
                if (address is Inet4Address && address.isLinkLocalAddress) return@mapNotNull null
                if (address is Inet6Address) {
                    if (!AdbIpv6DiscoveryPolicy.isUsableUnicastIpv6(address)) return@mapNotNull null
                    val normalized = AdbIpLiteralParser.formatIpv6(address.address)
                    if (address.isLinkLocalAddress) {
                        if (interfaceIndex <= 0 || (address.scopeId != 0 && address.scopeId != interfaceIndex)) return@mapNotNull null
                        AdbLocalAddress("$normalized%$interfaceIndex", link.prefixLength)
                    } else {
                        AdbLocalAddress(normalized, link.prefixLength)
                    }
                } else {
                    val host = address.hostAddress ?: return@mapNotNull null
                    AdbLocalAddress(host, link.prefixLength)
                }
            }.toMutableList()
            if (netInterface != null && interfaceIndex > 0) {
                val knownV6Bytes = mutableAddresses.mapNotNull {
                    AdbIpLiteralParser.parseIpv6Bytes(it.host.substringBefore('%'))?.toList()
                }.toHashSet()
                runCatching { netInterface.interfaceAddresses.orEmpty() }.getOrDefault(emptyList()).forEach { ifaceAddr ->
                    val addr = ifaceAddr.address as? Inet6Address ?: return@forEach
                    if (!addr.isLinkLocalAddress || !AdbIpv6DiscoveryPolicy.isUsableUnicastIpv6(addr)) return@forEach
                    if (addr.scopeId != 0 && addr.scopeId != interfaceIndex) return@forEach
                    val rawBytes = addr.address.toList()
                    if (rawBytes in knownV6Bytes) return@forEach
                    knownV6Bytes += rawBytes
                    val normalized = AdbIpLiteralParser.formatIpv6(addr.address)
                    val prefix = ifaceAddr.networkPrefixLength.toInt().let { if (it in 1..128) it else 64 }
                    mutableAddresses += AdbLocalAddress("$normalized%$interfaceIndex", prefix)
                }
            }
            val onLinkRoutes = if (interfaceName.isEmpty()) {
                emptyList()
            } else {
                properties.routes.mapNotNull { route ->
                    if (Build.VERSION.SDK_INT >= 33 && route.type != RouteInfo.RTN_UNICAST) return@mapNotNull null
                    if (route.isDefaultRoute) return@mapNotNull null
                    val gw = route.gateway
                    if (gw != null && !gw.isAnyLocalAddress) return@mapNotNull null
                    if (route.`interface` != interfaceName) return@mapNotNull null
                    val dest = route.destination ?: return@mapNotNull null
                    val addr = dest.address as? Inet6Address ?: return@mapNotNull null
                    if (!AdbIpv6DiscoveryPolicy.isUsableUnicastIpv6(addr) || addr.isLinkLocalAddress) return@mapNotNull null
                    if (dest.prefixLength !in 64..127) return@mapNotNull null
                    AdbLocalAddress(AdbIpLiteralParser.formatIpv6(addr.address), dest.prefixLength)
                }
            }
            val addresses = AdbIpv6DiscoveryPolicy.applyOnLinkIpv6Routes(mutableAddresses, onLinkRoutes)
            if (addresses.isEmpty()) return@mapNotNull null
            AdbLanNetwork(
                network.networkHandle,
                interfaceIndex,
                interfaceName.ifBlank { "局域网" },
                addresses,
                network.networkHandle == activeHandle,
                isSystemNetwork = true,
                isHotspot = false
            )
        }.toMutableList()

        // 补充读取手机自开个人热点等未出现在 ConnectivityManager.allNetworks 中的本地局域网接口
        val knownIndexes = networks.map { it.interfaceIndex }.filter { it > 0 }.toSet()
        val knownNames = networks.map { it.name.lowercase() }.toSet()
        val knownIps = networks.flatMap { net -> net.addresses.map { it.host.substringBefore('%') } }.toSet()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        interfaces.forEach { ni ->
            val alive = runCatching { ni.isUp && !ni.isLoopback }.getOrDefault(false)
            if (!alive) return@forEach
            val name = ni.name.orEmpty()
            if (!AdbLocalInterfaceFilter.isHotspotOrLanInterface(name)) return@forEach
            if ((ni.index > 0 && ni.index in knownIndexes) || name.lowercase() in knownNames) return@forEach
            val localAddresses = ni.interfaceAddresses.mapNotNull { ifaceAddr ->
                val addr = ifaceAddr.address ?: return@mapNotNull null
                when (addr) {
                    is Inet4Address -> {
                        if (!AdbNetworkPolicy.isPrivateIpv4(addr)) return@mapNotNull null
                        val host = addr.hostAddress ?: return@mapNotNull null
                        if (host in knownIps) return@mapNotNull null
                        val prefix = ifaceAddr.networkPrefixLength.toInt().let { if (it in 1..32) it else 24 }
                        AdbLocalAddress(host, prefix)
                    }
                    is Inet6Address -> {
                        if (!AdbIpv6DiscoveryPolicy.isUsableUnicastIpv6(addr)) return@mapNotNull null
                        val formatted = AdbIpLiteralParser.formatIpv6(addr.address)
                        if (formatted in knownIps) return@mapNotNull null
                        val prefix = ifaceAddr.networkPrefixLength.toInt().let { if (it in 1..128) it else 64 }
                        if (addr.isLinkLocalAddress) {
                            if (ni.index <= 0) return@mapNotNull null
                            AdbLocalAddress("$formatted%${ni.index}", prefix)
                        } else {
                            AdbLocalAddress(formatted, prefix)
                        }
                    }
                    else -> null
                }
            }
            if (localAddresses.isEmpty()) return@forEach
            networks += AdbLanNetwork(
                id = -1000L - ni.index.toLong(),
                interfaceIndex = ni.index,
                name = name.ifBlank { "个人热点" },
                addresses = localAddresses,
                isCurrent = false,
                isSystemNetwork = false,
                isHotspot = true
            )
        }

        if (networks.any { it.isCurrent }) return networks
        val preferredIndex = networks.indexOfFirst { it.isSystemNetwork }.let { if (it >= 0) it else 0 }
        return networks.mapIndexed { index, network ->
            if (index == preferredIndex) network.copy(isCurrent = true) else network
        }
    }
}

fun interface AdbDiscoveryPort {
    fun discover(networks: List<AdbLanNetwork>, timeoutMs: Long): List<AdbEndpoint>

    fun discover(
        networks: List<AdbLanNetwork>,
        timeoutMs: Long,
        listener: AdbDiscoveryListener?
    ): List<AdbEndpoint> = discover(networks, timeoutMs)

    fun discover(
        networks: List<AdbLanNetwork>,
        timeoutMs: Long,
        mode: AdbMode?,
        listener: AdbDiscoveryListener?,
        onMetrics: ((String) -> Unit)?
    ): List<AdbEndpoint> = discover(networks, timeoutMs, listener)
}

internal fun interface AdbPortProbe {
    fun isOpen(target: AdbScanTarget, timeoutMs: Int, activeSockets: MutableSet<Socket>): Boolean
}

internal class AdbLanPortScanner(
    private val probe: AdbPortProbe,
    private val concurrency: Int = 48,
    private val socketTimeoutMs: Int = 450
) {
    private val cancelled = AtomicBoolean(false)
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()

    fun cancel() {
        cancelled.set(true)
        activeSockets.forEach { socket -> runCatching { socket.close() } }
    }

    fun scan(
        targets: List<AdbScanTarget>,
        totalTimeoutMs: Long,
        onProgress: (scanned: Int, total: Int, foundEndpoint: AdbEndpoint?) -> Unit
    ): List<AdbEndpoint> {
        if (targets.isEmpty()) {
            onProgress(0, 0, null)
            return emptyList()
        }
        cancelled.set(false)
        val total = targets.size
        val scanned = AtomicInteger(0)
        val lastEmitNanos = AtomicLong(0L)
        val doneLatch = CountDownLatch(total)
        val found = ConcurrentHashMap<String, AdbEndpoint>()
        val workerSeq = AtomicInteger(1)
        val poolSize = minOf(concurrency.coerceAtLeast(1), total)
        val executor = Executors.newFixedThreadPool(poolSize) { runnable ->
            Thread(runnable, "deepal-adb-scan-${workerSeq.getAndIncrement()}").apply { isDaemon = true }
        }
        try {
            targets.forEach { target ->
                executor.execute {
                    try {
                        if (cancelled.get() || Thread.currentThread().isInterrupted) return@execute
                        val isOpen = probe.isOpen(target, socketTimeoutMs, activeSockets)
                        var newEndpoint: AdbEndpoint? = null
                        if (isOpen && !cancelled.get()) {
                            val endpoint = AdbEndpoint(
                                host = target.host,
                                port = target.port,
                                kind = AdbServiceKind.LEGACY,
                                name = "局域网 ADB 设备",
                                interfaceIndex = target.network.interfaceIndex,
                                networkId = target.network.id
                            )
                            found["${endpoint.networkId}|${endpoint.host}|${endpoint.port}"] = endpoint
                            newEndpoint = endpoint
                        }
                        val done = scanned.incrementAndGet()
                        val now = System.nanoTime()
                        val prev = lastEmitNanos.get()
                        if (newEndpoint != null || done == total || now - prev >= TimeUnit.MILLISECONDS.toNanos(100)) {
                            lastEmitNanos.compareAndSet(prev, now)
                            onProgress(done, total, newEndpoint)
                        }
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalTimeoutMs.coerceAtLeast(300))
            while (System.nanoTime() < deadline) {
                if (Thread.interrupted()) throw InterruptedException()
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceIn(1, 50)
                if (doneLatch.await(remainingMs, TimeUnit.MILLISECONDS)) break
            }
            if (doneLatch.count > 0) {
                cancel()
                executor.shutdownNow()
            }
        } catch (interrupted: InterruptedException) {
            cancel()
            executor.shutdownNow()
            Thread.currentThread().interrupt()
            throw interrupted
        } finally {
            activeSockets.forEach { socket -> runCatching { socket.close() } }
            activeSockets.clear()
            executor.shutdownNow()
        }
        return AdbNetworkPolicy.mergeDiscoveredEndpoints(found.values)
    }

    companion object {
        fun system(
            context: Context,
            concurrency: Int = 48,
            socketTimeoutMs: Int = 450
        ): AdbLanPortScanner {
            val app = context.applicationContext
            val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val systemNetworkByHandle = connectivity?.allNetworks?.associateBy { it.networkHandle }.orEmpty()
            return AdbLanPortScanner(AdbPortProbe { target, timeoutMs, sockets ->
                val socket = Socket()
                sockets += socket
                try {
                    val targetAddress = AdbNetworkPolicy.numericAddress(target.host, target.network.interfaceIndex)
                    if (target.network.isSystemNetwork) {
                        val androidNetwork = systemNetworkByHandle[target.network.id] ?: return@AdbPortProbe false
                        androidNetwork.bindSocket(socket)
                    } else {
                        val localBind = AdbNetworkPolicy.localBindAddress(target.network, targetAddress)
                            ?: return@AdbPortProbe false
                        socket.bind(InetSocketAddress(localBind, 0))
                    }
                    socket.connect(InetSocketAddress(targetAddress, target.port), timeoutMs)
                    true
                } catch (_: Throwable) {
                    false
                } finally {
                    sockets.remove(socket)
                    runCatching { socket.close() }
                }
            }, concurrency = concurrency, socketTimeoutMs = socketTimeoutMs)
        }
    }
}

internal data class AdbIpv6NeighborResult(
    val targets: List<AdbScanTarget>,
    val icmpCount: Int,
    val multicastCount: Int,
    val systemNeighCount: Int,
    val icmpStatus: String = "skip",
    val mcastStatus: String = "skip",
    val neighStatus: String = "skip"
)

internal fun defaultJvmSocketErrorToken(error: Throwable): String = when (error) {
    is SecurityException -> "denied"
    is java.net.SocketException -> "sock_err"
    is IOException -> "io_err"
    else -> "err"
}

internal fun runUdpDiscoveryProbe(
    socket: DatagramSocket,
    activeSockets: MutableSet<DatagramSocket>,
    cancelled: AtomicBoolean,
    targetAddress: InetAddress,
    port: Int,
    payloads: List<ByteArray>,
    windowMs: Long,
    configureSocket: (DatagramSocket) -> Unit = {},
    errorTokenOf: (Throwable) -> String = ::defaultJvmSocketErrorToken,
    onPacketReceived: (InetAddress?) -> Boolean
): String {
    var receivedPeer = false
    activeSockets += socket
    try {
        if (cancelled.get() || Thread.currentThread().isInterrupted) return "skip"
        socket.soTimeout = 120
        configureSocket(socket)
        var sendSuccess = false
        var lastSendError: Throwable? = null
        for (payload in payloads) {
            if (cancelled.get() || Thread.currentThread().isInterrupted) return "skip"
            try {
                socket.send(DatagramPacket(payload, payload.size, targetAddress, port))
                sendSuccess = true
            } catch (error: Throwable) {
                lastSendError = error
            }
        }
        if (!sendSuccess) {
            return if (cancelled.get() || Thread.currentThread().isInterrupted) {
                "skip"
            } else {
                AdbIpv6DiscoveryPolicy.prefixedErrorToken("send", errorTokenOf(lastSendError ?: IOException()))
            }
        }
        val started = System.nanoTime()
        val retryAt = started + TimeUnit.MILLISECONDS.toNanos(260)
        val deadline = started + TimeUnit.MILLISECONDS.toNanos(windowMs)
        var retried = false
        val recvBuf = ByteArray(1536)
        var recvError: Throwable? = null
        while (!cancelled.get() && !Thread.currentThread().isInterrupted) {
            val now = System.nanoTime()
            if (now >= deadline) break
            if (!retried && now >= retryAt) {
                retried = true
                for (payload in payloads) {
                    if (cancelled.get() || Thread.currentThread().isInterrupted) break
                    runCatching { socket.send(DatagramPacket(payload, payload.size, targetAddress, port)) }
                }
            }
            val packet = DatagramPacket(recvBuf, recvBuf.size)
            val received = try {
                socket.receive(packet)
                true
            } catch (_: java.net.SocketTimeoutException) {
                false
            } catch (error: Throwable) {
                if (!cancelled.get() && !Thread.currentThread().isInterrupted && recvError == null) {
                    recvError = error
                }
                break
            }
            if (received && onPacketReceived(packet.address)) {
                receivedPeer = true
            }
        }
        val isCancelled = cancelled.get() || Thread.currentThread().isInterrupted
        val recvErrorToken = if (isCancelled) {
            null
        } else {
            recvError?.let { AdbIpv6DiscoveryPolicy.prefixedErrorToken("recv", errorTokenOf(it)) }
        }
        return AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
            hasPeers = receivedPeer,
            cancelled = isCancelled,
            recvErrorToken = recvErrorToken
        )
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return if (receivedPeer) "ok" else "skip"
    } catch (error: java.net.SocketException) {
        val isCancelled = cancelled.get() || Thread.currentThread().isInterrupted
        return AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
            hasPeers = receivedPeer,
            cancelled = isCancelled,
            recvErrorToken = if (isCancelled) null else AdbIpv6DiscoveryPolicy.prefixedErrorToken("sock", errorTokenOf(error))
        )
    } catch (error: Exception) {
        val isCancelled = cancelled.get() || Thread.currentThread().isInterrupted
        return AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
            hasPeers = receivedPeer,
            cancelled = isCancelled,
            recvErrorToken = if (isCancelled) null else AdbIpv6DiscoveryPolicy.prefixedErrorToken("sock", errorTokenOf(error))
        )
    } finally {
        activeSockets.remove(socket)
        runCatching { socket.close() }
    }
}

/**
 * 免 root 的局域网 IPv6 邻近节点发现器：
 * 1) Android 公开非特权 ICMPv6 Socket（Os.socket(AF_INET6, SOCK_DGRAM, IPPROTO_ICMPV6)）向 ff02::1 发送 Echo Request；
 * 2) 持有 MulticastLock 向 ff02::fb:5353（mDNS）与 ff02::c:1900（SSDP）发组播查询诱出在线设备来源地址；
 * 3) 最佳努力只读读取 /system/bin/ip -6 neigh（Android 11+ 若 SELinux 拒绝则静默忽略）。
 */
internal class AndroidIpv6NeighborCollector(private val app: Context) {
    private val cancelled = AtomicBoolean(false)
    private val activeSockets = ConcurrentHashMap.newKeySet<DatagramSocket>()
    private val activeProcesses = ConcurrentHashMap.newKeySet<Process>()

    fun cancel() {
        cancelled.set(true)
        activeSockets.forEach { sock -> runCatching { sock.close() } }
        activeProcesses.forEach { proc -> runCatching { proc.destroyForcibly() } }
    }

    fun collectTargets(
        networks: List<AdbLanNetwork>,
        port: Int = AdbSubnetScannerPolicy.DEFAULT_LEGACY_PORT,
        windowMs: Long = 1_200L
    ): AdbIpv6NeighborResult {
        val candidates = networks.filter { it.interfaceIndex > 0 }
        if (candidates.isEmpty() || cancelled.get()) {
            return AdbIpv6NeighborResult(emptyList(), 0, 0, 0, "skip", "skip", "skip")
        }
        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val systemNetworkByHandle = connectivity?.allNetworks?.associateBy { it.networkHandle }.orEmpty()

        val allTargets = LinkedHashMap<String, AdbScanTarget>()
        val icmpPeers = AtomicInteger(0)
        val mcastPeers = AtomicInteger(0)
        val neighPeers = AtomicInteger(0)
        val icmpStatuses = ConcurrentHashMap<Long, String>()
        val mcastStatuses = ConcurrentHashMap<Long, String>()
        val neighStatuses = ConcurrentHashMap<Long, String>()

        val latch = CountDownLatch(candidates.size)
        val perNetworkTargets = ConcurrentHashMap<Long, List<AdbScanTarget>>()
        val workers = candidates.map { network ->
            Thread({
                try {
                    if (cancelled.get()) return@Thread
                    val systemNetwork = if (network.isSystemNetwork) systemNetworkByHandle[network.id] else null
                    val ownBytes = network.addresses.mapNotNull {
                        AdbIpLiteralParser.parseIpv6Bytes(it.host.substringBefore('%'))?.toList()
                    }.toSet()
                    val icmpSet = ConcurrentHashMap<String, Inet6Address>()
                    val mcastSet = ConcurrentHashMap<String, Inet6Address>()
                    val neighSet = ConcurrentHashMap<String, Inet6Address>()

                    val subLatch = CountDownLatch(2)
                    val t1 = Thread({
                        try {
                            icmpStatuses[network.id] = collectViaIcmpv6Multicast(network, systemNetwork, ownBytes, windowMs, icmpSet)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        } catch (error: Exception) {
                            if (!cancelled.get() && !Thread.currentThread().isInterrupted) {
                                icmpStatuses.putIfAbsent(network.id, prefixedErrnoToken("sock", error))
                            }
                        } finally {
                            subLatch.countDown()
                        }
                    }, "deepal-v6-icmp-${network.interfaceIndex}").apply { isDaemon = true; start() }
                    val t2 = Thread({
                        try {
                            mcastStatuses[network.id] = collectViaUdpMulticast(network, systemNetwork, ownBytes, windowMs, mcastSet)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        } catch (error: Exception) {
                            if (!cancelled.get() && !Thread.currentThread().isInterrupted) {
                                mcastStatuses.putIfAbsent(network.id, prefixedErrnoToken("sock", error))
                            }
                        } finally {
                            subLatch.countDown()
                        }
                    }, "deepal-v6-mcast-${network.interfaceIndex}").apply { isDaemon = true; start() }

                    val subFinished = subLatch.await(windowMs + 400L, TimeUnit.MILLISECONDS)
                    if (!subFinished) {
                        t1.interrupt()
                        t2.interrupt()
                    }
                    runCatching { t1.join(100) }
                    runCatching { t2.join(100) }

                    if (!cancelled.get() && !Thread.currentThread().isInterrupted) {
                        neighStatuses[network.id] = collectViaSystemNeighbors(network, ownBytes, neighSet)
                    }

                    icmpPeers.addAndGet(icmpSet.size)
                    mcastPeers.addAndGet(mcastSet.size)
                    neighPeers.addAndGet(neighSet.size)

                    val combinedPeers = LinkedHashMap<String, Inet6Address>()
                    icmpSet.forEach { (k, v) -> combinedPeers.putIfAbsent(k, v) }
                    mcastSet.forEach { (k, v) -> combinedPeers.putIfAbsent(k, v) }
                    neighSet.forEach { (k, v) -> combinedPeers.putIfAbsent(k, v) }
                    perNetworkTargets[network.id] = AdbIpv6DiscoveryPolicy.deriveTargets(combinedPeers.values, network, port)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }, "deepal-v6-net-${network.interfaceIndex}").apply { isDaemon = true; start() }
        }

        try {
            val finished = latch.await(windowMs + 1_300L, TimeUnit.MILLISECONDS)
            if (!finished) {
                cancel()
                workers.forEach { it.interrupt() }
            }
        } finally {
            workers.forEach { runCatching { it.join(100) } }
        }
        candidates.forEach { network ->
            perNetworkTargets[network.id].orEmpty().forEach { target ->
                allTargets.putIfAbsent("${target.network.id}|${target.host}|${target.port}", target)
            }
        }
        return AdbIpv6NeighborResult(
            targets = allTargets.values.toList(),
            icmpCount = icmpPeers.get(),
            multicastCount = mcastPeers.get(),
            systemNeighCount = neighPeers.get(),
            icmpStatus = AdbIpv6DiscoveryPolicy.summarizeChannelStatus(candidates.mapNotNull { icmpStatuses[it.id] }),
            mcastStatus = AdbIpv6DiscoveryPolicy.summarizeChannelStatus(candidates.mapNotNull { mcastStatuses[it.id] }),
            neighStatus = AdbIpv6DiscoveryPolicy.summarizeChannelStatus(candidates.mapNotNull { neighStatuses[it.id] })
        )
    }

    private fun collectViaIcmpv6Multicast(
        network: AdbLanNetwork,
        systemNetwork: Network?,
        ownBytes: Set<List<Byte>>,
        windowMs: Long,
        out: ConcurrentHashMap<String, Inet6Address>
    ): String {
        val fd = try {
            Os.socket(OsConstants.AF_INET6, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMPV6)
        } catch (error: Throwable) {
            return prefixedErrnoToken("sock", error)
        }
        var receivedPeer = false
        var pollError = false
        try {
            if (cancelled.get() || Thread.currentThread().isInterrupted) return "skip"
            if (systemNetwork != null) {
                runCatching { systemNetwork.bindSocket(fd) }
            } else {
                localLinkLocalAddress(network)?.let { localAddr ->
                    runCatching { Os.bind(fd, localAddr, 0) }
                }
            }
            runCatching {
                Os.setsockoptInt(fd, OsConstants.IPPROTO_IPV6, OsConstants.IPV6_MULTICAST_IF, network.interfaceIndex)
            }
            val group = Inet6Address.getByAddress(null, FF02_1_BYTES, network.interfaceIndex)
            val firstReq = buildIcmpv6EchoRequest(1)
            try {
                Os.sendto(fd, firstReq, 0, firstReq.size, 0, group, 0)
            } catch (error: Throwable) {
                return if (cancelled.get() || Thread.currentThread().isInterrupted) {
                    "skip"
                } else {
                    prefixedErrnoToken("send", error)
                }
            }

            val started = System.nanoTime()
            val secondSendAt = started + TimeUnit.MILLISECONDS.toNanos(220)
            val deadline = started + TimeUnit.MILLISECONDS.toNanos(windowMs)
            var sentSecond = false
            val buffer = ByteArray(256)
            val pollFd = StructPollfd().apply {
                this.fd = fd
                this.events = OsConstants.POLLIN.toShort()
            }

            var recvError: Throwable? = null
            while (!cancelled.get() && !Thread.currentThread().isInterrupted) {
                val now = System.nanoTime()
                if (now >= deadline) break
                if (!sentSecond && now >= secondSendAt) {
                    sentSecond = true
                    val secondReq = buildIcmpv6EchoRequest(2)
                    runCatching { Os.sendto(fd, secondReq, 0, secondReq.size, 0, group, 0) }
                }
                val nextWake = if (!sentSecond) minOf(deadline, secondSendAt) else deadline
                val timeout = TimeUnit.NANOSECONDS.toMillis(nextWake - now).coerceIn(10, 80).toInt()
                val ready = try {
                    Os.poll(arrayOf(pollFd), timeout)
                } catch (error: Throwable) {
                    if (!cancelled.get() && !Thread.currentThread().isInterrupted) recvError = error
                    break
                }
                if (ready > 0) {
                    val revents = pollFd.revents.toInt()
                    if ((revents and OsConstants.POLLIN) != 0) {
                        val src = InetSocketAddress(0)
                        val len = try {
                            Os.recvfrom(fd, buffer, 0, buffer.size, 0, src)
                        } catch (error: Throwable) {
                            if (!cancelled.get() && !Thread.currentThread().isInterrupted && recvError == null) {
                                recvError = error
                            }
                            -1
                        }
                        if (len > 0 && recordPeerAddress(src.address, network.interfaceIndex, ownBytes, out)) {
                            receivedPeer = true
                        }
                    } else if ((revents and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL)) != 0) {
                        if (!cancelled.get() && !Thread.currentThread().isInterrupted) pollError = true
                        break
                    }
                }
            }
            val isCancelled = cancelled.get() || Thread.currentThread().isInterrupted
            val recvErrorToken = if (isCancelled) null else recvError?.let { prefixedErrnoToken("recv", it) }
            return AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
                hasPeers = receivedPeer,
                cancelled = isCancelled,
                recvErrorToken = recvErrorToken,
                pollError = pollError
            )
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return if (receivedPeer) "ok" else "skip"
        } catch (error: Exception) {
            val isCancelled = cancelled.get() || Thread.currentThread().isInterrupted
            return AdbIpv6DiscoveryPolicy.resolveProbeOutcome(
                hasPeers = receivedPeer,
                cancelled = isCancelled,
                recvErrorToken = if (isCancelled) null else prefixedErrnoToken("recv", error),
                pollError = pollError
            )
        } finally {
            runCatching { Os.close(fd) }
        }
    }

    private fun collectViaUdpMulticast(
        network: AdbLanNetwork,
        systemNetwork: Network?,
        ownBytes: Set<List<Byte>>,
        windowMs: Long,
        out: ConcurrentHashMap<String, Inet6Address>
    ): String {
        val mDnsQueries = listOf(
            buildMdnsPtrQuery("_services._dns-sd._udp.local"),
            buildMdnsPtrQuery("_adb._tcp.local")
        )
        val ssdpQuery = listOf(
            "M-SEARCH * HTTP/1.1\r\nHOST: [ff02::c]:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: ssdp:all\r\n\r\n"
                .toByteArray(Charsets.US_ASCII)
        )
        val mDnsStatus = AtomicReference("skip")
        val ssdpStatus = AtomicReference("skip")
        val subLatch = CountDownLatch(2)
        val mDnsThread = Thread({
            try {
                mDnsStatus.set(probeUdpMulticastGroup(network, systemNetwork, FF02_FB_BYTES, 5353, mDnsQueries, ownBytes, windowMs, out))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Exception) {
                if (!cancelled.get() && !Thread.currentThread().isInterrupted) {
                    mDnsStatus.set(prefixedErrnoToken("sock", error))
                }
            } finally {
                subLatch.countDown()
            }
        }, "deepal-v6-mdns-${network.interfaceIndex}").apply { isDaemon = true; start() }
        val ssdpThread = Thread({
            try {
                ssdpStatus.set(probeUdpMulticastGroup(network, systemNetwork, FF02_C_BYTES, 1900, ssdpQuery, ownBytes, windowMs, out))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Exception) {
                if (!cancelled.get() && !Thread.currentThread().isInterrupted) {
                    ssdpStatus.set(prefixedErrnoToken("sock", error))
                }
            } finally {
                subLatch.countDown()
            }
        }, "deepal-v6-ssdp-${network.interfaceIndex}").apply { isDaemon = true; start() }
        try {
            val finished = subLatch.await(windowMs + 250L, TimeUnit.MILLISECONDS)
            if (!finished) {
                mDnsThread.interrupt()
                ssdpThread.interrupt()
            }
        } catch (_: InterruptedException) {
            mDnsThread.interrupt()
            ssdpThread.interrupt()
            Thread.currentThread().interrupt()
        } finally {
            runCatching { mDnsThread.join(150) }
            runCatching { ssdpThread.join(150) }
        }
        return AdbIpv6DiscoveryPolicy.summarizeChannelStatus(listOf(mDnsStatus.get(), ssdpStatus.get()))
    }

    private fun probeUdpMulticastGroup(
        network: AdbLanNetwork,
        systemNetwork: Network?,
        groupBytes: ByteArray,
        port: Int,
        payloads: List<ByteArray>,
        ownBytes: Set<List<Byte>>,
        windowMs: Long,
        out: ConcurrentHashMap<String, Inet6Address>
    ): String {
        if (cancelled.get() || Thread.currentThread().isInterrupted) return "skip"
        val sock = try {
            MulticastSocket(InetSocketAddress(InetAddress.getByAddress(IPV6_ANY_BYTES), 0))
        } catch (error: Throwable) {
            return if (cancelled.get() || Thread.currentThread().isInterrupted) {
                "skip"
            } else {
                prefixedErrnoToken("sock", error)
            }
        }
        val group = try {
            Inet6Address.getByAddress(null, groupBytes, network.interfaceIndex)
        } catch (error: Throwable) {
            runCatching { sock.close() }
            return if (cancelled.get() || Thread.currentThread().isInterrupted) {
                "skip"
            } else {
                prefixedErrnoToken("sock", error)
            }
        }
        return runUdpDiscoveryProbe(
            socket = sock,
            activeSockets = activeSockets,
            cancelled = cancelled,
            targetAddress = group,
            port = port,
            payloads = payloads,
            windowMs = windowMs,
            configureSocket = { s ->
                val multicastSocket = s as MulticastSocket
                if (systemNetwork != null) {
                    runCatching { systemNetwork.bindSocket(multicastSocket) }
                }
                if (network.interfaceIndex > 0) {
                    runCatching {
                        NetworkInterface.getByIndex(network.interfaceIndex)?.let { iface ->
                            multicastSocket.networkInterface = iface
                        }
                    }
                }
            },
            errorTokenOf = ::errnoToken,
            onPacketReceived = { addr -> recordPeerAddress(addr, network.interfaceIndex, ownBytes, out) }
        )
    }

    private fun collectViaSystemNeighbors(
        network: AdbLanNetwork,
        ownBytes: Set<List<Byte>>,
        out: ConcurrentHashMap<String, Inet6Address>
    ): String {
        val ifaceName = network.name.trim()
        if (ifaceName.isEmpty() || ifaceName.length > 32) return "skip"
        val safeName = ifaceName.all { c ->
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '.' || c == '-' || c == ':'
        }
        if (!safeName || cancelled.get()) return "skip"
        val process = try {
            ProcessBuilder("/system/bin/ip", "-6", "neigh", "show", "dev", ifaceName)
                .redirectErrorStream(true)
                .start()
        } catch (error: Throwable) {
            return errnoToken(error)
        }
        activeProcesses += process
        if (cancelled.get() || Thread.currentThread().isInterrupted) {
            runCatching { process.destroyForcibly() }
            activeProcesses.remove(process)
            return "skip"
        }
        val output = ByteArrayOutputStream()
        val reader = Thread({
            runCatching {
                val buf = ByteArray(2048)
                process.inputStream.use { stream ->
                    while (output.size() < 65536) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        val writable = minOf(n, 65536 - output.size())
                        output.write(buf, 0, writable)
                    }
                }
            }
        }, "deepal-v6-neigh-read").apply { isDaemon = true; start() }
        try {
            if (!process.waitFor(800, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                return AdbIpv6DiscoveryPolicy.resolveWaitTimeoutStatus(
                    cancelled.get() || Thread.currentThread().isInterrupted
                )
            }
            reader.join(200)
            if (cancelled.get() || Thread.currentThread().isInterrupted) return "skip"
            val exitCode = process.exitValue()
            val rawText = output.toString(Charsets.UTF_8.name())
            if (exitCode != 0) {
                val lower = rawText.lowercase()
                return if ("permission denied" in lower || "eacces" in lower || "operation not permitted" in lower) {
                    "denied"
                } else {
                    "exit_${exitCode.coerceIn(1, 255)}"
                }
            }
            val parsed = AdbIpv6DiscoveryPolicy.parseLinuxIpv6Neighbors(
                rawText,
                ifaceName,
                network.interfaceIndex
            )
            parsed.forEach { addr -> recordPeerAddress(addr, network.interfaceIndex, ownBytes, out) }
            return "ok"
        } catch (interrupted: InterruptedException) {
            runCatching { process.destroyForcibly() }
            Thread.currentThread().interrupt()
            return "skip"
        } catch (error: Throwable) {
            runCatching { process.destroyForcibly() }
            return if (cancelled.get() || Thread.currentThread().isInterrupted) "skip" else errnoToken(error)
        } finally {
            activeProcesses.remove(process)
        }
    }

    private fun errnoToken(error: Throwable): String {
        val errno = (error as? ErrnoException) ?: (error.cause as? ErrnoException)
        if (errno != null) {
            return when (errno.errno) {
                OsConstants.EACCES -> "eacces"
                OsConstants.EPERM -> "eperm"
                OsConstants.EINVAL -> "einval"
                OsConstants.ENETUNREACH -> "enetunreach"
                OsConstants.EHOSTUNREACH -> "ehostunreach"
                OsConstants.EADDRNOTAVAIL -> "eaddrnotavail"
                OsConstants.EPROTONOSUPPORT -> "eprotonosupport"
                OsConstants.EAFNOSUPPORT -> "eafnosupport"
                OsConstants.ENOENT -> "enoent"
                else -> "errno_${errno.errno}"
            }
        }
        return defaultJvmSocketErrorToken(error)
    }

    private fun prefixedErrnoToken(prefix: String, error: Throwable): String =
        AdbIpv6DiscoveryPolicy.prefixedErrorToken(prefix, errnoToken(error))

    private fun recordPeerAddress(
        address: InetAddress?,
        interfaceIndex: Int,
        ownBytes: Set<List<Byte>>,
        out: ConcurrentHashMap<String, Inet6Address>
    ): Boolean {
        val v6 = address as? Inet6Address ?: return false
        if (!AdbIpv6DiscoveryPolicy.isUsableUnicastIpv6(v6)) return false
        val bytes = v6.address
        if (bytes.toList() in ownBytes) return false
        val normalized = if (v6.isLinkLocalAddress) {
            if (interfaceIndex <= 0 || (v6.scopeId > 0 && v6.scopeId != interfaceIndex)) return false
            Inet6Address.getByAddress(null, bytes, interfaceIndex)
        } else {
            InetAddress.getByAddress(null, bytes) as? Inet6Address ?: return false
        }
        val key = "${AdbIpLiteralParser.formatIpv6(bytes)}%${if (normalized.isLinkLocalAddress) interfaceIndex else 0}"
        out.putIfAbsent(key, normalized)
        return true
    }

    private fun localLinkLocalAddress(network: AdbLanNetwork): Inet6Address? =
        network.addresses.firstNotNullOfOrNull { local ->
            val addr = runCatching {
                AdbNetworkPolicy.numericAddress(local.host, network.interfaceIndex)
            }.getOrNull() as? Inet6Address
            addr?.takeIf { it.isLinkLocalAddress }
        }

    companion object {
        private val FF02_1_BYTES = byteArrayOf(0xff.toByte(), 0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)
        private val FF02_FB_BYTES = byteArrayOf(0xff.toByte(), 0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xfb.toByte())
        private val FF02_C_BYTES = byteArrayOf(0xff.toByte(), 0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x0c)
        private val IPV6_ANY_BYTES = ByteArray(16)

        private fun buildIcmpv6EchoRequest(sequence: Int): ByteArray = ByteArray(16).apply {
            this[0] = 128.toByte()
            this[6] = ((sequence ushr 8) and 0xff).toByte()
            this[7] = (sequence and 0xff).toByte()
            byteArrayOf(0x44, 0x45, 0x45, 0x50, 0x41, 0x4c, 0x00, 0x00).copyInto(this, 8)
        }

        private fun buildMdnsPtrQuery(name: String): ByteArray {
            val out = ByteArrayOutputStream(64)
            out.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            name.split('.').filter { it.isNotEmpty() }.forEach { label ->
                val raw = label.toByteArray(Charsets.US_ASCII)
                out.write(raw.size and 0x3f)
                out.write(raw)
            }
            out.write(0)
            out.write(byteArrayOf(0x00, 0x0c, 0x00, 0x01))
            return out.toByteArray()
        }
    }
}

class AdbDiscovery(context: Context) : AdbDiscoveryPort {
    private data class ServiceKey(val networkId: Long, val type: String, val name: String)

    private val app = context.applicationContext

    override fun discover(networks: List<AdbLanNetwork>, timeoutMs: Long): List<AdbEndpoint> =
        discover(networks, timeoutMs, null, null, null)

    override fun discover(
        networks: List<AdbLanNetwork>,
        timeoutMs: Long,
        listener: AdbDiscoveryListener?
    ): List<AdbEndpoint> =
        discover(networks, timeoutMs, null, listener, null)

    override fun discover(
        networks: List<AdbLanNetwork>,
        timeoutMs: Long,
        mode: AdbMode?,
        listener: AdbDiscoveryListener?,
        onMetrics: ((String) -> Unit)?
    ): List<AdbEndpoint> {
        val selected = networks.distinctBy { it.id }
        if (selected.isEmpty()) throw IOException("未检测到已连接的 Wi-Fi、以太网或个人热点，请连接后再搜索。")

        val manager = app.getSystemService(Context.NSD_SERVICE) as? NsdManager
        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val networkAwareApiAvailable = Build.VERSION.SDK_INT >= 33
        val systemNetworks = selected.filter { it.isSystemNetwork }
        val serviceNetworks = if (networkAwareApiAvailable) {
            systemNetworks
        } else {
            AdbNetworkPolicy.discoverableNetworks(systemNetworks, allConnected = false, networkBoundNsdAvailable = false)
        }
        val runPortScans = mode != AdbMode.STANDARD
        val ipv4Targets = if (runPortScans) AdbSubnetScannerPolicy.scanTargets(selected) else emptyList()
        val subnetSummary = AdbNetworkPolicy.describeNetworks(selected, allConnected = true)

        val portEndpoints = ConcurrentHashMap<String, AdbEndpoint>()
        val nsdEndpoints = ConcurrentHashMap<String, AdbEndpoint>()
        val emitLock = Any()
        val lastEmitNanos = AtomicLong(0L)
        val ipv4Scanned = AtomicInteger(0)
        val ipv6Scanned = AtomicInteger(0)
        val ipv6Total = AtomicInteger(0)
        val ipv6NeighborDone = AtomicBoolean(!runPortScans)
        val ipv6IcmpCount = AtomicInteger(0)
        val ipv6McastCount = AtomicInteger(0)
        val ipv6NeighCount = AtomicInteger(0)
        val ipv6IcmpStatus = AtomicReference("skip")
        val ipv6McastStatus = AtomicReference("skip")
        val ipv6NeighStatus = AtomicReference("skip")

        fun totalHostCount(): Int = ipv4Targets.size + ipv6Total.get()

        fun currentPhaseLabel(): String = when {
            mode == AdbMode.STANDARD -> "正在搜索无线调试配对与连接服务…"
            !ipv6NeighborDone.get() -> "正在扫描局域网 IPv4 / IPv6 设备"
            else -> "正在确认局域网设备端口"
        }

        fun emitUpdate(phaseOverride: String? = null, force: Boolean = false) {
            val now = System.nanoTime()
            if (!force && now - lastEmitNanos.get() < TimeUnit.MILLISECONDS.toNanos(90)) return
            lastEmitNanos.set(now)
            val total = totalHostCount()
            val scanned = (ipv4Scanned.get() + ipv6Scanned.get()).coerceIn(0, total)
            val snapshot = synchronized(emitLock) {
                val raw = portEndpoints.values + nsdEndpoints.values
                AdbNetworkPolicy.filterAndMergeDiscoveredEndpoints(raw, selected, mode)
            }
            listener?.onUpdate(
                AdbDiscoveryProgress(scanned, total, snapshot.size, subnetSummary, phaseOverride ?: currentPhaseLabel()),
                snapshot
            )
        }

        emitUpdate(
            phaseOverride = if (mode == AdbMode.STANDARD) "正在搜索无线调试配对与连接服务…" else "正在搜索局域网 IPv4 / IPv6 设备…",
            force = true
        )

        val ipv4Scanner = AdbLanPortScanner.system(app, concurrency = 48, socketTimeoutMs = 450)
        val ipv6Scanner = AdbLanPortScanner.system(app, concurrency = 24, socketTimeoutMs = 900)
        val ipv6Collector = AndroidIpv6NeighborCollector(app)

        val scanDone = CountDownLatch(if (runPortScans) 2 else 0)
        val scanFailure = AtomicReference<Throwable?>(null)
        var ipv4Thread: Thread? = null
        var ipv6Thread: Thread? = null

        val activeServices = ConcurrentHashMap.newKeySet<ServiceKey>()
        val activeResolvers = ConcurrentHashMap.newKeySet<NsdManager.ResolveListener>()
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        val nsdErrors = ConcurrentHashMap.newKeySet<String>()
        var startedNsdCount = 0
        var multicastLock: WifiManager.MulticastLock? = null

        val effectiveTimeout = timeoutMs.coerceIn(1_200, 12_000)
        val serviceDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(effectiveTimeout)

        try {
            multicastLock = runCatching {
                val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                wifi?.createMulticastLock("deepal-adb-discovery")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()

            if (runPortScans) {
                ipv4Thread = Thread({
                    try {
                        ipv4Scanner.scan(
                            targets = ipv4Targets,
                            totalTimeoutMs = (effectiveTimeout - 300).coerceAtLeast(1_500)
                        ) { scanned, _, foundEndpoint ->
                            ipv4Scanned.set(scanned)
                            if (foundEndpoint != null) {
                                portEndpoints[endpointKey(foundEndpoint)] = foundEndpoint
                            }
                            emitUpdate(force = foundEndpoint != null)
                        }
                    } catch (error: Throwable) {
                        scanFailure.set(error)
                    } finally {
                        scanDone.countDown()
                    }
                }, "deepal-adb-v4-scan").apply {
                    isDaemon = true
                    start()
                }

                ipv6Thread = Thread({
                    try {
                        val neighborResult = ipv6Collector.collectTargets(selected, AdbSubnetScannerPolicy.DEFAULT_LEGACY_PORT, windowMs = 1_200L)
                        ipv6IcmpCount.set(neighborResult.icmpCount)
                        ipv6McastCount.set(neighborResult.multicastCount)
                        ipv6NeighCount.set(neighborResult.systemNeighCount)
                        ipv6IcmpStatus.set(neighborResult.icmpStatus)
                        ipv6McastStatus.set(neighborResult.mcastStatus)
                        ipv6NeighStatus.set(neighborResult.neighStatus)
                        ipv6Total.set(neighborResult.targets.size)
                        ipv6NeighborDone.set(true)
                        emitUpdate(force = true)

                        val remainingMs = TimeUnit.NANOSECONDS.toMillis(serviceDeadline - System.nanoTime()).coerceAtLeast(1_200)
                        ipv6Scanner.scan(
                            targets = neighborResult.targets,
                            totalTimeoutMs = remainingMs
                        ) { scanned, _, foundEndpoint ->
                            ipv6Scanned.set(scanned)
                            if (foundEndpoint != null) {
                                portEndpoints[endpointKey(foundEndpoint)] = foundEndpoint
                            }
                            emitUpdate(force = foundEndpoint != null)
                        }
                    } catch (error: Throwable) {
                        ipv6NeighborDone.set(true)
                        if (error !is InterruptedException) scanFailure.compareAndSet(null, error)
                    } finally {
                        ipv6NeighborDone.set(true)
                        scanDone.countDown()
                    }
                }, "deepal-adb-v6-scan").apply {
                    isDaemon = true
                    start()
                }
            }

            val nsdTypes = when (mode) {
                AdbMode.L06_COMPATIBLE -> AdbNetworkPolicy.SERVICE_TYPES.filterValues { it == AdbServiceKind.LEGACY }
                AdbMode.STANDARD -> AdbNetworkPolicy.SERVICE_TYPES.filterValues { it != AdbServiceKind.LEGACY }
                null -> AdbNetworkPolicy.SERVICE_TYPES
            }

            if (manager != null && serviceNetworks.isNotEmpty() && nsdTypes.isNotEmpty()) {
                serviceNetworks.forEach { selectedNetwork ->
                    if (System.nanoTime() >= serviceDeadline) return@forEach
                    nsdTypes.forEach { (serviceType, kind) ->
                        if (System.nanoTime() >= serviceDeadline) return@forEach
                        val nsdListener = object : NsdManager.DiscoveryListener {
                            override fun onDiscoveryStarted(serviceType: String) = Unit
                            override fun onDiscoveryStopped(serviceType: String) = Unit
                            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                                nsdErrors += errorKey(serviceType, selectedNetwork.id)
                            }
                            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

                            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                                val name = serviceInfo.serviceName?.takeIf { it.isNotBlank() } ?: return
                                val serviceKey = ServiceKey(selectedNetwork.id, serviceType, name)
                                if (!activeServices.add(serviceKey)) return
                                val resolver = object : NsdManager.ResolveListener {
                                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                        activeServices.remove(serviceKey)
                                        activeResolvers.remove(this)
                                    }

                                    override fun onServiceResolved(info: NsdServiceInfo) {
                                        activeResolvers.remove(this)
                                        if (!activeServices.contains(serviceKey)) return
                                        val addresses = if (Build.VERSION.SDK_INT >= 34) {
                                            info.hostAddresses.orEmpty()
                                        } else {
                                            listOfNotNull(info.host)
                                        }
                                        var addedAny = false
                                        addresses.forEach { address ->
                                            if (!activeServices.contains(serviceKey)) return@forEach
                                            val serviceNetwork = if (Build.VERSION.SDK_INT >= 33) info.network else null
                                            val endpoint = AdbNetworkPolicy.resolvedEndpoint(
                                                address.hostAddress ?: return@forEach,
                                                info.port,
                                                kind,
                                                name,
                                                serviceNetwork?.networkHandle ?: if (networkAwareApiAvailable) selectedNetwork.id else null,
                                                serviceNetworks
                                            ) ?: return@forEach
                                            if (endpoint.networkId != selectedNetwork.id) return@forEach
                                            nsdEndpoints[endpointKey(endpoint)] = endpoint
                                            addedAny = true
                                        }
                                        if (addedAny) {
                                            emitUpdate(
                                                phaseOverride = if (mode == AdbMode.STANDARD) "已发现无线调试设备" else "已发现广播设备",
                                                force = true
                                            )
                                        }
                                    }
                                }
                                if (Build.VERSION.SDK_INT >= 34) activeResolvers.add(resolver)
                                try {
                                    if (Build.VERSION.SDK_INT >= 34) {
                                        manager.resolveService(serviceInfo, app.mainExecutor, resolver)
                                    } else {
                                        manager.resolveService(serviceInfo, resolver)
                                    }
                                } catch (_: IllegalArgumentException) {
                                    activeResolvers.remove(resolver)
                                    activeServices.remove(serviceKey)
                                }
                            }

                            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                                val name = serviceInfo.serviceName ?: return
                                activeServices.remove(ServiceKey(selectedNetwork.id, serviceType, name))
                                nsdEndpoints.entries.removeAll { entry ->
                                    entry.value.networkId == selectedNetwork.id && entry.value.kind == kind && entry.value.name == name
                                }
                            }
                        }

                        listeners += nsdListener
                        try {
                            if (Build.VERSION.SDK_INT >= 33) {
                                val serviceNetwork = connectivity?.allNetworks
                                    ?.firstOrNull { it.networkHandle == selectedNetwork.id }
                                    ?: throw IOException("所选局域网已断开，请重新搜索。")
                                manager.discoverServices(
                                    serviceType,
                                    NsdManager.PROTOCOL_DNS_SD,
                                    serviceNetwork,
                                    app.mainExecutor,
                                    nsdListener
                                )
                            } else {
                                manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, nsdListener)
                            }
                            startedNsdCount++
                        } catch (_: IllegalArgumentException) {
                            nsdErrors += errorKey(serviceType, selectedNetwork.id)
                        } catch (_: IOException) {
                            nsdErrors += errorKey(serviceType, selectedNetwork.id)
                        }
                    }
                }
            }

            if (runPortScans) {
                while (System.nanoTime() < serviceDeadline) {
                    if (Thread.interrupted()) throw InterruptedException()
                    if (scanDone.await(100, TimeUnit.MILLISECONDS)) break
                }
                if (startedNsdCount > 0 && System.nanoTime() < serviceDeadline) {
                    val nsdGraceDeadline = minOf(
                        serviceDeadline,
                        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(400)
                    )
                    emitUpdate(phaseOverride = "正在补充确认局域网广播…", force = true)
                    while (System.nanoTime() < nsdGraceDeadline) {
                        if (Thread.interrupted()) throw InterruptedException()
                        val remaining = nsdGraceDeadline - System.nanoTime()
                        if (remaining > 0) TimeUnit.NANOSECONDS.sleep(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(100)))
                    }
                }
            } else {
                while (System.nanoTime() < serviceDeadline) {
                    if (Thread.interrupted()) throw InterruptedException()
                    val remaining = serviceDeadline - System.nanoTime()
                    if (remaining > 0) TimeUnit.NANOSECONDS.sleep(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(100)))
                }
            }
        } catch (interrupted: InterruptedException) {
            ipv6Collector.cancel()
            ipv4Scanner.cancel()
            ipv6Scanner.cancel()
            ipv4Thread?.interrupt()
            ipv6Thread?.interrupt()
            Thread.currentThread().interrupt()
            throw IOException("无线设备搜索已取消。", interrupted)
        } finally {
            ipv6Collector.cancel()
            ipv4Scanner.cancel()
            ipv6Scanner.cancel()
            ipv4Thread?.interrupt()
            ipv6Thread?.interrupt()
            runCatching { ipv4Thread?.join(500) }
            runCatching { ipv6Thread?.join(500) }
            activeServices.clear()
            if (Build.VERSION.SDK_INT >= 34 && manager != null) {
                activeResolvers.forEach { resolver ->
                    runCatching { manager.stopServiceResolution(resolver) }
                }
            }
            if (manager != null) {
                listeners.forEach { nsdListener -> runCatching { manager.stopServiceDiscovery(nsdListener) } }
            }
            runCatching {
                if (multicastLock?.isHeld == true) multicastLock?.release()
            }
        }

        if (ipv4Targets.isEmpty() && ipv6Total.get() == 0 && startedNsdCount == 0 && scanFailure.get() != null) {
            throw IOException("无法在当前网络上启动设备搜索，请检查网络权限和连接状态。")
        }
        val (modeMatchedRaw, merged) = synchronized(emitLock) {
            val raw = portEndpoints.values + nsdEndpoints.values
            val matched = raw.filter { mode == null || AdbNetworkPolicy.matchesMode(it, mode) }
                .distinctBy { endpointKey(it) }
            matched to AdbNetworkPolicy.filterAndMergeDiscoveredEndpoints(raw, selected, mode)
        }
        val rawV4 = modeMatchedRaw.count { ':' !in it.host }
        val rawV6 = modeMatchedRaw.count { ':' in it.host }
        val keptV4 = merged.count { ':' !in it.host }
        val keptV6 = merged.count { ':' in it.host }
        onMetrics?.invoke(
            "nets=${selected.size} v6_loc=${AdbIpv6DiscoveryPolicy.describeLocalIpv6Capability(selected)} v4_t=${ipv4Targets.size} v6_t=${ipv6Total.get()} icmp=${ipv6IcmpCount.get()}_${ipv6IcmpStatus.get()} mcast=${ipv6McastCount.get()}_${ipv6McastStatus.get()} neigh=${ipv6NeighCount.get()}_${ipv6NeighStatus.get()} raw_v4=$rawV4 raw_v6=$rawV6 kept_v4=$keptV4 kept_v6=$keptV6"
        )
        val total = totalHostCount()
        listener?.onUpdate(AdbDiscoveryProgress(total, total, merged.size, subnetSummary, "搜索完成"), merged)
        return merged
    }

    private fun endpointKey(endpoint: AdbEndpoint) = "${endpoint.kind}|${endpoint.host}|${endpoint.port}|${endpoint.networkId}"

    private fun errorKey(serviceType: String, networkId: Long) = "$serviceType|$networkId"
}
