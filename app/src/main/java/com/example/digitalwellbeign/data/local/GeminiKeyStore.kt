package com.example.digitalwellbeign.data.local

import android.content.Context
import android.content.SharedPreferences
import com.example.digitalwellbeign.BuildConfig

/**
 * Archivio credenziali BYOK dedicato (`gemini_credentials.xml`), escluso da Android Auto Backup
 * e device transfer tramite `backup_rules.xml` e `data_extraction_rules.xml`.
 *
 * Precedenza chiave:
 * 1. Chiave BYOK salvata dall'utente in Dashboard.
 * 2. Fallback `BuildConfig.GEMINI_API_KEY` SOLO nei build `debug` (sempre `""` in `release`).
 */
class GeminiKeyStore(
    private val prefs: SharedPreferences,
    private val isDebugBuild: Boolean = BuildConfig.DEBUG,
    private val debugFallbackKey: String = BuildConfig.GEMINI_API_KEY,
    private val configuredModel: String = BuildConfig.GEMINI_MODEL
) {

    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    companion object {
        const val PREFS_NAME = "gemini_credentials"
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        const val FALLBACK_MODEL = "gemini-3.1-flash-lite"
        private const val KEY_USER_API_KEY = "gemini_user_api_key"
        private val VALID_MODEL_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    }

    fun saveUserApiKey(key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) {
            clearUserApiKey()
        } else {
            prefs.edit().putString(KEY_USER_API_KEY, trimmed).apply()
        }
    }

    fun clearUserApiKey() {
        prefs.edit().remove(KEY_USER_API_KEY).apply()
    }

    fun hasUserByokKey(): Boolean {
        return !prefs.getString(KEY_USER_API_KEY, null).isNullOrBlank()
    }

    fun resolveApiKey(): String? {
        val userKey = prefs.getString(KEY_USER_API_KEY, null)?.trim()
        if (!userKey.isNullOrEmpty()) return userKey
        if (isDebugBuild) {
            val debugKey = debugFallbackKey.trim()
            if (debugKey.isNotEmpty()) return debugKey
        }
        return null
    }

    fun isConfigured(): Boolean = resolveApiKey() != null

    fun resolveModel(): String {
        val candidate = configuredModel.trim()
        return if (candidate.isNotEmpty() && VALID_MODEL_REGEX.matches(candidate)) {
            candidate
        } else {
            DEFAULT_MODEL
        }
    }
}
