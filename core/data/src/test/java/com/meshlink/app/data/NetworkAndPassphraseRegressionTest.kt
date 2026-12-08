package com.meshlink.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.data.remote.NetworkModule
import com.meshlink.app.data.security.SecureDbPassphraseProvider
import com.meshlink.app.domain.model.SyncTelemetry
import com.meshlink.app.domain.model.ThemeMode
import com.meshlink.app.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NetworkAndPassphraseRegressionTest {

    @Test
    fun okHttpClient_scopesBackendAuthHeadersOnlyToConfiguredHost() {
        val fakeSettings = object : SettingsRepository {
            override val useNearby: Flow<Boolean> = flowOf(true)
            override val useMeshtastic: Flow<Boolean> = flowOf(false)
            override val batteryOptimization: Flow<Boolean> = flowOf(true)
            override val crashReportingOptIn: Flow<Boolean> = flowOf(false)
            override val themeMode: Flow<ThemeMode> = flowOf(ThemeMode.DARK)
            override val autoDownloadOfflineMaps: Flow<Boolean> = flowOf(false)
            override val offlineMapWifiOnly: Flow<Boolean> = flowOf(true)
            override val offlineMapRadiusKm: Flow<Int> = flowOf(15)
            override val offlineMapCacheMaxMb: Flow<Int> = flowOf(512)
            override val backendBaseUrl: Flow<String> = flowOf("https://ops.meshlink.example/")
            override val gatewayKey: Flow<String> = flowOf("secret-gateway-key")
            override val syncTelemetry: Flow<SyncTelemetry> = flowOf(SyncTelemetry())
            override fun getEffectiveBackendBaseUrl(): String = "https://ops.meshlink.example/"
            override fun getEffectiveGatewayKey(): String = "secret-gateway-key"
            override suspend fun setUseNearby(enabled: Boolean) {}
            override suspend fun setUseMeshtastic(enabled: Boolean) {}
            override suspend fun setBatteryOptimization(enabled: Boolean) {}
            override suspend fun setCrashReportingOptIn(optIn: Boolean) {}
            override suspend fun setThemeMode(mode: ThemeMode) {}
            override suspend fun setAutoDownloadOfflineMaps(enabled: Boolean) {}
            override suspend fun setOfflineMapWifiOnly(wifiOnly: Boolean) {}
            override suspend fun setOfflineMapRadiusKm(radiusKm: Int) {}
            override suspend fun setOfflineMapCacheMaxMb(maxMb: Int) {}
            override suspend fun setBackendBaseUrl(url: String) {}
            override suspend fun setGatewayKey(key: String) {}
            override suspend fun recordSyncResult(timestampMs: Long, success: Boolean, syncedCount: Int, httpStatus: Int?, error: String?) {}
        }

        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val kp = kpg.generateKeyPair()
        val fakeKeyProvider = object : KeyProvider {
            override val keyPair: KeyPair = kp
            override val publicKeyBytes: ByteArray = kp.public.encoded
            override val deviceId: String = "dev-regression-1"
            override fun computeSharedSecret(peerPublicKeyBytes: ByteArray): ByteArray = ByteArray(32)
            override fun sign(data: ByteArray): String = "sig-test"
            override fun verify(data: ByteArray, signatureBase64: String, publicKeyBase64: String): Boolean = true
        }

        val capturedRequests = mutableListOf<Request>()
        val client = NetworkModule.createOkHttpClient(
            settingsRepository = fakeSettings,
            keyProvider = fakeKeyProvider,
            certificatePinner = null
        ).newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedRequests.add(req)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ResponseBody.create(MediaType.parse("application/json"), "{}"))
                    .build()
            }
            .build()

        client.newCall(Request.Builder().url("https://${NetworkModule.PLACEHOLDER_HOST}/api/sos").build()).execute().close()
        client.newCall(Request.Builder().url("https://tile.openstreetmap.org/0/0/0.png").build()).execute().close()

        assertEquals(2, capturedRequests.size)
        val backendReq = capturedRequests[0]
        assertEquals("ops.meshlink.example", backendReq.url().host())
        assertEquals("dev-regression-1", backendReq.header("X-Device-Id"))
        assertEquals("secret-gateway-key", backendReq.header("X-Gateway-Key"))
        assertEquals("Bearer secret-gateway-key", backendReq.header("Authorization"))
        assertNotNull(backendReq.header("X-Device-Signature"))

        val externalReq = capturedRequests[1]
        assertEquals("tile.openstreetmap.org", externalReq.url().host())
        assertNull(externalReq.header("X-Device-Id"))
        assertNull(externalReq.header("X-Device-Signature"))
        assertNull(externalReq.header("X-Gateway-Key"))
        assertNull(externalReq.header("Authorization"))
    }

    @Test
    fun secureDbPassphraseProvider_corruptedExistingEntry_failsClosedWithoutOverwriting() {
        val context: Context = ApplicationProvider.getApplicationContext()
        SecureDbPassphraseProvider.resetForTesting()
        val prefs = context.getSharedPreferences("meshlink_db_secure_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("db_passphrase", "Y29ycnVwdC1jaXBoZXJ0ZXh0").commit()

        var threw = false
        try {
            SecureDbPassphraseProvider.getOrGeneratePassphrase(context)
        } catch (_: IllegalStateException) {
            threw = true
        }

        assertTrue("Expected fail-closed IllegalStateException on corrupt passphrase ciphertext", threw)
        assertEquals("Y29ycnVwdC1jaXBoZXJ0ZXh0", prefs.getString("db_passphrase", null))
        SecureDbPassphraseProvider.resetForTesting()
    }
}
