package com.example.digitalwellbeign.data.local

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiKeyStoreTest {

    private fun createFakePrefs(): SharedPreferences {
        val backing = mutableMapOf<String, Any?>()
        return object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = backing.toMutableMap()
            override fun getString(key: String?, defValue: String?): String? =
                (backing[key] as? String) ?: defValue
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
            override fun getInt(key: String?, defValue: Int): Int = (backing[key] as? Int) ?: defValue
            override fun getLong(key: String?, defValue: Long): Long = (backing[key] as? Long) ?: defValue
            override fun getFloat(key: String?, defValue: Float): Float = (backing[key] as? Float) ?: defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean = (backing[key] as? Boolean) ?: defValue
            override fun contains(key: String?): Boolean = backing.containsKey(key)
            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                private val pending = mutableMapOf<String, Any?>()
                private val removals = mutableSetOf<String>()
                override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                    if (key != null) { removals.remove(key); pending[key] = value }
                }
                override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
                override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
                override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
                override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
                override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
                override fun remove(key: String?): SharedPreferences.Editor = apply {
                    if (key != null) { pending.remove(key); removals.add(key) }
                }
                override fun clear(): SharedPreferences.Editor = apply { backing.clear() }
                override fun commit(): Boolean { apply(); return true }
                override fun apply() {
                    removals.forEach { backing.remove(it) }
                    pending.forEach { (k, v) -> backing[k] = v }
                }
            }
        }
    }

    @Test
    fun byokKeyTakesPrecedenceOverDebugFallback() {
        val store = GeminiKeyStore(
            prefs = createFakePrefs(),
            isDebugBuild = true,
            debugFallbackKey = "debug-key-123",
            configuredModel = "gemini-2.5-flash"
        )
        assertEquals("debug-key-123", store.resolveApiKey())
        assertFalse(store.hasUserByokKey())
        assertTrue(store.isConfigured())

        store.saveUserApiKey("  user-byok-key-999  ")
        assertEquals("user-byok-key-999", store.resolveApiKey())
        assertTrue(store.hasUserByokKey())

        store.clearUserApiKey()
        assertFalse(store.hasUserByokKey())
        assertEquals("debug-key-123", store.resolveApiKey())
    }

    @Test
    fun releaseBuildNeverUsesDebugFallbackKey() {
        val store = GeminiKeyStore(
            prefs = createFakePrefs(),
            isDebugBuild = false,
            debugFallbackKey = "debug-key-should-not-leak",
            configuredModel = "gemini-2.5-flash"
        )
        assertNull(store.resolveApiKey())
        assertFalse(store.isConfigured())
        assertFalse(store.hasUserByokKey())

        store.saveUserApiKey("release-byok-key")
        assertEquals("release-byok-key", store.resolveApiKey())
        assertTrue(store.isConfigured())
    }

    @Test
    fun blankSaveRemovesKey() {
        val store = GeminiKeyStore(
            prefs = createFakePrefs(),
            isDebugBuild = false,
            debugFallbackKey = "",
            configuredModel = "gemini-2.5-flash"
        )
        store.saveUserApiKey("abc")
        assertTrue(store.hasUserByokKey())
        store.saveUserApiKey("   ")
        assertFalse(store.hasUserByokKey())
        assertNull(store.resolveApiKey())
    }

    @Test
    fun resolveModelValidatesRegexAndFallsBackToDefault() {
        val prefs = createFakePrefs()
        assertEquals(
            "gemini-2.5-flash-lite",
            GeminiKeyStore(prefs, false, "", "gemini-2.5-flash-lite").resolveModel()
        )
        assertEquals(
            GeminiKeyStore.DEFAULT_MODEL,
            GeminiKeyStore(prefs, false, "", "../evil/path?x=1").resolveModel()
        )
        assertEquals(
            GeminiKeyStore.DEFAULT_MODEL,
            GeminiKeyStore(prefs, false, "", "   ").resolveModel()
        )
    }
}
