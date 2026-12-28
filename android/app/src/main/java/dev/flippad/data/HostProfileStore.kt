package dev.flippad.data

import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.TargetOs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Multi-host PC profile storing per-machine LAN/Tailscale endpoints, WoL MAC,
 * TOFU cryptographic fingerprint, and best-working Bluetooth HID descriptor profile.
 */
data class HostProfile(
    val id: String,
    val name: String,
    val targetOs: TargetOs = TargetOs.WINDOWS,
    val btAddress: String = "",
    val btDescriptorProfile: HidDescriptorProfile = HidDescriptorProfile.COMBO_ALL,
    val lanIp: String = "",
    val tailscaleIp: String = "",
    val port: Int = 37284,
    val wolMac: String = "",
    val tofuFingerprint: String = "",
    val authToken: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("targetOs", targetOs.name)
        put("btAddress", btAddress)
        put("btDescriptorProfile", btDescriptorProfile.name)
        put("lanIp", lanIp)
        put("tailscaleIp", tailscaleIp)
        put("port", port)
        put("wolMac", wolMac)
        put("tofuFingerprint", tofuFingerprint)
        put("authToken", authToken)
    }

    companion object {
        fun fromJson(obj: JSONObject): HostProfile = HostProfile(
            id = obj.optString("id", ""),
            name = obj.optString("name", "PC"),
            targetOs = runCatching { TargetOs.valueOf(obj.optString("targetOs")) }.getOrDefault(TargetOs.WINDOWS),
            btAddress = obj.optString("btAddress", ""),
            btDescriptorProfile = runCatching {
                HidDescriptorProfile.valueOf(obj.optString("btDescriptorProfile"))
            }.getOrDefault(HidDescriptorProfile.COMBO_ALL),
            lanIp = obj.optString("lanIp", ""),
            tailscaleIp = obj.optString("tailscaleIp", ""),
            port = obj.optInt("port", 37284).coerceIn(1, 65535),
            wolMac = obj.optString("wolMac", ""),
            tofuFingerprint = obj.optString("tofuFingerprint", ""),
            authToken = obj.optString("authToken", ""),
        )

        fun encodeList(list: List<HostProfile>): String {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            return arr.toString(2)
        }

    fun decodeList(raw: String): List<HostProfile> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length().coerceAtMost(MAX_HOST_PROFILES)) {
                val item = arr.optJSONObject(i) ?: continue
                runCatching { fromJson(item) }.getOrNull()?.let(::add)
            }
        }
    }.getOrDefault(emptyList())

    private const val MAX_HOST_PROFILES = 64
    }
}
