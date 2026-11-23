package com.meshlink.app.crypto.identity

import android.content.Context
import com.meshlink.app.crypto.storage.TinkSecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Interface for hardware/Keystore-backed administrative credential storage.
 */
interface AdminCredentialStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun contains(key: String): Boolean
    fun remove(key: String)
    fun clear()
}

/**
 * Concrete implementation backed by Android KeyStore and Google Tink AEAD (AES256-GCM).
 */
@Singleton
class TinkAdminCredentialStore @Inject constructor(
    @ApplicationContext private val context: Context
) : AdminCredentialStore {

    private val storage: TinkSecureStorage by lazy {
        TinkSecureStorage(context, "meshlink_admin_credentials_v2", "meshlink_admin_master_key")
    }

    override fun get(key: String): String? = storage.getString(key)

    override fun put(key: String, value: String) {
        storage.putString(key, value)
    }

    override fun contains(key: String): Boolean = storage.contains(key)

    override fun remove(key: String) {
        storage.remove(key)
    }

    override fun clear() {
        storage.clear()
    }
}
