package com.meshlink.app.data.remote

import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.domain.repository.SettingsRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.CertificatePinner
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLPeerUnverifiedException

class NetworkModuleTest {

    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setUp() {
        mockWebServer = MockWebServer()
        mockWebServer.start()
    }

    @After
    fun tearDown() {
        mockWebServer.shutdown()
    }

    @Test
    fun `dynamic interceptor routes requests to runtime backendBaseUrl including subpaths and injects gateway key`() = runTest {
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val baseWithPrefix = mockWebServer.url("/mesh-proxy/").toString()
        every { settingsRepository.getEffectiveBackendBaseUrl() } returns baseWithPrefix
        every { settingsRepository.getEffectiveGatewayKey() } returns "runtime-gw-key-42"

        val client = NetworkModule.createOkHttpClient(settingsRepository, certificatePinner = null)
        assertEquals(15_000, client.connectTimeoutMillis)
        assertEquals(20_000, client.readTimeoutMillis)

        val service = NetworkModule.provideMeshBackendService(client)
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"status":"ok","database_connected":true,"migration_head":"6f1a8b92c431"}""")
        )

        val health = service.checkHealth()
        assertEquals("ok", health.status)

        val recorded = mockWebServer.takeRequest()
        assertEquals("/mesh-proxy/health", recorded.path)
        assertEquals("runtime-gw-key-42", recorded.getHeader("X-Gateway-Key"))
        assertEquals("Bearer runtime-gw-key-42", recorded.getHeader("Authorization"))
    }

    @Test
    fun `ecdsa device headers are attached when KeyProvider is supplied`() = runTest {
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepository.getEffectiveBackendBaseUrl() } returns mockWebServer.url("/").toString()
        every { settingsRepository.getEffectiveGatewayKey() } returns ""

        val keyProvider = mockk<KeyProvider>()
        every { keyProvider.deviceId } returns "dev-ecdsa-99"
        every { keyProvider.sign(any()) } returns "c2lnbmF0dXJl"

        val client = NetworkModule.createOkHttpClient(settingsRepository, keyProvider, certificatePinner = null)
        val service = NetworkModule.provideMeshBackendService(client)
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok"}"""))

        service.checkHealth()
        val recorded = mockWebServer.takeRequest()
        assertEquals("dev-ecdsa-99", recorded.getHeader("X-Device-Id"))
        assertEquals("c2lnbmF0dXJl", recorded.getHeader("X-Device-Signature"))
        assertNotNull(recorded.getHeader("X-Device-Timestamp"))
        assertFalse(recorded.getHeader("X-Device-Nonce").isNullOrBlank())
    }

    @Test
    fun `certificate pinner is disabled only when enforcePinning is false and enforces primary plus backup pins when true`() {
        assertNull(NetworkModule.buildCertificatePinner("", "", "", enforcePinning = false))

        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(256)
        val livePub: PublicKey = kpg.generateKeyPair().public
        val backupPub: PublicKey = kpg.generateKeyPair().public
        val wrongPub: PublicKey = kpg.generateKeyPair().public

        val liveCert = mockk<X509Certificate>(relaxed = true) { every { publicKey } returns livePub }
        val backupCert = mockk<X509Certificate>(relaxed = true) { every { publicKey } returns backupPub }
        val wrongCert = mockk<X509Certificate>(relaxed = true) { every { publicKey } returns wrongPub }

        val primaryPin = CertificatePinner.pin(liveCert)
        val backupPin = CertificatePinner.pin(backupCert)
        val pinner = NetworkModule.buildCertificatePinner(
            host = "api.meshlink.example",
            primaryPin = primaryPin,
            backupPin = backupPin,
            enforcePinning = true
        )!!

        // Primary and backup certs both pass
        pinner.check("api.meshlink.example", listOf(liveCert))
        pinner.check("api.meshlink.example", listOf(backupCert))

        // Unpinned rogue cert throws SSLPeerUnverifiedException
        var failed = false
        try {
            pinner.check("api.meshlink.example", listOf(wrongCert))
        } catch (_: SSLPeerUnverifiedException) {
            failed = true
        }
        assertTrue("Expected SSLPeerUnverifiedException for unpinned certificate", failed)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `certificate pinner rejects duplicate primary and backup pins in enforced mode`() {
        val pin = "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        NetworkModule.buildCertificatePinner("api.meshlink.example", pin, pin, enforcePinning = true)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `certificate pinner rejects placeholder dummy pins in enforced mode`() {
        NetworkModule.buildCertificatePinner(
            host = "api.meshlink.example",
            primaryPin = "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            backupPin = "sha256/BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
            enforcePinning = true
        )
    }

    @Test
    fun `provideOkHttpClient fails closed on non-debug builds with placeholder SPKI pins`() {
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val keyProvider = mockk<KeyProvider>(relaxed = true)
        if (com.meshlink.app.data.BuildConfig.ENABLE_TLS_PINNING) {
            val singleErr = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                NetworkModule.provideOkHttpClient(settingsRepository)
            }
            assertTrue(singleErr.message?.contains("placeholder", ignoreCase = true) == true)

            val diErr = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                NetworkModule.provideOkHttpClient(settingsRepository, keyProvider)
            }
            assertTrue(diErr.message?.contains("placeholder", ignoreCase = true) == true)
        } else {
            assertTrue(com.meshlink.app.data.BuildConfig.DEBUG)
            assertNotNull(NetworkModule.provideOkHttpClient(settingsRepository, keyProvider))
        }
    }

    @Test
    fun `createOkHttpClient is restricted to tests and unreachable from production code`() {
        // Verify @Provides is only on provideOkHttpClient, never on test helper createOkHttpClient
        val createMethods = NetworkModule::class.java.declaredMethods.filter { it.name == "createOkHttpClient" }
        assertTrue("Expected createOkHttpClient method to exist", createMethods.isNotEmpty())
        assertTrue(
            "createOkHttpClient must never be a Dagger @Provides binding",
            createMethods.none { it.isAnnotationPresent(dagger.Provides::class.java) }
        )
        val provideMethods = NetworkModule::class.java.declaredMethods.filter {
            it.name == "provideOkHttpClient" && it.isAnnotationPresent(dagger.Provides::class.java)
        }
        assertEquals(1, provideMethods.size)

        // Locate repository root regardless of whether test runner CWD is root or :app
        var dir = java.io.File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (!java.io.File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile ?: break
        }
        assertTrue("Repo root must contain settings.gradle.kts", java.io.File(dir, "settings.gradle.kts").exists())

        val prodMainDirs = listOf("app", "core/domain", "core/crypto", "core/data", "core/mesh")
            .map { java.io.File(dir, "$it/src/main") }
            .filter { it.exists() }
        assertTrue(prodMainDirs.isNotEmpty())

        val networkModuleFile = java.io.File(
            dir,
            "core/data/src/main/java/com/meshlink/app/data/remote/NetworkModule.kt"
        )
        assertTrue(networkModuleFile.exists())
        val networkModuleSrc = networkModuleFile.readText()
        assertTrue(
            "createOkHttpClient must carry @VisibleForTesting(otherwise = NONE)",
            networkModuleSrc.contains("@androidx.annotation.VisibleForTesting(otherwise = androidx.annotation.VisibleForTesting.NONE)")
        )

        val callersInProduction = prodMainDirs
            .flatMap { root -> root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
            .filter { file ->
                val text = file.readText()
                if (file.canonicalPath == networkModuleFile.canonicalPath) {
                    // Only the single declaration itself may mention createOkHttpClient in NetworkModule.kt
                    Regex("""\bcreateOkHttpClient\b""").findAll(text).count() > 1
                } else {
                    Regex("""\bcreateOkHttpClient\b""").containsMatchIn(text)
                }
            }
        assertEquals(
            "Production sources must never call createOkHttpClient: $callersInProduction",
            emptyList<java.io.File>(),
            callersInProduction
        )
    }
}
