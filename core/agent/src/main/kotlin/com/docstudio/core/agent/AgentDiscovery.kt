package com.docstudio.core.agent

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** A DocStudio PC agent found on the local network via UDP discovery. */
data class DiscoveredAgent(
    val name: String,
    val host: String,
    val port: Int,
    val version: String = "",
    val platform: String = "",
    val protocol: Int = AgentProtocol.VERSION,
    val authRequired: Boolean = true,
    val printers: List<String> = emptyList(),
) {
    val platformLabel: String get() = platformLabel(platform)
    val isCompatible: Boolean get() = protocol == AgentProtocol.VERSION
    val displayAddress: String get() = "$host:$port"
}

/**
 * Finds DocStudio PC agents on the same Wi-Fi/hotspot. Broadcasts
 * [AgentProtocol.DISCOVERY_PROBE] to UDP port 47821 on the global broadcast
 * address and every interface broadcast address, then collects JSON replies
 * until the timeout expires.
 */
class AgentDiscovery(
    private val discoveryPort: Int = AgentProtocol.DEFAULT_DISCOVERY_PORT,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val targetsProvider: () -> List<String> = { broadcastTargets() },
) {
    /** Returns discovered agents sorted by name; empty when none answered in time. */
    suspend fun discover(): List<DiscoveredAgent> = withContext(ioDispatcher) {
        discoverBlocking()
    }

    internal fun discoverBlocking(): List<DiscoveredAgent> {
        val targets = targetsProvider().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (targets.isEmpty()) return emptyList()
        val probe = AgentProtocol.DISCOVERY_PROBE.toByteArray(Charsets.UTF_8)
        val found = LinkedHashMap<String, DiscoveredAgent>()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = SEND_TIMEOUT_MS
            for (target in targets) {
                try {
                    val address = InetAddress.getByName(target)
                    socket.send(DatagramPacket(probe, probe.size, address, discoveryPort))
                } catch (_: Exception) {
                    // Some interfaces have no broadcast address; keep trying the rest.
                }
            }
            val deadlineNanos = System.nanoTime() + timeoutMs.coerceAtLeast(1) * 1_000_000L
            val buffer = ByteArray(4096)
            while (true) {
                val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
                if (remainingMs <= 0) break
                socket.soTimeout = remainingMs.coerceAtMost(250L).coerceAtLeast(20L).toInt()
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    break
                }
                val parsed = parseReply(packet.data, packet.length, packet.address) ?: continue
                found["${parsed.host}:${parsed.port}"] = parsed
            }
        }
        return found.values.sortedWith(compareBy({ it.name.lowercase() }, { it.host }))
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 2_500
        private const val SEND_TIMEOUT_MS = 200
        private const val SERVICE_NAME = "docstudio-agent"

        /** Parses one discovery reply; returns null for unrelated or malformed datagrams. */
        fun parseReply(data: ByteArray, length: Int, address: InetAddress): DiscoveredAgent? {
            if (length <= 0 || length > data.size) return null
            val response = try {
                val text = String(data, 0, length, Charsets.UTF_8)
                AgentProtocol.json.decodeFromString(AgentDiscoveryResponse.serializer(), text)
            } catch (_: Exception) {
                return null
            }
            if (response.service != SERVICE_NAME) return null
            if (response.port !in 1..65535) return null
            if (response.name.isBlank()) return null
            val host = address.hostAddress ?: return null
            return DiscoveredAgent(
                name = response.name.trim(),
                host = host,
                port = response.port,
                version = response.version,
                platform = response.platform,
                protocol = response.protocol,
                authRequired = response.authRequired,
                printers = response.printers,
            )
        }

        /** Global broadcast plus the directed broadcast address of every active IPv4 interface. */
        fun broadcastTargets(): List<String> {
            val targets = LinkedHashSet<String>()
            targets += "255.255.255.255"
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                if (interfaces != null) {
                    while (interfaces.hasMoreElements()) {
                        val networkInterface = interfaces.nextElement()
                        val usable = try {
                            networkInterface.isUp && !networkInterface.isLoopback
                        } catch (_: Exception) {
                            false
                        }
                        if (!usable) continue
                        for (interfaceAddress in networkInterface.interfaceAddresses) {
                            val broadcast = interfaceAddress.broadcast?.hostAddress
                            if (!broadcast.isNullOrBlank()) targets += broadcast
                        }
                    }
                }
            } catch (_: Exception) {
                // Best effort: the global broadcast address is still attempted.
            }
            return targets.toList()
        }
    }
}
