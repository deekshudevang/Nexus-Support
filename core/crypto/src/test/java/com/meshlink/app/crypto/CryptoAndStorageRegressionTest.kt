package com.meshlink.app.crypto

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.identity.ProductionKeyManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CryptoAndStorageRegressionTest {

    @Test
    fun eciesDecryptFromBase64_malformedOrShortInput_returnsNullSafely() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val keyManager = ProductionKeyManager(context)
        val ecies = EciesService(keyManager, EncryptionService())

        assertNull(ecies.decryptFromBase64("not-valid-base64!!!"))
        assertNull(ecies.decryptFromBase64(""))
        assertNull(ecies.decryptFromBase64("AAAA"))
    }

    @Test
    @Config(sdk = [28])
    fun productionKeyManager_belowApi31_generatesKeyPairSignsAndAgrees() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val keyManager = ProductionKeyManager(context)

        val payload = "meshlink-api28-test".toByteArray(Charsets.UTF_8)
        val sig = keyManager.sign(payload)
        val pubB64 = android.util.Base64.encodeToString(keyManager.publicKeyBytes, android.util.Base64.NO_WRAP)

        assertTrue(keyManager.verify(payload, sig, pubB64))
        val secret = keyManager.computeSharedSecret(keyManager.publicKeyBytes)
        assertNotNull(secret)
        assertTrue(secret.isNotEmpty())
        assertArrayEquals(secret, keyManager.computeSharedSecret(keyManager.publicKeyBytes))
    }
}
