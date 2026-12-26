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
        val cleaned = rawMac.trim().replace(":", "").replace("-", "").replace(".", "")
        if (cleaned.length != 12) return null
        val bytes = ByteArray(6)
        for (i in 0 until 6) {
            val pair = cleaned.substring(i * 2, i * 2 + 2)
            val parsed = pair.toIntOrNull(16) ?: return null
            bytes[i] = parsed.toByte()
        }
        return bytes
    }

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
        val payload = buildMagicPacket(rawMac)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid MAC address (use AA:BB:CC:DD:EE:FF)"))

        runCatching {
            val targets = linkedSetOf<InetAddress>()
            if (!broadcastIp.isNullOrBlank()) {
                runCatching { targets.add(InetAddress.getByName(broadcastIp.trim())) }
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
                        sock.send(DatagramPacket(payload, payload.size, addr, port.coerceIn(1, 65535)))
                        sent += 1
                    }
                }
            }
            if (sent == 0) error("No reachable broadcast interface")
            sent
        }
    }
}
