package com.meshlink.app.ui.admin

import android.os.SystemClock
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.identity.AdminAuthManager
import com.meshlink.app.crypto.identity.AdminCredentialStore
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.data.local.dao.AdminAuditDao
import com.meshlink.app.data.local.dao.AssignmentDao
import com.meshlink.app.data.local.dao.DeviceDao
import com.meshlink.app.data.local.dao.SosPacketDao
import com.meshlink.app.data.local.entity.AdminAuditEntity
import com.meshlink.app.data.local.entity.AssignmentEntity
import com.meshlink.app.data.local.entity.KnownDeviceEntity
import com.meshlink.app.data.local.entity.SosPacketEntity
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.mesh.routing.RoutingTable
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AdminDashboardViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var routingTable: RoutingTable
    private lateinit var nearbyRepo: NearbyRepository
    private lateinit var assignmentDao: AssignmentDao
    private lateinit var deviceDao: DeviceDao
    private lateinit var sosPacketDao: SosPacketDao
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var fakeCredentialStore: FakeAdminCredentialStore
    private lateinit var adminAuthManager: AdminAuthManager
    private lateinit var fakeAdminAuditDao: FakeAdminAuditDao
    private lateinit var keyProvider: KeyProvider
    private lateinit var encryptionService: EncryptionService

    private val localDeviceId = "local-device-admin-123"

    class FakeAdminCredentialStore : AdminCredentialStore {
        private val map = mutableMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun remove(key: String) { map.remove(key) }
        override fun clear() { map.clear() }
    }

    class FakeAdminAuditDao : AdminAuditDao {
        val entriesFlow = MutableStateFlow<List<AdminAuditEntity>>(emptyList())
        override fun getRecent(limit: Int): Flow<List<AdminAuditEntity>> = entriesFlow
        override fun getByAction(action: String, limit: Int): Flow<List<AdminAuditEntity>> = flow {
            entriesFlow.collect { list -> emit(list.filter { it.action == action }.take(limit)) }
        }
        override suspend fun getLatestEntry(): AdminAuditEntity? = entriesFlow.value.firstOrNull()
        override suspend fun insert(entry: AdminAuditEntity) {
            entriesFlow.value = listOf(entry) + entriesFlow.value
        }
        override suspend fun getAllEntries(): List<AdminAuditEntity> = entriesFlow.value.reversed()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } returns 120_000L

        routingTable = mockk(relaxed = true)
        nearbyRepo = mockk(relaxed = true)
        assignmentDao = mockk(relaxed = true)
        deviceDao = mockk(relaxed = true)
        sosPacketDao = mockk(relaxed = true)
        settingsRepo = mockk(relaxed = true)
        keyProvider = mockk(relaxed = true)
        every { keyProvider.publicKeyBytes } returns byteArrayOf(1, 2, 3, 4)
        every { keyProvider.sign(any()) } returns "ecdsa-sig-test"
        encryptionService = EncryptionService()

        fakeCredentialStore = FakeAdminCredentialStore()
        adminAuthManager = AdminAuthManager(fakeCredentialStore)
        fakeAdminAuditDao = FakeAdminAuditDao()

        every { routingTable.graphFlow } returns MutableStateFlow(emptyMap())
        every { nearbyRepo.discoveredDevices } returns MutableStateFlow(emptyList())
        every { nearbyRepo.connectionStates } returns MutableStateFlow(emptyMap())
        every { deviceDao.getAll() } returns flowOf(emptyList())
        every { assignmentDao.getAll() } returns flowOf(emptyList())
        every { sosPacketDao.getAll() } returns flowOf(emptyList())
        every { settingsRepo.useNearby } returns flowOf(true)
        every { settingsRepo.useMeshtastic } returns flowOf(false)
        every { settingsRepo.batteryOptimization } returns flowOf(true)
    }

    @After
    fun tearDown() {
        unmockkStatic(SystemClock::class)
        Dispatchers.resetMain()
    }

    private fun createViewModel() = AdminDashboardViewModel(
        routingTable = routingTable,
        nearbyRepository = nearbyRepo,
        assignmentDao = assignmentDao,
        deviceDao = deviceDao,
        sosPacketDao = sosPacketDao,
        settingsRepository = settingsRepo,
        adminAuthManager = adminAuthManager,
        adminAuditDao = fakeAdminAuditDao,
        keyProvider = keyProvider,
        encryptionService = encryptionService,
        localDeviceId = localDeviceId
    )

    @Test
    fun initialState_overviewStatsReflectRealCountsAndNoFabricatedData() = runTest(testDispatcher) {
        val testSos = listOf(
            SosPacketEntity(
                uuid = "sos-1",
                senderId = "peer-alpha",
                emergencyType = "MEDICAL",
                status = "PENDING",
                timestamp = System.currentTimeMillis()
            )
        )
        val testAssignments = listOf(
            AssignmentEntity(
                id = "task-1",
                incidentId = "inc-101",
                status = "DISPATCHED",
                priority = 1
            )
        )
        every { sosPacketDao.getAll() } returns flowOf(testSos)
        every { assignmentDao.getAll() } returns flowOf(testAssignments)

        val vm = createViewModel()
        advanceUntilIdle()

        val stats = vm.overviewStats.value
        assertEquals(1, stats.activeSosCount)
        assertEquals(1, stats.totalAssignments)
        assertEquals(1, stats.pendingAssignments)
        assertEquals("LOCAL_ONLY", stats.meshSyncState)
    }

    @Test
    fun nodesFlow_unreportedBatteryRemainsNullInsteadOfFabricating75Percent() = runTest(testDispatcher) {
        val known = listOf(
            KnownDeviceEntity(
                deviceId = "peer-beta",
                displayName = "Alpha Responder",
                publicKey = byteArrayOf(1, 2, 3),
                lastSeen = 1_000L,
                isVerified = true
            )
        )
        every { deviceDao.getAll() } returns flowOf(known)

        val vm = createViewModel()
        advanceUntilIdle()

        val nodes = vm.nodes.value
        assertEquals(1, nodes.size)
        assertEquals("peer-beta", nodes.first().deviceId)
        assertNull("Unreported battery must remain null", nodes.first().batteryLevel)
        assertTrue(nodes.first().isVerified)
    }

    @Test
    fun privilegedOperations_blockedWhenUnauthorized() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.updateAssignmentStatus("task-42", "ACCEPTED")
        vm.setUseNearby(false)
        vm.setUseMeshtastic(true)
        vm.setBatteryOptimization(false)
        advanceUntilIdle()

        coVerify(exactly = 0) { assignmentDao.updateStatus(any(), any(), any(), any()) }
        coVerify(exactly = 0) { settingsRepo.setUseNearby(any()) }
        coVerify(exactly = 0) { settingsRepo.setUseMeshtastic(any()) }
        coVerify(exactly = 0) { settingsRepo.setBatteryOptimization(any()) }

        val blockedEntries = vm.auditLog.value.filter { it.action == "UNAUTHORIZED_ACCESS_BLOCKED" }
        assertEquals(4, blockedEntries.size)
    }

    @Test
    fun privilegedOperations_allowedWhenAuthorized() = runTest(testDispatcher) {
        coEvery { assignmentDao.updateStatus(any(), any(), any(), any()) } returns Unit

        val vm = createViewModel()
        advanceUntilIdle()

        assertTrue(vm.provisionMasterPin("849210"))
        val unlocked = vm.unlockAdmin("849210")
        assertTrue("Unlock must succeed with provisioned 4-8 digit PIN", unlocked)
        assertTrue(vm.isAuthorized.value)

        vm.updateAssignmentStatus("task-42", "ACCEPTED")
        advanceUntilIdle()
        coVerify(exactly = 1) { assignmentDao.updateStatus("task-42", "ACCEPTED", any(), false) }

        vm.setUseNearby(false)
        advanceUntilIdle()
        coVerify(exactly = 1) { settingsRepo.setUseNearby(false) }

        vm.setUseMeshtastic(true)
        advanceUntilIdle()
        coVerify(exactly = 1) { settingsRepo.setUseMeshtastic(true) }

        vm.setBatteryOptimization(false)
        advanceUntilIdle()
        coVerify(exactly = 1) { settingsRepo.setBatteryOptimization(false) }
    }

    @Test
    fun pinProvisioning_enforces4To8NumericDigitsOnly() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        assertFalse("Reject < 4 digits", vm.provisionMasterPin("123"))
        assertFalse("Reject > 8 digits", vm.provisionMasterPin("123456789"))
        assertFalse("Reject non-digits", vm.provisionMasterPin("abcd12"))
        assertTrue("Accept 4 digits", vm.provisionMasterPin("4829"))
        assertTrue("Accept 8 digits", vm.provisionMasterPin("48291037"))
    }

    @Test
    fun test_adminAuthorization_lifecycle_provisioning_and_authentication() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        assertFalse("Must be locked by default", vm.isAuthorized.value)
        assertFalse("Must not be provisioned initially", vm.isProvisioned.value)

        val unprovAttempt = vm.unlockAdmin("774912")
        assertFalse(unprovAttempt)
        assertFalse(vm.isAuthorized.value)
        assertTrue(vm.auditLog.value.any { it.action == "ADMIN_NOT_PROVISIONED" })

        val provisioned = vm.provisionMasterPin("774912")
        assertTrue("Provisioning must succeed", provisioned)
        assertTrue("State must reflect provisioned", vm.isProvisioned.value)

        val wrongAttempt = vm.unlockAdmin("000001")
        assertFalse(wrongAttempt)
        assertFalse(vm.isAuthorized.value)
        assertTrue(vm.auditLog.value.any { it.action == "ADMIN_AUTH_FAILED" })

        val validAttempt = vm.unlockAdmin("774912")
        assertTrue(validAttempt)
        assertTrue(vm.isAuthorized.value)
        assertTrue(vm.auditLog.value.any { it.action == "ADMIN_UNLOCKED" })

        vm.lockAdmin("USER_MANUAL")
        assertFalse(vm.isAuthorized.value)
        assertTrue(vm.auditLog.value.any { it.action == "ADMIN_LOCKED" })
    }

    @Test
    fun test_rateLimiting_lockoutAfterFiveConsecutiveFailures() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.provisionMasterPin("739104")

        for (i in 1..4) {
            val result = vm.unlockAdmin("100$i")
            assertFalse(result)
            assertEquals(0L, vm.lockoutRemainingSeconds.value)
        }

        val fifth = vm.unlockAdmin("1005")
        assertFalse(fifth)
        assertTrue("Lockout must be active after 5 failures", vm.lockoutRemainingSeconds.value > 0L)
        assertTrue(vm.auditLog.value.any { it.action == "ADMIN_LOCKOUT" })

        val lockedAttempt = vm.unlockAdmin("739104")
        assertFalse("Access must be denied during lockout period", lockedAttempt)

        every { SystemClock.elapsedRealtime() } returns (120_000L + 35_000L)

        val postLockoutAttempt = vm.unlockAdmin("739104")
        assertTrue("Authentication must succeed after lockout expires", postLockoutAttempt)
        assertTrue(vm.isAuthorized.value)
    }

    @Test
    fun test_sessionExpiration_autoRelocksAfterInactivityTimeout() = runTest(testDispatcher) {
        coEvery { assignmentDao.updateStatus(any(), any(), any(), any()) } returns Unit

        val vm = createViewModel()
        advanceUntilIdle()

        vm.provisionMasterPin("482910")
        assertTrue(vm.unlockAdmin("482910"))
        assertTrue(vm.isAuthorized.value)

        every { SystemClock.elapsedRealtime() } returns (120_000L + 301_000L)

        vm.updateAssignmentStatus("task-99", "COMPLETED")
        advanceUntilIdle()

        assertFalse("Session must be revoked after timeout", vm.isAuthorized.value)
        coVerify(exactly = 0) { assignmentDao.updateStatus("task-99", any(), any(), any()) }
        assertTrue(vm.auditLog.value.any { it.action == "UNAUTHORIZED_ACCESS_BLOCKED" })
    }

    @Test
    fun test_biometricUnlock_succeeds_when_provisioned() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        assertFalse("Biometric unlock fails when not provisioned", vm.unlockWithBiometric())
        assertFalse(vm.isAuthorized.value)

        assertTrue(vm.provisionMasterPin("518293"))
        advanceUntilIdle()

        assertTrue("Biometric unlock must succeed when provisioned", vm.unlockWithBiometric())
        assertTrue(vm.isAuthorized.value)
        assertTrue(vm.auditLog.value.any { it.action == "ADMIN_BIOMETRIC_UNLOCKED" })
    }

    @Test
    fun test_sessionCountdown_and_extendSession() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.provisionMasterPin("518293")
        assertTrue(vm.unlockAdmin("518293"))
        assertTrue(vm.isAuthorized.value)

        val initialRemaining = vm.sessionRemainingSeconds.value
        assertTrue("Initial session remaining should be ~300s", initialRemaining in 290L..300L)

        vm.extendSession()
        val extendedRemaining = vm.sessionRemainingSeconds.value
        assertTrue("Extended session should be > initial", extendedRemaining >= initialRemaining)
        assertTrue(vm.auditLog.value.any { it.action == "SESSION_EXTENDED" })
    }

    @Test
    fun test_escalatingLockout_tiers() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.provisionMasterPin("518293")

        for (i in 1..5) vm.unlockAdmin("900$i")
        assertEquals(30L, vm.lockoutRemainingSeconds.value)

        every { SystemClock.elapsedRealtime() } returns (120_000L + 31_000L)
        for (i in 6..10) vm.unlockAdmin("900$i")
        assertEquals(60L, vm.lockoutRemainingSeconds.value)

        every { SystemClock.elapsedRealtime() } returns (120_000L + 95_000L)
        for (i in 11..15) vm.unlockAdmin("90$i")
        assertEquals(300L, vm.lockoutRemainingSeconds.value)

        every { SystemClock.elapsedRealtime() } returns (120_000L + 400_000L)
        for (i in 16..20) vm.unlockAdmin("90$i")
        assertEquals(900L, vm.lockoutRemainingSeconds.value)
    }

    @Test
    fun test_auditTrail_hashChained_persisted_and_signedEncryptedExport() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        assertTrue(vm.provisionMasterPin("518293"))
        assertTrue(vm.unlockAdmin("518293"))
        vm.recordAuditAction("TEST_ACTION", "Testing hash-chained audit trail persistence")
        advanceUntilIdle()

        val entries = vm.auditLog.value
        assertTrue(entries.size >= 2)
        val latest = entries.first()
        val previous = entries[1]
        assertTrue("entryHash must be populated", latest.entryHash.length == 64)
        assertEquals("Hash chain prevHash must link to previous entryHash", previous.entryHash, latest.prevHash)
        assertEquals("ecdsa-sig-test", latest.signature)

        val json = vm.getExportableAuditLogJson()
        assertTrue("Exported JSON should contain TEST_ACTION", json.contains("TEST_ACTION"))
        assertTrue("Exported JSON should contain entryHash", json.contains("entryHash"))
        assertTrue("Exported JSON should be valid JSON array", json.trim().startsWith("[") && json.trim().endsWith("]"))

        val encryptedExport = vm.getExportableSignedEncryptedAuditLogJson()
        assertTrue(encryptedExport.contains("NEXUS_SIGNED_ENCRYPTED_AUDIT_V1"))
        assertTrue(encryptedExport.contains("AES-256-GCM"))
        assertTrue(encryptedExport.contains("ecdsa-sig-test"))
        assertFalse("Ciphertext must not expose raw plaintext TEST_ACTION", encryptedExport.contains("TEST_ACTION"))
    }
}
