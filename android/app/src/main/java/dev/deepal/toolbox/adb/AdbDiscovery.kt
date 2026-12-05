package dev.deepal.toolbox.adb

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class AdbLocalAddress(val host: String, val prefixLength: Int)

data class AdbLanNetwork(
    val id: Long,
    val interfaceIndex: Int,
    val name: String,
    val addresses: List<AdbLocalAddress>,
    val isCurrent: Boolean
)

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
                network.networkHandle == activeHandle
            )
        }
        if (networks.any { it.isCurrent }) return networks
        return networks.firstOrNull()?.let { network -> listOf(network.copy(isCurrent = true)) }.orEmpty()
    }
}

fun interface AdbDiscoveryPort {
    fun discover(networks: List<AdbLanNetwork>, timeoutMs: Long): List<AdbEndpoint>
}

class AdbDiscovery(context: Context) : AdbDiscoveryPort {
    private data class ServiceKey(val networkId: Long, val type: String, val name: String)

    private val app = context.applicationContext

    override fun discover(networks: List<AdbLanNetwork>, timeoutMs: Long): List<AdbEndpoint> {
        val manager = app.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: throw IOException("系统无线服务发现当前不可用。")
        val activeNetworks = networks.filter { it.isCurrent }
        if (activeNetworks.isEmpty()) throw IOException("系统未提供当前 Wi-Fi/以太网网络，无法安全搜索。")
        val networkAwareApiAvailable = Build.VERSION.SDK_INT >= 33
        val selected = AdbNetworkPolicy.discoverableNetworks(networks, allConnected = true, networkBoundNsdAvailable = networkAwareApiAvailable)
        if (selected.isEmpty()) return emptyList()

        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val found = ConcurrentHashMap<String, AdbEndpoint>()
        val activeServices = ConcurrentHashMap.newKeySet<ServiceKey>()
        val activeResolvers = ConcurrentHashMap.newKeySet<NsdManager.ResolveListener>()
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        val errors = ConcurrentHashMap.newKeySet<String>()
        var startedCount = 0
        val serviceNetworks = if (networkAwareApiAvailable) selected else AdbNetworkPolicy.discoverableNetworks(
            networks, allConnected = true, networkBoundNsdAvailable = false
        )
        val serviceDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceIn(500, 10_000))

        try {
            serviceNetworks.forEach { selectedNetwork ->
                if (System.nanoTime() >= serviceDeadline) return@forEach
                AdbNetworkPolicy.SERVICE_TYPES.forEach { (serviceType, kind) ->
                    if (System.nanoTime() >= serviceDeadline) return@forEach
                    val listener = object : NsdManager.DiscoveryListener {
                        override fun onDiscoveryStarted(serviceType: String) = Unit
                        override fun onDiscoveryStopped(serviceType: String) = Unit
                        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                            errors += errorKey(serviceType, selectedNetwork.id)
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
                                        found[endpointKey(endpoint)] = endpoint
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
                            found.entries.removeAll { entry ->
                                entry.value.networkId == selectedNetwork.id && entry.value.kind == kind && entry.value.name == name
                            }
                        }
                    }

                    listeners += listener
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
                                listener
                            )
                        } else {
                            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                        }
                        startedCount++
                    } catch (_: IllegalArgumentException) {
                        errors += errorKey(serviceType, selectedNetwork.id)
                    } catch (_: IOException) {
                        errors += errorKey(serviceType, selectedNetwork.id)
                    }
                }
            }

            while (System.nanoTime() < serviceDeadline) {
                if (Thread.interrupted()) throw InterruptedException()
                val remaining = serviceDeadline - System.nanoTime()
                if (remaining > 0) TimeUnit.NANOSECONDS.sleep(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(100)))
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("无线调试服务搜索已取消。", interrupted)
        } finally {
            activeServices.clear()
            if (Build.VERSION.SDK_INT >= 34) {
                activeResolvers.forEach { resolver ->
                    runCatching { manager.stopServiceResolution(resolver) }
                }
            }
            listeners.forEach { listener -> runCatching { manager.stopServiceDiscovery(listener) } }
        }

        if (startedCount == 0 || found.isEmpty() && errors.size == serviceNetworks.size * AdbNetworkPolicy.SERVICE_TYPES.size) {
            throw IOException("系统无线服务发现无法启动，请检查网络权限和连接状态。")
        }
        return found.values.sortedWith(
            compareBy<AdbEndpoint> { it.networkId }.thenBy { it.kind.ordinal }.thenBy { it.address }
        )
    }

    private fun endpointKey(endpoint: AdbEndpoint) = "${endpoint.kind}|${endpoint.host}|${endpoint.port}|${endpoint.networkId}"

    private fun errorKey(serviceType: String, networkId: Long) = "$serviceType|$networkId"
}
