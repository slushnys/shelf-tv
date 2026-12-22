package dev.shelf.tv.data

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SharedPreferences in memory: enough of it for Prefs. */
private class MemoryPrefs : SharedPreferences {
    val map = HashMap<String, Any?>()
    override fun getAll(): MutableMap<String, *> = map
    override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val puts = HashMap<String, Any?>(); val removes = HashSet<String>()
        override fun putString(key: String, value: String?) = apply { puts[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { puts[key] = values }
        override fun putInt(key: String, value: Int) = apply { puts[key] = value }
        override fun putLong(key: String, value: Long) = apply { puts[key] = value }
        override fun putFloat(key: String, value: Float) = apply { puts[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }
        override fun remove(key: String) = apply { removes += key }
        override fun clear() = apply { removes += map.keys }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { removes.forEach { k -> map.remove(k) }; puts.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v } }
    }
}

class PrefsTest {
    private val a = JellyfinLogin("http://192.168.1.50:8096", "TOKEN-A", "user-a", "srv-a", "Home", "alex")

    @Test fun anotherAddressNeverPairsWithTheToken() {
        val prefs = Prefs(MemoryPrefs())
        prefs.jellyfin = a
        // The user picks or types another server before signing in there: the sign-in keeps its own address.
        prefs.jellyfinAddress = "http://192.168.1.99:8096"
        assertEquals(a, prefs.jellyfin)
        assertEquals("http://192.168.1.99:8096", prefs.jellyfinAddress)
    }

    @Test fun signOutKeepsTheAddressToOfferAgain() {
        val prefs = Prefs(MemoryPrefs())
        prefs.jellyfin = a
        assertEquals(a.url, prefs.jellyfinAddress) // nothing typed: the signed-in one
        prefs.jellyfin = null
        assertNull(prefs.jellyfin)
        assertEquals(a.url, prefs.jellyfinAddress)
        // A new sign-in elsewhere is its own address and token.
        val b = a.copy(url = "http://10.0.0.2:8096", token = "TOKEN-B")
        prefs.jellyfin = b
        assertEquals(b, prefs.jellyfin)
    }

    @Test fun surroundFromPlexIsOptIn() {
        val prefs = Prefs(MemoryPrefs())
        assertEquals(false, prefs.surroundFromPlex)
        prefs.surroundFromPlex = true
        assertEquals(true, prefs.surroundFromPlex)
        prefs.surroundFromPlex = false
        assertEquals(false, prefs.surroundFromPlex)
        // Stage 2's key (on by default there) does not turn it on.
        val old = MemoryPrefs()
        old.edit().putBoolean("jf_surround_from_plex", true).apply()
        assertEquals(false, Prefs(old).surroundFromPlex)
    }
}
