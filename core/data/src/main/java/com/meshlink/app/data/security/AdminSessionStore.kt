package com.meshlink.app.data.security

import android.content.Context
import com.meshlink.app.crypto.storage.TinkSecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

data class PersistedAdminSession(
    val authHeader: String,
    val username: String,
    val role: String,
    val savedAtMs: Long,
)

/**
 * Persists operator/admin authentication headers inside hardware-backed [TinkSecureStorage]
 * so Android Admin sessions survive process restarts without plaintext token storage.
 */
@Singleton
class AdminSessionStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val secureStorage = TinkSecureStorage(
        context = context,
        prefFileName = PREF_FILE,
        masterKeyAlias = MASTER_KEY_ALIAS,
    )

    fun saveSession(authHeader: String, username: String, role: String, nowMs: Long = System.currentTimeMillis()) {
        val json = JSONObject().apply {
            put("authHeader", authHeader)
            put("username", username)
            put("role", role)
            put("savedAtMs", nowMs)
        }.toString()
        secureStorage.putString(KEY_SESSION, json)
    }

    fun readSession(maxAgeMs: Long = SESSION_MAX_AGE_MS, nowMs: Long = System.currentTimeMillis()): PersistedAdminSession? {
        val raw = secureStorage.getString(KEY_SESSION) ?: return null
        return try {
            val obj = JSONObject(raw)
            val authHeader = obj.optString("authHeader", "")
            val username = obj.optString("username", "")
            val role = obj.optString("role", "operator")
            val savedAt = obj.optLong("savedAtMs", 0L)
            if (authHeader.isBlank() || (nowMs - savedAt) > maxAgeMs) {
                clear()
                null
            } else {
                PersistedAdminSession(authHeader, username, role, savedAt)
            }
        } catch (_: Exception) {
            clear()
            null
        }
    }

    fun clear() {
        secureStorage.remove(KEY_SESSION)
    }

    companion object {
        private const val PREF_FILE = "meshlink_admin_session_prefs"
        private const val MASTER_KEY_ALIAS = "meshlink_admin_session_master_key"
        private const val KEY_SESSION = "persisted_admin_session"
        const val SESSION_MAX_AGE_MS = 12 * 60 * 60_000L
    }
}
