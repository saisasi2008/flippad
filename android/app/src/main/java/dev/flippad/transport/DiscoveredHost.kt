package dev.flippad.transport

/**
 * A FlipPad companion host discovered on LAN or configured directly (e.g. Tailscale).
 */
data class DiscoveredHost(
    val name: String,
    val ip: String,
    val port: Int = DEFAULT_WIRE_PORT,
    val os: String = "windows",
    val tailscaleIp: String? = null,
    val pinRequired: Boolean = false,
    val hostId: String? = null,
    val fingerprint: String? = null,
    val encSupported: Boolean = false,
    val webPort: Int? = null,
) {
    companion object {
        const val DEFAULT_WIRE_PORT = 37284
    }
}
