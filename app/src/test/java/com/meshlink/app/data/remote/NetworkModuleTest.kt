package com.meshlink.app.data.remote

import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.domain.repository.SettingsRepository
import io.mockk.every
import io.mockk.mockk
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLPeerUnverifiedException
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

    private fun createRetrofitService(): MeshBackendService {
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepository.getEffectiveBackendBaseUrl() } returns mockWebServer.url("/").toString()
        every { settingsRepository.getEffectiveGatewayKey() } returns "test-key"
        val client = NetworkModule.createOkHttpClient(settingsRepository, certificatePinner = null)
        return NetworkModule.provideMeshBackendService(client)
    }

    @Test
    fun `renamed SOS and assignment DTOs preserve snake_case wire JSON through Retrofit GsonConverterFactory`() = runTest {
        val service = createRetrofitService()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"status":"ok","database_connected":true,"migration_head":"abc123"}"""
            )
        )
        val health = service.checkHealth()
        assertTrue(health.databaseConnected)
        assertEquals("abc123", health.migrationHead)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"status":"ready","database":"ok","outbox_lag":4}""")
        )
        assertEquals(4, service.checkReadiness().body()?.outboxLag)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                listOf(
                    """{"status":"success","synced_count":1,""",
                    """"receipts":[{"uuid":"sos-1","status":"DELIVERED","synced":true,""",
                    """"incident_status":"REPORTED","responder_ack_at":1700000001}],""",
                    """"downlinks":[{"assignment_id":"asgn-1","incident_id":"inc-1",""",
                    """"responder_id":"resp-1","offered_at":1700000002}],""",
                    """"sos_acks":[{"uuid":"sos-2","incident_status":"DISPATCHED",""",
                    """"responder_status":"ACCEPTED","responder_ack_at":1700000003}]}"""
                ).joinToString("")
            )
        )
        val sosResp = service.syncSos(emptyList())
        assertEquals(1, sosResp.syncedCount)
        assertEquals("REPORTED", sosResp.receipts.single().incidentStatus)
        assertEquals(1700000001L, sosResp.receipts.single().responderAckAt)
        assertEquals("asgn-1", sosResp.downlinks.single().assignmentId)
        assertEquals("inc-1", sosResp.downlinks.single().incidentId)
        assertEquals("resp-1", sosResp.downlinks.single().responderId)
        assertEquals(1700000002L, sosResp.downlinks.single().offeredAt)
        assertEquals("DISPATCHED", sosResp.sosAcks.single().incidentStatus)
        assertEquals("ACCEPTED", sosResp.sosAcks.single().responderStatus)
        assertEquals(1700000003L, sosResp.sosAcks.single().responderAckAt)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"status":"success","assignment_id":"asgn-1","assignment_status":"ACCEPTED","responder_availability":"BUSY"}"""
            )
        )
        val assignUpd = service.updateAssignmentStatus("asgn-1", AssignmentStatusUpdateRequest("ACCEPTED", "dev-9"))
        assertEquals("asgn-1", assignUpd.assignmentId)
        assertEquals("ACCEPTED", assignUpd.assignmentStatus)
        assertEquals("BUSY", assignUpd.responderAvailability)
        assertTrue(mockWebServer.takeRequest().body.readUtf8().contains(""""device_id":"dev-9""""))
    }

    @Test
    fun `renamed admin, map, device, and audit DTOs preserve snake_case wire JSON via GsonConverterFactory`() = runTest {
        val service = createRetrofitService()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                listOf(
                    """{"backend_status":"ok","database_status":"ok","websocket_subscribers":3,""",
                    """"outbox_queue_size":7,"server_time":1700000004,""",
                    """"last_error":{"source":"sync","message":"none","timestamp":10},""",
                    """"devices":[{"device_id":"gw-1","last_seen_at":99,"battery_level":85}]}"""
                ).joinToString("")
            )
        )
        val adminHealth = service.getAdminHealth("Bearer tok")
        assertEquals("ok", adminHealth.backendStatus)
        assertEquals("ok", adminHealth.databaseStatus)
        assertEquals(3, adminHealth.websocketSubscribers)
        assertEquals(7, adminHealth.outboxQueueSize)
        assertEquals(1700000004L, adminHealth.serverTime)
        assertEquals("sync", adminHealth.lastError?.source)
        assertEquals("gw-1", adminHealth.devices.single().deviceId)
        assertEquals(99L, adminHealth.devices.single().lastSeenAt)
        assertEquals(85, adminHealth.devices.single().batteryLevel)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """[{"id":"r1","callsign":"SAR-1","responder_type":"MEDICAL","availability":"AVAILABLE"}]"""
            )
        )
        assertEquals("MEDICAL", service.getResponders("Bearer tok").single().responderType)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                listOf(
                    """{"incident_id":"inc-9","status":"REPORTED",""",
                    """"provenance":{"origin_channel":"MESH_RELAY","hop_count":2,""",
                    """"gateway_device_id":"gw-1","relay_device_id":"rel-1"}}"""
                ).joinToString("")
            )
        )
        val chain = service.getIncidentStatusChain("inc-9", "Bearer tok")
        assertEquals("inc-9", chain.incidentId)
        assertEquals("MESH_RELAY", chain.provenance.originChannel)
        assertEquals(2, chain.provenance.hopCount)
        assertEquals("gw-1", chain.provenance.gatewayDeviceId)
        assertEquals("rel-1", chain.provenance.relayDeviceId)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"id":"d1","incident_id":"inc-9","responder_id":"r1","status":"DISPATCHED"}""")
        )
        val dispResp = service.assignResponder("inc-9", DispatchAssignmentRequest("r1", "t1"), "Bearer tok")
        assertEquals("inc-9", dispResp.incidentId)
        assertEquals("r1", dispResp.responderId)
        val dispReqBody = mockWebServer.takeRequest().body.readUtf8()
        assertTrue(dispReqBody.contains(""""responder_id":"r1""""))
        assertTrue(dispReqBody.contains(""""team_id":"t1""""))

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"id":"d1","incident_id":"inc-9","responder_id":"r2","status":"DISPATCHED"}""")
        )
        service.reassignIncident("inc-9", ReassignRequest("r2", "t2", "closer"), "Bearer tok")
        val reassignReqBody = mockWebServer.takeRequest().body.readUtf8()
        assertTrue(reassignReqBody.contains(""""responder_id":"r2""""))
        assertTrue(reassignReqBody.contains(""""team_id":"t2""""))

        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"inc-9","status":"CLOSED"}"""))
        service.closeIncident("inc-9", CloseIncidentRequest("resolved", "RESOLVED"), "Bearer tok")
        assertTrue(mockWebServer.takeRequest().body.readUtf8().contains(""""target_status":"RESOLVED""""))

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                listOf(
                    """{"region_id":"reg-1","cell":"c1","radius_km":15,"status":"ready",""",
                    """"size_bytes":2048,"data_version":"india-v2","updated_at":100,""",
                    """"expires_at":200,"error_message":"none"}"""
                ).joinToString("")
            )
        )
        val mapResp = service.requestMapRegion(MapRegionRequestDto("c1", 15)).body()!!
        assertEquals("reg-1", mapResp.regionId)
        assertEquals(15, mapResp.radiusKm)
        assertEquals(2048L, mapResp.sizeBytes)
        assertEquals("india-v2", mapResp.dataVersion)
        assertEquals(100L, mapResp.updatedAt)
        assertEquals(200L, mapResp.expiresAt)
        assertEquals("none", mapResp.errorMessage)
        assertTrue(mockWebServer.takeRequest().body.readUtf8().contains(""""radius_km":15"""))

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"data_version":"india-v2","cache_used_bytes":1000,"cache_max_bytes":5000}"""
            )
        )
        val mapHealth = service.getMapsHealth()
        assertEquals("india-v2", mapHealth.dataVersion)
        assertEquals(1000L, mapHealth.cacheUsedBytes)
        assertEquals(5000L, mapHealth.cacheMaxBytes)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"success","synced_count":5}"""))
        assertEquals(5, service.syncNodes(emptyList()).syncedCount)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """[{"device_id":"d-1","organization_id":"org-7","last_seen_at":55,"created_at":12}]"""
            )
        )
        val dev = service.listDevices("Bearer tok").single()
        assertEquals("d-1", dev.deviceId)
        assertEquals("org-7", dev.organizationId)
        assertEquals(55L, dev.lastSeenAt)
        assertEquals(12L, dev.createdAt)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """[{"id":1,"username":"u","role":"op","organization_id":"org-7","is_active":false,"last_login":77,"created_at":33}]"""
            )
        )
        val user = service.listAdminUsers("Bearer tok").single()
        assertEquals("org-7", user.organizationId)
        assertFalse(user.isActive)
        assertEquals(77L, user.lastLogin)
        assertEquals(33L, user.createdAt)
        mockWebServer.takeRequest()

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"id":1,"username":"u","role":"op","is_active":true}""")
        )
        service.updateAdminUser(1, AdminUserUpdateRequestDto(isActive = true), "Bearer tok")
        assertTrue(mockWebServer.takeRequest().body.readUtf8().contains(""""is_active":true"""))

        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                listOf(
                    """[{"id":9,"event_type":"SOS_RX","actor_id":"a1",""",
                    """"organization_id":"org-7","target_type":"sos","target_id":"s1","created_at":88}]"""
                ).joinToString("")
            )
        )
        val audit = service.listAuditLogs("Bearer tok").single()
        assertEquals("SOS_RX", audit.eventType)
        assertEquals("a1", audit.actorId)
        assertEquals("org-7", audit.organizationId)
        assertEquals("sos", audit.targetType)
        assertEquals("s1", audit.targetId)
        assertEquals(88L, audit.createdAt)
    }
}
