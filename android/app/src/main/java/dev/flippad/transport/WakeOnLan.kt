package dev.flippad.transport

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Pure-Kotlin Wake-on-LAN (WoL) Magic Packet builder & UDP broadcaster.
 * Sends the standard 102-byte payload (`6 × 0xFF` + `16 × 6-byte MAC`) to
 * `255.255.255.255:9` and all active IPv4 interface broadcast addresses.
 */
object WakeOnLan {
    const val DEFAULT_PORT: Int = 9
    const val MAGIC_PACKET_SIZE: Int = 102

    fun parseMacBytes(rawMac: String): ByteArray? {
        val trimmed = rawMac.trim()
        if (!MAC_REGEX.matches(trimmed)) return null
        val cleaned = trimmed.replace(":", "").replace("-", "").replace(".", "")
        if (cleaned.length != 12) return null
        val bytes = ByteArray(6)
        for (i in 0 until 6) {
            val pair = cleaned.substring(i * 2, i * 2 + 2)
            val parsed = pair.toIntOrNull(16) ?: return null
            bytes[i] = parsed.toByte()
        }
        if (bytes.all { it == 0.toByte() } || bytes.all { it == 0xFF.toByte() }) return null
        return bytes
    }

    private val MAC_REGEX = Regex("^([0-9A-Fa-f]{2}([:-])){5}[0-9A-Fa-f]{2}$|^([0-9A-Fa-f]{4}\\.){2}[0-9A-Fa-f]{4}$|^[0-9A-Fa-f]{12}$")
    private val IPV4_REGEX = Regex("^((25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])$")

    fun buildMagicPacket(rawMac: String): ByteArray? {
        val mac = parseMacBytes(rawMac) ?: return null
        val packet = ByteArray(MAGIC_PACKET_SIZE)
        for (i in 0 until 6) {
            packet[i] = 0xFF.toByte()
        }
        for (rep in 0 until 16) {
            mac.copyInto(packet, destinationOffset = 6 + rep * 6)
        }
        return packet
    }

    suspend fun sendMagicPacket(
        rawMac: String,
        broadcastIp: String? = null,
        port: Int = DEFAULT_PORT,
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (port !in 1..65535) {
            return@withContext Result.failure(IllegalArgumentException("Invalid UDP port: $port"))
        }
        val payload = buildMagicPacket(rawMac)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid MAC address (use AA:BB:CC:DD:EE:FF)"))

        runCatching {
            val targets = linkedSetOf<InetAddress>()
            if (!broadcastIp.isNullOrBlank()) {
                val ipTrim = broadcastIp.trim()
                if (!IPV4_REGEX.matches(ipTrim)) {
                    throw IllegalArgumentException("Invalid IPv4 broadcast address")
                }
                targets.add(InetAddress.getByName(ipTrim))
            }
            targets.add(InetAddress.getByName("255.255.255.255"))
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces != null && ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    for (ia in nif.interfaceAddresses) {
                        val bcast = ia.broadcast
                        if (bcast is Inet4Address) targets.add(bcast)
                    }
                }
            }

            var sent = 0
            DatagramSocket().use { sock ->
                sock.broadcast = true
                for (addr in targets) {
                    runCatching {
                        sock.send(DatagramPacket(payload, payload.size, addr, port))
                        sent += 1
                    }
                }
            }
            if (sent == 0) error("No reachable broadcast interface")
            sent
        }
    }
}
