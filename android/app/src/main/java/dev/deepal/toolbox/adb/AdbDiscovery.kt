package dev.deepal.toolbox.adb

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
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
            val interfaceIndex = runCatching { NetworkInterface.getByName(interfaceName)?.index ?: 0 }.getOrDefault(0)
            val addresses = properties.linkAddresses.mapNotNull { link ->
                val address = link.address ?: return@mapNotNull null
                if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isMulticastAddress) return@mapNotNull null
                if (address is Inet4Address && address.isLinkLocalAddress) return@mapNotNull null
                if (address is Inet6Address && address.isLinkLocalAddress) {
                    if (interfaceIndex <= 0 || address.scopeId != 0 && address.scopeId != interfaceIndex) return@mapNotNull null
                    AdbLocalAddress("${address.hostAddress.substringBefore('%')}%$interfaceIndex", link.prefixLength)
                } else {
                    val host = address.hostAddress ?: return@mapNotNull null
                    AdbLocalAddress(host, link.prefixLength)
                }
            }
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
                if (!AdbNetworkPolicy.isPrivateIpv4(addr)) return@mapNotNull null
                val host = addr.hostAddress ?: return@mapNotNull null
                if (host in knownIps) return@mapNotNull null
                val prefix = ifaceAddr.networkPrefixLength.toInt().let { if (it in 1..32) it else 24 }
                AdbLocalAddress(host, prefix)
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
}

internal fun interface AdbPortProbe {
    fun isOpen(target: AdbScanTarget, timeoutMs: Int, activeSockets: MutableSet<Socket>): Boolean
}

internal class AdbLanPortScanner(
    private val probe: AdbPortProbe,
    private val concurrency: Int = 48,
    private val socketTimeoutMs: Int = 400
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
        fun system(context: Context): AdbLanPortScanner {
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
            })
        }
    }
}

class AdbDiscovery(context: Context) : AdbDiscoveryPort {
    private data class ServiceKey(val networkId: Long, val type: String, val name: String)

    private val app = context.applicationContext

    override fun discover(networks: List<AdbLanNetwork>, timeoutMs: Long): List<AdbEndpoint> =
        discover(networks, timeoutMs, null)

    override fun discover(
        networks: List<AdbLanNetwork>,
        timeoutMs: Long,
        listener: AdbDiscoveryListener?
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
        val scanTargets = AdbSubnetScannerPolicy.scanTargets(selected)
        val subnetSummary = AdbNetworkPolicy.describeNetworks(selected, allConnected = true)

        val portEndpoints = ConcurrentHashMap<String, AdbEndpoint>()
        val nsdEndpoints = ConcurrentHashMap<String, AdbEndpoint>()
        val emitLock = Any()
        val lastEmitNanos = AtomicLong(0L)
        val latestScanned = AtomicInteger(0)

        fun emitUpdate(scanned: Int, total: Int, phaseLabel: String, force: Boolean) {
            val now = System.nanoTime()
            if (!force && now - lastEmitNanos.get() < TimeUnit.MILLISECONDS.toNanos(90)) return
            lastEmitNanos.set(now)
            val snapshot = synchronized(emitLock) {
                AdbNetworkPolicy.mergeDiscoveredEndpoints(portEndpoints.values + nsdEndpoints.values)
            }
            listener?.onUpdate(
                AdbDiscoveryProgress(scanned, total, snapshot.size, subnetSummary, phaseLabel),
                snapshot
            )
        }

        emitUpdate(0, scanTargets.size, "正在搜索局域网设备…", force = true)

        val portScanner = AdbLanPortScanner.system(app)
        val scanDone = CountDownLatch(1)
        val scanFailure = AtomicReference<Throwable?>(null)
        val scanThread = Thread({
            try {
                portScanner.scan(
                    targets = scanTargets,
                    totalTimeoutMs = (timeoutMs - 300).coerceAtLeast(1_500)
                ) { scanned, total, foundEndpoint ->
                    latestScanned.set(scanned)
                    if (foundEndpoint != null) {
                        portEndpoints[endpointKey(foundEndpoint)] = foundEndpoint
                    }
                    emitUpdate(scanned, total, "正在扫描局域网设备", force = foundEndpoint != null)
                }
            } catch (error: Throwable) {
                scanFailure.set(error)
            } finally {
                scanDone.countDown()
            }
        }, "deepal-adb-lan-scan").apply {
            isDaemon = true
            start()
        }

        val activeServices = ConcurrentHashMap.newKeySet<ServiceKey>()
        val activeResolvers = ConcurrentHashMap.newKeySet<NsdManager.ResolveListener>()
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        val nsdErrors = ConcurrentHashMap.newKeySet<String>()
        var startedNsdCount = 0
        var multicastLock: WifiManager.MulticastLock? = null

        val serviceDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceIn(800, 12_000))

        try {
            if (manager != null && serviceNetworks.isNotEmpty()) {
                multicastLock = runCatching {
                    val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    wifi?.createMulticastLock("deepal-adb-discovery")?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }.getOrNull()

                serviceNetworks.forEach { selectedNetwork ->
                    if (System.nanoTime() >= serviceDeadline) return@forEach
                    AdbNetworkPolicy.SERVICE_TYPES.forEach { (serviceType, kind) ->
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
                                            emitUpdate(latestScanned.get(), scanTargets.size, "已发现无线调试广播", force = true)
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

            // 先等待局域网 5555 端口并发扫描完成，再短暂补充等待无线调试 mDNS 广播
            while (System.nanoTime() < serviceDeadline) {
                if (Thread.interrupted()) throw InterruptedException()
                if (scanDone.await(100, TimeUnit.MILLISECONDS)) break
            }
            if (startedNsdCount > 0 && System.nanoTime() < serviceDeadline) {
                val nsdGraceDeadline = minOf(
                    serviceDeadline,
                    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(600)
                )
                emitUpdate(latestScanned.get(), scanTargets.size, "正在等待无线调试广播…", force = true)
                while (System.nanoTime() < nsdGraceDeadline) {
                    if (Thread.interrupted()) throw InterruptedException()
                    val remaining = nsdGraceDeadline - System.nanoTime()
                    if (remaining > 0) TimeUnit.NANOSECONDS.sleep(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(100)))
                }
            }
        } catch (interrupted: InterruptedException) {
            portScanner.cancel()
            scanThread.interrupt()
            Thread.currentThread().interrupt()
            throw IOException("无线设备搜索已取消。", interrupted)
        } finally {
            portScanner.cancel()
            scanThread.interrupt()
            runCatching { scanThread.join(500) }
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

        if (scanTargets.isEmpty() && startedNsdCount == 0 && scanFailure.get() != null) {
            throw IOException("无法在当前网络上启动设备搜索，请检查网络权限和连接状态。")
        }
        val merged = synchronized(emitLock) {
            AdbNetworkPolicy.mergeDiscoveredEndpoints(portEndpoints.values + nsdEndpoints.values)
        }
        emitUpdate(scanTargets.size, scanTargets.size, "搜索完成", force = true)
        return merged
    }

    private fun endpointKey(endpoint: AdbEndpoint) = "${endpoint.kind}|${endpoint.host}|${endpoint.port}|${endpoint.networkId}"

    private fun errorKey(serviceType: String, networkId: Long) = "$serviceType|$networkId"
}
