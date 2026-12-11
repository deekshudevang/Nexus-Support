package com.meshlink.app.ui.medical

import android.content.Context
import android.content.SharedPreferences
import com.meshlink.app.crypto.storage.TinkSecureStorage
import com.meshlink.app.domain.model.EmergencyContact
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/**
 * Encrypts sensitive personal medical profile fields via [TinkSecureStorage] (AES-256-GCM AEAD)
 * and migrates any legacy plaintext entries out of `meshlink_profile`.
 */
internal object MedicalProfileStore {

    const val LEGACY_PREFS_NAME = "meshlink_profile"
    private const val SECURE_PREFS_NAME = "meshlink_profile_secure"
    private const val MASTER_KEY_ALIAS = "meshlink_profile_master_key"

    const val KEY_FULL_NAME = "full_name"
    const val KEY_BLOOD_GROUP = "blood_group"
    const val KEY_ALLERGIES = "allergies"
    const val KEY_MEDICATIONS = "medications"
    const val KEY_EMERGENCY_CONTACTS = "emergency_contacts"

    internal var secureStorageOpener: (Context) -> TinkSecureStorage? = { ctx ->
        defaultOpenSecureStorage(ctx)
    }

    fun load(context: Context): MedicalProfileState {
        val secure = openSecureStorage(context)
        migrateLegacyIfNeeded(context, secure)

        val fullName = readString(secure, KEY_FULL_NAME)
        val bloodGroup = readString(secure, KEY_BLOOD_GROUP) ?: ""
        val allergies = readString(secure, KEY_ALLERGIES) ?: ""
        val medications = readString(secure, KEY_MEDICATIONS) ?: ""
        val contactsJson = readString(secure, KEY_EMERGENCY_CONTACTS)

        val contacts = contactsJson?.let { json ->
            try {
                val arr = JSONArray(json)
                (0 until arr.length()).map { i ->
                    val obj = arr.getJSONObject(i)
                    EmergencyContact(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        name = obj.getString("name"),
                        relation = obj.getString("relation"),
                        phone = obj.getString("phone")
                    )
                }
            } catch (_: Exception) {
                null
            }
        } ?: emptyList()

        return MedicalProfileState(
            fullName = fullName ?: "ALEXANDER VANCE",
            bloodGroup = bloodGroup,
            allergies = allergies,
            medications = medications,
            emergencyContacts = contacts,
            isSaved = fullName != null
        )
    }

    fun save(context: Context, state: MedicalProfileState) {
        val contactsJson = JSONArray().apply {
            state.emergencyContacts.forEach { c ->
                put(
                    JSONObject().apply {
                        put("id", c.id)
                        put("name", c.name)
                        put("relation", c.relation)
                        put("phone", c.phone)
                    }
                )
            }
        }.toString()

        val secure = openSecureStorage(context)
            ?: throw SecurityException("Encrypted medical profile storage unavailable (fail-closed)")
        secure.putString(KEY_FULL_NAME, state.fullName)
        secure.putString(KEY_BLOOD_GROUP, state.bloodGroup)
        secure.putString(KEY_ALLERGIES, state.allergies)
        secure.putString(KEY_MEDICATIONS, state.medications)
        secure.putString(KEY_EMERGENCY_CONTACTS, contactsJson)
        clearLegacyPrefs(context)
    }

    private fun openSecureStorage(context: Context): TinkSecureStorage? = runCatching { secureStorageOpener(context) }
        .onFailure { e -> Timber.e(e, "MedicalProfileStore: Tink secure storage unavailable (fail-closed)") }
        .getOrNull()

    private fun defaultOpenSecureStorage(context: Context): TinkSecureStorage? = runCatching {
        val prefsCheck = context.getSharedPreferences(SECURE_PREFS_NAME, Context.MODE_PRIVATE)
        if (prefsCheck == null) return null
        TinkSecureStorage(context, SECURE_PREFS_NAME, MASTER_KEY_ALIAS)
    }.onFailure { e ->
        Timber.e(e, "MedicalProfileStore: failed opening Tink secure storage")
    }.getOrNull()

    private fun migrateLegacyIfNeeded(context: Context, secure: TinkSecureStorage?) {
        if (secure == null) return
        val legacy = legacyPrefs(context) ?: return
        val keys = listOf(KEY_FULL_NAME, KEY_BLOOD_GROUP, KEY_ALLERGIES, KEY_MEDICATIONS, KEY_EMERGENCY_CONTACTS)
        if (keys.none { legacy.contains(it) }) return

        for (key in keys) {
            if (legacy.contains(key) && !secure.contains(key)) {
                legacy.getString(key, null)?.let { value ->
                    secure.putString(key, value)
                }
            }
        }
        clearLegacyPrefs(context)
    }

    private fun clearLegacyPrefs(context: Context) {
        legacyPrefs(context)?.edit()?.clear()?.apply()
    }

    private fun readString(secure: TinkSecureStorage?, key: String): String? = secure?.getString(key, null)

    private fun legacyPrefs(context: Context): SharedPreferences? =
        runCatching { context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
}
