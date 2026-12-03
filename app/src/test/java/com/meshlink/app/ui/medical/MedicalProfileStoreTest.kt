package com.meshlink.app.ui.medical

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.meshlink.app.domain.model.EmergencyContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MedicalProfileStoreTest {

    @Test
    fun `migrates legacy plaintext profile to Tink encrypted storage and clears legacy prefs`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val legacy = context.getSharedPreferences(MedicalProfileStore.LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        legacy.edit()
            .putString(MedicalProfileStore.KEY_FULL_NAME, "Jane Doe")
            .putString(MedicalProfileStore.KEY_BLOOD_GROUP, "O+")
            .putString(MedicalProfileStore.KEY_ALLERGIES, "Penicillin")
            .putString(MedicalProfileStore.KEY_MEDICATIONS, "Inhaler")
            .commit()

        val loaded = MedicalProfileStore.load(context)
        assertEquals("Jane Doe", loaded.fullName)
        assertEquals("O+", loaded.bloodGroup)
        assertEquals("Penicillin", loaded.allergies)
        assertEquals("Inhaler", loaded.medications)
        assertTrue(loaded.isSaved)

        // Legacy plaintext file should be cleared after migration
        assertFalse(legacy.contains(MedicalProfileStore.KEY_BLOOD_GROUP))
        assertFalse(legacy.contains(MedicalProfileStore.KEY_ALLERGIES))

        // Saving updated encrypted data works cleanly and never writes plaintext legacy prefs
        val updated = loaded.copy(
            bloodGroup = "AB-",
            emergencyContacts = listOf(EmergencyContact("c1", "John Doe", "Spouse", "+919999999999"))
        )
        MedicalProfileStore.save(context, updated)
        val reloaded = MedicalProfileStore.load(context)
        assertEquals("AB-", reloaded.bloodGroup)
        assertEquals(1, reloaded.emergencyContacts.size)
        assertFalse(legacy.contains(MedicalProfileStore.KEY_BLOOD_GROUP))
    }

    @Test
    fun `fails closed and never falls back to plaintext when Tink secure storage is unavailable`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val legacy = context.getSharedPreferences(MedicalProfileStore.LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        legacy.edit().clear().commit()

        val prevOpener = MedicalProfileStore.secureStorageOpener
        MedicalProfileStore.secureStorageOpener = { null }
        try {
            var threwSecurity = false
            try {
                MedicalProfileStore.save(
                    context,
                    MedicalProfileState(fullName = "Secret Patient", bloodGroup = "B+", allergies = "Peanuts")
                )
            } catch (_: SecurityException) {
                threwSecurity = true
            }
            assertTrue("MedicalProfileStore.save must throw SecurityException fail-closed", threwSecurity)
            assertFalse(legacy.contains(MedicalProfileStore.KEY_FULL_NAME))
            assertFalse(legacy.contains(MedicalProfileStore.KEY_BLOOD_GROUP))
            assertFalse(legacy.contains(MedicalProfileStore.KEY_ALLERGIES))
        } finally {
            MedicalProfileStore.secureStorageOpener = prevOpener
        }
    }
}
