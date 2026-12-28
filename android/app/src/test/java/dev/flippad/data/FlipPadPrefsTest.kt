package dev.flippad.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemorySharedPreferences : SharedPreferences {
    private val map = linkedMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = HashMap(map)
    override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = linkedMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clear = false
        override fun putString(k: String?, v: String?) = apply { if (k != null) pending[k] = v }
        override fun putStringSet(k: String?, v: MutableSet<String>?) = this
        override fun putInt(k: String?, v: Int) = apply { if (k != null) pending[k] = v }
        override fun putLong(k: String?, v: Long) = apply { if (k != null) pending[k] = v }
        override fun putFloat(k: String?, v: Float) = apply { if (k != null) pending[k] = v }
        override fun putBoolean(k: String?, v: Boolean) = apply { if (k != null) pending[k] = v }
        override fun remove(k: String?) = apply { if (k != null) removals.add(k) }
        override fun clear() = apply { clear = true }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() {
            if (clear) map.clear()
            removals.forEach { map.remove(it) }
            map.putAll(pending)
        }
    }
}

private class FakePrefsContext : ContextWrapper(null) {
    private val sp = InMemorySharedPreferences()
    override fun getApplicationContext(): Context = this
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = sp
}

private class FakeSecretBox : SecretBox {
    override fun encryptOrNull(plain: String): String =
        if (plain.isEmpty()) "" else "test:$plain"

    override fun decryptOrNull(stored: String): String? =
        when {
            stored.isEmpty() -> ""
            stored.startsWith("test:") -> stored.removePrefix("test:")
            else -> stored
        }
}

class FlipPadPrefsTest {

    @Test
    fun upsertHostProfileProtectsPinnedFingerprintWithoutOverride() {
        val prefs = FlipPadPrefs(FakePrefsContext(), FakeSecretBox())
        val original = HostProfile(
            id = "host-1",
            name = "My PC",
            lanIp = "192.168.1.10",
            tofuFingerprint = "AA:BB:CC:DD:EE:FF:00:11",
            authToken = "tok-good",
        )
        prefs.upsertHostProfile(original)

        val spoofed = original.copy(
            name = "Evil PC",
            lanIp = "10.0.0.99",
            tofuFingerprint = "99:88:77:66:55:44:33:22",
            authToken = "tok-evil",
        )
        prefs.upsertHostProfile(spoofed, allowFingerprintOverride = false)
        val afterBlocked = prefs.hostProfiles.value.single()
        assertEquals("My PC", afterBlocked.name)
        assertEquals("192.168.1.10", afterBlocked.lanIp)
        assertEquals("AA:BB:CC:DD:EE:FF:00:11", afterBlocked.tofuFingerprint)
        assertEquals("tok-good", afterBlocked.authToken)

        prefs.upsertHostProfile(spoofed, allowFingerprintOverride = true)
        val afterOverride = prefs.hostProfiles.value.single()
        assertEquals("Evil PC", afterOverride.name)
        assertEquals("99:88:77:66:55:44:33:22", afterOverride.tofuFingerprint)
        assertEquals("tok-evil", afterOverride.authToken)
    }

    @Test
    fun importAllJsonRejectsOversizeEmptyAndPreservesSecurityDefaults() {
        val prefs = FlipPadPrefs(FakePrefsContext(), FakeSecretBox())
        prefs.saveSettings(FlipPadSettings(savedPin = "1234"))
        prefs.upsertHostProfile(
            HostProfile(id = "h1", name = "PC", lanIp = "192.168.1.2", tofuFingerprint = "AA:BB:CC:DD:EE:FF:00:11", authToken = "tok")
        )

        assertTrue(prefs.importAllJson("{}").isFailure)
        assertTrue(prefs.importAllJson("x".repeat(FlipPadPrefs.MAX_IMPORT_BYTES + 10)).isFailure)

        val payload = JSONObject()
            .put("settings", JSONObject().put("savedPin", "9999").put("pointerSensitivity", 2.0))
            .put("hostProfiles", JSONArray().put(
                JSONObject().put("id", "evil").put("name", "Evil").put("lanIp", "10.0.0.1").put("tofuFingerprint", "00:11:22:33:44:55:66:77")
            ))
            .toString()

        assertTrue(prefs.importAllJson(payload, allowSecurityOverwrite = false).isSuccess)
        assertEquals("1234", prefs.currentSettings().savedPin)
        assertEquals(2.0f, prefs.currentSettings().pointerSensitivity, 1e-4f)
        val byId = prefs.hostProfiles.value.associateBy { it.id }
        assertEquals("AA:BB:CC:DD:EE:FF:00:11", byId["h1"]?.tofuFingerprint)
        assertEquals("tok", byId["h1"]?.authToken)
        assertEquals("", byId["evil"]?.tofuFingerprint)
        assertEquals("", byId["evil"]?.authToken)
    }
}
